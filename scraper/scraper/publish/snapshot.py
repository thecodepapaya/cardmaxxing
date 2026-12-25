"""Snapshot stage: build, validate and store the catalog snapshot.

Contract: catalog-schema.md (document, signing, versioning) and
server-interfaces.md 4.4 (snapshot: how database rows become snapshot fields).

A build happens when no snapshot exists yet, when change-ledger rows are not
yet in a snapshot, or when a seed-owned entity table changed after the latest
snapshot. Even then a new version is written only when the content differs
from the latest snapshot; otherwise nothing is stored and the pending ledger
rows are stamped with the latest version, whose content already reflects them.

The document has only the shapes of ``catalog.schema.json``. So a bank or a card known
by name only (its one citation is its published ``identity`` fact) is an ordinary
issuer or product with no rule; and a card that is not ``listed`` or has no network,
and a sender that is not ``active`` or has no issuer in the snapshot, are left out
whatever names them.

A published rule that gives the cardholder nothing ("No reward points on rent") is left
out too (``benefits.not_a_benefit``), whoever approved it. Its fact stays published and
still cites the card. A latest snapshot that carries such a rule is reason enough to
build, unless it is a rollback, which holds until facts change. So is a latest snapshot
that no longer fits the schema.

Lounges and the lists that name them are not in the snapshot: they are the data pack's
part ``lounges`` (lounges-and-benefits.md 3), made from the tables. Only the links from a
card's rule to a list are here. A ledger row about a lounge starts no build; it is stamped
with the newest version, so the lounges stage can tell what it has handled.
"""

from __future__ import annotations

import hashlib
import json
from collections import defaultdict
from dataclasses import dataclass, field, replace
from datetime import UTC, date, datetime, timedelta
from typing import Any

import psycopg
from psycopg.rows import dict_row

from scraper.core.codes import find_code, quote_parts
from scraper.core.db import Jsonb, transaction
from scraper.core.log import get_logger
from scraper.core.models import Run, SnapshotResult
from scraper.publish.changelog import (
    COLLECTIONS,
    Explanation,
    content_changed,
    diff_entries,
    explain,
)
from scraper.publish.validate import (
    CARD_LINK_KEY,
    SnapshotInvalid,
    link_problem,
    schema_problems,
    validate_snapshot,
)
from scraper.reconcile.benefits import not_a_benefit
from scraper.reconcile.periods import contains

log = get_logger(__name__)

SCHEMA_VERSION = 1
NO_KNOWN_START = date(2000, 1, 1)
QUOTE_MAX = 1000
# Seed-owned tables whose change alone starts a build, each with the rows that count:
# a row that was never in one (a card that is not listed, a sender nobody has verified)
# starts none, so a night that only found candidates builds nothing. A retired sender
# counts: it may just have left the registry.
SEED_TABLES: dict[str, str] = {
    "issuers": "true",
    "card_products": "lifecycle = 'listed'",
    "lounge_programmes": "true",
    "senders": "status <> 'unverified'",
    "spend_categories": "true",
}

RULE_BODY_KEYS = (
    "benefit_type",
    "title",
    "period",
    "quota",
    "spend_gate",
    "earn",
    "cap",
    "eligible_categories",
    "eligible_merchants",
    "excluded_categories",
    "upi_spend_counts",
    "delivery",
    "reward_description",
)
# Rule properties that are left out when empty.
RULE_CODE_KEYS = ("mcc_include", "mcc_exclude")
RULE_OPTIONAL_KEYS = (*RULE_CODE_KEYS, "unlimited", "quota_limit", "spend_region", "note")
# What the ledger calls the rows behind the part `lounges`.
LOUNGE_ENTITIES = frozenset({"lounge", "lounge_listing", "lounge_programme", "programme_lounge"})

__all__ = ["SnapshotInvalid", "build_document", "build_snapshot", "instant", "serialise"]


# ---------------------------------------------------------------------------
# Small helpers
# ---------------------------------------------------------------------------


def instant(ts: datetime) -> str:
    """RFC 3339 UTC with a Z suffix, whole seconds."""
    if ts.tzinfo is None:
        raise ValueError("timestamps must be timezone-aware")
    return ts.astimezone(UTC).replace(microsecond=0).strftime("%Y-%m-%dT%H:%M:%SZ")


