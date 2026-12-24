"""The discover stage (server-interfaces.md 4.3, 4.4; decisions.md P37).

Nobody types a card. Each issuer in the registry has one to three listing pages
(``sources.role = 'index'``); fetch stores them, and this stage reads what fetch
stored. It makes no HTTP request of its own.

Part 1, for each listing page whose text changed since discover last read it:

1. the issuer's identity fact is staged, without a model, when the registry
   name is printed on the page;
2. the page's anchors on the issuer's own hosts are collected, without a model;
3. the model lists the cards the page names (one call per chunk of text);
4. code checks every item: the quote and the name must be literally on the
   page, a network must be named on the page, a product link must be one of the
   anchors of step 2;
5. code decides whether an item is a card the issuer already has;
6. code mints the id of a new card and inserts it as a ``candidate`` with its
   ``card_product``/``identity`` fact. The model never supplies an id or a URL;
7. a listed card the page stopped naming on two changed readings in a row is
   sent to review (``not_listed``);
8. the page's text hash is recorded, so an unchanged page costs no call.

Each page is one transaction, and no transaction is open while the model works.
The stage stops starting pages at ``DISCOVER_MAX_CALLS``, ``LLM_MAX_COST_USD`` or
its share of the run's time, and reports ``partial_reason``; the pages left are
read on a later night. A page whose own reading fails goes behind the pages that
have not failed, and after PAGE_HOLD_AFTER failures in a row waits PAGE_HOLD_FOR,
so it never keeps the stage from the issuers after it. When the database has
reached ``DATABASE_MAX_MB`` the stage does nothing and is partial.

Part 2, without a model, runs every night: a card's own page becomes a source,
links to its terms, fees and benefits found on that page become sources, and a
candidate's network is filled from its own page when the page names exactly one.

Nothing here publishes anything. An identity fact is tier 2, so reconcile sends
it to review and the owner confirms it on the review page.
"""

from __future__ import annotations

import hashlib
import re
import time
from collections.abc import Callable, Sequence
from dataclasses import dataclass, fields, replace
from datetime import UTC, datetime, timedelta
from typing import Any

import psycopg

from scraper.core.config import Settings
from scraper.core.db import Jsonb, database_full, end_read, select_rows, transaction
from scraper.core.llm import LLMClient, LLMError, LLMUsage
from scraper.core.log import get_logger
from scraper.core.models import (
    CONFLICT_DETAIL_NETWORK_UNKNOWN,
    CONFLICT_DETAIL_NOT_LISTED,
    CONFLICT_DETAIL_POSSIBLE_DUPLICATE_PRODUCT,
    IDENTITY_FIELD,
    CardProductRow,
    DiscoverResult,
    IssuerRow,
    Run,
    summarise_result,
)
from scraper.discover.links import Anchor, is_pdf, keyword_of, parse_anchors
from scraper.discover.names import (
    NETWORKS,
    contains_words,
    fold,
    mint_id,
    name_key,
    name_tokens,
    near_match,
    networks_named,
    short_name,
)
from scraper.discover.prompt import REPLY_SCHEMA, SCHEMA_NAME, SYSTEM_PROMPT, user_message
from scraper.extract.chunking import DEFAULT_MAX_CHARS, chunk_pages
from scraper.extract.citations import normalise, verify_citation
from scraper.extract.text import DocumentTextError, Page, extract_pages

log = get_logger(__name__)

MAX_NAME_CHARS = 120
MAX_CO_BRAND_CHARS = 80
MAX_QUOTE_CHARS = 500
MAX_ISSUER_QUOTE_CHARS = 240
MAX_DESCRIPTION_CHARS = 200
# This many pages in a row failing without an answer from the model means the provider,
# not the pages.
MAX_PROVIDER_FAILURES = 3
# sources.discover_failures: from this many failed readings in a row on, the page waits
# PAGE_HOLD_FOR before the next try.
PAGE_HOLD_AFTER = 3
PAGE_HOLD_FOR = timedelta(days=7)
# A fact that still speaks for its entity: waiting, published, or refused by the owner.
# One rejected by reconcile alone (say, its document was replaced before review) does not.
_LIVE_FACT = (
    "(status IN ('staging', 'conflict', 'published', 'superseded') OR review_decision = 'rejected')"
)


@dataclass(frozen=True)
class DiscoverStageResult(DiscoverResult):
    """DiscoverResult plus the counts the run stats should show
    (summarise_result writes every field to pipeline_runs.stats.discover).

    dropped_items     model items refused by the guards (quote, name, network, kind)
    renames           identity facts staged for a listed card printed under a new name
    networks_filled   candidates whose network was read from their own page
    failed_pages      listing pages whose reading failed (model or unexpected error)
    unreadable_pages  listing pages whose text could not be read
    pending_pages     changed listing pages left for a later night
    held_pages        changed listing pages that wait after failing several times
    """

    dropped_items: int = 0
    renames: int = 0
    networks_filled: int = 0
    failed_pages: int = 0
    unreadable_pages: int = 0
    pending_pages: int = 0
    held_pages: int = 0


@dataclass(frozen=True)
class CardItem:
    """One card the model named, after the guards."""

    name: str
    kind: str
    network: str | None
    co_brand: str | None
    quote: str
    product_url: str | None
    page: int


