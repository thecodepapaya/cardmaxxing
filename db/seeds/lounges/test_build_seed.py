"""Tests for build_seed.py. Run: python3 -m unittest test_build_seed (from this directory)."""

from __future__ import annotations

import csv
import io
import json
import re
import shutil
import tempfile
import unittest
from pathlib import Path

import build_seed as bs

HERE = Path(__file__).resolve().parent
HEADER = ",".join(bs.COLUMNS)


def make_dataset(tmp: Path, lists: dict[str, str], programmes: list[str] | None = None) -> Path:
    """Write a minimal sources.json plus the given CSV bodies into tmp."""
    programmes = programmes or ["prog-a", "prog-b"]
    (tmp / "lists").mkdir()
    doc = {
        "programmes": [{"id": p, "name": f"Programme {p}", "operator": "visa", "website": None}
                       for p in programmes],
        "lists": [],
    }
    for i, (name, body) in enumerate(lists.items()):
        (tmp / "lists" / name).write_text(HEADER + "\n" + body, encoding="utf-8")
        doc["lists"].append({
            "file": f"lists/{name}",
            "programme_id": programmes[i % len(programmes)],
            "title": f"Synthetic list {name}",
            "url": f"https://example.com/{name}",
            "source_type": "network_page",
            "format": "pdf",
            "retrieved_on": "2026-12-23",
            "document_sha256": "0" * 64,
            "effective_from": None,
            "verification": "primary",
        })
    (tmp / "sources.json").write_text(json.dumps(doc), encoding="utf-8")
    return tmp


class NormaliseTest(unittest.TestCase):
    def test_spec_rules(self):
        self.assertEqual(bs.normalise_lounge_name("BlackBerry Restaurant & Bar"),
                         "blackberry restaurant and bar")
        self.assertEqual(bs.normalise_lounge_name("O\u2019Vetra Domestic Lounge"), "o vetra domestic lounge")
        self.assertEqual(bs.normalise_lounge_name("  Travel Club Lounge -T1 Lounge A "),
                         "travel club lounge t1 lounge a")
        self.assertEqual(bs.normalise_lounge_name("Caf\u00e9 Lounge"), "cafe lounge")

    def test_lounge_id(self):
        self.assertEqual(bs.lounge_id("BLR", "T1", "080 domestic lounge"), "blr-t1-080-domestic-lounge")
        self.assertEqual(bs.lounge_id("PNQ", None, "elysian lounge"), "pnq-x-elysian-lounge")
        long_id = bs.lounge_id("DEL", "T3", " ".join(["word"] * 40))
        self.assertLessEqual(len(long_id), 80)
        self.assertRegex(long_id, bs.ID_RE)


class MergeTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())

    def tearDown(self):
        shutil.rmtree(self.tmp)

    def test_same_lounge_across_lists_merges(self):
        make_dataset(self.tmp, {
            "a.csv": "1,Sample Lounge,T1 dom,airport,AAA,Alpha Airport,Alpha,T1,domestic,,\n",
            "b.csv": "x,SAMPLE  lounge,Alpha | Domestic T1,airport,AAA,Alpha,Alpha,T1,domestic,,\n",
        })
        ds = bs.build(self.tmp)
        self.assertEqual(len(ds.lounges), 1)
        lounge = ds.lounges[0]
        self.assertEqual(lounge.programme_ids, ["prog-a", "prog-b"])
        self.assertEqual(lounge.location_name, "Alpha Airport")  # first list wins
        methods = sorted(bs.alias_match_method(lounge, l) for l in lounge.listings)
        self.assertEqual(methods, ["exact", "normalised"])

    def test_domestic_and_international_same_name_kept_apart(self):
        make_dataset(self.tmp, {
            "a.csv": ("1,Sample Lounge,T1 | Domestic | A1,airport,AAA,Alpha,Alpha,T1,domestic,,\n"
                      "2,Sample Lounge,T1 | International | A2,airport,AAA,Alpha,Alpha,T1,international,,\n"),
            "b.csv": "1,Sample Lounge,Intl T1,airport,AAA,Alpha,Alpha,T1,international,,\n",
        })
        ds = bs.build(self.tmp)
        ids = [x.id for x in ds.lounges]
        self.assertEqual(ids, ["aaa-t1-sample-lounge", "aaa-t1-sample-lounge-international"])
        intl = ds.lounges[1]
        self.assertEqual(intl.name, "Sample Lounge (International)")
        self.assertEqual(intl.programme_ids, ["prog-a", "prog-b"])
        self.assertTrue(all(bs.alias_match_method(intl, l) == "manual" for l in intl.listings))

    def test_two_rows_of_one_list_on_one_lounge_is_an_error(self):
        make_dataset(self.tmp, {
            "a.csv": ("1,Sample Lounge,T1 | Domestic | A1,airport,AAA,Alpha,Alpha,T1,domestic,,\n"
                      "2,Sample Lounge,T1 | Domestic | A2,airport,AAA,Alpha,Alpha,T1,domestic,,\n"),
        })
        with self.assertRaisesRegex(bs.SeedError, "canonical_name"):
            bs.build(self.tmp)

    def test_canonical_name_resolves_collision(self):
        make_dataset(self.tmp, {
            "a.csv": ("1,Sample Lounge,T1 | Domestic | A1,airport,AAA,Alpha,Alpha,T1,domestic,Sample Lounge (Gate 1),\n"
                      "2,Sample Lounge,T1 | Domestic | A2,airport,AAA,Alpha,Alpha,T1,domestic,Sample Lounge (Gate 9),\n"),
        })
        ds = bs.build(self.tmp)
        self.assertEqual([x.normalised_name for x in ds.lounges],
                         ["sample lounge gate 1", "sample lounge gate 9"])

    def test_zone_rules(self):
        make_dataset(self.tmp, {"a.csv": "1,Rail Lounge,PF 1,railway,ABC,Station,City,PF1,domestic,,\n"})
        with self.assertRaisesRegex(bs.SeedError, "railway listing must have no zone"):
            bs.build(self.tmp)
        shutil.rmtree(self.tmp)
        self.tmp.mkdir()
        make_dataset(self.tmp, {"a.csv": "1,Air Lounge,T1,airport,ABC,Airport,City,T1,,,\n"})
        with self.assertRaisesRegex(bs.SeedError, "needs zone"):
            bs.build(self.tmp)

    def test_bad_terminal_and_code_rejected(self):
        make_dataset(self.tmp, {"a.csv": "1,Air Lounge,T1,airport,ABC,Airport,City,Terminal 1,domestic,,\n"})
        with self.assertRaisesRegex(bs.SeedError, "terminal"):
            bs.build(self.tmp)
        shutil.rmtree(self.tmp)
        self.tmp.mkdir()
        make_dataset(self.tmp, {"a.csv": "1,Air Lounge,T1,airport,abc,Airport,City,T1,domestic,,\n"})
        with self.assertRaisesRegex(bs.SeedError, "location_code"):
            bs.build(self.tmp)

    def test_sql_quotes_and_is_deterministic(self):
        make_dataset(self.tmp, {
            "a.csv": "1,Pilot's Lounge,T1,airport,AAA,Alpha,Alpha,T1,domestic,,\n",
        })
        ds = bs.build(self.tmp)
        sql = bs.render_sql(ds)
        self.assertIn("'Pilot''s Lounge'", sql)
        self.assertEqual(sql, bs.render_sql(bs.build(self.tmp)))
        self.assertNotRegex(sql, r"(?im)^\s*(BEGIN|COMMIT)\b")


