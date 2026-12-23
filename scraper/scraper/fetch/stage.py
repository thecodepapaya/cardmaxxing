"""The fetch stage: load due sources, fetch, hash, store, record."""

from __future__ import annotations

import logging
import time
from collections.abc import Callable
from dataclasses import dataclass
from datetime import datetime, timedelta
from typing import Any

import httpx

from scraper.core.models import ChangedDocument, FetchResult, Run

from .http import FetchError, PoliteFetcher
from .normalise import decode_html, html_main_text, sha256_hex
from .render import Renderer, default_renderer

log = logging.getLogger("scraper.fetch")

CADENCE_DAYS = {"daily": 1, "weekly": 7, "monthly": 30}
# A nightly cron fires a few seconds earlier or later than the night before; without
# a grace period a daily source would be skipped every other night.
DUE_GRACE = timedelta(hours=1)
# Plain-HTTP HTML with less main text than this is probably a JavaScript shell.
THIN_TEXT_CHARS = 200

TEXT_CONTENT_TYPE = "text/plain; charset=utf-8"
HTML_CONTENT_TYPE = "text/html; charset=utf-8"
PDF_CONTENT_TYPE = "application/pdf"


@dataclass(frozen=True)
class FetchedDocument:
    content: bytes
    content_type: str
    sha256: str  # sha256 of `content`, the exact stored bytes
    http_status: int
    # HTML only: sha256 of the normalised main text. Decides new vs unchanged so
    # navigation or timestamp noise does not trigger re-extraction. None for PDFs.
    text_sha256: str | None = None


def is_due(last_fetched_at: datetime | None, cadence: str, now: datetime) -> bool:
    if last_fetched_at is None:
        return True
    return last_fetched_at <= now - timedelta(days=CADENCE_DAYS[cadence]) + DUE_GRACE


def _looks_like_pdf(body: bytes, content_type: str) -> bool:
    return body[:1024].lstrip().startswith(b"%PDF-") or "application/pdf" in content_type.lower()


def fetch_document(
    fetcher: PoliteFetcher, url: str, fmt: str, renderer: Renderer | None
) -> FetchedDocument:
    """Fetch one URL. The bytes as served are what is stored and hashed.

    PDF: the bytes as served, hashed as they are.
    HTML: the bytes as served (or, for a JavaScript shell, the browser-rendered
    HTML), stored under the sha256 of those exact bytes so citations point at
    exact bytes. Alongside, the sha256 of the normalised main text, which the
    stage uses only to decide whether the page meaningfully changed.
    """
    resp = fetcher.get(url)
    if not resp.body:
        raise FetchError("empty response", resp.status)
    if _looks_like_pdf(resp.body, resp.content_type):
        if not resp.body.lstrip().startswith(b"%PDF-"):
            raise FetchError("served as application/pdf but is not a PDF", resp.status)
        return FetchedDocument(resp.body, PDF_CONTENT_TYPE, sha256_hex(resp.body), resp.status)
    if fmt == "pdf":
        raise FetchError(
            f"expected a PDF, got {resp.content_type or 'unknown content type'}", resp.status
        )

    body = resp.body
    content_type = resp.content_type or HTML_CONTENT_TYPE
    text = html_main_text(decode_html(body, resp.content_type))
    if len(text) < THIN_TEXT_CHARS and renderer is not None:
        log.info("thin html from %s (%d chars); rendering with a browser", url, len(text))
        try:
            rendered_html = renderer.render(url)
            rendered = html_main_text(rendered_html)
        except FetchError as exc:
            if not text:
                raise
            log.warning("render failed for %s (%s); keeping plain-HTTP text", url, exc)
        else:
            if len(rendered) > len(text):
                text = rendered
                body = rendered_html.encode("utf-8")
                content_type = HTML_CONTENT_TYPE
    if not text:
        raise FetchError("page has no extractable text", resp.status)
    return FetchedDocument(
        body,
        content_type,
        sha256_hex(body),
        resp.status,
        text_sha256=sha256_hex(text.encode("utf-8")),
    )


def _store_document(conn: Any, doc: FetchedDocument) -> None:
    conn.execute(
        """INSERT INTO raw_documents (sha256, content, content_type, byte_size)
           VALUES (%s, %s, %s, %s) ON CONFLICT (sha256) DO NOTHING""",
        (doc.sha256, doc.content, doc.content_type, len(doc.content)),
    )


def _tier4_stub(url: str, text_sha256: str) -> FetchedDocument:
    """Community pages are only a "changed, go look" signal, so their text is never stored.

    The stored stub is the URL plus the hash of the normalised page text; it changes
    exactly when the page text does, and holds no usernames or posts.
    """
    data = f"community page; go look: {url}\ncontent-sha256: {text_sha256}\n".encode()
    return FetchedDocument(data, TEXT_CONTENT_TYPE, sha256_hex(data), 200)