@dataclass
class _Counts:
    pages: int = 0
    candidates: int = 0
    matched_existing: int = 0
    possible_duplicates: int = 0
    not_listed: int = 0
    issuer_identities: int = 0
    sources_added: int = 0
    dropped_items: int = 0
    renames: int = 0
    networks_filled: int = 0
    failed_pages: int = 0
    unreadable_pages: int = 0
    pending_pages: int = 0
    held_pages: int = 0

    def add(self, other: _Counts) -> None:
        for f in fields(self):
            setattr(self, f.name, getattr(self, f.name) + getattr(other, f.name))


@dataclass
class _Budget:
    max_calls: int
    max_cost_usd: float
    llm: LLMClient
    usage_before: LLMUsage
    deadline: float | None = None
    clock: Callable[[], float] = time.monotonic
    calls: int = 0
    stopped: str | None = None
    streak: int = 0

    def cost(self) -> float:
        return self.llm.usage.since(self.usage_before).spend_usd

    def exhausted(self) -> str | None:
        """Why no further page may be started, or None."""
        if self.calls >= self.max_calls:
            return f"DISCOVER_MAX_CALLS ({self.max_calls}) reached"
        return self.overrun()

    def overrun(self) -> str | None:
        """Why not even the next part of a page already started may be read."""
        if self.deadline is not None and self.clock() >= self.deadline:
            return "discover's share of RUN_TIME_LIMIT_S used up"
        if self.cost() >= self.max_cost_usd:
            return f"LLM_MAX_COST_USD ({self.max_cost_usd:g}) reached"
        return None


class _OutOfBudget(Exception):
    """The money or the time ran out between two parts of a page; it stays unread."""


# ---------------------------------------------------------------------------
# Entry point
# ---------------------------------------------------------------------------


def discover_products(
    conn: psycopg.Connection,
    run: Run,
    *,
    llm: LLMClient,
    settings: Settings,
    max_chunk_chars: int = DEFAULT_MAX_CHARS,
    now: datetime | None = None,
    deadline: float | None = None,
    clock: Callable[[], float] = time.monotonic,
) -> DiscoverResult:
    """Read changed listing pages into candidate cards, then follow cards' own pages.

    Never raises for a model failure: the pages not read stay pending and the
    result carries ``partial_reason``. Raises psycopg.OperationalError when the
    database connection is lost. `deadline` is the value of `clock` after which no
    page, and no further part of one, is started.
    """
    now = now or datetime.now(UTC)
    if full := database_full(conn, settings.database_max_mb):
        log.error("discover.database_full", extra={"reason": full})
        return DiscoverStageResult(partial_reason=full)
    counts = _Counts()
    budget = _Budget(
        max_calls=settings.discover_max_calls,
        max_cost_usd=settings.llm_max_cost_usd,
        llm=llm,
        usage_before=replace(llm.usage),
        deadline=deadline,
        clock=clock,
    )
    for src in _index_sources(conn):
        _handle_index_page(conn, run, src, budget, counts, max_chunk_chars, now)

    _follow_cards(conn, settings, counts)

    result = DiscoverStageResult(
        pages=counts.pages,
        candidates=counts.candidates,
        matched_existing=counts.matched_existing,
        possible_duplicates=counts.possible_duplicates,
        not_listed=counts.not_listed,
        issuer_identities=counts.issuer_identities,
        sources_added=counts.sources_added,
        calls=budget.calls,
        partial_reason=_partial_reason(counts, budget.stopped),
        model_usage=llm.usage.since(budget.usage_before),
        dropped_items=counts.dropped_items,
        renames=counts.renames,
        networks_filled=counts.networks_filled,
        failed_pages=counts.failed_pages,
        unreadable_pages=counts.unreadable_pages,
        pending_pages=counts.pending_pages,
        held_pages=counts.held_pages,
    )
    log.info("discover.done", extra=summarise_result(result))
    return result


def _partial_reason(counts: _Counts, stopped: str | None) -> str | None:
    if not counts.failed_pages and not counts.pending_pages:
        return None
    text = (
        f"{counts.pages} listing pages read, {counts.failed_pages} failed,"
        f" {counts.pending_pages} left"
    )
    return f"{text}; stopped: {stopped}" if stopped else text


def _describe(exc: Exception) -> str:
    return f"{type(exc).__name__}: {str(exc)[:300]}"


# ---------------------------------------------------------------------------
# Part 1: listing pages
# ---------------------------------------------------------------------------


def _index_sources(conn: psycopg.Connection) -> list[dict[str, Any]]:
    """Active listing pages that have a stored document: those whose last reading did
    not fail first, then larger issuers first."""
    rows = conn.execute(
        """
        SELECT s.id, s.url, s.tier, s.format, s.issuer_id, s.last_sha256,
               s.discovered_text_sha256, s.discover_after
          FROM sources s
          JOIN issuers i ON i.id = s.issuer_id
          JOIN raw_documents d ON d.sha256 = s.last_sha256
         WHERE s.role = 'index' AND s.active AND s.fetch_state <> 'needs_render'
         ORDER BY s.discover_failures, i.size_rank DESC, s.id
        """
    ).fetchall()
    end_read(conn)
    return rows


