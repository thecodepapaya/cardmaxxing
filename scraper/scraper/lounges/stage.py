"""The lounges stage (server-interfaces.md 4.4): merge_lounges(conn, run).

Reads `lounge_listing` and `card_programme` facts published tonight (via change_ledger),
or on an earlier night whose run stopped before its snapshot (ledger rows with no
snapshot_version yet), and writes lounges, lounge_aliases, programme_lounges, card_programmes and conflicts, in
one transaction. All matching is done by `LoungeIndex` (see matching.py for the rules).

An entry that is only weakly similar to a known lounge (or whose terminal is known on one
side only, or that matches several lounges) is never merged and nothing is written for it
except a `lounge_match_ambiguous` conflict. A reviewer maps it (`map-lounge` inserts a
`manual` alias), and the next run resolves it through that alias.

Link rows (programme_lounges, card_programmes) follow the published facts: before a fact's
row is written, rows left by other facts of the same entity are synchronised (truncated
facts shorten their row, superseded or rejected facts lose it).

Owner decisions (migration 0003) are never overridden silently. A fact that lands on a
row the owner confirmed, with the same period (and, for a card programme, the same rule
series, zones and exceptions), attaches to it; any other fact that overlaps a row carrying an owner decision
(a different period or series, or a row the owner rejected, for those also one that a fact
gave and of any period) leaves the row alone and opens
an ``owner_review_disagrees`` conflict whose detail starts ``<table>:<row id>;``.
"""

from __future__ import annotations

from datetime import date
from typing import Any

import psycopg

from scraper.core.db import end_read, transaction
from scraper.core.log import get_logger
from scraper.core.models import LoungeMergeResult, Run
from scraper.lounges.merge import (
    Alias,
    InvalidListing,
    Listing,
    Lounge,
    LoungeIndex,
    Plan,
    Resolution,
    prepare,
    sort_key,
)

log = get_logger(__name__)


def merge_lounges(conn: psycopg.Connection, run: Run) -> LoungeMergeResult:
    end_read(conn)
    with transaction(conn), conn.cursor() as cur:
        stage = _Stage(cur, run)
        stage.run()
        unlinked = stage.unlinked_card_programmes()
        result = LoungeMergeResult(
            stage.lounges_added, stage.aliases_added, stage.ambiguous, len(unlinked)
        )
    for link in unlinked:
        log.warning("lounges.card_programme_without_rule", extra=link)
    log.info(
        "lounges merged", extra={"lounges_added": result.lounges_added,
                                 "aliases_added": result.aliases_added,
                                 "ambiguous": result.ambiguous,
                                 "unlinked_card_programmes": result.unlinked_card_programmes},
    )  # fmt: skip
    return result


