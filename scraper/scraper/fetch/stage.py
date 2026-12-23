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
PDF_CONTENT_TYPE = "application/pdf"


@dataclass(frozen=True)
class FetchedDocument:
    content: bytes
    content_type: str
    sha256: str
    http_status: int


def is_due(last_fetched_at: datetime | None, cadence: str, now: datetime) -> bool:
    if last_fetched_at is None:
        return True
    return last_fetched_at <= now - timedelta(days=CADENCE_DAYS[cadence]) + DUE_GRACE


def _looks_like_pdf(body: bytes, content_type: str) -> bool:
    return body[:1024].lstrip().startswith(b"%PDF-") or "application/pdf" in content_type.lower()


def fetch_document(
    fetcher: PoliteFetcher, url: str, fmt: str, renderer: Renderer | None
) -> FetchedDocument:
    """Fetch one URL and reduce it to the bytes we store and hash.

    PDF: the bytes as served, hashed as they are.
    HTML: the normalised main text (UTF-8). The hash is the sha256 of exactly the
    stored bytes, so raw_documents' own hash check holds, and navigation, scripts
    and timestamps cannot change it.
    """
    resp = fetcher.get(url)
    if not resp.body:
        raise FetchError("empty response", resp.status)
    if _looks_like_pdf(resp.body, resp.content_type):
        if not resp.body.lstrip().startswith(b"%PDF-"):
            raise FetchError("served as application/pdf but is not a PDF", resp.status)
        return FetchedDocument(resp.body, PDF_CONTENT_TYPE, sha256_hex(resp.body), resp.status)
    if fmt == "pdf":
        raise FetchError(f"expected a PDF, got {resp.content_type or 'unknown content type'}", resp.status)

    text = html_main_text(decode_html(resp.body, resp.content_type))
    if len(text) < THIN_TEXT_CHARS and renderer is not None:
        log.info("thin html from %s (%d chars); rendering with a browser", url, len(text))
        rendered = html_main_text(renderer.render(url))
        if len(rendered) > len(text):
            text = rendered
    if not text:
        raise FetchError("page has no extractable text", resp.status)
    data = text.encode("utf-8")
    return FetchedDocument(data, TEXT_CONTENT_TYPE, sha256_hex(data), resp.status)


def _store_document(conn: Any, doc: FetchedDocument) -> None:
    conn.execute(
        """INSERT INTO raw_documents (sha256, content, content_type, byte_size)
           VALUES (%s, %s, %s, %s) ON CONFLICT (sha256) DO NOTHING""",
        (doc.sha256, doc.content, doc.content_type, len(doc.content)),
    )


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
    """Fetch every due source and commit once. Re-running a night reuses its earlier rows."""
    if renderer is None:
        renderer = default_renderer()
    fetcher = PoliteFetcher(http, delay=delay, sleep=sleep)

    try:
        sources = conn.execute(
            """SELECT id, url, tier, format, cadence, last_fetched_at, last_sha256
               FROM sources WHERE active ORDER BY id"""
        ).fetchall()
        earlier = {
            r["source_id"]: r
            for r in conn.execute(
                "SELECT source_id, outcome, document_sha256 FROM source_fetches WHERE run_id = %s",
                (run.id,),
            ).fetchall()
        }
        tiers = {s["id"]: s["tier"] for s in sources}

        changed: list[ChangedDocument] = []
        unchanged = errors = skipped = signals = 0

        def count_earlier(row: Any, source_id: int) -> None:
            nonlocal unchanged, errors, skipped, signals
            outcome = row["outcome"]
            if outcome == "new":
                if tiers[source_id] == 4:
                    signals += 1
                else:
                    changed.append(ChangedDocument(source_id, row["document_sha256"], tiers[source_id]))
            elif outcome == "unchanged":
                unchanged += 1
            elif outcome == "error":
                errors += 1
            else:
                skipped += 1

        for src in sources:
            sid = src["id"]
            if sid in earlier and earlier[sid]["outcome"] != "error":
                count_earlier(earlier[sid], sid)
                continue
            if sid not in earlier and not is_due(src["last_fetched_at"], src["cadence"], now):
                conn.execute(
                    """INSERT INTO source_fetches (run_id, source_id, fetched_at, outcome)
                       VALUES (%s, %s, %s, 'skipped') ON CONFLICT (run_id, source_id) DO NOTHING""",
                    (run.id, sid, now),
                )
                skipped += 1
                continue

            try:
                doc = fetch_document(fetcher, src["url"], src["format"], renderer)
            except FetchError as exc:
                log.warning("fetch failed for source %s: %s", sid, exc)
                _record_error(conn, run.id, sid, now, exc)
                errors += 1
                continue
            except Exception as exc:  # one bad source must not stop the night
                log.exception("unexpected failure for source %s", sid)
                _record_error(conn, run.id, sid, now, FetchError(f"{type(exc).__name__}: {exc}"))
                errors += 1
                continue

            _store_document(conn, doc)
            is_new = doc.sha256 != src["last_sha256"]
            outcome = "new" if is_new else "unchanged"
            conn.execute(
                """INSERT INTO source_fetches (run_id, source_id, fetched_at, outcome, http_status, document_sha256)
                   VALUES (%s, %s, %s, %s, %s, %s)
                   ON CONFLICT (run_id, source_id) DO UPDATE
                   SET fetched_at = EXCLUDED.fetched_at, outcome = EXCLUDED.outcome,
                       http_status = EXCLUDED.http_status, document_sha256 = EXCLUDED.document_sha256,
                       error = NULL""",
                (run.id, sid, now, outcome, doc.http_status, doc.sha256),
            )
            if is_new:
                conn.execute(
                    """UPDATE sources SET last_fetched_at = %s, last_changed_at = %s, last_sha256 = %s
                       WHERE id = %s""",
                    (now, now, doc.sha256, sid),
                )
                if src["tier"] == 4:
                    signals += 1  # "changed, go look": never data, never extracted
                else:
                    changed.append(ChangedDocument(sid, doc.sha256, src["tier"]))
            else:
                conn.execute("UPDATE sources SET last_fetched_at = %s WHERE id = %s", (now, sid))
                unchanged += 1

        conn.commit()
    except BaseException:
        conn.rollback()
        raise
    return FetchResult(changed=changed, unchanged=unchanged, errors=errors, skipped=skipped, signals=signals)


def _record_error(conn: Any, run_id: int, source_id: int, now: datetime, exc: FetchError) -> None:
    conn.execute(
        """INSERT INTO source_fetches (run_id, source_id, fetched_at, outcome, http_status, error)
           VALUES (%s, %s, %s, 'error', %s, %s)
           ON CONFLICT (run_id, source_id) DO UPDATE
           SET fetched_at = EXCLUDED.fetched_at, outcome = 'error',
               http_status = EXCLUDED.http_status, document_sha256 = NULL, error = EXCLUDED.error""",
        (run_id, source_id, now, exc.http_status, str(exc)[:1000]),
    )