def _handle_index_page(
    conn: psycopg.Connection,
    run: Run,
    src: dict[str, Any],
    budget: _Budget,
    counts: _Counts,
    max_chunk_chars: int,
    now: datetime,
) -> None:
    try:
        with transaction(conn):
            pages, raw = _document_pages(conn, src["last_sha256"], src["format"])
    except DocumentTextError as exc:
        counts.unreadable_pages += 1
        log.warning(
            "discover.page_unreadable",
            extra={"source_id": src["id"], "error": _describe(exc)},
        )
        return
    text_hash = _text_hash(pages)
    if text_hash == src["discovered_text_sha256"]:
        return
    if src["discover_after"] is not None and src["discover_after"] > now:
        counts.held_pages += 1
        return
    if budget.stopped is None:
        budget.stopped = budget.exhausted()
    if budget.stopped is not None:
        counts.pending_pages += 1
        return

    try:
        _read_index_page(conn, run, src, pages, raw, text_hash, budget, counts, max_chunk_chars)
    except _OutOfBudget as exc:
        budget.stopped = str(exc)
        counts.pending_pages += 1
    except LLMError as exc:
        counts.failed_pages += 1
        # A page the model answered badly says nothing about the provider.
        budget.streak = 0 if exc.answered else budget.streak + 1
        log.warning(
            "discover.page_failed",
            extra={"source_id": src["id"], "scope": exc.scope, "error": _describe(exc)},
        )
        if exc.scope in ("stop", "outage") or budget.streak >= MAX_PROVIDER_FAILURES:
            budget.stopped = _describe(exc)
        if exc.scope == "input":
            _page_failed(conn, src["id"], now)
    except psycopg.OperationalError:
        raise  # the connection, not the page
    except Exception as exc:  # one bad page must not stop the night
        if conn.closed:
            raise
        conn.rollback()
        counts.failed_pages += 1
        log.exception(
            "discover.page_failed", extra={"source_id": src["id"], "error": _describe(exc)}
        )
        _page_failed(conn, src["id"], now)
    else:
        budget.streak = 0
        counts.pages += 1


def _page_failed(conn: psycopg.Connection, source_id: int, now: datetime) -> None:
    """Count a failed reading of the page itself (not an outage of the provider)."""
    with transaction(conn):
        conn.execute(
            """
            UPDATE sources
               SET discover_failures = least(discover_failures + 1, 1000),
                   discover_after = CASE WHEN discover_failures + 1 >= %s THEN %s END
             WHERE id = %s
            """,
            (PAGE_HOLD_AFTER, now + PAGE_HOLD_FOR, source_id),
        )


def _read_index_page(
    conn: psycopg.Connection,
    run: Run,
    src: dict[str, Any],
    pages: list[Page],
    raw: dict[str, Any],
    text_hash: str,
    budget: _Budget,
    counts: _Counts,
    max_chunk_chars: int,
) -> None:
    issuer = _issuer(conn, src["issuer_id"])
    known_names = [
        r["name"]
        for r in conn.execute(
            "SELECT name FROM card_products WHERE issuer_id = %s ORDER BY id", (issuer.id,)
        ).fetchall()
    ]
    end_read(conn)
    anchors = parse_anchors(bytes(raw["content"]), raw["content_type"], src["url"], issuer.domains)
    page_map = {p.number: p.text for p in pages}

    # The model works with no transaction open.
    chunks = chunk_pages(pages, max_chunk_chars)
    raw_items: list[Any] = []
    for number, chunk in enumerate(chunks):
        if number and (reason := budget.overrun()):
            raise _OutOfBudget(reason)
        budget.calls += 1
        content = budget.llm.complete_json(
            system=SYSTEM_PROMPT,
            user=user_message(
                issuer_name=issuer.name,
                page_url=src["url"],
                chunk=chunk,
                chunk_count=len(chunks),
                anchors=anchors,
                known_names=known_names,
            ),
            schema=REPLY_SCHEMA,
            schema_name=SCHEMA_NAME,
        ).content
        cards = content.get("cards") if isinstance(content, dict) else None
        if not isinstance(cards, list):
            raise LLMError('reply has no "cards" list', status=200, scope="input")
        raw_items.extend(cards)

    items, dropped = check_items(raw_items, page_map, anchors)
    tally = _Counts(dropped_items=dropped)  # added to the totals only once committed
    with transaction(conn):
        page = _PageWriter(conn, run, src, issuer, tally)
        page.stage_issuer_identity(pages)
        shown = page.place_items(items)
        page.flag_not_listed(page_map, shown)
        conn.execute(
            "UPDATE sources SET discovered_text_sha256 = %s, discover_failures = 0,"
            " discover_after = NULL WHERE id = %s",
            (text_hash, src["id"]),
        )
    counts.add(tally)
    log.info(
        "discover.page_read",
        extra={
            "source_id": src["id"],
            "issuer_id": issuer.id,
            "anchors": len(anchors),
            "items": len(items),
            "dropped": dropped,
        },
    )


# ---------------------------------------------------------------------------
# Guards (step 4): what the model said against what the page says
# ---------------------------------------------------------------------------


