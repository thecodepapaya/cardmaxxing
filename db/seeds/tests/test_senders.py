"""Tests for the header list's senders: senders/seed.py and its wiring in build.py
(standard library only; no database, and the list is not read).

    python3 -m unittest discover -s db/seeds/tests

Banks and headers here are invented. The real files are only checked as a whole.
"""
from __future__ import annotations

import json
import sys
import unittest
from pathlib import Path

SEEDS = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(SEEDS))
sys.path.insert(0, str(SEEDS / "senders"))

import build  # noqa: E402
import seed  # noqa: E402

REGISTRY = {
    "northwind": {"id": "northwind", "name": "Northwind Bank Limited", "short_name": "Northwind"},
    "tidewater": {"id": "tidewater", "name": "Tidewater Bank", "short_name": None},
    "o-brien": {"id": "o-brien", "name": "O'Brien Bank", "short_name": "O'Brien"},
}
ALIASES = {
    "format": 1,
    "issuers": {"northwind": ["NORTHWIND BANK LIMITED"], "tidewater": ["TIDEWATER BANK"]},
    "unmatched": {"o-brien": "No entity of that name in the list."},
}


def headers(**by_issuer: list[str]) -> dict:
    return {"format": 1, "source": {"publisher": "TRAI", "title": "List of Headers", "as_on": "2026-12-25", "url": "https://example.invalid/", "sha256": "ab"},
            "issuers": {i: {"entities": ALIASES["issuers"][i], "headers": h} for i, h in by_issuer.items()}}


GOOD = headers(northwind=["NWBANK", "NWCARD"], tidewater=["TDWTRB"])


class ValidateTest(unittest.TestCase):
    def test_good_input_has_no_errors(self):
        self.assertEqual(seed.validate(ALIASES, GOOD, REGISTRY), [])

    def test_every_issuer_is_matched_or_unmatched_with_a_reason(self):
        a = {**ALIASES, "unmatched": {}}
        self.assertIn("issuer o-brien is neither matched nor listed under unmatched", "\n".join(seed.validate(a, GOOD, REGISTRY)))
        a = {**ALIASES, "unmatched": {"o-brien": " "}}
        self.assertIn("unmatched o-brien needs a reason", "\n".join(seed.validate(a, GOOD, REGISTRY)))

    def test_an_unknown_issuer_fails(self):
        a = {**ALIASES, "unmatched": {**ALIASES["unmatched"], "nobody": "x"}}
        self.assertIn("nobody is not an issuer of the registry", "\n".join(seed.validate(a, GOOD, REGISTRY)))

    def test_derived_file_must_follow_the_alias_table(self):
        a = {**ALIASES, "issuers": {**ALIASES["issuers"], "tidewater": ["TIDEWATER BANK LTD"]}}
        self.assertIn("does not match aliases.json", "\n".join(seed.validate(a, GOOD, REGISTRY)))

    def test_keys_the_server_refuses_and_repeats_fail(self):
        for bad in ("567678", "NW9000000001", "nwbank", "N", "NW-BNK"):
            text = "\n".join(seed.validate(ALIASES, headers(northwind=[bad], tidewater=[]), REGISTRY))
            self.assertIn("is no business sender key", text, bad)
        text = "\n".join(seed.validate(ALIASES, headers(northwind=["NWBANK"], tidewater=["NWBANK"]), REGISTRY))
        self.assertIn("NWBANK is given to northwind and tidewater", text)


    def test_a_header_held_for_another_company_is_never_seeded(self):
        a = {**ALIASES, "not_the_issuers": {"NWCARD": "a subsidiary's"}}
        self.assertIn("NWCARD is listed under not_the_issuers", "\n".join(seed.validate(a, GOOD, REGISTRY)))
        a = {**ALIASES, "not_the_issuers": {"NWLOAN": " "}}
        self.assertIn("not_the_issuers NWLOAN needs a reason", "\n".join(seed.validate(a, GOOD, REGISTRY)))


class RenderTest(unittest.TestCase):
    def test_rows_are_active_transactional_and_never_overwrite(self):
        sql = seed.render_sql(GOOD, REGISTRY)
        self.assertIn("INSERT INTO senders (id, issuer_id, display_name, kind, status)", sql)
        self.assertIn("SELECT v.id, v.issuer_id, v.display_name, 'transactional', 'active'", sql)
        self.assertIn("('NWBANK', 'northwind', 'Northwind (DLT header list)')", sql)
        self.assertIn("('TDWTRB', 'tidewater', 'Tidewater Bank (DLT header list)')", sql)
        self.assertIn("WHERE NOT EXISTS (SELECT 1 FROM senders s WHERE s.id = v.id)", sql)
        self.assertIn("ON CONFLICT (id) DO NOTHING", sql)
        self.assertNotIn("UPDATE", sql)
        self.assertNotIn("DELETE", sql)
        self.assertIn("apply the issuer registry", sql)
        self.assertIn("IN ('northwind', 'tidewater')) <> 2", sql)

    def test_rows_are_sorted_and_quoted(self):
        a = {"format": 1, "issuers": {"o-brien": ["O'BRIEN BANK"]}}
        h = {"format": 1, "issuers": {"o-brien": {"entities": ["O'BRIEN BANK"], "headers": ["OBRNBK", "OBRIEN"]}}}
        self.assertEqual(seed.validate(a, h, {"o-brien": REGISTRY["o-brien"]}), [])
        self.assertEqual([r[0] for r in seed.rows(h, REGISTRY)], ["OBRIEN", "OBRNBK"])
        self.assertIn("'O''Brien (DLT header list)'", seed.render_sql(h, REGISTRY))


class RealDataTest(unittest.TestCase):
    def test_seed_is_current(self):
        self.assertEqual(build.HEADER_SENDERS_SQL.read_text(encoding="utf-8"), build.header_senders_sql())

    def test_real_files_cover_the_registry(self):
        aliases, derived = seed.load()
        reg = {i["id"]: i for i in json.loads((SEEDS / "issuers" / "registry.json").read_text(encoding="utf-8"))["issuers"]}
        self.assertEqual(seed.validate(aliases, derived, reg), [])
        self.assertEqual(len(aliases["issuers"]) + len(aliases["unmatched"]), len(reg))
        data = seed.rows(derived, reg)
        self.assertEqual(len({r[0] for r in data}), len(data))
        self.assertGreater(len(data), 400)

    def test_no_entity_name_reaches_the_sql(self):
        # The SQL carries the issuer's own short name, never a name from the list.
        aliases, _ = seed.load()
        sql = build.HEADER_SENDERS_SQL.read_text(encoding="utf-8")
        for names in aliases["issuers"].values():
            for name in names:
                self.assertNotIn(f"'{name} (", sql)


if __name__ == "__main__":
    unittest.main()