class RealDataTest(unittest.TestCase):
    """Invariants of the committed seed data."""

    @classmethod
    def setUpClass(cls):
        cls.ds = bs.build(HERE)

    def test_outputs_are_up_to_date(self):
        self.assertEqual((HERE / "lounges_seed.sql").read_text(encoding="utf-8"), bs.render_sql(self.ds))
        self.assertEqual((HERE / "merged-lounges.csv").read_text(encoding="utf-8"), bs.render_csv(self.ds))

    def test_every_list_has_provenance(self):
        for m in self.ds.lists:
            self.assertEqual(m["retrieved_on"], "2026-12-23", m["file"])
            self.assertRegex(m["url"], r"^https://")
            self.assertIn(m["verification"], {"primary", "unverified"})

    def test_lounge_invariants(self):
        ids = set()
        for x in self.ds.lounges:
            self.assertNotIn(x.id, ids)
            ids.add(x.id)
            self.assertRegex(x.id, bs.ID_RE)
            self.assertRegex(x.normalised_name, bs.NORMALISED_RE)
            self.assertEqual(x.normalised_name, bs.normalise_lounge_name(x.name))
            self.assertEqual(x.zone is None, x.kind == "railway")
            self.assertTrue(x.programme_ids)

    def test_expected_counts_and_known_merges(self):
        by_id = {x.id: x for x in self.ds.lounges}
        visa = [x for x in self.ds.lounges if "visa-india-domestic-lounges" in x.programme_ids]
        self.assertEqual(len(visa), 83)  # rows 1-83 of the main Visa table, one lounge each
        self.assertEqual(by_id["hyd-t1-encalm-lounge"].programme_ids,
                         ["sbi-card-domestic-lounges", "visa-india-domestic-lounges",
                          "visa-india-domestic-lounges-scb"])
        self.assertEqual(by_id["hyd-t1-encalm-lounge-international"].zone, "international")
        self.assertEqual(by_id["ndls-pf16-irctc-executive-lounge"].programme_ids,
                         ["bobcard-irctc-railway-lounges", "sbi-card-irctc-railway-lounges"])
        self.assertEqual(by_id["vtz-t1-encalm"].location_code, "VTZ")

    def test_no_personal_data_shapes(self):
        text = "\n".join(p.read_text(encoding="utf-8") for p in (HERE / "lists").glob("*.csv"))
        self.assertIsNone(re.search(r"[\w.+-]+@[\w-]+\.[\w.]+", text))  # no e-mail addresses
        self.assertIsNone(re.search(r"\b\d{10,}\b", text))  # no phone or card numbers

    def test_csv_files_parse_with_header(self):
        for path in sorted((HERE / "lists").glob("*.csv")):
            rows = list(csv.reader(io.StringIO(path.read_text(encoding="utf-8"))))
            self.assertEqual(rows[0], bs.COLUMNS, path.name)
            self.assertTrue(all(len(r) == len(bs.COLUMNS) for r in rows), path.name)


if __name__ == "__main__":
    unittest.main()