def check_items(
    raw_items: Sequence[Any], page_map: dict[int, str], anchors: Sequence[Anchor]
) -> tuple[list[CardItem], int]:
    """Keep the items the page itself backs; return them and how many were dropped.

    Dropped: no literal quote, a name that is neither in the quote nor on the
    page, a kind that is not credit or debit, a network the page does not name
    as a word. A ``product_url`` that is not literally one of `anchors` becomes
    None; so does a co-brand the page does not print.
    """
    anchor_urls = {a.url for a in anchors}
    whole = {n: normalise(t) for n, t in page_map.items()}
    page_networks = set(networks_named("\n".join(page_map.values())))
    items: list[CardItem] = []
    dropped = 0
    for raw in raw_items:
        item = _check_item(raw, page_map, whole, page_networks, anchor_urls)
        if item is None:
            dropped += 1
        else:
            items.append(item)
    return items, dropped


def _text(value: Any, limit: int) -> str | None:
    if not isinstance(value, str):
        return None
    text = normalise(value)
    return text if 0 < len(text) <= limit else None


def _check_item(
    raw: Any,
    page_map: dict[int, str],
    whole: dict[int, str],
    page_networks: set[str],
    anchor_urls: set[str],
) -> CardItem | None:
    if not isinstance(raw, dict):
        return None
    name = _text(raw.get("name"), MAX_NAME_CHARS)
    quote = _text(raw.get("quote"), MAX_QUOTE_CHARS)
    kind = raw.get("kind")
    if name is None or quote is None or kind not in ("credit", "debit"):
        return None
    if not verify_citation(quote, page_map, None):
        return None
    if name not in quote and not any(name in text for text in whole.values()):
        return None
    if not fold(name):
        return None  # nothing an id or a match could be made from
    network = raw.get("network")
    if network is not None and (network not in NETWORKS or network not in page_networks):
        return None
    url = raw.get("product_url")
    if not isinstance(url, str) or url not in anchor_urls:
        url = None
    co_brand = _text(raw.get("co_brand"), MAX_CO_BRAND_CHARS)
    if co_brand is not None and not any(co_brand in text for text in whole.values()):
        co_brand = None
    page_no = next(n for n in sorted(whole) if quote in whole[n])
    return CardItem(name, kind, network, co_brand, quote, url, page_no)


# ---------------------------------------------------------------------------
# Steps 1, 5, 6, 7: one page's writes, inside one transaction
# ---------------------------------------------------------------------------


