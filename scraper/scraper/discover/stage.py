"""The discover stage (server-interfaces.md 4.3, 4.4; decisions.md P37).

Nobody types a card. Each issuer in the registry has one to three listing pages
(``sources.role = 'index'``); fetch stores them, and this stage reads what fetch
stored. It makes no HTTP request of its own. A bank's sitemap is a second source of
cards' pages (decisions.md P47).

Part 1, for each listing page whose text changed since discover last read it:

1. the issuer's identity fact is staged, without a model, when the registry
   name is printed on the page;
2. the page's anchors on the issuer's own hosts are collected, without a model;
3. the model lists the cards the page names (one call per chunk of text);
4. code checks every item: the quote and the name must be literally on the
   page, a network must be named by its own literal quote, a product link must be
   one of the anchors of step 2;
5. code decides whether an item is a card the issuer already has;
6. code mints the id of a new card and inserts it as a ``candidate`` with its
   ``card_product``/``identity`` fact. The model never supplies an id or a URL.
   A card the page states on several networks is one row per network;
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

Part 2, without a model, runs every night: the pages fetch found in the banks'
sitemaps (role ``sitemap``) are read once each (_read_sitemap_pages): one that is a
card's own page becomes its source, and a card nobody had becomes a candidate named by
that page (pagename.py), marked as found in the sitemap. Then a card's own page becomes
a source, the text of candidates' documents is stored, and the networks the stored
listing pages, cards' own pages and the documents linked from those state are read
(networks.py): a candidate with none gets one, and each further network is proposed as a
card. Last, links to a card's terms, fees and benefits found on its own page become
sources. All of it is done for candidates as for listed cards, because the owner can
confirm a card only once a page or document of its own has been read (P63).

Nothing here publishes anything. An identity fact is tier 2, so reconcile sends
it to review and the owner confirms it on the review page.
"""

from __future__ import annotations

import hashlib
import re
import time
from collections import Counter
from collections.abc import Callable, Sequence
from dataclasses import dataclass, fields, replace
from datetime import UTC, datetime, timedelta
from typing import Any
from urllib.parse import urlsplit

import psycopg

from scraper.core.cardpaths import SiteRules, card_page, slug_words, url_key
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
    variant_id,
    variant_key,
)
from scraper.discover.networks import (
    NetworkClaim,
    NetworkLine,
    OwnCard,
    PageLines,
    document_networks,
    merge_claims,
    network_lines,
    own_page_networks,
    printed_names,
    quoted_network,
    refused_quote,
    stated_networks,
    telling_names,
)
from scraper.discover.pagename import CHECK_NAME, PageName, read_name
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
# A sitemap page read this many times without a card's name on it is set aside for good.
MAX_SITEMAP_READINGS = 2
# A fact that still speaks for its entity: waiting, published, or refused by the owner.
# One rejected by reconcile alone (say, its document was replaced before review) does not.
_LIVE_FACT = (
    "(status IN ('staging', 'conflict', 'published', 'superseded') OR review_decision = 'rejected')"
)


@dataclass(frozen=True)
class DiscoverStageResult(DiscoverResult):
    """DiscoverResult plus the counts the run stats should show
    (summarise_result writes every field to pipeline_runs.stats.discover).

    dropped_items     model items refused by the guards (quote, name, kind)
    dropped_networks  networks the model gave that their quote does not back; the
                      card itself is kept
    renames           identity facts staged for a listed card printed under a new name
    networks_filled   candidates whose network was read from a stored page
    networks_cleared  candidates whose network was taken back: the line that gave it
                      no longer counts, or their own page states another
    variants          candidates minted for a further network of a card
    failed_pages      listing pages whose reading failed (model or unexpected error)
    unreadable_pages  listing pages whose text could not be read
    pending_pages     changed listing pages left for a later night
    held_pages        changed listing pages that wait after failing several times
    sitemap_pages     pages from banks' sitemaps read tonight
    sitemap_candidates  candidates minted from one
    sitemap_matched   such pages that are the own page of a card already known
    sitemap_unclear   candidates among them whose name the owner must check
    sitemap_not_cards pages read that are no card's, or a second page of one
    """

    dropped_items: int = 0
    dropped_networks: int = 0
    renames: int = 0
    networks_filled: int = 0
    networks_cleared: int = 0
    variants: int = 0
    failed_pages: int = 0
    unreadable_pages: int = 0
    pending_pages: int = 0
    held_pages: int = 0
    sitemap_pages: int = 0
    sitemap_candidates: int = 0
    sitemap_matched: int = 0
    sitemap_unclear: int = 0
    sitemap_not_cards: int = 0