def render_from(d: date | None) -> str:
    return (d or NO_KNOWN_START).isoformat()


def render_to(d: date | None) -> str | None:
    """Half-open database end -> inclusive snapshot end."""
    return None if d is None else (d - timedelta(days=1)).isoformat()


def range_empty(d_from: date | None, d_to: date | None) -> bool:
    return d_to is not None and d_to - timedelta(days=1) < (d_from or NO_KNOWN_START)


def serialise(doc: dict[str, Any]) -> bytes:
    """The one serialisation of a snapshot: UTF-8 JSON, two-space indent, final newline."""
    return (json.dumps(doc, ensure_ascii=False, indent=2) + "\n").encode("utf-8")


def _rows(conn: psycopg.Connection, query: str, params: Any = None) -> list[dict[str, Any]]:
    with conn.cursor(row_factory=dict_row) as cur:
        cur.execute(query, params)
        return cur.fetchall()


@dataclass
class Fact:
    id: int
    entity_type: str
    entity_id: str
    field: str
    value: Any
    effective_from: date | None
    effective_to: date | None
    citation: dict[str, Any]
    quote: str = ""  # whole; the citation has at most QUOTE_MAX characters of it


FACT_QUERY = """
SELECT f.id, f.entity_type, f.entity_id, f.field, f.value, f.effective_from, f.effective_to,
       f.source_id, f.tier, f.citation_document_sha256, f.citation_page, f.citation_quote,
       s.url AS source_url,
       coalesce((SELECT min(sf.fetched_at) FROM source_fetches sf
                  WHERE sf.source_id = f.source_id
                    AND sf.document_sha256 = f.citation_document_sha256),
                rd.first_seen_at) AS retrieved_at
  FROM extracted_facts f
  JOIN sources s ON s.id = f.source_id
  JOIN raw_documents rd ON rd.sha256 = f.citation_document_sha256
"""


def citation_of(row: dict[str, Any]) -> dict[str, Any]:
    c: dict[str, Any] = {
        "source_id": str(row["source_id"]),
        "tier": row["tier"],
        "url": row["source_url"],
        "document_sha256": row["citation_document_sha256"],
    }
    if row["citation_page"] is not None:
        c["page"] = row["citation_page"]
    c["quote"] = row["citation_quote"][:QUOTE_MAX]
    c["retrieved_at"] = instant(row["retrieved_at"])
    return c


def load_facts(conn: psycopg.Connection, where: str, params: Any = None) -> list[Fact]:
    return [
        Fact(
            id=r["id"],
            entity_type=r["entity_type"],
            entity_id=r["entity_id"],
            field=r["field"],
            value=r["value"],
            effective_from=r["effective_from"],
            effective_to=r["effective_to"],
            citation=citation_of(r),
            quote=r["citation_quote"],
        )
        for r in _rows(conn, FACT_QUERY + " WHERE " + where + " ORDER BY f.id", params)
    ]


def _dedupe(citations: list[dict[str, Any]]) -> list[dict[str, Any]]:
    seen: set[str] = set()
    out = []
    for c in citations:
        k = json.dumps(c, sort_keys=True)
        if k not in seen:
            seen.add(k)
            out.append(c)
    return out


# ---------------------------------------------------------------------------
# Building the document body
# ---------------------------------------------------------------------------


@dataclass
class Built:
    """The snapshot collections plus what the changelog needs to explain them."""

    body: dict[str, list[dict[str, Any]]]
    # fact id -> (changelog entity, entry id), for every fact that shaped the body
    fact_entities: dict[int, tuple[str, str]] = field(default_factory=dict)
    # rule id -> why it is not in the body although its fact is published
    not_benefits: dict[str, Explanation] = field(default_factory=dict)


def fact_citations(f: Fact) -> list[dict[str, Any]]:
    """The fact's citation, one for each further line that states its numbers, and one when
    its merchant codes stand elsewhere in the same document. A quote longer than a citation may be is cited in as many parts as it
    takes to show every code."""
    if not isinstance(f.value, dict):
        return [f.citation]
    codes = [i for k in (*RULE_CODE_KEYS, "mcc") for i in f.value.get(k) or ()]
    citations = [{**f.citation, "quote": q} for q in quote_parts(f.quote, codes, QUOTE_MAX)]
    elsewhere = {k: v for k, v in f.citation.items() if k != "page"}
    for more in f.value.get("more_quotes") or ():
        citations.append(elsewhere | more | {"quote": more["quote"][:QUOTE_MAX]})
    if second := f.value.get("mcc_quote"):
        c = elsewhere | second
        left = [i for i in codes if not find_code(i, f.quote)]
        citations += [{**c, "quote": q} for q in quote_parts(second["quote"], left, QUOTE_MAX)]
    return citations