class _PageWriter:
    def __init__(
        self,
        conn: psycopg.Connection,
        run: Run,
        src: dict[str, Any],
        issuer: IssuerRow,
        counts: _Counts,
    ) -> None:
        self.conn = conn
        self.run = run
        self.src = src
        self.issuer = issuer
        self.counts = counts
        self.issuer_names = (issuer.name, issuer.short_name)

    # -- step 1 ------------------------------------------------------------

    def stage_issuer_identity(self, pages: Sequence[Page]) -> None:
        exists = self.conn.execute(
            f"SELECT 1 FROM extracted_facts WHERE entity_type = 'issuer' AND entity_id = %s"
            f" AND field = %s AND {_LIVE_FACT} LIMIT 1",
            (self.issuer.id, IDENTITY_FIELD),
        ).fetchone()
        if exists:
            return
        found = find_issuer_name(pages, self.issuer_names)
        if found is None:
            return
        page_no, quote = found
        self._insert_fact("issuer", self.issuer.id, {"name": self.issuer.name}, page_no, quote)
        self.counts.issuer_identities += 1

    # -- steps 5 and 6 -------------------------------------------------------

    def place_items(self, items: Sequence[CardItem]) -> set[str]:
        """Match each item to a card or mint one. Returns the ids of the cards this
        reading of the page shows."""
        cards = select_rows(
            self.conn, CardProductRow, "card_products", "issuer_id = %s", (self.issuer.id,), "id"
        )
        items = self._distinct(items)
        matches = [(item, self._same_card(item, cards)) for item in items]
        shown = {card.id for _, card in matches if card is not None}
        seen_before = set(shown)
        taken = {
            r["id"]
            for r in self.conn.execute(
                "SELECT id FROM card_products WHERE left(id, %s) = %s",
                (len(self.issuer.id) + 1, f"{self.issuer.id}-"),
            ).fetchall()
        }
        for item, card in matches:
            if card is not None:
                self.counts.matched_existing += 1
                self._update_matched(item, card)
                continue
            # A card this very page also shows is a sibling, not an older name.
            lookalike = next(
                (
                    c
                    for c in cards
                    if c.card_kind == item.kind
                    and c.lifecycle != "rejected"
                    and c.id not in seen_before
                    and self._near(item, c)
                ),
                None,
            )
            new_id = self._mint(item, taken, lookalike)
            if new_id is not None:
                taken.add(new_id)
                shown.add(new_id)
        return shown

    def _key(self, name: str) -> str:
        return name_key(name, self.issuer_names)

    def _distinct(self, items: Sequence[CardItem]) -> list[CardItem]:
        """One item per card name and kind; a link two different cards claim is
        nobody's own page."""
        merged: dict[tuple[str, str], CardItem] = {}
        for item in items:
            key = (item.kind, self._key(item.name))
            prior = merged.get(key)
            if prior is None:
                merged[key] = item
            else:
                merged[key] = replace(
                    prior,
                    network=prior.network or item.network,
                    co_brand=prior.co_brand or item.co_brand,
                    product_url=prior.product_url or item.product_url,
                )
        claims: dict[str, int] = {}
        for item in merged.values():
            if item.product_url:
                claims[item.product_url] = claims.get(item.product_url, 0) + 1
        return [
            replace(i, product_url=None) if i.product_url and claims[i.product_url] > 1 else i
            for i in merged.values()
        ]

    def _same_card(self, item: CardItem, cards: Sequence[CardProductRow]) -> CardProductRow | None:
        key = self._key(item.name)
        same = [
            c
            for c in cards
            if c.card_kind == item.kind
            and (
                (item.product_url is not None and c.product_url == item.product_url)
                or key == self._key(c.name)
                or any(key == self._key(a) for a in c.aliases)
            )
        ]
        if not same:
            return None
        return min(
            same,
            key=lambda c: (
                item.network is not None and c.network != item.network,
                c.lifecycle != "listed",
                c.id,
            ),
        )

    def _near(self, item: CardItem, card: CardProductRow) -> bool:
        tokens = name_tokens(item.name, self.issuer_names)
        return any(
            near_match(tokens, name_tokens(n, self.issuer_names))
            for n in (card.name, *card.aliases)
        )

    def _update_matched(self, item: CardItem, card: CardProductRow) -> None:
        """An existing card was named again: a candidate gains a missing network or
        link; a name not seen before for a listed card is staged as a rename."""
        if card.lifecycle == "rejected":
            return  # the row only keeps its id from being minted again
        network, url = card.network, card.product_url
        if card.lifecycle == "candidate":
            if (
                network is None
                and item.network is not None
                and set_candidate_network(
                    self.conn, card.id, card.issuer_id, card.name, item.network
                )
            ):
                network = item.network
            if url is None and item.product_url is not None:
                cur = self.conn.execute(
                    "UPDATE card_products SET product_url = %s WHERE id = %s"
                    " AND NOT EXISTS (SELECT 1 FROM card_products WHERE product_url = %s)",
                    (item.product_url, card.id, item.product_url),
                )
                if cur.rowcount == 1:
                    url = item.product_url
        live = self.conn.execute(
            f"SELECT value->>'name' AS name FROM extracted_facts"
            f" WHERE entity_type = 'card_product' AND entity_id = %s AND field = %s"
            f" AND {_LIVE_FACT}",
            (card.id, IDENTITY_FIELD),
        ).fetchall()
        names = {r["name"] for r in live}
        if item.name in names:
            return
        orphan = card.lifecycle == "candidate" and not names
        renamed = card.lifecycle == "listed" and item.name != card.name
        if not (orphan or renamed):
            return
        self._insert_fact(
            "card_product",
            card.id,
            self._identity_value(item, network, url),
            item.page,
            item.quote,
            status_reason=None if network else CONFLICT_DETAIL_NETWORK_UNKNOWN,
        )
        if renamed:
            self.counts.renames += 1

    def _identity_value(
        self, item: CardItem, network: str | None, product_url: str | None
    ) -> dict[str, Any]:
        return {
            "issuer_id": self.issuer.id,
            "name": item.name,
            "kind": item.kind,
            "network": network,
            "product_url": product_url,
        }

    def _mint(
        self, item: CardItem, taken: set[str], lookalike: CardProductRow | None
    ) -> str | None:
        if (
            item.network is not None
            and self.conn.execute(
                "SELECT 1 FROM card_products WHERE issuer_id = %s AND name = %s AND network = %s"
                " LIMIT 1",
                (self.issuer.id, item.name, item.network),
            ).fetchone()
        ):
            # The same name and network as a card of the other kind: the table holds one.
            self.counts.dropped_items += 1
            log.warning(
                "discover.name_taken", extra={"source_id": self.src["id"], "kind": item.kind}
            )
            return None
        url = item.product_url
        if (
            url is not None
            and self.conn.execute(
                "SELECT 1 FROM card_products WHERE product_url = %s LIMIT 1", (url,)
            ).fetchone()
        ):
            url = None  # another card's page (of the other kind, say) is not this card's
        card_id = mint_id(self.issuer.id, item.name, item.kind, self.issuer_names, taken)
        self.conn.execute(
            """
            INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network,
                                       co_brand, lifecycle, product_url)
            VALUES (%s, %s, %s, %s, %s, %s, %s, 'candidate', %s)
            """,
            (
                card_id,
                self.issuer.id,
                item.name,
                short_name(item.name, self.issuer_names),
                item.kind,
                item.network,
                item.co_brand,
                url,
            ),
        )
        fact_id = self._insert_fact(
            "card_product",
            card_id,
            self._identity_value(item, item.network, url),
            item.page,
            item.quote,
            status="conflict" if lookalike is not None else "staging",
            status_reason=None if item.network else CONFLICT_DETAIL_NETWORK_UNKNOWN,
        )
        self.counts.candidates += 1
        if lookalike is not None:
            other = self.conn.execute(
                f"SELECT id FROM extracted_facts WHERE entity_type = 'card_product'"
                f" AND entity_id = %s AND field = %s AND {_LIVE_FACT}"
                f" ORDER BY (status = 'published') DESC, id DESC LIMIT 1",
                (lookalike.id, IDENTITY_FIELD),
            ).fetchone()
            self._open_conflict(
                fact_id,
                f"{CONFLICT_DETAIL_POSSIBLE_DUPLICATE_PRODUCT}: {lookalike.id}",
                existing_fact_id=other["id"] if other else None,
            )
            self.counts.possible_duplicates += 1
        log.info(
            "discover.candidate",
            extra={
                "source_id": self.src["id"],
                "card_product_id": card_id,
                "network_known": item.network is not None,
                "possible_duplicate_of": lookalike.id if lookalike else None,
            },
        )
        return card_id

    # -- step 7 ------------------------------------------------------------

    def flag_not_listed(self, page_map: dict[int, str], shown: set[str]) -> None:
        """A listed card this page named before, and names neither now nor in the
        reading before this one, goes to review. Nothing is withdrawn."""
        facts = self.conn.execute(
            """
            SELECT DISTINCT ON (f.entity_id) f.id, f.entity_id, f.value->>'name' AS name
              FROM extracted_facts f
              JOIN card_products p ON p.id = f.entity_id
             WHERE f.entity_type = 'card_product' AND f.field = %s AND f.source_id = %s
               AND f.status IN ('published', 'staging', 'conflict')
               AND p.lifecycle = 'listed' AND p.status = 'active'
             ORDER BY f.entity_id, (f.status = 'published') DESC, f.id DESC
            """,
            (IDENTITY_FIELD, self.src["id"]),
        ).fetchall()
        now_text = fold("\n".join(page_map.values()))
        missing = [
            f
            for f in facts
            if f["entity_id"] not in shown and not contains_words(now_text, fold(f["name"] or ""))
        ]
        if not missing:
            return
        before = self._previous_reading_text()
        if before is None:
            return
        for f in missing:
            if contains_words(before, fold(f["name"] or "")):
                continue  # the first changed reading without it; wait for a second
            flagged = self.conn.execute(
                "SELECT 1 FROM conflicts WHERE fact_id = %s"
                " AND (status = 'open' OR detail = %s) LIMIT 1",
                (f["id"], CONFLICT_DETAIL_NOT_LISTED),
            ).fetchone()
            if flagged:
                continue  # already waiting, or the owner already said keep
            self._open_conflict(f["id"], CONFLICT_DETAIL_NOT_LISTED)
            self.counts.not_listed += 1
            log.info(
                "discover.not_listed",
                extra={"source_id": self.src["id"], "card_product_id": f["entity_id"]},
            )

    def _previous_reading_text(self) -> str | None:
        """Folded text of the document discover read on this source before the
        current one (only discover stores page text for a listing page)."""
        row = self.conn.execute(
            """
            SELECT sf.document_sha256
              FROM source_fetches sf
             WHERE sf.source_id = %s AND sf.document_sha256 IS NOT NULL
               AND sf.document_sha256 <> %s
               AND EXISTS (SELECT 1 FROM raw_document_pages rp
                            WHERE rp.document_sha256 = sf.document_sha256)
             ORDER BY sf.fetched_at DESC, sf.id DESC
             LIMIT 1
            """,
            (self.src["id"], self.src["last_sha256"]),
        ).fetchone()
        if row is None:
            return None
        texts = self.conn.execute(
            "SELECT text FROM raw_document_pages WHERE document_sha256 = %s ORDER BY page_no",
            (row["document_sha256"],),
        ).fetchall()
        return fold("\n".join(t["text"] for t in texts))

    # -- rows ----------------------------------------------------------------

    def _insert_fact(
        self,
        entity_type: str,
        entity_id: str,
        value: dict[str, Any],
        page: int,
        quote: str,
        *,
        status: str = "staging",
        status_reason: str | None = None,
    ) -> int:
        row = self.conn.execute(
            """
            INSERT INTO extracted_facts (
                run_id, entity_type, entity_id, field, value, source_id, tier,
                citation_document_sha256, citation_page, citation_quote, citation_verified,
                status, status_reason
            ) VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, true, %s, %s)
            RETURNING id
            """,
            (
                self.run.id,
                entity_type,
                entity_id,
                IDENTITY_FIELD,
                Jsonb(value),
                self.src["id"],
                self.src["tier"],
                self.src["last_sha256"],
                page,
                quote,
                status,
                status_reason,
            ),
        ).fetchone()
        return row["id"]

    def _open_conflict(
        self, fact_id: int, detail: str, *, existing_fact_id: int | None = None
    ) -> None:
        self.conn.execute(
            "INSERT INTO conflicts (run_id, fact_id, existing_fact_id, kind, detail)"
            " VALUES (%s, %s, %s, 'needs_review', %s)",
            (self.run.id, fact_id, existing_fact_id, detail),
        )


