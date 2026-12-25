"""Collect the part `lounges` from the tables (lounges-and-benefits.md section 3).

Only what the owner confirmed or a published fact backs is in it (D70). The lists that the
catalog part's card links name are always there, with no lounges if need be, so one bad list
never stops a pack.
"""

from __future__ import annotations

from collections.abc import Iterable
from datetime import date
from typing import Any

import psycopg

from scraper.core.log import get_logger
from scraper.core.runs import night_of
from scraper.lounges.places import places

log = get_logger(__name__)

QUOTE_MAX = 300
NAME_MAX = 120
URL_MAX = 2000

# One row a list and room in force on the day, with its one citation: the published fact's,
# or, for a row without a fact that the owner confirmed, that of the seed document it was
# copied from (of several: the best tier, then the newest, then the oldest source).
ACCESS_QUERY = """
SELECT l.id, l.kind, l.location_code, l.city, l.terminal, l.zone, l.name, pl.programme_id,
       c.source_id, c.tier, c.url, c.sha256, c.page, c.quote, c.read_at
  FROM programme_lounges pl
  JOIN lounges l ON l.id = pl.lounge_id AND l.status = 'active'
  JOIN lounge_programmes g ON g.id = pl.programme_id AND g.lifecycle = 'listed'
  CROSS JOIN LATERAL (
        SELECT f.source_id, f.tier, s.url, f.citation_document_sha256 AS sha256,
               f.citation_page AS page, f.citation_quote AS quote,
               coalesce((SELECT min(sf.fetched_at) FROM source_fetches sf
                          WHERE sf.source_id = f.source_id
                            AND sf.document_sha256 = f.citation_document_sha256),
                        rd.first_seen_at) AS read_at
          FROM extracted_facts f
          JOIN sources s ON s.id = f.source_id
          JOIN raw_documents rd ON rd.sha256 = f.citation_document_sha256
         WHERE f.id = pl.fact_id AND f.status = 'published'
        UNION ALL
        (SELECT a.source_id, s.tier, s.url, d.document_sha256, NULL, a.raw_name, d.retrieved_at
           FROM lounge_aliases a
           JOIN sources s ON s.id = a.source_id
           JOIN seed_documents d ON d.source_id = a.source_id
          WHERE pl.fact_id IS NULL AND pl.owner_decision = 'confirmed'
            AND a.lounge_id = pl.lounge_id AND a.programme_id = pl.programme_id
            AND s.tier BETWEEN 1 AND 3
          ORDER BY s.tier, d.retrieved_at DESC, a.source_id, a.id
          LIMIT 1)) c
 WHERE pl.owner_decision IS DISTINCT FROM 'rejected'
   AND (pl.effective_from IS NULL OR pl.effective_from <= %(day)s)
   AND (pl.effective_to IS NULL OR pl.effective_to > %(day)s)
 ORDER BY l.id COLLATE "C", pl.programme_id COLLATE "C"
"""


def collect(cur: psycopg.Cursor[Any], linked: Iterable[str], now: Any) -> dict[str, Any]:
    """The part as of India's date at `now`. `linked`: the lists that card links name."""
    known = places()
    rows = []
    for r in cur.execute(ACCESS_QUERY, {"day": night_of(now)}).fetchall():
        place = known.get((r["kind"], r["location_code"]))
        if place is None or not place.is_called(r["city"]):
            # A code the table lacks, or one that is another city's: showing it would send
            # people to the wrong airport.
            log.warning(
                "pack.lounge_left_out",
                extra={"lounge_id": r["id"], "code": r["location_code"], "city": r["city"]},
            )
            continue
        rows.append(r)

    read_on: dict[tuple[int, str], date] = {}
    for r in rows:
        key, day = (r["source_id"], r["sha256"]), night_of(r["read_at"])
        read_on[key] = min(day, read_on.get(key, day))
    ids = _document_ids(read_on)

    lounges: dict[str, dict[str, Any]] = {}
    documents: dict[str, dict[str, Any]] = {}
    for r in rows:
        key = (r["source_id"], r["sha256"])
        documents[ids[key]] = {
            "id": ids[key],
            "read_on": read_on[key].isoformat(),
            "sha256": r["sha256"],
            "tier": r["tier"],
            "url": r["url"],
        }
        access = {
            "document": ids[key],
            "programme": r["programme_id"],
            "quote": " ".join(r["quote"].split())[:QUOTE_MAX],
        }
        if r["page"] is not None:
            access["page"] = r["page"]
        lounge = lounges.setdefault(
            r["id"],
            {
                "access": [],
                "id": r["id"],
                "kind": r["kind"],
                "name": r["name"][:NAME_MAX],
                "place": r["location_code"],
                "terminal": r["terminal"],
                "zone": r["zone"],
            },
        )
        lounge["access"].append(access)

    named = {(x["kind"], x["place"]) for x in lounges.values()}
    lists = sorted({*linked, *(r["programme_id"] for r in rows)})
    programmes = cur.execute(
        "SELECT id, name, operator, website FROM lounge_programmes WHERE id = ANY(%s)"
        ' ORDER BY id COLLATE "C"',
        (lists,),
    ).fetchall()
    return {
        "documents": [documents[k] for k in sorted(documents)],
        "format": 1,
        "lounges": list(lounges.values()),
        "places": [
            {
                "city": known[k].city,
                "code": known[k].code,
                "country": known[k].country,
                "kind": known[k].kind,
                "name": known[k].name,
            }
            for k in sorted(named)
        ],
        "programmes": [
            {
                "finder_url": _finder(p["website"]),
                "id": p["id"],
                "name": p["name"][:NAME_MAX],
                "operator": p["operator"],
            }
            for p in programmes
        ],
    }


def _document_ids(read_on: dict[tuple[int, str], date]) -> dict[tuple[int, str], str]:
    """The source's id; of several versions of one source the oldest keeps it, and the
    others get -2, -3."""
    out: dict[tuple[int, str], str] = {}
    seen: dict[int, int] = {}
    for source, sha256 in sorted(read_on, key=lambda k: (k[0], read_on[k], k[1])):
        seen[source] = n = seen.get(source, 0) + 1
        out[(source, sha256)] = str(source) if n == 1 else f"{source}-{n}"
    return out


def _finder(website: str | None) -> str | None:
    ok = website is not None and website.startswith("https://") and len(website) <= URL_MAX
    return website if ok else None