def build_document(conn: psycopg.Connection, night: date) -> Built:
    """The snapshot collections as of `night` (dated facts keep their dates)."""
    facts = load_facts(conn, "f.status = 'published'")
    fact_entities: dict[int, tuple[str, str]] = {}

    # Scalar fields: the published fact in force tonight overrides the table.
    in_force: dict[tuple[str, str, str], Fact] = {}
    by_type: dict[str, list[Fact]] = defaultdict(list)
    for f in facts:
        by_type[f.entity_type].append(f)
        if f.entity_type in ("issuer", "card_product") and contains(
            f.effective_from, f.effective_to, night
        ):
            in_force[(f.entity_type, f.entity_id, f.field)] = f

    scalars: dict[tuple[str, str], dict[str, Fact]] = defaultdict(dict)
    for (etype, eid, name), f in in_force.items():
        scalars[(etype, eid)][name] = f

    def scalar(etype: str, eid: str) -> dict[str, Fact]:
        return scalars.get((etype, eid), {})

    # --- tables
    issuer_rows = _rows(conn, "SELECT id, name, short_name, website FROM issuers ORDER BY id")
    product_rows = _rows(
        conn,
        "SELECT id, issuer_id, name, short_name, card_kind, network, digital_only, upi_capable,"
        " co_brand, aliases, status FROM card_products"
        # Only reviewed cards with a network: a candidate, a rejected card or a card whose
        # network nobody knows is in no snapshot, whatever facts name it (P37, P39).
        " WHERE lifecycle = 'listed' AND network IS NOT NULL ORDER BY id",
    )
    cp_rows = _rows(
        conn,
        "SELECT c.card_product_id, c.programme_id, c.rule_series, c.zones, c.except_lounges,"
        "       c.effective_from, c.effective_to, c.fact_id, c.owner_decision"
        " FROM card_programmes c JOIN lounge_programmes g ON g.id = c.programme_id"
        # A list nobody confirmed, or one taken back, opens nothing.
        " WHERE g.lifecycle = 'listed'"
        " ORDER BY c.card_product_id, c.programme_id, c.rule_series,"
        "          c.effective_from NULLS FIRST",
    )
    sender_rows = _rows(
        conn, "SELECT id, issuer_id, kind FROM senders WHERE status = 'active' ORDER BY id"
    )
    category_rows = _rows(conn, "SELECT id, name FROM spend_categories ORDER BY id")
    fact_by_id = {f.id: f for f in facts}
    product_ids = {p["id"] for p in product_rows}

    # --- benefit rules: one per published fact, id `<series>.v<fact id>` (stable forever)
    rules_by_product: dict[str, list[dict[str, Any]]] = defaultdict(list)
    rule_citations: dict[str, list[dict[str, Any]]] = defaultdict(list)
    not_benefits: dict[str, Explanation] = {}
    for f in by_type["benefit_rule"]:
        if f.field != "rule":
            continue
        rule_id = f"{f.entity_id}.v{f.id}"
        fact_entities[f.id] = ("benefit_rule", rule_id)
        if range_empty(f.effective_from, f.effective_to):
            continue
        product_id = f.value.get("product_id") if isinstance(f.value, dict) else None
        if not isinstance(product_id, str) or product_id not in product_ids:
            continue  # refers to no known product: left out like any dangling reference
        # Also for a rule left out below: the fact is still about this card, and a card
        # whose only facts are such rules must not vanish from the phones that hold it.
        citations = fact_citations(f)
        rule_citations[product_id].extend(citations)
        reason = not_a_benefit(f.value)
        if reason is not None:
            not_benefits[rule_id] = Explanation("correction", f.citation, NOT_BENEFIT_NOTES[reason])
            log.info("snapshot.not_a_benefit", extra={"rule_id": rule_id, "reason": reason})
            continue
        rule = {"id": rule_id, "series": f.entity_id, "product_id": product_id}
        rule.update({k: f.value.get(k) for k in RULE_BODY_KEYS})
        rule.update({k: f.value[k] for k in RULE_OPTIONAL_KEYS if f.value.get(k)})
        rule["effective_from"] = render_from(f.effective_from)
        rule["effective_to"] = render_to(f.effective_to)
        rule["citations"] = citations
        rules_by_product[product_id].append(rule)

    # --- card programmes: rows from the lounges stage, cited by their fact, and rows the
    # owner confirmed on the review page (no fact), cited by their rule series' rules.
    card_programmes: list[dict[str, Any]] = []
    for r in cp_rows:
        fact = fact_by_id.get(r["fact_id"]) if r["fact_id"] is not None else None
        if fact is not None:
            fact_entities[fact.id] = (
                "card_programme",
                f"{r['card_product_id']}/{r['programme_id']}/{r['rule_series']}",
            )
        if r["rule_series"] is None or r["card_product_id"] not in product_ids:
            continue  # no series yet, or a card that is not in the snapshot
        if r["owner_decision"] == "rejected":
            continue  # whatever stated it
        if fact is not None:
            citations = [fact.citation]
        elif r["fact_id"] is None and r["owner_decision"] == "confirmed":
            citations = _dedupe(
                [
                    c
                    for rule in rules_by_product.get(r["card_product_id"], [])
                    if rule["series"] == r["rule_series"]
                    for c in rule["citations"]
                ]
            )
        else:
            continue
        if not citations or range_empty(r["effective_from"], r["effective_to"]):
            continue
        link = {
            "product_id": r["card_product_id"],
            "programme_id": r["programme_id"],
            "rule_series": r["rule_series"],
        }
        if r["zones"]:
            link["zones"] = r["zones"]
        if r["except_lounges"]:
            link["except"] = r["except_lounges"]
        link["effective_from"] = render_from(r["effective_from"])
        link["effective_to"] = render_to(r["effective_to"])
        link["citations"] = citations
        card_programmes.append(link)
    for f in by_type["card_programme"]:
        fact_entities.setdefault(f.id, ("card_programme", f.entity_id.replace(":", "/")))
    cp_citations: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for cp in card_programmes:
        cp_citations[cp["product_id"]].extend(cp["citations"])

    # --- products
    products: list[dict[str, Any]] = []
    for row in product_rows:
        pid = row["id"]
        sf = scalar("card_product", pid)
        for f in sf.values():
            fact_entities[f.id] = ("product", pid)

        def val(name: str, default: Any, sf: dict[str, Fact] = sf) -> Any:
            return sf[name].value if name in sf else default

        product: dict[str, Any] = {
            "id": pid,
            "issuer_id": row["issuer_id"],
            "name": val("name", row["name"]),
            "short_name": val("short_name", row["short_name"]),
            "kind": val("kind", row["card_kind"]),
            "network": val("network", row["network"]),
            "digital_only": val("digital_only", row["digital_only"]),
            "upi_capable": val("upi_capable", row["upi_capable"]),
            "co_brand": val("co_brand", row["co_brand"]),
        }
        if "fees" in sf:
            product["fees"] = sf["fees"].value
        # Empty only when every term was unknown and the owner approved it all the same.
        if (fact := sf.get("not_earned")) and (fact.value["categories"] or fact.value["mcc"]):
            product["not_earned"] = {
                "categories": fact.value["categories"],
                "mcc": fact.value["mcc"],
                "citations": fact_citations(fact),
            }
        if fact := sf.get("forex_markup"):
            product["forex_markup_bp"] = fact.value["rate_bp"]
        product["status"] = val("status", row["status"])
        # The schema refuses an empty alias; one typed on the review page is dropped here.
        product["aliases"] = [a for a in val("aliases", row["aliases"] or []) if a]
        # A card known by name only has one citation, its identity fact, and nothing else.
        citations = [c for f in sf.values() for c in fact_citations(f)]
        citations += rule_citations.get(pid, [])
        citations += cp_citations.get(pid, [])
        product["citations"] = _dedupe(citations)
        products.append(product)
    products = [p for p in products if p["citations"]]
    product_citations: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for p in products:
        product_citations[p["issuer_id"]].extend(p["citations"])

    # --- issuers
    issuers: list[dict[str, Any]] = []
    for row in issuer_rows:
        iid = row["id"]
        sf = scalar("issuer", iid)
        for f in sf.values():
            fact_entities[f.id] = ("issuer", iid)
        issuer: dict[str, Any] = {
            "id": iid,
            "name": sf["name"].value if "name" in sf else row["name"],
            "short_name": sf["short_name"].value if "short_name" in sf else row["short_name"],
            "typical_grace_days": sf["typical_grace_days"].value
            if "typical_grace_days" in sf
            else None,
        }
        website = sf["website"].value if "website" in sf else row["website"]
        if website:
            issuer["website"] = website
        # An issuer with no product is here on its identity fact alone, so its senders are.
        citations = [f.citation for f in sf.values()]
        citations += product_citations.get(iid, [])
        issuer["citations"] = _dedupe(citations)
        issuers.append(issuer)
    issuers = [i for i in issuers if i["citations"]]
    kept_issuers = {i["id"] for i in issuers}
    products = [p for p in products if p["issuer_id"] in kept_issuers]
    kept_products = {p["id"] for p in products}

    rules = [r for pid in sorted(rules_by_product) for r in rules_by_product[pid]]
    rules = [r for r in rules if r["product_id"] in kept_products]
    rules.sort(key=lambda r: (r["series"], r["effective_from"], r["id"]))
    # A card programme whose series has no rule of its product in this snapshot
    # (for example the rule still awaits review), or that a rule of its type may not have
    # (international visits that do not say where), is left out, not a failed build.
    series_type = {(r["product_id"], r["series"]): r["benefit_type"] for r in rules}
    kept_links = []
    for cp in card_programmes:
        benefit_type = series_type.get((cp["product_id"], cp["rule_series"]))
        if cp["product_id"] not in kept_products or benefit_type is None:
            continue
        problem = link_problem(benefit_type, cp.get("zones"))
        if problem is None:
            kept_links.append(cp)
        else:
            log.warning(
                "snapshot.card_programme_left_out",
                extra={k: cp[k] for k in CARD_LINK_KEY} | {"reason": problem},
            )

    senders = [
        {"key": r["id"], "issuer_id": r["issuer_id"], "kind": r["kind"]}
        for r in sender_rows
        if r["issuer_id"] in kept_issuers
    ]
    categories = [{"id": r["id"], "name": r["name"]} for r in category_rows]

    body = {
        "issuers": issuers,
        "products": products,
        "spend_categories": categories,
        "benefit_rules": rules,
        "card_programmes": kept_links,
        "senders": senders,
    }
    return Built(body=body, fact_entities=fact_entities, not_benefits=not_benefits)