def find_issuer_name(pages: Sequence[Page], names: Sequence[str]) -> tuple[int, str] | None:
    """Where one of `names` is printed literally, as words: (page, quote). The
    quote is the line it stands on, or the name alone when the line is long."""
    for name in names:
        needle = normalise(name or "")
        if not needle:
            continue
        pattern = re.compile(rf"(?<![A-Za-z0-9]){re.escape(needle)}(?![A-Za-z0-9])")
        for page in pages:
            for line in page.text.splitlines():
                text = normalise(line)
                if pattern.search(text):
                    return page.number, text if len(text) <= MAX_ISSUER_QUOTE_CHARS else needle
            if pattern.search(normalise(page.text)):
                return page.number, needle
    return None


def set_candidate_network(
    conn: psycopg.Connection, card_id: str, issuer_id: str, name: str, network: str
) -> bool:
    """Give a candidate with no network one, unless the issuer already has a card
    of that name and network. Its waiting identity facts lose the
    ``network_unknown`` flag."""
    cur = conn.execute(
        """
        UPDATE card_products SET network = %s
         WHERE id = %s AND lifecycle = 'candidate' AND network IS NULL
           AND NOT EXISTS (SELECT 1 FROM card_products o
                            WHERE o.issuer_id = %s AND o.name = %s AND o.network = %s)
        """,
        (network, card_id, issuer_id, name, network),
    )
    if cur.rowcount != 1:
        return False
    conn.execute(
        "UPDATE extracted_facts SET status_reason = NULL"
        " WHERE entity_type = 'card_product' AND entity_id = %s AND field = %s"
        "   AND status IN ('staging', 'conflict') AND status_reason = %s",
        (card_id, IDENTITY_FIELD, CONFLICT_DETAIL_NETWORK_UNKNOWN),
    )
    return True