class _Stage:
    def __init__(self, cur: psycopg.Cursor, run: Run) -> None:
        self.cur = cur
        self.run_ = run
        self.index = LoungeIndex()
        self.lounges_added = 0
        self.aliases_added = 0
        self.ambiguous = 0
        self._persisted: set[str] = set()

    # -- driver ----------------------------------------------------------
    def run(self) -> None:
        facts = self._new_facts()
        listing_facts = [f for f in facts if f["entity_type"] == "lounge_listing"]
        card_facts = [f for f in facts if f["entity_type"] == "card_programme"]
        if listing_facts:
            self._load_index()
            items: list[tuple[Listing, dict[str, Any]]] = []
            for f in listing_facts:
                listing = self._listing_of(f)
                if listing is not None:
                    items.append((listing, f))
            items.sort(key=lambda it: (*sort_key(it[0])[:6], it[1]["id"]))
            for listing, fact in items:
                self._merge_one(listing, fact)
        for f in card_facts:
            self._card_programme(f)

    def unlinked_card_programmes(self) -> list[dict[str, Any]]:
        """Links in force or still to come that the snapshot must leave out, because their
        rule series has no published rule of that product (catalog-schema.md 3, rule 9).
        Counted every night until the rule is published or the link goes."""
        self.cur.execute(
            """
            SELECT cp.card_product_id, cp.programme_id, cp.rule_series, cp.fact_id
              FROM card_programmes cp
              LEFT JOIN extracted_facts f ON f.id = cp.fact_id
             WHERE cp.rule_series IS NOT NULL
               AND (f.status = 'published'
                    OR (cp.fact_id IS NULL AND cp.owner_decision = 'confirmed'))
               AND (cp.effective_to IS NULL OR cp.effective_to > %s)
               AND NOT EXISTS (
                   SELECT 1 FROM extracted_facts r
                    WHERE r.status = 'published' AND r.entity_type = 'benefit_rule'
                      AND r.field = 'rule' AND r.entity_id = cp.rule_series
                      AND r.value->>'product_id' = cp.card_product_id)
             ORDER BY cp.id
            """,
            (self.run_.run_date,),
        )
        return list(self.cur.fetchall())

    def _new_facts(self) -> list[dict[str, Any]]:
        self.cur.execute(
            """
            SELECT DISTINCT f.id, f.entity_type, f.entity_id, f.field, f.value,
                   f.effective_from, f.effective_to
              FROM extracted_facts f
              JOIN change_ledger l ON l.fact_id = f.id
             WHERE (l.night = %s OR l.snapshot_version IS NULL) AND f.status = 'published'
               AND ((f.entity_type = 'lounge_listing' AND f.field = 'listing')
                 OR (f.entity_type = 'card_programme' AND f.field = 'link'))
             ORDER BY f.id
            """,
            (self.run_.run_date,),
        )
        return list(self.cur.fetchall())

    def _load_index(self) -> None:
        self.cur.execute(
            "SELECT id, kind, location_code, terminal, zone, city, name, normalised_name, same_as "
            "FROM lounges ORDER BY id"
        )
        for r in self.cur.fetchall():
            self.index.add_lounge(
                Lounge(r["id"], r["kind"], r["location_code"], r["terminal"], r["zone"],
                       r["city"], r["name"], r["normalised_name"])
            )  # fmt: skip
            self._persisted.add(r["id"])
            if r["same_as"]:
                self.index.same_as[r["id"]] = r["same_as"]
        self.cur.execute("SELECT lounge_id, programme_id FROM programme_lounges")
        for r in self.cur.fetchall():
            if r["lounge_id"] in self.index.lounges:
                self.index.lounges[r["lounge_id"]].programme_ids.add(r["programme_id"])
        self.cur.execute(
            "SELECT lounge_id, programme_id, raw_name, location_code, raw_terminal, "
            "normalised_name, match_method FROM lounge_aliases ORDER BY id"
        )
        for r in self.cur.fetchall():
            lounge = self.index.lounges.get(r["lounge_id"])
            if lounge is None:
                continue
            alias = Alias(r["raw_name"], r["programme_id"], r["location_code"], r["raw_terminal"],
                          r["normalised_name"], r["match_method"])  # fmt: skip
            lounge.aliases.append(alias)
            self.index._remember(alias, lounge.id)

    # -- facts -> listings -----------------------------------------------
    def _listing_of(self, fact: dict[str, Any]) -> Listing | None:
        value = fact["value"]
        programme_id = fact["entity_id"].split(":", 1)[0]
        try:
            listing = Listing(
                programme_id=programme_id,
                name=value["name"],
                location_code=value["location_code"],
                kind=value["kind"],
                terminal=value.get("terminal"),
                zone=value.get("zone"),
                city=value.get("city"),
                effective_from=fact["effective_from"],
                effective_to=fact["effective_to"],
                ref=fact["id"],
            )
            prepare(listing)
        except (KeyError, TypeError, AttributeError, InvalidListing) as exc:
            self._conflict(fact["id"], "needs_review", f"invalid_listing: {exc!r}")
            return None
        self.cur.execute("SELECT 1 FROM lounge_programmes WHERE id = %s", (programme_id,))
        if self.cur.fetchone() is None:
            self._conflict(fact["id"], "needs_review", f"unknown_programme: {programme_id}")
            return None
        return listing

    # -- one listing -----------------------------------------------------
    def _merge_one(self, listing: Listing, fact: dict[str, Any]) -> None:
        plan: Plan = self.index.plan(listing)
        p = plan.prepared
        if plan.creates_lounge and (
            not (listing.city or "").strip() or (p.kind == "airport" and p.zone is None)
        ):
            self._conflict(fact["id"], "needs_review", "incomplete_listing")
            return
        if plan.existing_alias_lounge is None and plan.decision.outcome == "review":
            self.ambiguous += 1
            d = plan.decision
            cands = ", ".join(c.lounge_id for c in d.candidates)
            self._conflict(
                fact["id"], "lounge_match_ambiguous",
                f"{d.reason}; score {d.score:.2f}; candidates: {cands}",
            )  # fmt: skip
            return
        res: Resolution = self.index.apply(plan)
        lounge = self.index.lounges[res.lounge_id]
        if res.created:
            self._insert_lounge(lounge)
            self.lounges_added += 1
        if res.alias is not None:
            self._insert_alias(lounge.id, res.alias)
        self._upsert_programme_lounge(listing.programme_id, lounge.id, fact)

    def _insert_lounge(self, lounge: Lounge) -> None:
        self.cur.execute(
            """
            INSERT INTO lounges (id, kind, location_code, location_name, city, terminal, zone,
                                 name, normalised_name)
            VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s)
            """,
            (lounge.id, lounge.kind, lounge.location_code, lounge.city, lounge.city,
             lounge.terminal, lounge.zone, lounge.name, lounge.normalised_name),
        )  # fmt: skip
        self._persisted.add(lounge.id)

    def _insert_alias(self, lounge_id: str, a: Alias) -> None:
        self.cur.execute(
            """
            INSERT INTO lounge_aliases (lounge_id, programme_id, raw_name, location_code,
                                        raw_terminal, normalised_name, match_method)
            VALUES (%s, %s, %s, %s, %s, %s, %s)
            ON CONFLICT DO NOTHING
            """,
            (lounge_id, a.programme_id, a.raw_name, a.location_code, a.raw_terminal,
             a.normalised_name, a.method),
        )  # fmt: skip
        self.aliases_added += self.cur.rowcount

    def _conflict(self, fact_id: int, kind: str, detail: str) -> None:
        self.cur.execute(
            """
            INSERT INTO conflicts (run_id, fact_id, kind, detail)
            SELECT %s, %s, %s, %s
             WHERE NOT EXISTS (SELECT 1 FROM conflicts WHERE fact_id = %s AND status = 'open')
            """,
            (self.run_.id, fact_id, kind, detail, fact_id),
        )

    # -- links with dates --------------------------------------------------
    def _upsert_programme_lounge(self, programme_id: str, lounge_id: str, fact: dict) -> None:
        self._upsert_dated(
            "programme_lounges", {"programme_id": programme_id, "lounge_id": lounge_id},
            fact, {},
        )  # fmt: skip

    def _card_programme(self, fact: dict[str, Any]) -> None:
        value = fact["value"] if isinstance(fact["value"], dict) else {}
        rule_series = value.get("rule_series")
        # The id is <card>:<programme>:<rule series>; the value repeats the series.
        card_id, programme_id, stated = (*fact["entity_id"].split(":", 2), "", "")[:3]
        if not (card_id and programme_id and rule_series) or stated != rule_series:
            self._conflict(fact["id"], "needs_review", "invalid_card_programme")
            return
        self.cur.execute("SELECT 1 FROM card_products WHERE id = %s", (card_id,))
        ok_card = self.cur.fetchone() is not None
        self.cur.execute("SELECT 1 FROM lounge_programmes WHERE id = %s", (programme_id,))
        ok_prog = self.cur.fetchone() is not None
        if not (ok_card and ok_prog):
            self._conflict(fact["id"], "needs_review", "unknown_card_or_programme")
            return
        self._upsert_dated(
            "card_programmes", {"card_product_id": card_id, "programme_id": programme_id},
            fact,
            {"rule_series": rule_series, "zones": value.get("zones"),
             "except_lounges": self._rooms_meant(value.get("except") or [])},
        )  # fmt: skip

    def _rooms_meant(self, ids: list[str]) -> list[str]:
        """The rooms an exception names, with each closed double as the room it is."""
        self.cur.execute(
            "SELECT id, same_as FROM lounges WHERE same_as IS NOT NULL AND id = ANY(%s)", (ids,)
        )
        meant = {r["id"]: r["same_as"] for r in self.cur.fetchall()}
        return sorted({meant.get(i, i) for i in ids})

    def _upsert_dated(
        self, table: str, keys: dict[str, str], fact: dict, extra: dict[str, Any]
    ) -> None:
        """Insert or update the dated link row. A row that starts on the same date, or that
        overlaps the fact's period, takes the fact's dates (the newest published fact wins),
        which keeps the no-overlap exclusion constraint satisfied. A card has one link to a
        list for each rule series, so there only a row of the same series counts."""
        start, end = fact["effective_from"], fact["effective_to"]
        if start is not None and end is not None and end <= start:
            self._conflict(fact["id"], "needs_review", "invalid_period")
            return
        self._sync_other_facts(table, fact)
        where = " AND ".join(f"{k} = %s" for k in keys)
        more = "".join(f", {k}" for k in extra)
        self.cur.execute(
            f"SELECT id, fact_id, effective_from, effective_to, owner_decision{more}"
            f" FROM {table} WHERE {where} ORDER BY id",
            tuple(keys.values()),
        )
        rows = self.cur.fetchall()
        target = next((r for r in rows if r["fact_id"] == fact["id"]), None)
        if target is None and self._owner_rows_block(table, rows, fact, start, end, extra):
            return
        target = target or next(
            (
                r
                for r in rows
                if _overlaps(r["effective_from"], r["effective_to"], start, end)
                and r.get("rule_series") == extra.get("rule_series")
            ),
            None,
        )
        sets = {"effective_from": start, "effective_to": end, "fact_id": fact["id"], **extra}
        if target is not None:
            assign = ", ".join(f"{k} = %s" for k in sets)
            self.cur.execute(
                f"UPDATE {table} SET {assign} WHERE id = %s", (*sets.values(), target["id"])
            )
            return
        cols = {**keys, **sets}
        names = ", ".join(cols)
        marks = ", ".join(["%s"] * len(cols))
        self.cur.execute(f"INSERT INTO {table} ({names}) VALUES ({marks})", tuple(cols.values()))

    def _owner_rows_block(
        self,
        table: str,
        rows: list[dict],
        fact: dict,
        start: date | None,
        end: date | None,
        extra: dict[str, Any],
    ) -> bool:
        """Handle rows carrying an owner decision that the fact overlaps. Returns True when
        the fact must not be written the normal way (it attached, or a conflict opened)."""
        # A row a document gave and the owner refused ("Not right") blocks every later
        # statement, whatever its dates: it says something new, and the owner is asked.
        owned = [
            r for r in rows
            if (r["owner_decision"] is not None and r["fact_id"] is None
                and _overlaps(r["effective_from"], r["effective_to"], start, end))
            or (r["owner_decision"] == "rejected" and r["fact_id"] is not None
                and r.get("rule_series") == extra.get("rule_series"))
        ]  # fmt: skip
        if not owned:
            return False
        if len(owned) == 1:
            r = owned[0]
            same = (
                r["owner_decision"] == "confirmed"
                and (r["effective_from"], r["effective_to"]) == (start, end)
                and all(r.get(k) == v for k, v in extra.items())
            )
            if same:
                self.cur.execute(
                    f"UPDATE {table} SET fact_id = %s WHERE id = %s", (fact["id"], r["id"])
                )
                return True
        r = owned[0]
        self.cur.execute(
            "SELECT 1 FROM conflicts WHERE fact_id = %s AND kind = 'owner_review_disagrees'"
            " AND status = 'resolved' AND resolution = 'keep_existing'"
            " AND detail LIKE %s LIMIT 1",
            (fact["id"], f"{table}:{r['id']}; owner {r['owner_decision']} %"),
        )
        if self.cur.fetchone() is not None:
            return True  # answered already, and a fact is read again until a snapshot has it
        said = ", ".join(f"{k} {v}" for k, v in extra.items() if v)
        theirs = ", ".join(f"{k} {r[k]}" for k in extra if r[k])
        self._conflict(
            fact["id"], "owner_review_disagrees",
            f"{table}:{r['id']}; owner {r['owner_decision']} "
            f"[{_fmt(r['effective_from'])}, {_fmt(r['effective_to'])})"
            f"{' ' + theirs if theirs else ''}; fact says [{_fmt(start)}, {_fmt(end)})"
            f"{' ' + said if said else ''}",
        )  # fmt: skip
        return True

    def _sync_other_facts(self, table: str, fact: dict[str, Any]) -> None:
        """Bring rows written for other facts of the same entity in line with those facts as
        they are now: published (possibly truncated) -> their current dates; superseded or
        rejected -> row removed."""
        self.cur.execute(
            f"""
            SELECT t.id, t.effective_from AS row_from, t.effective_to AS row_to,
                   t.owner_decision, f.status, f.effective_from, f.effective_to
              FROM {table} t JOIN extracted_facts f ON f.id = t.fact_id
             WHERE f.entity_type = %s AND f.entity_id = %s AND f.field = %s AND f.id <> %s
             ORDER BY t.id
            """,
            (fact["entity_type"], fact["entity_id"], fact["field"], fact["id"]),
        )
        for r in self.cur.fetchall():
            if r["status"] in ("superseded", "rejected") and r["owner_decision"] is not None:
                # The row was the owner's before the fact attached: it goes back to them.
                self.cur.execute(f"UPDATE {table} SET fact_id = NULL WHERE id = %s", (r["id"],))
            elif r["status"] in ("superseded", "rejected"):
                self.cur.execute(f"DELETE FROM {table} WHERE id = %s", (r["id"],))
            elif r["status"] == "published" and (
                (r["row_from"], r["row_to"]) != (r["effective_from"], r["effective_to"])
            ):
                self.cur.execute(
                    f"UPDATE {table} SET effective_from = %s, effective_to = %s WHERE id = %s",
                    (r["effective_from"], r["effective_to"], r["id"]),
                )


def _overlaps(
    a_from: date | None, a_to: date | None, b_from: date | None, b_to: date | None
) -> bool:
    """Half-open [from, to) ranges with open ends, as in daterange(from, to, '[)')."""
    a_start = a_from or date.min
    b_start = b_from or date.min
    a_end = a_to or date.max
    b_end = b_to or date.max
    return a_start < b_end and b_start < a_end


def _fmt(d: date | None) -> str:
    return d.isoformat() if d is not None else "open"