@dataclass(frozen=True)
class CardItem:
    """One card the model named, after the guards."""

    name: str
    kind: str
    networks: tuple[NetworkClaim, ...]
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
    dropped_networks: int = 0
    renames: int = 0
    networks_filled: int = 0
    networks_cleared: int = 0
    variants: int = 0
    failed_pages: int = 0
    unreadable_pages: int = 0
    pending_pages: int = 0
    held_pages: int = 0
    sitemap_pages: int = 0
    sitemap_candidates: int = 0
    sitemap_matched: int = 0
    sitemap_unclear: int = 0
    sitemap_not_cards: int = 0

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

    _follow_cards(conn, run, settings, counts, budget)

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
        dropped_networks=counts.dropped_networks,
        renames=counts.renames,
        networks_filled=counts.networks_filled,
        networks_cleared=counts.networks_cleared,
        variants=counts.variants,
        failed_pages=counts.failed_pages,
        unreadable_pages=counts.unreadable_pages,
        pending_pages=counts.pending_pages,
        held_pages=counts.held_pages,
        sitemap_pages=counts.sitemap_pages,
        sitemap_candidates=counts.sitemap_candidates,
        sitemap_matched=counts.sitemap_matched,
        sitemap_unclear=counts.sitemap_unclear,
        sitemap_not_cards=counts.sitemap_not_cards,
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
    known_cards = conn.execute(
        "SELECT name, aliases FROM card_products WHERE issuer_id = %s ORDER BY id", (issuer.id,)
    ).fetchall()
    known_names = [r["name"] for r in known_cards]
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

    items, dropped, dropped_networks = check_items(
        raw_items,
        page_map,
        anchors,
        issuer_names=(issuer.name, issuer.short_name),
        known_names=[n for r in known_cards for n in (r["name"], *r["aliases"])],
    )
    # Added to the totals only once committed.
    tally = _Counts(dropped_items=dropped, dropped_networks=dropped_networks)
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
    raw_items: Sequence[Any],
    page_map: dict[int, str],
    anchors: Sequence[Anchor],
    *,
    issuer_names: Sequence[str] = (),
    known_names: Sequence[str] = (),
) -> tuple[list[CardItem], int, int]:
    """Keep the items the page itself backs; return them, how many were dropped,
    and how many networks of kept items were.

    Dropped: no literal quote, a name that is neither in the quote nor on the
    page, a kind that is not credit or debit. A ``product_url`` that is not
    literally one of `anchors` becomes None; so does a co-brand the page does not
    print. A network is dropped, and the card kept, unless its own quote is
    literally on the page, names it as a word and stands in or under the card's own
    line (networks.quoted_network). `known_names` are the issuer's cards already
    known; with the items' own names they tell whose line a quote is.
    """
    anchor_urls = {a.url for a in anchors}
    whole = {n: normalise(t) for n, t in page_map.items()}
    checked = [(raw, _check_item(raw, page_map, whole, anchor_urls)) for raw in raw_items]
    dropped = sum(item is None for _, item in checked)
    kept = [(raw, item) for raw, item in checked if item is not None]
    lines = [PageLines.of(n, page_map[n]) for n in sorted(page_map)]

    def forms(name: str) -> frozenset[str]:
        # Unlike printed_names, one word too: it counts when it is a whole line.
        return frozenset({fold(name), fold(short_name(name, issuer_names))} - {""})

    every_name = frozenset().union(*(forms(n) for n in (*known_names, *(i.name for _, i in kept))))
    items: list[CardItem] = []
    dropped_networks = 0
    for raw, item in kept:
        own = forms(item.name)
        claims, refused = _check_networks(
            raw.get("networks"), item, whole, lines, own, every_name - own
        )
        dropped_networks += refused
        items.append(replace(item, networks=claims))
    return items, dropped, dropped_networks


def _check_networks(
    raw: Any,
    item: CardItem,
    whole: dict[int, str],
    lines: Sequence[PageLines],
    names: frozenset[str],
    other_names: frozenset[str],
) -> tuple[tuple[NetworkClaim, ...], int]:
    """The networks stated for an item, in the catalog's order, and how many the
    model gave that nothing on the page backs. A name that names a network decides:
    what the model says of such a card is not used."""
    if named := networks_named(item.name):
        quote, page = item.quote, item.page
        if not set(named) <= set(networks_named(quote)):
            # The quote leaves the name out, so the name itself is the evidence.
            quote = item.name
            page = next(n for n in sorted(whole) if quote in whole[n])
        return tuple(NetworkClaim(n, quote, page) for n in named), 0
    found: dict[str, NetworkClaim] = {}
    refused = 0
    for entry in raw if isinstance(raw, list) else []:
        network = entry.get("network") if isinstance(entry, dict) else None
        quote = _text(entry.get("quote"), MAX_QUOTE_CHARS) if isinstance(entry, dict) else None
        claim = (
            quoted_network(network, quote, names, other_names, lines)
            if isinstance(network, str) and quote
            else None
        )
        if claim is None:
            refused += 1
        else:
            found.setdefault(claim.network, claim)
    return tuple(found[n] for n in NETWORKS if n in found), refused


def _text(value: Any, limit: int) -> str | None:
    if not isinstance(value, str):
        return None
    text = normalise(value)
    return text if 0 < len(text) <= limit else None