# ---------------------------------------------------------------------------
# Part 2: cards' own pages, without a model
# ---------------------------------------------------------------------------


def _follow_cards(conn: psycopg.Connection, settings: Settings, counts: _Counts) -> None:
    for step in (_add_product_pages, _fill_networks, _harvest_links):
        try:
            step(conn, settings, counts)
        except psycopg.OperationalError:
            raise
        except Exception as exc:  # the listing pages' work is committed; keep the night
            if conn.closed:
                raise
            conn.rollback()
            counts.failed_pages += 1
            log.exception(
                "discover.follow_failed", extra={"step": step.__name__, "error": _describe(exc)}
            )


def _add_product_pages(conn: psycopg.Connection, settings: Settings, counts: _Counts) -> None:
    """A card's own page becomes a source: for a listed card, and for a candidate
    whose network is unknown (its page is where the network is read from)."""
    rows = conn.execute(
        """
        SELECT p.id, p.name, p.issuer_id, p.product_url, i.domains
          FROM card_products p
          JOIN issuers i ON i.id = p.issuer_id
         WHERE p.product_url IS NOT NULL AND p.status = 'active'
           AND (p.lifecycle = 'listed' OR (p.lifecycle = 'candidate' AND p.network IS NULL))
           AND NOT EXISTS (SELECT 1 FROM sources s
                            WHERE s.card_product_id = p.id AND s.role = 'product')
           AND NOT EXISTS (SELECT 1 FROM sources s WHERE s.url = p.product_url)
         ORDER BY p.id
        """
    ).fetchall()
    end_read(conn)
    for card in rows:
        with transaction(conn):
            if not _is_cited_anchor(conn, card):
                log.warning("discover.product_url_unbacked", extra={"card_product_id": card["id"]})
                continue
            counts.sources_added += _insert_source(
                conn,
                url=card["product_url"],
                pdf=False,
                role="product",
                issuer_id=card["issuer_id"],
                card_product_id=card["id"],
                discovered_from=None,
                description=f"{card['name']}: the card's own page",
            )


def _is_cited_anchor(conn: psycopg.Connection, card: dict[str, Any]) -> bool:
    """True when the card's product_url is an anchor, on the issuer's hosts, of a
    stored page one of the card's identity facts cites. Checked again here so no
    URL becomes a source on the word of a column alone."""
    docs = conn.execute(
        """
        SELECT DISTINCT ON (d.sha256, s.url) d.content, d.content_type, s.url
          FROM extracted_facts f
          JOIN sources s ON s.id = f.source_id AND s.issuer_id = %s
          JOIN raw_documents d ON d.sha256 = f.citation_document_sha256
         WHERE f.entity_type = 'card_product' AND f.entity_id = %s AND f.field = %s
        """,
        (card["issuer_id"], card["id"], IDENTITY_FIELD),
    ).fetchall()
    for doc in docs:
        anchors = parse_anchors(
            bytes(doc["content"]), doc["content_type"], doc["url"], card["domains"]
        )
        if any(a.url == card["product_url"] for a in anchors):
            return True
    return False


def _product_pages(conn: psycopg.Connection, where: str) -> list[dict[str, Any]]:
    """Cards' own pages that have a stored document. `where` is a fixed fragment
    written in this module."""
    rows = conn.execute(
        f"""
        SELECT s.id AS source_id, s.url, s.format, s.last_sha256, s.discovered_text_sha256,
               p.id AS card_id, p.name, p.issuer_id, i.domains
          FROM sources s
          JOIN card_products p ON p.id = s.card_product_id
          JOIN issuers i ON i.id = p.issuer_id
          JOIN raw_documents d ON d.sha256 = s.last_sha256
         WHERE s.role = 'product' AND s.active AND s.fetch_state <> 'needs_render'
           AND p.status = 'active' AND {where}
         ORDER BY p.id, s.id
        """
    ).fetchall()
    end_read(conn)
    return rows