# ---------------------------------------------------------------------------
# Ledger -> changelog explanations
# ---------------------------------------------------------------------------


def _first_document_of_source(conn: psycopg.Connection, source_id: int, sha: str) -> bool:
    """True when `sha` is the first document the source ever produced."""
    rows = _rows(
        conn,
        """
        SELECT count(*) AS earlier
          FROM (SELECT document_sha256, min(fetched_at) AS first_at
                  FROM source_fetches
                 WHERE source_id = %(s)s AND outcome IN ('new', 'unchanged')
                 GROUP BY document_sha256) d
         WHERE d.document_sha256 <> %(d)s
           AND d.first_at < (SELECT min(fetched_at) FROM source_fetches
                              WHERE source_id = %(s)s AND document_sha256 = %(d)s)
        """,
        {"s": source_id, "d": sha},
    )
    has_doc = _rows(
        conn,
        "SELECT 1 FROM source_fetches WHERE source_id = %s AND document_sha256 = %s LIMIT 1",
        (source_id, sha),
    )
    return bool(has_doc) and rows[0]["earlier"] == 0


NOT_BENEFIT_NOTES = {
    "exclusion_only": "Not a benefit: it says only what earns nothing.",
    "no_reward_stated": "Not shown: it does not say what the cardholder gets.",
    "no_rate_stated": "Not shown: it says the card earns, but not how much.",
}