def fetch_sources(
    conn: Any,
    run: Run,
    *,
    http: httpx.Client,
    now: datetime,
    renderer: Renderer | None = None,
    delay: float = 2.0,
    sleep: Callable[[float], None] = time.sleep,
) -> FetchResult:
    """Fetch every due source, then write everything in one short transaction.

    Network work happens first with no transaction held open; re-running a night
    reuses its earlier rows and retries only the errors.
    """
    if renderer is None:
        renderer = default_renderer(
            user_agent=http.headers.get("User-Agent", "cardcatalog-scraper/1.0")
        )
    fetcher = PoliteFetcher(http, delay=delay, sleep=sleep)

    try:
        sources = conn.execute(
            """SELECT id, url, tier, format, cadence, active, last_fetched_at, last_sha256,
                      last_text_sha256
               FROM sources ORDER BY id"""
        ).fetchall()
        earlier = {
            r["source_id"]: r
            for r in conn.execute(
                "SELECT source_id, outcome, document_sha256 FROM source_fetches WHERE run_id = %s",
                (run.id,),
            ).fetchall()
        }
        conn.commit()  # end the read transaction before any network work
    except BaseException:
        conn.rollback()
        raise
    tiers = {s["id"]: s["tier"] for s in sources}

    changed: list[ChangedDocument] = []
    unchanged = errors = skipped = signals = 0
    skips: list[int] = []
    failures: list[tuple[int, FetchError]] = []
    docs: list[tuple[Any, FetchedDocument]] = []

    for src in sources:
        sid = src["id"]
        if sid in earlier and earlier[sid]["outcome"] != "error":
            row = earlier[sid]
            if row["outcome"] == "new":
                if tiers[sid] == 4:
                    signals += 1
                else:
                    changed.append(ChangedDocument(sid, row["document_sha256"], tiers[sid]))
            elif row["outcome"] == "unchanged":
                unchanged += 1
            else:
                skipped += 1
            continue
        if sid not in earlier and (
            not src["active"] or not is_due(src["last_fetched_at"], src["cadence"], now)
        ):
            skips.append(sid)
            skipped += 1
            continue
        if not src["active"]:
            skipped += 1  # inactive source with an earlier error row: leave the row alone
            continue
        try:
            doc = fetch_document(fetcher, src["url"], src["format"], renderer)
        except FetchError as exc:
            log.warning("fetch failed for source %s: %s", sid, exc)
            failures.append((sid, exc))
            errors += 1
            continue
        except Exception as exc:  # one bad source must not stop the night
            log.exception("unexpected failure for source %s", sid)
            failures.append((sid, FetchError(f"{type(exc).__name__}: {exc}")))
            errors += 1
            continue
        if src["tier"] == 4:
            doc = _tier4_stub(src["url"], doc.text_sha256 or doc.sha256)
        docs.append((src, doc))

    try:
        for sid in skips:
            conn.execute(
                """INSERT INTO source_fetches (run_id, source_id, fetched_at, outcome)
                   VALUES (%s, %s, %s, 'skipped') ON CONFLICT (run_id, source_id) DO NOTHING""",
                (run.id, sid, now),
            )
        for sid, exc in failures:
            _record_error(conn, run.id, sid, now, exc)
        for src, doc in docs:
            sid = src["id"]
            _store_document(conn, doc)
            is_new = _is_new(doc, src)
            conn.execute(
                """INSERT INTO source_fetches (run_id, source_id, fetched_at, outcome, http_status, document_sha256)
                   VALUES (%s, %s, %s, %s, %s, %s)
                   ON CONFLICT (run_id, source_id) DO UPDATE
                   SET fetched_at = EXCLUDED.fetched_at, outcome = EXCLUDED.outcome,
                       http_status = EXCLUDED.http_status, document_sha256 = EXCLUDED.document_sha256,
                       error = NULL""",
                (run.id, sid, now, "new" if is_new else "unchanged", doc.http_status, doc.sha256),
            )
            if is_new:
                conn.execute(
                    """UPDATE sources SET last_fetched_at = %s, last_changed_at = %s, last_sha256 = %s,
                                          last_text_sha256 = %s
                       WHERE id = %s""",
                    (now, now, doc.sha256, doc.text_sha256, sid),
                )
                if src["tier"] == 4:
                    signals += 1  # "changed, go look": never data, never extracted
                else:
                    changed.append(ChangedDocument(sid, doc.sha256, src["tier"]))
            else:
                # last_sha256 keeps naming the document the current facts came from.
                conn.execute(
                    """UPDATE sources SET last_fetched_at = %s,
                                          last_text_sha256 = coalesce(last_text_sha256, %s)
                       WHERE id = %s""",
                    (now, doc.text_sha256, sid),
                )
                unchanged += 1
        conn.commit()
    except BaseException:
        conn.rollback()
        raise
    return FetchResult(
        changed=changed, unchanged=unchanged, errors=errors, skipped=skipped, signals=signals
    )


def _is_new(doc: FetchedDocument, src: Any) -> bool:
    """HTML whose text hash is known on both sides: compare normalised text.
    Otherwise (PDFs, community stubs, a source's first HTML fetch since text
    hashes were introduced): compare the exact bytes."""
    if doc.text_sha256 is not None and src["last_text_sha256"] is not None:
        return doc.text_sha256 != src["last_text_sha256"]
    return doc.sha256 != src["last_sha256"]


def _record_error(conn: Any, run_id: int, source_id: int, now: datetime, exc: FetchError) -> None:
    conn.execute(
        """INSERT INTO source_fetches (run_id, source_id, fetched_at, outcome, http_status, error)
           VALUES (%s, %s, %s, 'error', %s, %s)
           ON CONFLICT (run_id, source_id) DO UPDATE
           SET fetched_at = EXCLUDED.fetched_at, outcome = 'error',
               http_status = EXCLUDED.http_status, document_sha256 = NULL, error = EXCLUDED.error""",
        (run_id, source_id, now, exc.http_status, str(exc)[:1000]),
    )