def _fill_networks(conn: psycopg.Connection, settings: Settings, counts: _Counts) -> None:
    """A candidate with no network gets the one its own page names, when the page
    names exactly one as a word."""
    for row in _product_pages(conn, "p.lifecycle = 'candidate' AND p.network IS NULL"):
        with transaction(conn):
            try:
                pages, _raw = _document_pages(conn, row["last_sha256"], row["format"])
            except DocumentTextError:
                continue
            named = networks_named("\n".join(p.text for p in pages))
            if len(named) != 1:
                continue
            if set_candidate_network(conn, row["card_id"], row["issuer_id"], row["name"], named[0]):
                counts.networks_filled += 1
                log.info(
                    "discover.network_filled",
                    extra={"card_product_id": row["card_id"], "source_id": row["source_id"]},
                )


def _harvest_links(conn: psycopg.Connection, settings: Settings, counts: _Counts) -> None:
    """Links on a listed card's own page to its terms, fees and benefits become
    sources, up to DISCOVER_MAX_SOURCES_PER_PRODUCT discovered sources a card."""
    cap = settings.discover_max_sources_per_product
    for row in _product_pages(conn, "p.lifecycle = 'listed'"):
        with transaction(conn):
            try:
                pages, raw = _document_pages(conn, row["last_sha256"], row["format"])
            except DocumentTextError:
                continue
            text_hash = _text_hash(pages)
            if text_hash == row["discovered_text_sha256"]:
                continue
            have = conn.execute(
                "SELECT count(*) AS n FROM sources"
                " WHERE card_product_id = %s AND origin = 'discovered'",
                (row["card_id"],),
            ).fetchone()["n"]
            anchors = parse_anchors(
                bytes(raw["content"]), raw["content_type"], row["url"], row["domains"]
            )
            for anchor in anchors:
                if have >= cap:
                    break
                keyword = keyword_of(anchor)
                if keyword is None:
                    continue
                added = _insert_source(
                    conn,
                    url=anchor.url,
                    pdf=is_pdf(anchor.url),
                    role="document",
                    issuer_id=row["issuer_id"],
                    card_product_id=row["card_id"],
                    discovered_from=row["source_id"],
                    description=f"{row['name']}: {anchor.text or keyword}",
                )
                have += added
                counts.sources_added += added
            conn.execute(
                "UPDATE sources SET discovered_text_sha256 = %s WHERE id = %s",
                (text_hash, row["source_id"]),
            )


def _insert_source(
    conn: psycopg.Connection,
    *,
    url: str,
    pdf: bool,
    role: str,
    issuer_id: str,
    card_product_id: str,
    discovered_from: int | None,
    description: str,
) -> int:
    """Insert a discovered source; 0 when the URL is a source already (it is left
    alone, so a document several cards share is read once)."""
    cur = conn.execute(
        """
        INSERT INTO sources (url, tier, source_type, format, cadence, issuer_id,
                             card_product_id, description, role, origin, discovered_from)
        VALUES (%s, %s, %s, %s, 'monthly', %s, %s, %s, %s, 'discovered', %s)
        ON CONFLICT (url) DO NOTHING
        """,
        (
            url,
            1 if pdf else 2,
            "issuer_document" if pdf else "issuer_page",
            "pdf" if pdf else "html",
            issuer_id,
            card_product_id,
            " ".join(description.split())[:MAX_DESCRIPTION_CHARS],
            role,
            discovered_from,
        ),
    )
    return cur.rowcount


# ---------------------------------------------------------------------------
# Stored documents
# ---------------------------------------------------------------------------


def _issuer(conn: psycopg.Connection, issuer_id: str) -> IssuerRow:
    rows = select_rows(conn, IssuerRow, "issuers", "id = %s", (issuer_id,))
    if not rows:
        raise LookupError(f"issuer {issuer_id} does not exist")
    return rows[0]


def _document_pages(
    conn: psycopg.Connection, sha256: str, declared_format: str | None
) -> tuple[list[Page], dict[str, Any]]:
    """Page text of a stored document (written to raw_document_pages the first
    time, exactly as extract writes it) and the raw document row.

    Raises DocumentTextError when the text cannot be read."""
    raw = conn.execute(
        "SELECT sha256, content, content_type FROM raw_documents WHERE sha256 = %s", (sha256,)
    ).fetchone()
    if raw is None:
        raise LookupError(f"raw document {sha256} does not exist")
    rows = conn.execute(
        "SELECT page_no, text FROM raw_document_pages WHERE document_sha256 = %s ORDER BY page_no",
        (sha256,),
    ).fetchall()
    if rows:
        return [Page(r["page_no"], r["text"]) for r in rows], raw
    pages = extract_pages(bytes(raw["content"]), raw["content_type"], declared_format)
    with conn.cursor() as cur:
        cur.executemany(
            "INSERT INTO raw_document_pages (document_sha256, page_no, text) VALUES (%s, %s, %s)"
            " ON CONFLICT (document_sha256, page_no) DO NOTHING",
            [(sha256, p.number, p.text) for p in pages],
        )
    return pages, raw


def _text_hash(pages: Sequence[Page]) -> str:
    return hashlib.sha256("\f".join(p.text for p in pages).encode("utf-8")).hexdigest()