OWNER_NOTES = {
    "owner_confirmed": "Confirmed by owner review.",
    "owner_rejected": "Rejected in owner review.",
    "owner_cleared": "Owner review decision withdrawn.",
}


def _no_cause(row: dict[str, Any]) -> bool:
    """A ledger row that changes nothing here: about a lounge, or the owner's answer to a link
    that is not published yet (its publication has a row of its own)."""
    return row["entity_type"] in LOUNGE_ENTITIES or (
        row["reason"] == "owner_review" and row["field"] == "link"
    )


def owner_targets(row: dict[str, Any]) -> list[tuple[str, str]]:
    """Changelog entities an owner-review ledger row explains, strongest first."""
    eid = row["entity_id"] or ""
    if row["entity_type"] == "card_programme":  # the link's series is in its value
        states = (row["new_value"], row["old_value"])
        series = [s["rule_series"] for s in states if isinstance(s, dict) and s.get("rule_series")]
        return [("card_programme", f"{eid.replace(':', '/')}/{s}") for s in dict.fromkeys(series)]
    if row["entity_type"] == "card_product":  # rename, network, discontinued (P37)
        return [("product", eid)]
    if row["entity_type"] == "sender":  # assigned, retired or restored on /senders
        return [("sender", eid)]
    return []


def ledger_reason(conn: psycopg.Connection, row: dict[str, Any]) -> str:
    if row["reason"] == "owner_review":
        return "review_approved"
    if row["change_kind"] in ("corrected", "withdrawn"):
        return "correction"
    if row["reason"] == "review_approved":
        return "review_approved"
    if row["reason"] == "snapshot_rollback":
        return "rollback"
    if _first_document_of_source(conn, row["source_id"], row["citation_document_sha256"]):
        return "new_source"
    return "source_changed"