def _check_item(
    raw: Any,
    page_map: dict[int, str],
    whole: dict[int, str],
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
    url = raw.get("product_url")
    if not isinstance(url, str) or url not in anchor_urls:
        url = None
    co_brand = _text(raw.get("co_brand"), MAX_CO_BRAND_CHARS)
    if co_brand is not None and not any(co_brand in text for text in whole.values()):
        co_brand = None
    page_no = next(n for n in sorted(whole) if quote in whole[n])
    return CardItem(name, kind, (), co_brand, quote, url, page_no)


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
        # Cards whose name says their network first: a card named without one is not
        # proposed again on a network such a card of the same page already has.
        items = sorted(self._distinct(items), key=lambda i: not networks_named(i.name))
        matches = []
        shown: set[str] = set()
        for item in items:
            same = self._same_cards(item, cards)
            matches.append((item, same[0] if same else None))
            shown.update(c.id for c in same)
            for c in same:
                self._note_listed(item, c)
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
                _filled, minted = self.give_networks(card.id, item.networks)
                shown.update(minted)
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
            taken.add(new_id)
            shown.add(new_id)
            _filled, minted = self.give_networks(new_id, item.networks)
            shown.update(minted)
            taken.update(minted)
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
                    networks=tuple(
                        next(c for c in (*prior.networks, *item.networks) if c.network == n)
                        for n in NETWORKS
                        if any(c.network == n for c in (*prior.networks, *item.networks))
                    ),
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

    def _same_cards(self, item: CardItem, cards: Sequence[CardProductRow]) -> list[CardProductRow]:
        """The rows that are this card, the one to update first; several when the
        card has a row for each of its networks."""
        stated = {c.network for c in item.networks}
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
        return sorted(
            same,
            key=lambda c: (
                bool(stated) and c.network not in stated,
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
        """An existing card was named again: a candidate gains a missing link; a name
        not seen before for a listed card is staged as a rename."""
        if card.lifecycle == "rejected":
            return  # the row only keeps its id from being minted again
        network = self.conn.execute(
            "SELECT network FROM card_products WHERE id = %s", (card.id,)
        ).fetchone()["network"]
        url = card.product_url
        if card.lifecycle == "candidate" and url is None and item.product_url is not None:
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

    def _note_listed(self, item: CardItem, card: CardProductRow) -> None:
        """A candidate known from the sitemap alone stands on a listing page too: its
        waiting fact says so, and one whose own page did not settle its name takes the
        name, quote and all, from the listing page. Its id stays."""
        if card.lifecycle != "candidate":
            return
        waiting = self.conn.execute(
            "SELECT id, value->>'name_check' AS name_check FROM extracted_facts"
            " WHERE entity_type = 'card_product' AND entity_id = %s AND field = %s"
            "   AND status IN ('staging', 'conflict') AND review_decision IS NULL"
            "   AND value ? 'sitemap_url' AND NOT value ? 'listing_url' FOR UPDATE",
            (card.id, IDENTITY_FIELD),
        ).fetchall()
        for fact in waiting:
            value: dict[str, Any] = {"listing_url": self.src["url"]}
            if fact["name_check"] == CHECK_NAME and item.name != card.name:
                renamed = self.conn.execute(
                    "UPDATE card_products SET name = %s, short_name = %s WHERE id = %s"
                    " AND NOT EXISTS (SELECT 1 FROM card_products o WHERE o.issuer_id = %s"
                    "   AND o.id <> %s AND o.name = %s AND o.network IS NOT DISTINCT FROM %s)",
                    (
                        item.name,
                        short_name(item.name, self.issuer_names),
                        card.id,
                        self.issuer.id,
                        card.id,
                        item.name,
                        card.network,
                    ),
                ).rowcount
                if renamed:
                    value["name"] = item.name
                    self.conn.execute(
                        "UPDATE extracted_facts SET source_id = %s, citation_document_sha256 = %s,"
                        " citation_page = %s, citation_quote = %s WHERE id = %s",
                        (
                            self.src["id"],
                            self.src["last_sha256"],
                            item.page,
                            item.quote,
                            fact["id"],
                        ),
                    )
            self.conn.execute(
                "UPDATE extracted_facts SET value = (value - 'name_check') || %s WHERE id = %s",
                (Jsonb(value), fact["id"]),
            )

    # -- a page from the bank's sitemap ------------------------------------------

    def place_sitemap_page(self, page: PageName) -> str:
        """Tie a card's own page, found in the sitemap, to its card, minting a candidate
        when the issuer has none. Returns 'card', 'matched' or 'duplicate'."""
        url = self.src["url"]
        item = CardItem(page.name, page.kind, (), None, page.quote, url, page.page)
        cards = select_rows(
            self.conn, CardProductRow, "card_products", "issuer_id = %s", (self.issuer.id,), "id"
        )
        # A name the owner has to check says nothing about which card this is.
        same = [] if page.check == CHECK_NAME else self._same_cards(item, cards)
        family = [] if page.check == CHECK_NAME else self._family(item, cards)
        named = networks_named(item.name)
        if not same and len(named) == 1:
            # "Aurora RuPay Credit Card" is the card "Aurora" on RuPay (P45), not one more.
            same = [c for c in family if c.network == named[0]]
        if same:
            if any(c.lifecycle == "rejected" for c in same) and not any(
                c.lifecycle != "rejected" for c in same
            ):
                self.own_page(same[0].id, active=False)
                return "duplicate"
            card = next(c for c in same if c.lifecycle != "rejected")
            pages = self.conn.execute(
                "SELECT 1 FROM sources WHERE card_product_id = ANY(%s) AND role = 'product' LIMIT 1",
                ([c.id for c in same],),
            ).fetchone()
            if pages or any(c.product_url for c in same):
                self.set_aside()
                return "duplicate"
            if card.lifecycle == "candidate":
                self.conn.execute(
                    "UPDATE card_products SET product_url = %s WHERE id = %s", (url, card.id)
                )
            self.own_page(card.id)
            return "matched"
        # Two cards that each have a page of their own are siblings, however alike
        # their names; only a card with no page may be this one under another name, or
        # one whose name differs by nothing but a network's.
        lookalike = next(
            (
                c
                for c in cards
                if c.card_kind == item.kind
                and c.lifecycle != "rejected"
                and page.check != CHECK_NAME
                and (
                    # The same words but for a network, which one of the two does not state.
                    (not named or c.network is None)
                    if c in family
                    else (c.product_url is None and self._near(item, c))
                )
            ),
            None,
        )
        taken = {c.id for c in cards} | {
            r["id"]
            for r in self.conn.execute(
                "SELECT id FROM card_products WHERE left(id, %s) = %s",
                (len(self.issuer.id) + 1, f"{self.issuer.id}-"),
            ).fetchall()
        }
        found: dict[str, Any] = {"sitemap_url": self.src["sitemap_url"]}
        if page.check:
            found["name_check"] = page.check
        # An uncertain name makes a poor permanent id; the page's address does not change.
        id_name = " ".join(slug_words(url)) if page.check == CHECK_NAME else item.name
        self.own_page(self._mint(item, taken, lookalike, id_name=id_name, found=found))
        return "card"

    def _family(self, item: CardItem, cards: Sequence[CardProductRow]) -> list[CardProductRow]:
        """The cards that are `item` on some network: the same words but for one's name."""
        key = variant_key(item.name, self.issuer_names)
        return [
            c
            for c in cards
            if key
            and c.card_kind == item.kind
            and any(variant_key(n, self.issuer_names) == key for n in (c.name, *c.aliases))
        ]

    def own_page(self, card_id: str, *, active: bool = True) -> None:
        """The page is that card's from now on, and is treated like any card's page."""
        self.conn.execute(
            "UPDATE sources SET role = 'product', card_product_id = %s, active = %s,"
            " description = %s, discovered_text_sha256 = NULL, discover_failures = 0"
            " WHERE id = %s",
            (card_id, active, "A card's own page, found in the bank's sitemap", self.src["id"]),
        )

    def set_aside(self) -> None:
        self.conn.execute("UPDATE sources SET active = false WHERE id = %s", (self.src["id"],))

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

    # -- networks --------------------------------------------------------------

    def give_networks(self, card_id: str, claims: Sequence[NetworkClaim]) -> tuple[bool, list[str]]:
        """Apply the networks a page states for a card: a candidate with none takes the
        first, and each other one becomes a candidate of its own, ``<id>-<network>``.
        Returns whether the card's network was filled, and the ids minted.

        A network some card of the same variant_key already has is left alone, so a page
        read again changes nothing, "RuPay Platinum" is not proposed a second time as
        "Platinum" on RuPay, and a variant the owner rejected does not come back."""
        card = self.conn.execute(
            "SELECT * FROM card_products WHERE id = %s FOR UPDATE", (card_id,)
        ).fetchone()
        if card["lifecycle"] == "rejected" or card["status"] != "active":
            return False, []
        named = networks_named(card["name"])
        claims = [c for c in claims if not named or c.network in named]
        if not claims:
            return False, []
        keys = {variant_key(n, self.issuer_names) for n in (card["name"], *card["aliases"])}
        family = [
            r
            for r in self.conn.execute(
                "SELECT id, issuer_id, name, aliases, network, lifecycle FROM card_products"
                " WHERE issuer_id = %s AND card_kind = %s AND id <> %s",
                (self.issuer.id, card["card_kind"], card_id),
            ).fetchall()
            if any(variant_key(n, self.issuer_names) in keys for n in (r["name"], *r["aliases"]))
        ]
        # A variant whose network was taken back gets it again, before the card it was made
        # from may take it: its id says which one it is.
        ids = {card_id, *(r["id"] for r in family)}
        for claim in claims:
            variant = next(
                (r for r in family if r["id"] == variant_id(card_id, claim.network, ids)), None
            )
            if variant and variant["network"] is None and self._fill_network(variant, claim):
                variant["network"] = claim.network
                self.counts.networks_filled += 1
        network, filled = card["network"], False
        if network is None:
            held = {r["network"] for r in family if r["lifecycle"] != "rejected"}
            for claim in claims:
                if claim.network not in held and self._fill_network(card, claim):
                    network, filled = claim.network, True
                    break
        else:
            self._record_evidence(card, claims)
        held = {r["network"] for r in family} | {network}
        minted = []
        for claim in claims:
            if claim.network not in held and (new_id := self._mint_variant(card, claim)):
                minted.append(new_id)
        return filled, minted

    def _evidence(self, claim: NetworkClaim) -> dict[str, str]:
        return {"network_quote": claim.quote, "network_url": self.src["url"]}

    def _record_evidence(self, card: dict[str, Any], claims: Sequence[NetworkClaim]) -> None:
        """A candidate whose network was filled before the line that states it was kept
        gains that line, once, so the owner sees it. Its network does not change."""
        claim = next((c for c in claims if c.network == card["network"]), None)
        if claim is None or card["lifecycle"] != "candidate":
            return
        self.conn.execute(
            "UPDATE extracted_facts SET value = value || %s"
            " WHERE entity_type = 'card_product' AND entity_id = %s AND field = %s"
            "   AND status IN ('staging', 'conflict') AND value->>'network' = %s"
            "   AND value->>'network_quote' IS NULL",
            (Jsonb(self._evidence(claim)), card["id"], IDENTITY_FIELD, claim.network),
        )

    def _fill_network(self, card: dict[str, Any], claim: NetworkClaim) -> bool:
        """Give a candidate with no network one, unless the issuer already has a card of
        that name and network (one of the other kind, say). Its waiting identity facts
        lose the ``network_unknown`` flag and gain the line that states the network."""
        cur = self.conn.execute(
            """
            UPDATE card_products SET network = %s
             WHERE id = %s AND lifecycle = 'candidate' AND network IS NULL
               AND NOT EXISTS (SELECT 1 FROM card_products o
                                WHERE o.issuer_id = %s AND o.name = %s AND o.network = %s)
            """,
            (claim.network, card["id"], card["issuer_id"], card["name"], claim.network),
        )
        if cur.rowcount != 1:
            return False
        self.conn.execute(
            "UPDATE extracted_facts SET value = value || %s,"
            " status_reason = CASE WHEN status_reason = %s THEN NULL ELSE status_reason END"
            " WHERE entity_type = 'card_product' AND entity_id = %s AND field = %s"
            "   AND status IN ('staging', 'conflict')",
            (
                Jsonb({"network": claim.network, **self._evidence(claim)}),
                CONFLICT_DETAIL_NETWORK_UNKNOWN,
                card["id"],
                IDENTITY_FIELD,
            ),
        )
        return True

    def _mint_variant(self, card: dict[str, Any], claim: NetworkClaim) -> str | None:
        """A candidate row and identity fact for `card` on another network, cited by the
        line that states the network. None when the id, or the name on that network,
        is taken."""
        ids = {
            r["id"]
            for r in self.conn.execute(
                "SELECT id FROM card_products WHERE issuer_id = %s", (self.issuer.id,)
            ).fetchall()
        }
        new_id = variant_id(card["id"], claim.network, ids)
        inserted = self.conn.execute(
            """
            INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network,
                                       co_brand, aliases, lifecycle)
            VALUES (%s, %s, %s, %s, %s, %s, %s, %s, 'candidate')
            ON CONFLICT DO NOTHING
            """,
            (
                new_id,
                self.issuer.id,
                card["name"],
                card["short_name"],
                card["card_kind"],
                claim.network,
                card["co_brand"],
                list(card["aliases"]),
            ),
        )
        if inserted.rowcount != 1:
            return None
        value = {
            "issuer_id": self.issuer.id,
            "name": card["name"],
            "kind": card["card_kind"],
            "network": claim.network,
            "product_url": None,
            **self._found_where(card["id"]),
            **self._evidence(claim),
        }
        # What may be a card the bank already has may be one on every network.
        doubt = self.conn.execute(
            "SELECT c.existing_fact_id, c.detail FROM conflicts c"
            " JOIN extracted_facts f ON f.id = c.fact_id"
            " WHERE f.entity_type = 'card_product' AND f.entity_id = %s AND c.status = 'open'"
            "   AND c.detail LIKE %s ORDER BY c.id LIMIT 1",
            (card["id"], f"{CONFLICT_DETAIL_POSSIBLE_DUPLICATE_PRODUCT}:%"),
        ).fetchone()
        fact_id = self._insert_fact(
            "card_product",
            new_id,
            value,
            claim.page,
            claim.quote,
            status="conflict" if doubt else "staging",
        )
        if doubt:
            self._open_conflict(
                fact_id, doubt["detail"], existing_fact_id=doubt["existing_fact_id"]
            )
            self.counts.possible_duplicates += 1
        self.counts.variants += 1
        log.info(
            "discover.variant",
            extra={
                "source_id": self.src["id"],
                "card_product_id": new_id,
                "variant_of": card["id"],
                "network": claim.network,
            },
        )
        return new_id

    def _found_where(self, card_id: str) -> dict[str, Any]:
        """What the card's own identity fact says of the sitemap, for its variants."""
        row = self.conn.execute(
            f"SELECT value FROM extracted_facts WHERE entity_type = 'card_product'"
            f" AND entity_id = %s AND field = %s AND {_LIVE_FACT} ORDER BY id DESC LIMIT 1",
            (card_id, IDENTITY_FIELD),
        ).fetchone()
        value = row["value"] if row else {}
        return {k: value[k] for k in ("sitemap_url", "listing_url", "name_check") if k in value}

    # -- step 6 ----------------------------------------------------------------

    def _mint(
        self,
        item: CardItem,
        taken: set[str],
        lookalike: CardProductRow | None,
        *,
        id_name: str | None = None,
        found: dict[str, Any] | None = None,
    ) -> str:
        """A new candidate, its network not known yet (give_networks fills it). `id_name`
        is what the id is made from when not the name; `found` is added to the fact."""
        url = item.product_url
        if (
            url is not None
            and self.conn.execute(
                "SELECT 1 FROM card_products WHERE product_url = %s LIMIT 1", (url,)
            ).fetchone()
        ):
            url = None  # another card's page (of the other kind, say) is not this card's
        card_id = mint_id(self.issuer.id, id_name or item.name, item.kind, self.issuer_names, taken)
        self.conn.execute(
            """
            INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network,
                                       co_brand, lifecycle, product_url)
            VALUES (%s, %s, %s, %s, %s, NULL, %s, 'candidate', %s)
            """,
            (
                card_id,
                self.issuer.id,
                item.name,
                short_name(item.name, self.issuer_names),
                item.kind,
                item.co_brand,
                url,
            ),
        )
        fact_id = self._insert_fact(
            "card_product",
            card_id,
            {**self._identity_value(item, None, url), **(found or {})},
            item.page,
            item.quote,
            status="conflict" if lookalike is not None else "staging",
            status_reason=CONFLICT_DETAIL_NETWORK_UNKNOWN,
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
                "network_known": bool(item.networks),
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


# ---------------------------------------------------------------------------
# Part 2: cards' own pages, without a model
# ---------------------------------------------------------------------------


def _follow_cards(
    conn: psycopg.Connection, run: Run, settings: Settings, counts: _Counts, budget: _Budget
) -> None:
    def late() -> bool:
        return budget.deadline is not None and budget.clock() >= budget.deadline

    def _sitemap_pages(*args: Any) -> None:
        _read_sitemap_pages(*args, late=late)

    def _waiting_documents(*args: Any) -> None:
        _read_waiting_documents(*args, late=late)

    for step in (
        _sitemap_pages,
        _add_product_pages,
        _waiting_documents,
        _read_networks,
        _harvest_links,
    ):
        try:
            step(conn, run, settings, counts)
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


def _read_sitemap_pages(
    conn: psycopg.Connection,
    run: Run,
    settings: Settings,
    counts: _Counts,
    *,
    late: Callable[[], bool] = lambda: False,
) -> None:
    """The pages fetch took from the banks' sitemaps, without a model.

    First, one that is already some card's page by its address is given to that card (a
    rejected card's is switched off). Then each stored page not read yet is read once
    (pagename.read_name): a card's page is tied to its card or mints one; a page that
    shows the same text as another page of the bank (a redirect, "page not found") or a
    second page of a card is set aside; one that names no card is looked at once more
    when its text changes, and then set aside. One transaction a page, so a second run
    finds nothing left to do."""
    rows = conn.execute(
        """
        SELECT s.id, s.url, s.tier, s.format, s.issuer_id, s.sitemap_url, s.last_sha256,
               s.last_text_sha256, s.discovered_text_sha256
          FROM sources s
         WHERE s.role = 'sitemap' AND s.active
         ORDER BY s.issuer_id, s.id
        """
    ).fetchall()
    rules = {
        r["issuer_id"]: SiteRules.of(r["rules"])
        for r in conn.execute("SELECT issuer_id, rules FROM issuer_sitemaps").fetchall()
    }
    pages_of: dict[str, dict[str, tuple[str, str]]] = {}
    for r in conn.execute(
        "SELECT id, issuer_id, product_url, lifecycle FROM card_products"
        " WHERE product_url IS NOT NULL ORDER BY id"
    ).fetchall():
        pages_of.setdefault(r["issuer_id"], {})[url_key(r["product_url"])] = (
            r["id"],
            r["lifecycle"],
        )
    end_read(conn)
    with transaction(conn):
        # Nobody waits for what was found of a card the owner rejected (nor a variant of it).
        conn.execute(
            """
            UPDATE sources s SET active = false
              FROM card_products p
             WHERE p.id = s.card_product_id AND s.role IN ('product', 'document') AND s.active
               AND s.origin = 'discovered' AND p.lifecycle = 'rejected'
               AND NOT EXISTS (SELECT 1 FROM card_products v
                                WHERE v.issuer_id = p.issuer_id AND v.lifecycle <> 'rejected'
                                  AND left(v.id, length(p.id) + 1) = p.id || '-')
            """
        )
    for src in rows:
        if late():
            return
        issuer = _issuer(conn, src["issuer_id"])
        end_read(conn)
        tally = _Counts()
        try:
            with transaction(conn):
                writer = _PageWriter(conn, run, src, issuer, tally)
                owner = pages_of.get(issuer.id, {}).get(url_key(src["url"]))
                if owner is not None:
                    writer.own_page(owner[0], active=owner[1] != "rejected")
                    tally.sitemap_matched += 1
                elif src["last_sha256"] is not None:
                    _read_sitemap_page(writer, src, rules.get(issuer.id, SiteRules()), tally)
        except psycopg.OperationalError:
            raise
        except Exception as exc:  # one odd page must not keep the others from being read
            if conn.closed:
                raise
            conn.rollback()
            log.exception(
                "discover.sitemap_page_failed",
                extra={"source_id": src["id"], "error": _describe(exc)},
            )
            tally = _Counts(sitemap_pages=1, sitemap_not_cards=1)
            with transaction(conn):
                conn.execute(_SITEMAP_PAGE_UNREAD, (None, MAX_SITEMAP_READINGS, src["id"]))
        counts.add(tally)


# No card's name was read from the page: once more when it changes, then never again.
_SITEMAP_PAGE_UNREAD = """
    UPDATE sources
       SET discovered_text_sha256 = %s, discover_failures = discover_failures + 1,
           active = discover_failures + 1 < %s
     WHERE id = %s
"""


def _read_sitemap_page(
    writer: _PageWriter, src: dict[str, Any], rules: SiteRules, tally: _Counts
) -> None:
    conn = writer.conn
    try:
        pages, raw = _document_pages(conn, src["last_sha256"], src["format"])
    except DocumentTextError:
        pages, raw = [], {"content": b""}
    text_hash = _text_hash(pages)
    if text_hash == src["discovered_text_sha256"]:
        return
    tally.sitemap_pages += 1
    # The address decides the kind; a rule that changed may no longer keep the page.
    address = card_page(src["url"], rules)
    twin = conn.execute(
        "SELECT 1 FROM sources WHERE issuer_id = %s AND id <> %s AND role <> 'document'"
        " AND (last_sha256 = %s OR last_text_sha256 = %s) AND (role <> 'sitemap' OR id < %s)"
        " LIMIT 1",
        (src["issuer_id"], src["id"], src["last_sha256"], src["last_text_sha256"], src["id"]),
    ).fetchone()
    if address is None or twin:
        writer.set_aside()
        tally.sitemap_not_cards += 1
        return
    page = pages and read_name(
        src["url"],
        bytes(raw["content"]),
        pages,
        kind=address.kind,
        issuer_names=writer.issuer_names,
    )
    if not page:
        conn.execute(_SITEMAP_PAGE_UNREAD, (text_hash, MAX_SITEMAP_READINGS, src["id"]))
        tally.sitemap_not_cards += 1
        return
    placed = writer.place_sitemap_page(page)
    if placed == "card":
        tally.sitemap_candidates += 1
        tally.sitemap_unclear += page.check is not None
    elif placed == "matched":
        tally.sitemap_matched += 1
    else:
        tally.sitemap_not_cards += 1
    log.info(
        "discover.sitemap_page",
        extra={"source_id": src["id"], "result": placed, "name_check": page.check},
    )


def _add_product_pages(
    conn: psycopg.Connection, run: Run, settings: Settings, counts: _Counts
) -> None:
    """The own page of a listed card and of a candidate becomes a source."""
    rows = conn.execute(
        """
        SELECT p.id, p.name, p.issuer_id, p.product_url, i.domains
          FROM card_products p
          JOIN issuers i ON i.id = p.issuer_id
         WHERE p.product_url IS NOT NULL AND p.status = 'active'
           AND p.lifecycle IN ('listed', 'candidate')
           AND NOT EXISTS (SELECT 1 FROM sources s
                            WHERE s.card_product_id = p.id AND s.role = 'product')
           AND NOT EXISTS (SELECT 1 FROM sources s
                            WHERE s.url = p.product_url
                              AND (s.role <> 'document' OR s.origin <> 'discovered'))
         ORDER BY p.id
        """
    ).fetchall()
    end_read(conn)
    anchors: dict[tuple[str, str], frozenset[str]] = {}
    for card in rows:
        with transaction(conn):
            if not _is_stored_anchor(conn, card, anchors):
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


def _is_stored_anchor(
    conn: psycopg.Connection, card: dict[str, Any], seen: dict[tuple[str, str], frozenset[str]]
) -> bool:
    """True when the card's product_url is an anchor, on the issuer's hosts, of a
    stored page: one that an identity fact of the card cites, or one of the bank's
    listing pages. Checked again here so no URL becomes a source on the word of a
    column alone. `seen` keeps the anchors of the pages already parsed."""
    docs = conn.execute(
        """
        SELECT f.citation_document_sha256 AS sha256, s.url
          FROM extracted_facts f
          JOIN sources s ON s.id = f.source_id AND s.issuer_id = %(issuer)s
         WHERE f.entity_type = 'card_product' AND f.entity_id = %(card)s AND f.field = %(field)s
        UNION
        SELECT s.last_sha256, s.url
          FROM sources s
         WHERE s.issuer_id = %(issuer)s AND s.role = 'index' AND s.last_sha256 IS NOT NULL
        """,
        {"issuer": card["issuer_id"], "card": card["id"], "field": IDENTITY_FIELD},
    ).fetchall()
    for doc in docs:
        key = (doc["sha256"], doc["url"])
        if key not in seen:
            raw = conn.execute(
                "SELECT content, content_type FROM raw_documents WHERE sha256 = %s", (key[0],)
            ).fetchone()
            found = parse_anchors(
                bytes(raw["content"]), raw["content_type"], doc["url"], card["domains"]
            )
            seen[key] = frozenset(a.url for a in found)
        if card["product_url"] in seen[key]:
            return True
    return False


def _product_pages(conn: psycopg.Connection) -> list[dict[str, Any]]:
    """The own pages, with a stored document, of listed cards and then of candidates."""
    rows = conn.execute(
        """
        SELECT s.id AS source_id, s.url, s.format, s.last_sha256, s.discovered_text_sha256,
               p.id AS card_id, p.name, p.lifecycle, p.issuer_id, i.domains
          FROM sources s
          JOIN card_products p ON p.id = s.card_product_id
          JOIN issuers i ON i.id = p.issuer_id
          JOIN raw_documents d ON d.sha256 = s.last_sha256
         WHERE s.role = 'product' AND s.active AND s.fetch_state <> 'needs_render'
           AND p.status = 'active' AND p.lifecycle IN ('listed', 'candidate')
         ORDER BY p.lifecycle <> 'listed', p.id, s.id
        """
    ).fetchall()
    end_read(conn)
    return rows


def _read_networks(conn: psycopg.Connection, run: Run, settings: Settings, counts: _Counts) -> None:
    """The networks the stored listing pages, cards' own pages and the documents linked
    from them state (networks.py), for every candidate and listed card. It reads what is
    stored, whether or not the page changed, so cards found before this rule existed are
    covered too; a second reading of the same pages changes nothing."""
    docs: dict[str, list[dict[str, Any]]] = {}
    for row in conn.execute(
        """
        SELECT s.id, s.url, s.tier, s.format, s.issuer_id, s.role, s.card_product_id,
               s.last_sha256, s.description
          FROM sources s
          JOIN raw_documents d ON d.sha256 = s.last_sha256
         WHERE s.active AND s.fetch_state <> 'needs_render' AND s.issuer_id IS NOT NULL
           AND (s.role IN ('index', 'product')
                OR (s.role = 'document' AND s.card_product_id IS NOT NULL
                    AND EXISTS (SELECT 1 FROM raw_document_pages rp
                                 WHERE rp.document_sha256 = s.last_sha256)))
         ORDER BY s.issuer_id, s.role = 'document', s.role, s.id
        """
    ).fetchall():
        docs.setdefault(row["issuer_id"], []).append(row)
    end_read(conn)
    for issuer_id, sources in docs.items():
        tally = _Counts()
        with transaction(conn):
            _read_issuer_networks(conn, run, _issuer(conn, issuer_id), sources, tally)
        counts.add(tally)


def _read_issuer_networks(
    conn: psycopg.Connection,
    run: Run,
    issuer: IssuerRow,
    sources: Sequence[dict[str, Any]],
    tally: _Counts,
) -> None:
    cards = select_rows(conn, CardProductRow, "card_products", "issuer_id = %s", (issuer.id,), "id")
    issuer_names = (issuer.name, issuer.short_name)
    printed = {c.id: printed_names(c.name, c.aliases, issuer_names) for c in cards}
    every_name = frozenset().union(*printed.values())
    own_names = {i: telling_names(names, issuer_names) for i, names in printed.items()}
    unknown = {c.id for c in cards if c.network is None}
    read, papers, paper_urls, texts = [], [], set(), {}
    for src in sources:
        try:
            pages, _raw = _document_pages(conn, src["last_sha256"], src["format"])
        except DocumentTextError:
            continue
        if src["role"] == "document":
            paper_urls.add(src["url"])
        if lines := network_lines({p.number: p.text for p in pages}):
            (papers if src["role"] == "document" else read).append((src, lines))
            texts[src["url"]] = pages
    on_pages = Counter(text for _, lines in read for text in {line.folded for line in lines})
    elsewhere = {text for text, n in on_pages.items() if n > 1}

    def own_card(card: CardProductRow, url: str) -> OwnCard:
        names = (card.name, *card.aliases)
        return OwnCard.of(names, every_name - printed[card.id], url, issuer_names)

    paper_cards = {c.id: own_card(c, "") for c in cards} if papers else {}

    def stated_in_paper(src: dict[str, Any], card: CardProductRow) -> list[NetworkClaim]:
        link_text = (src["description"] or "").partition(": ")[2]
        return document_networks(
            {p.number: p.text for p in texts[src["url"]]},
            f"{urlsplit(src['url']).path} {link_text}",
            paper_cards[card.id],
            [paper_cards[c.id] for c in cards if c.id != card.id],
            issuer_names,
        )

    def stated(src: dict[str, Any], lines: list[NetworkLine], card: CardProductRow, **kw: bool):
        if src["role"] == "document":
            return stated_in_paper(src, card) if kw["own_page"] else []
        others = every_name - printed[card.id]
        claims = stated_networks(
            lines, own_names[card.id], others, elsewhere=elsewhere, issuer_names=issuer_names, **kw
        )
        if kw["own_page"]:
            own = own_card(card, src["url"])
            more = own_page_networks(lines, own, others, issuer_names, elsewhere=elsewhere)
            claims = merge_claims(claims, more)
        return claims

    keys = {
        c.id: {variant_key(n, issuer_names) for n in (c.name, *c.aliases)} - {""} for c in cards
    }
    for card, evidence in _undecided_networks(conn, issuer.id, cards):
        # The own page of a card is that of its variants too.
        family = {
            c.id
            for c in cards
            if c.id == card.id or (c.card_kind == card.card_kind and keys[c.id] & keys[card.id])
        }
        quote, url = evidence
        said: dict[bool, set[str]] = {True: set(), False: set()}
        own_urls = set()
        for src, lines in read:
            own_page = src["role"] == "product" and src["card_product_id"] in family
            if own_page:
                own_urls.add(src["url"])
            # As when the network was given: the card had none.
            claims = stated(src, lines, card, own_page=own_page, network_known=False)
            said[own_page] |= {c.network for c in claims}
        in_papers = {
            c.network
            for src, _ in papers
            if src["card_product_id"] in family or src["url"] == url
            for c in stated_in_paper(src, card)
        }
        if card.network in said[True] | said[False] | in_papers:
            continue
        page = [PageLines.of(p.number, p.text) for p in texts.get(url, ())]
        refused = bool(quote) and refused_quote(quote, page)
        # The card's own page names other networks only, and nothing better is recorded.
        # A document gives a network only while it states it (P85).
        contradicted = bool(said[True]) and (not quote or url in own_urls)
        if refused or contradicted or url in paper_urls:
            _clear_network(conn, card.id)
            unknown.add(card.id)
            tally.networks_cleared += 1
            log.info(
                "discover.network_cleared",
                extra={"card_product_id": card.id, "network": card.network, "quote": quote},
            )

    for src, lines in [*read, *papers]:
        writer = _PageWriter(conn, run, src, issuer, tally)
        for card in cards:
            if card.lifecycle == "rejected" or card.status != "active":
                continue
            own_page = src["role"] != "index" and src["card_product_id"] == card.id
            claims = stated(
                src, lines, card, own_page=own_page, network_known=card.id not in unknown
            )
            if not claims:
                continue
            filled, _minted = writer.give_networks(card.id, claims)
            if filled:
                unknown.discard(card.id)
                tally.networks_filled += 1
                log.info(
                    "discover.network_filled",
                    extra={"card_product_id": card.id, "source_id": src["id"]},
                )


def _undecided_networks(
    conn: psycopg.Connection, issuer_id: str, cards: Sequence[CardProductRow]
) -> list[tuple[CardProductRow, tuple[str | None, str | None]]]:
    """The candidates whose network the scraper gave and nobody has looked at yet, each
    with the line and page recorded for it. Not one whose own name says its network, one
    the owner gave a network (an `owner_review` ledger row that changes it) or one the
    owner decided on."""
    rows = conn.execute(
        """
        SELECT DISTINCT ON (p.id) p.id, f.value->>'network_quote' AS quote,
               f.value->>'network_url' AS url
          FROM card_products p
          JOIN extracted_facts f ON f.entity_type = 'card_product' AND f.entity_id = p.id
           AND f.field = %(field)s AND f.status IN ('staging', 'conflict')
         WHERE p.issuer_id = %(issuer)s AND p.lifecycle = 'candidate' AND p.status = 'active'
           AND p.network IS NOT NULL
           AND NOT EXISTS (SELECT 1 FROM extracted_facts d
                            WHERE d.entity_type = 'card_product' AND d.entity_id = p.id
                              AND d.field = %(field)s AND d.review_decision IS NOT NULL)
           AND NOT EXISTS (SELECT 1 FROM change_ledger l
                            WHERE l.reason = 'owner_review' AND l.entity_type = 'card_product'
                              AND l.entity_id = p.id AND l.field = %(field)s
                              AND l.old_value->>'network' IS DISTINCT FROM l.new_value->>'network')
         ORDER BY p.id, f.id DESC
        """,
        {"field": IDENTITY_FIELD, "issuer": issuer_id},
    ).fetchall()
    evidence = {r["id"]: (r["quote"], r["url"]) for r in rows}
    return [
        (c, evidence[c.id])
        for c in cards
        if c.id in evidence and c.network not in networks_named(c.name)
    ]


def _clear_network(conn: psycopg.Connection, card_id: str) -> None:
    """Take back a candidate's network: it waits on /discovered as "network unknown"."""
    conn.execute(
        "UPDATE card_products SET network = NULL WHERE id = %s AND lifecycle = 'candidate'",
        (card_id,),
    )
    conn.execute(
        "UPDATE extracted_facts SET value = value - 'network_quote' - 'network_url' || %s,"
        " status_reason = coalesce(status_reason, %s)"
        " WHERE entity_type = 'card_product' AND entity_id = %s AND field = %s"
        "   AND status IN ('staging', 'conflict')",
        (Jsonb({"network": None}), CONFLICT_DETAIL_NETWORK_UNKNOWN, card_id, IDENTITY_FIELD),
    )


def _harvest_links(conn: psycopg.Connection, run: Run, settings: Settings, counts: _Counts) -> None:
    """Links on a card's own page to its terms, fees and benefits become sources, up to
    DISCOVER_MAX_SOURCES_PER_PRODUCT discovered sources a card. A candidate's page is
    read for links once more when the card is listed: a document it shares with cards
    that are not is its own from then on (_insert_source)."""
    cap = settings.discover_max_sources_per_product
    for row in _product_pages(conn):
        with transaction(conn):
            try:
                pages, raw = _document_pages(conn, row["last_sha256"], row["format"])
            except DocumentTextError:
                continue
            text_hash = _text_hash(pages)
            if row["lifecycle"] == "candidate":
                text_hash = hashlib.sha256(f"candidate {text_hash}".encode()).hexdigest()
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


def _read_waiting_documents(
    conn: psycopg.Connection,
    run: Run,
    settings: Settings,
    counts: _Counts,
    *,
    late: Callable[[], bool] = lambda: False,
) -> None:
    """Store the page text of candidates' documents, as extract does for listed cards'
    (it does not read these until the card is listed). Text is what makes a document
    count for the review page: a card with none of its own is on hold (P63)."""
    rows = conn.execute(
        """
        SELECT s.id, s.last_sha256, s.format
          FROM sources s
          JOIN card_products p ON p.id = s.card_product_id
          JOIN raw_documents d ON d.sha256 = s.last_sha256
         WHERE s.role = 'document' AND s.active AND p.lifecycle = 'candidate'
           AND NOT EXISTS (SELECT 1 FROM raw_document_pages rp
                            WHERE rp.document_sha256 = s.last_sha256)
         ORDER BY s.id
        """
    ).fetchall()
    end_read(conn)
    for src in rows:
        if late():
            return
        try:
            with transaction(conn):
                _document_pages(conn, src["last_sha256"], src["format"])
        except DocumentTextError as exc:
            log.warning(
                "discover.document_unreadable",
                extra={"source_id": src["id"], "error": _describe(exc)},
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
    alone, so a document several cards share is read once). One exception: a document
    found for a card that is not listed goes to a listed card that links it too, and to
    the card whose own page it is."""
    cur = conn.execute(
        """
        INSERT INTO sources AS s (url, tier, source_type, format, cadence, issuer_id,
                                  card_product_id, description, role, origin, discovered_from)
        VALUES (%s, %s, %s, %s, 'monthly', %s, %s, %s, %s, 'discovered', %s)
        ON CONFLICT (url) DO UPDATE
           SET role = EXCLUDED.role, card_product_id = EXCLUDED.card_product_id,
               description = EXCLUDED.description, discovered_from = EXCLUDED.discovered_from,
               active = s.active OR s.fetch_state = 'ok'
         WHERE s.role = 'document' AND s.origin = 'discovered'
           AND s.issuer_id = EXCLUDED.issuer_id
           AND EXISTS (SELECT 1 FROM card_products p
                        WHERE p.id = s.card_product_id AND p.lifecycle <> 'listed')
           AND (EXCLUDED.role = 'product'
                OR EXISTS (SELECT 1 FROM card_products p
                            WHERE p.id = EXCLUDED.card_product_id AND p.lifecycle = 'listed'))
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