def explanations_from_ledger(
    conn: psycopg.Connection, ledger: list[dict[str, Any]], built: Built
) -> dict[tuple[str, str], Explanation]:
    out: dict[tuple[str, str], Explanation] = {}
    weaker: dict[tuple[str, str], Explanation] = {}
    ids = sorted(
        {r[k] for r in ledger for k in ("fact_id", "previous_fact_id") if r[k] is not None}
    )
    loaded = load_facts(conn, "f.id = ANY(%s)", (ids,)) if ids else []
    cited = {f.id: f.citation for f in loaded}
    entity_of = dict(built.fact_entities)
    # Facts no longer published (superseded) still name their entity.
    for f in loaded:
        entity_of.setdefault(f.id, _entity_for_unpublished(f))
    for row in ledger:
        if row["change_kind"] == "snapshot_rollback":
            continue
        if row["reason"] == "owner_review":
            ex = Explanation("review_approved", None, OWNER_NOTES.get(row["change_kind"]))
            targets = owner_targets(row)
            if targets:
                out[targets[0]] = ex
                for t in targets[1:]:
                    weaker[t] = ex
            continue
        ex = Explanation(ledger_reason(conn, row), cited.get(row["fact_id"]))
        target = entity_of.get(row["fact_id"])
        if target:
            out[target] = ex
        prev = entity_of.get(row["previous_fact_id"]) if row["previous_fact_id"] else None
        if prev:
            weaker[prev] = ex
    for k, v in weaker.items():
        out.setdefault(k, v)
    return out


def _entity_for_unpublished(f: Fact) -> tuple[str, str]:
    if f.entity_type == "card_product":
        return ("product", f.entity_id)
    if f.entity_type == "card_programme":
        return ("card_programme", f.entity_id.replace(":", "/"))
    if f.entity_type == "benefit_rule":
        return ("benefit_rule", f"{f.entity_id}.v{f.id}")  # the rule id, 4.4 changelog entities
    return (f.entity_type, f.entity_id)


# ---------------------------------------------------------------------------
# Assembling, storing
# ---------------------------------------------------------------------------


def latest_snapshot(conn: psycopg.Connection) -> dict[str, Any] | None:
    rows = _rows(
        conn,
        "SELECT version, content, created_at FROM catalog_snapshots ORDER BY version DESC LIMIT 1",
    )
    return rows[0] if rows else None


def assemble(
    *,
    version: int,
    previous: dict[str, Any] | None,
    body: dict[str, list[dict[str, Any]]],
    changelog: list[dict[str, Any]],
    now: datetime,
    rollback_of: int | None = None,
) -> dict[str, Any]:
    """Header + body + changelog, in the schema's field order."""
    doc: dict[str, Any] = {"schema_version": SCHEMA_VERSION, "snapshot_version": version}
    if previous is not None:
        doc["previous_version"] = previous["snapshot_version"]
    if rollback_of is not None:
        doc["rollback_of"] = rollback_of
    doc["generated_at"] = instant(now)
    for coll in COLLECTIONS:
        doc[coll] = body[coll]
    doc["changelog"] = changelog
    return doc


def store_snapshot(
    conn: psycopg.Connection, doc: dict[str, Any], *, run_id: int | None
) -> SnapshotResult:
    """Validate, serialise once and insert. Caller owns the transaction."""
    validate_snapshot(doc)
    content = serialise(doc)
    sha256 = hashlib.sha256(content).hexdigest()
    with conn.cursor() as cur:
        cur.execute(
            """
            INSERT INTO catalog_snapshots
                (version, schema_version, content, size_bytes, sha256, changelog, run_id,
                 rollback_of)
            VALUES (%s, %s, %s, %s, %s, %s, %s, %s)
            """,
            (
                doc["snapshot_version"],
                doc["schema_version"],
                content,
                len(content),
                sha256,
                Jsonb(doc["changelog"]),
                run_id,
                doc.get("rollback_of"),
            ),
        )
    return SnapshotResult(version=doc["snapshot_version"], sha256=sha256)


def _seed_tables_changed(conn: psycopg.Connection, since: datetime) -> bool:
    for table, counts in SEED_TABLES.items():
        rows = _rows(
            conn,
            f"SELECT 1 FROM {table}"
            f" WHERE greatest(created_at, updated_at) > %s AND {counts} LIMIT 1",
            (since,),
        )
        if rows:
            return True
    return False


def _carries_non_benefits(latest: dict[str, Any]) -> bool:
    doc = json.loads(bytes(latest["content"]))
    return "rollback_of" not in doc and any(not_a_benefit(r) for r in doc["benefit_rules"])


def _stamp(conn: psycopg.Connection, ledger: list[dict[str, Any]], version: int) -> None:
    conn.execute(
        "UPDATE change_ledger SET snapshot_version = %s WHERE id = ANY(%s)",
        (version, [r["id"] for r in ledger]),
    )


def build_snapshot(conn: psycopg.Connection, run: Run, *, now: datetime) -> SnapshotResult | None:
    """Build and store the next snapshot, or return None when nothing changed."""
    with transaction(conn):
        # Serialise concurrent builds; the insert trigger takes the same lock.
        conn.execute("SELECT pg_advisory_xact_lock(hashtext('catalog_snapshots_version'))")
        latest = latest_snapshot(conn)
        previous = json.loads(bytes(latest["content"])) if latest is not None else None
        # One from before a change of the schema is replaced, or no pack could carry it.
        outdated = previous is not None and bool(schema_problems(previous))
        ledger = _rows(
            conn,
            "SELECT * FROM change_ledger WHERE snapshot_version IS NULL ORDER BY id FOR UPDATE",
        )
        causes = [r for r in ledger if not _no_cause(r)]
        if (
            latest is not None
            and not outdated
            and not causes
            and not _seed_tables_changed(conn, latest["created_at"])
            and not _carries_non_benefits(latest)
        ):
            if ledger:
                _stamp(conn, ledger, latest["version"])
            return None

        built = build_document(conn, run.run_date)
        if latest is not None and not outdated and not content_changed(previous, built.body):
            # Nothing visible changed: the pending rows are covered by the latest
            # snapshot. Stamping them stops them forcing a rebuild later, which
            # would silently undo a manual rollback with no new facts.
            if ledger:
                _stamp(conn, ledger, latest["version"])
            return None

        entries = diff_entries(previous, built.body)
        reasons = explanations_from_ledger(conn, ledger, built)
        reasons.update({("benefit_rule", i): ex for i, ex in built.not_benefits.items()})
        changelog = explain(entries, reasons)
        version = (latest["version"] + 1) if latest is not None else 1
        doc = assemble(
            version=version, previous=previous, body=built.body, changelog=changelog, now=now
        )
        result = store_snapshot(conn, doc, run_id=run.id)
        if ledger:
            _stamp(conn, ledger, version)
    return replace(result, not_benefits=len(built.not_benefits))
