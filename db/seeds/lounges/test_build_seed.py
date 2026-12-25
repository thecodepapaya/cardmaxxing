"""Tests for build_seed.py. Run from this directory:

    python3 -m unittest test_build_seed
    uv run --project ../../../scraper --frozen python -m unittest test_build_seed

The second form also runs ScraperCompatibilityTest, which feeds every seeded listing
through the scraper's own lounge matcher (scraper.lounges); plain python3 skips it."""

from __future__ import annotations

import csv
import io
import json
import re
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

import build_seed as bs

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent.parent
sys.path.insert(0, str(REPO / "scraper"))
try:  # the scraper package needs its own virtualenv (psycopg); see the module docstring
    from scraper.lounges.merge import Alias as SAlias
    from scraper.lounges.merge import Listing as SListing
    from scraper.lounges.merge import Lounge as SLounge
    from scraper.lounges.merge import LoungeIndex
    from scraper.lounges.normalise import normalise_lounge_name as s_normalise_name
    from scraper.lounges.normalise import normalise_terminal as s_normalise_terminal
    HAVE_SCRAPER = True
except ImportError:
    HAVE_SCRAPER = False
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
        self.assertEqual(len(long_id), 80)
        self.assertRegex(long_id, bs.ID_RE)


class MergeTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())

    def tearDown(self):
        shutil.rmtree(self.tmp)

    def test_same_lounge_across_lists_merges(self):
        make_dataset(self.tmp, {
            "a.csv": "1,Sample Lounge,T1 dom,airport,AAA,Alpha Airport,Alpha,T1,domestic,,,\n",
            "b.csv": "x,SAMPLE  lounge,Alpha | Domestic T1,airport,AAA,Alpha,Alpha,T1,domestic,,,\n",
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
            "a.csv": ("1,Sample Lounge,T1 | Domestic | A1,airport,AAA,Alpha,Alpha,T1,domestic,,,\n"
                      "2,Sample Lounge,T1 | International | A2,airport,AAA,Alpha,Alpha,T1,international,,,\n"),
            "b.csv": "1,Sample Lounge,Intl T1,airport,AAA,Alpha,Alpha,T1,international,,,\n",
        })
        ds = bs.build(self.tmp)
        ids = [x.id for x in ds.lounges]
        self.assertEqual(ids, ["aaa-t1-sample-lounge", "aaa-t1-sample-lounge-international"])
        intl = ds.lounges[1]
        self.assertEqual(intl.name, "Sample Lounge (International)")
        self.assertEqual(intl.programme_ids, ["prog-a", "prog-b"])
        self.assertTrue(all(bs.alias_match_method(intl, l) == "manual" for l in intl.listings))
        # One programme lists both under one raw terminal: neither keeps the bare key.
        a_rows = sorted((l.ref, l.alias_terminal) for x in ds.lounges for l in x.listings
                        if l.list_file == "lists/a.csv")
        self.assertEqual(a_rows, [("1", "T1 | Domestic | A1"), ("2", "T1 | International | A2")])

    def test_colliding_alias_keys_are_qualified(self):
        make_dataset(self.tmp, {
            "a.csv": ("1,Sample Lounge,Terminal 1,airport,AAA,Alpha,Alpha,T1,domestic,,,\n"
                      "2,Sample Lounge,Terminal 1,airport,AAA,Alpha,Alpha,T1,international,,,\n"
                      "3,Cafe,Main Terminal,airport,AAA,Alpha,Alpha,,domestic,Cafe (Gate 1),,\n"
                      "4,Cafe,Main Terminal,airport,AAA,Alpha,Alpha,,domestic,Cafe (Gate 9),,\n"
                      "5,Other Lounge,Terminal 1,airport,AAA,Alpha,Alpha,T1,domestic,,,\n"),
        })
        ds = bs.build(self.tmp)
        got = {l.ref: l.alias_terminal for x in ds.lounges for l in x.listings}
        self.assertEqual(got, {
            "1": "Terminal 1 | domestic", "2": "Terminal 1 | international",
            "3": "Main Terminal | ref 3", "4": "Main Terminal | ref 4",
            "5": "Terminal 1",  # unique key: the source's own terminal text
        })
        sql = bs.render_sql(ds)
        self.assertIn("'Terminal 1 | international'", sql)
        self.assertNotIn("| AAA", sql)

    def test_inferred_column_is_validated(self):
        make_dataset(self.tmp, {"a.csv": "1,Air Lounge,T1,airport,ABC,Airport,City,T1,domestic,,zone,why\n"})
        ds = bs.build(self.tmp)
        self.assertEqual(ds.lounges[0].listings[0].inferred, ("zone",))
        self.assertIn("prog-a 1: zone", bs.render_csv(ds))
        for bad, msg in (("colour,why", "inferred must be"), ("zone,", "needs a note")):
            shutil.rmtree(self.tmp)
            self.tmp.mkdir()
            make_dataset(self.tmp, {"a.csv": f"1,Air Lounge,T1,airport,ABC,Airport,City,T1,domestic,,{bad}\n"})
            with self.assertRaisesRegex(bs.SeedError, msg):
                bs.build(self.tmp)

    def test_catalog_owned_lists_need_the_catalog_seed(self):
        make_dataset(self.tmp, {
            "a.csv": "1,Sample Lounge,T1,airport,AAA,Alpha,Alpha,T1,domestic,,,\n",
            "b.csv": "1,Sample Lounge,T1,airport,AAA,Alpha,Alpha,T1,domestic,,,\n",
        })
        doc = json.loads((self.tmp / "sources.json").read_text())
        doc["external_programmes"] = [{"id": "catalog-prog"}]
        doc["lists"][1]["programme_id"] = "catalog-prog"
        doc["lists"][1]["source_owner"] = "catalog"
        (self.tmp / "sources.json").write_text(json.dumps(doc))
        ds = bs.build(self.tmp)
        sql = bs.render_sql(ds)
        self.assertIn("RAISE EXCEPTION 'lounge seed: apply db/seeds/catalog first", sql)
        self.assertIn("WHERE id IN ('catalog-prog')) <> 1", sql)
        sources_block = sql.split("INSERT INTO sources", 1)[1].split(";", 1)[0]
        self.assertIn("https://example.com/a.csv", sources_block)
        self.assertNotIn("https://example.com/b.csv", sources_block)
        self.assertEqual(ds.lounges[0].programme_ids, ["catalog-prog", "prog-a"])

    def test_two_rows_of_one_list_on_one_lounge_is_an_error(self):
        make_dataset(self.tmp, {
            "a.csv": ("1,Sample Lounge,T1 | Domestic | A1,airport,AAA,Alpha,Alpha,T1,domestic,,,\n"
                      "2,Sample Lounge,T1 | Domestic | A2,airport,AAA,Alpha,Alpha,T1,domestic,,,\n"),
        })
        with self.assertRaisesRegex(bs.SeedError, "canonical_name"):
            bs.build(self.tmp)

    def test_canonical_name_resolves_collision(self):
        make_dataset(self.tmp, {
            "a.csv": ("1,Sample Lounge,T1 | Domestic | A1,airport,AAA,Alpha,Alpha,T1,domestic,Sample Lounge (Gate 1),,\n"
                      "2,Sample Lounge,T1 | Domestic | A2,airport,AAA,Alpha,Alpha,T1,domestic,Sample Lounge (Gate 9),,\n"),
        })
        ds = bs.build(self.tmp)
        self.assertEqual([x.normalised_name for x in ds.lounges],
                         ["sample lounge gate 1", "sample lounge gate 9"])

    def test_zone_rules(self):
        make_dataset(self.tmp, {"a.csv": "1,Rail Lounge,PF 1,railway,ABC,Station,City,PF1,domestic,,,\n"})
        with self.assertRaisesRegex(bs.SeedError, "railway listing must have no zone"):
            bs.build(self.tmp)
        shutil.rmtree(self.tmp)
        self.tmp.mkdir()
        make_dataset(self.tmp, {"a.csv": "1,Air Lounge,T1,airport,ABC,Airport,City,T1,,,,\n"})
        with self.assertRaisesRegex(bs.SeedError, "needs zone"):
            bs.build(self.tmp)

    def test_bad_terminal_and_code_rejected(self):
        make_dataset(self.tmp, {"a.csv": "1,Air Lounge,T1,airport,ABC,Airport,City,Terminal 1,domestic,,,\n"})
        with self.assertRaisesRegex(bs.SeedError, "terminal"):
            bs.build(self.tmp)
        shutil.rmtree(self.tmp)
        self.tmp.mkdir()
        make_dataset(self.tmp, {"a.csv": "1,Air Lounge,T1,airport,abc,Airport,City,T1,domestic,,,\n"})
        with self.assertRaisesRegex(bs.SeedError, "location_code"):
            bs.build(self.tmp)

    def test_sql_quotes_and_is_deterministic(self):
        make_dataset(self.tmp, {
            "a.csv": "1,Pilot's Lounge,T1,airport,AAA,Alpha,Alpha,T1,domestic,,,\n",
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
        self.assertEqual(bs.SQL_OUT.read_text(encoding="utf-8"), bs.render_sql(self.ds))
        self.assertEqual((HERE / "merged-lounges.csv").read_text(encoding="utf-8"), bs.render_csv(self.ds))
        self.assertEqual(bs.DOCS_SQL_OUT.read_text(encoding="utf-8"), bs.render_documents_sql(self.ds))
        self.assertEqual(bs.MOVED_SQL_OUT.read_text(encoding="utf-8"), bs.render_moved_sql(self.ds))
        self.assertEqual(bs.ADDED_SQL_OUT.read_text(encoding="utf-8"), bs.render_added_sql(self.ds))

    def test_a_moved_document_keeps_its_row(self):
        moves = bs.moved_urls(self.ds.lists)
        self.assertEqual([(o.split("/")[2], n.split("/")[2]) for o, n in moves],
                         [("info.dreamfolks.in", "info.dreamfolks.com")])
        old, new = moves[0]
        self.assertEqual(old.split("/", 3)[3], new.split("/", 3)[3], "only the host changes")
        moved = bs.render_moved_sql(self.ds)
        seed = bs.render_sql(self.ds)
        statement = bs.render_moves(moves)
        # The same statement in the new file (for a database that applied 0200 already) and
        # at the start of 0200 (for load.sh, which applies every file again).
        self.assertIn(statement, moved)
        self.assertLess(seed.index(statement), seed.index("INSERT INTO"))
        # It changes the URL only, of the old row only, and never onto an existing row.
        self.assertEqual(statement.count("UPDATE sources\n   SET url = "), 1)
        self.assertNotRegex(statement, r"(?i)\b(insert|delete|active|tier|source_type)\b")
        self.assertIn(f" WHERE url = '{old}'\n   AND NOT EXISTS (SELECT 1 FROM sources n WHERE n.url = '{new}');",
                      statement)
        self.assertNotRegex(moved, r"(?im)^\s*(BEGIN|COMMIT)\b")
        # No other statement names the old URL: nothing would create the old row again.
        for sql in (seed.replace(statement, ""), bs.render_documents_sql(self.ds)):
            self.assertNotIn(old, sql)

    def test_former_urls_are_validated(self):
        def lists(**over):
            doc = json.loads((HERE / "sources.json").read_text(encoding="utf-8"))
            owned = next(m for m in doc["lists"] if m.get("source_owner", "lounges") == "lounges")
            owned.pop("former_urls", None)
            return doc, owned
        for label, change in [
            ("not a list", lambda d, m: m.update(former_urls="https://old.example/")),
            ("not http", lambda d, m: m.update(former_urls=["ftp://old.example/"])),
            ("a current url", lambda d, m: m.update(former_urls=[d["lists"][-1]["url"]])),
            ("catalog owned", lambda d, m: next(x for x in d["lists"] if x.get("source_owner") == "catalog")
             .update(former_urls=["https://old.example/"])),
        ]:
            doc, owned = lists()
            change(doc, owned)
            with tempfile.TemporaryDirectory() as tmp, self.subTest(label):
                (Path(tmp) / "sources.json").write_text(json.dumps(doc), encoding="utf-8")
                with self.assertRaises(bs.SeedError):
                    bs.load_sources(Path(tmp))

    def test_every_list_document_is_recorded_once(self):
        first = bs.render_documents_sql(self.ds)
        added = bs.render_added_sql(self.ds).split("-- The document behind each list", 1)[1]
        for url in {m["url"] for m in self.ds.lists}:
            self.assertEqual((first + added).count(f"('{url}', "), 1, url)
        for sql in (first, added):
            self.assertIn("WHERE NOT EXISTS (SELECT 1 FROM seed_documents d WHERE d.source_id = s.id)", sql)
            self.assertNotRegex(sql, r"(?im)^\s*(BEGIN|COMMIT)\b")

    def test_every_list_has_provenance(self):
        for m in self.ds.lists:
            day = "2026-12-25" if bs.is_added(m) and "split_from" not in m else "2026-12-23"
            self.assertEqual(m["retrieved_on"], day, m["file"])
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
        # rows 1-83 of the main Visa table less the three arrival lounges with no stated zone
        self.assertEqual(len(visa), 80)
        for gone in ("blr-t2-080-arrival", "bom-t2-aviserv-east-lounge", "bom-t2-aviserv-west-lounge"):
            self.assertNotIn(gone, by_id)
        first = {x.id: x for x in self.ds.part(added=False).lounges}
        self.assertEqual(first["hyd-t1-encalm-lounge"].programme_ids,
                         ["axis-domestic-airport", "hdfc-debit-airport", "icici-domestic-airport",
                          "sbi-card-domestic-lounges", "visa-india-domestic-lounges",
                          "visa-india-domestic-lounges-scb"])
        self.assertEqual(by_id["bom-t1b-adani-lounge"].terminal, "T1B")  # not folded into T1
        self.assertEqual(by_id["sdah-pf8-irctc-executive-lounge"].programme_ids,
                         ["au-railway", "icici-railway", "rbl-irctc-executive-lounges"])
        self.assertEqual(by_id["hyd-t1-encalm-lounge-international"].zone, "international")
        self.assertEqual(by_id["ndls-pf16-irctc-executive-lounge"].programme_ids,
                         ["bobcard-irctc-railway-lounges", "sbi-card-irctc-railway-lounges"])
        self.assertEqual(by_id["vtz-t1-encalm"].location_code, "VTZ")

    def test_catalog_programmes_have_lounges(self):
        counts = {p: 0 for p in self.ds.external_programmes}
        for x in self.ds.lounges:
            for p in x.programme_ids:
                if p in counts:
                    counts[p] += 1
        self.assertEqual(counts, {"icici-domestic-airport": 86, "icici-railway": 25,
                                  "axis-domestic-airport": 12, "au-railway": 6,
                                  "hdfc-debit-airport": 11})

    def test_added_lists_have_their_rooms(self):
        counts: dict[str, int] = {}
        for x in self.ds.part(added=True).lounges:
            for p in x.programme_ids:
                counts[p] = counts.get(p, 0) + 1
        self.assertEqual(counts, {
            "axis-domestic-airport-set-b": 21, "sbi-card-domestic-lounges-set-b": 29,
            "mastercard-india-lounges": 63, "mastercard-india-lounges-25": 25, "axis-mastercard-lounges": 70,
            "amex-platinum-travel-lounges": 16, "amex-platinum-reserve-lounges": 23,
            "hdfc-tata-neu-infinity-lounges": 21, "hdfc-tata-neu-plus-lounges": 15,
            "hdfc-phonepe-ultimo-lounges": 13, "hdfc-rupay-debit-lounges": 11,
            "indusind-lounges-indulge-pioneer": 63, "indusind-lounges-pinnacle-cashin": 32,
            "indusind-lounges-amex": 41})

    def test_the_first_seed_holds_only_the_first_lists(self):
        first, added = self.ds.part(added=False), self.ds.part(added=True)
        self.assertEqual((len(first.lounges), sum(len(x.listings) for x in first.lounges)), (135, 314))
        self.assertFalse({p["id"] for p in added.programmes} & {p["id"] for p in first.programmes})
        for text in (bs.render_sql(self.ds), bs.render_documents_sql(self.ds)):
            for p in added.programmes:
                self.assertNotIn(f"'{p['id']}'", text)
        # The rooms no earlier list names, and no other, are inserted by the new file.
        rooms = bs.render_added_sql(self.ds).split("-- Merged lounges", 1)[1].split("ON CONFLICT", 1)[0]
        self.assertEqual(re.findall(r"^    \('([^']+)'", rooms, re.M), [
            "bbi-t1-bird-lounge", "bdq-x-premium-lounge", "ded-t1-bird-lounge",
            "dxn-t1-travel-club-lounge-vip", "gau-t1-adani-silver-lounge", "ixc-x-plaza-premium-lounge",
            "ixc-x-plaza-premium-lounge-international", "jai-t1-adani-lounge"])

    def test_axis_set_b_takes_its_own_rooms(self):
        by_id = {x.id: x for x in self.ds.lounges}
        set_a = {i for i, x in by_id.items() if "axis-domestic-airport" in x.programme_ids}
        set_b = {i for i, x in by_id.items() if "axis-domestic-airport-set-b" in x.programme_ids}
        self.assertLess(set_a, set_b)  # the document: every lounge of Set A is in Set B
        self.assertEqual(bs.split_rooms(self.ds),
                         [("axis-domestic-airport", "axis-domestic-airport-set-b", sorted(set_b - set_a))])
        sql = bs.render_added_sql(self.ds)
        for table in ("programme_lounges p", "lounge_aliases a"):
            self.assertIn(f"UPDATE {table}\n   SET programme_id = 'axis-domestic-airport-set-b'\n", sql)
        self.assertLess(sql.index("UPDATE programme_lounges"), sql.index("INSERT INTO programme_lounges"))
        self.assertNotIn("owner_decision", sql)
        self.assertNotRegex(sql, r"(?i)\bdelete\b")

    def test_a_room_loaded_twice_becomes_one(self):
        rooms = {x.id: x for x in self.ds.lounges}
        sql = bs.render_added_sql(self.ds)
        for old, kept in bs.SAME_ROOMS.items():
            self.assertNotIn(old, rooms)
            self.assertIn(kept, rooms)
            self.assertNotIn(old, bs.render_sql(self.ds))
            for table in ("programme_lounges p", "lounge_aliases"):
                self.assertIn(f"UPDATE {table}\n   SET lounge_id = '{kept}'", sql)
            self.assertIn(f"UPDATE lounges SET status = 'closed' WHERE id = '{old}'", sql)
        # HDFC prints "080 Domestic Lounge East (erstwhile BLR Lounge)"; code BLR104 is both names.
        names = {l.raw_name for l in rooms["blr-t1-080-domestic-lounge-east"].listings}
        self.assertLessEqual({"BLR Domestic Lounge", "BLR Domestic", "080 Domestic Lounge - East",
                              "080 Domestic Lounge East (erstwhile BLR Lounge)"}, names)

    def test_a_copied_list_is_not_the_networks_own_document(self):
        """Tier 1 publishes a listing without the owner. A bank's undated copy of Mastercard's
        list must wait for one, like Visa's own list does."""
        for m in self.ds.lists:
            if m["programme_id"].startswith("mastercard-india-lounges"):
                self.assertEqual(m["source_type"], "network_page", m["url"])

    def test_added_lists_are_validated(self):
        def bad(change):
            doc = json.loads((HERE / "sources.json").read_text(encoding="utf-8"))
            change(doc)
            with tempfile.TemporaryDirectory() as tmp:
                (Path(tmp) / "sources.json").write_text(json.dumps(doc), encoding="utf-8")
                with self.assertRaises(bs.SeedError) as cm:
                    bs.load_sources(Path(tmp))
            return str(cm.exception)
        self.assertIn("go last", bad(lambda d: d["lists"].reverse()))
        self.assertIn("only added by", bad(lambda d: d["lists"][-1].pop("seed")
                                          and d["lists"].insert(0, d["lists"].pop())))
        self.assertIn("seed must be", bad(lambda d: d["lists"][-1].update(seed="0400")))
        self.assertIn("split_from", bad(lambda d: d["lists"][-1].update(split_from="no-such-list")))
        self.assertIn("bad issuer", bad(lambda d: d["programmes"][0].update(issuer="Not An Id")))
        self.assertIn("empty label", bad(lambda d: d["programmes"][0].update(label=" ")))

    def test_external_programmes_exist_in_catalog_seed(self):
        catalog = REPO / "db" / "seeds" / "0130_catalog_lounge_programmes.sql"
        text = catalog.read_text(encoding="utf-8")
        for pid in self.ds.external_programmes:
            self.assertIn(f"('{pid}',", text)
        sources = (REPO / "db" / "seeds" / "0140_catalog_sources.sql").read_text(encoding="utf-8")
        for url in self.ds.catalog_urls:
            self.assertIn(f"('{url}',", sources)

    def test_raw_terminal_is_source_text_only(self):
        for x in self.ds.lounges:
            for l in x.listings:
                self.assertNotIn(l.ref, l.raw_terminal.split(" | "), l.where())

    def test_no_personal_data_shapes(self):
        text = "\n".join(p.read_text(encoding="utf-8") for p in (HERE / "lists").glob("*.csv"))
        self.assertIsNone(re.search(r"[\w.+-]+@[\w-]+\.[\w.]+", text))  # no e-mail addresses
        self.assertIsNone(re.search(r"\b\d{10,}\b", text))  # no phone or card numbers

    def test_csv_files_parse_with_header(self):
        for path in sorted((HERE / "lists").glob("*.csv")):
            rows = list(csv.reader(io.StringIO(path.read_text(encoding="utf-8"))))
            self.assertEqual(rows[0], bs.COLUMNS, path.name)
            self.assertTrue(all(len(r) == len(bs.COLUMNS) for r in rows), path.name)


@unittest.skipUnless(HAVE_SCRAPER, "scraper package not importable; run under the scraper's venv")
class ScraperCompatibilityTest(unittest.TestCase):
    """Load the seed the way the lounges stage does (stage._load_index) and plan every
    seeded listing as an extracted lounge_listing fact with the terminal in the form the
    extract prompt asks for ("T1", "PF1"). Each must match its own seeded lounge, except
    where the seed itself records two outlets the source names identically (review is
    then the right answer) and the known normaliser gap below."""

    # scraper.lounges.normalise.normalise_lounge_name drops non-ASCII characters
    # (O’Vetra -> ovetra), the spec and this seed turn them into a space (o vetra).
    # Reported to the scraper owner; these listings go to review until that is fixed.
    def normaliser_gap(self, name: str) -> bool:
        return s_normalise_name(name) != bs.normalise_lounge_name(name)

    @classmethod
    def setUpClass(cls):
        cls.ds = bs.build(HERE)
        cls.index = LoungeIndex()
        for x in cls.ds.lounges:
            lounge = SLounge(x.id, x.kind, x.location_code, x.terminal, x.zone, x.city, x.name,
                             x.normalised_name, programme_ids=set(x.programme_ids))
            for l in x.listings:
                lounge.aliases.append(SAlias(l.raw_name, l.programme_id, l.location_code,
                                             l.alias_terminal or None,
                                             bs.normalise_lounge_name(l.raw_name),
                                             bs.alias_match_method(x, l)))
            cls.index.add_lounge(lounge)

    def shared_identity(self, x, l) -> bool:
        """Another seeded lounge in the same place carries this listing's name too."""
        norm = bs.normalise_lounge_name(l.raw_name)
        for y in self.ds.lounges:
            if y is x or (y.kind, y.location_code, y.terminal, y.zone) != (
                    x.kind, x.location_code, x.terminal, x.zone):
                continue
            if norm == y.normalised_name or any(
                    bs.normalise_lounge_name(m.raw_name) == norm for m in y.listings):
                return True
        return False

    def plan(self, l, terminal):
        return self.index.plan(SListing(
            programme_id=l.programme_id, name=l.raw_name, location_code=l.location_code,
            kind=l.kind, terminal=terminal, zone=l.zone, city=l.city))

    def test_every_listing_matches_its_lounge(self):
        failures, reviewed = [], 0
        for x in self.ds.lounges:
            for l in x.listings:
                d = self.plan(l, x.terminal).decision
                if self.shared_identity(x, l) or self.normaliser_gap(l.raw_name):
                    self.assertNotEqual((d.outcome, d.lounge_id == x.id), ("match", False),
                                        f"{l.where()} silently matched another lounge")
                    reviewed += 1
                    continue
                if d.outcome != "match" or d.lounge_id != x.id:
                    failures.append(f"{l.where()}: {d.outcome} {d.lounge_id} ({d.reason}), want {x.id}")
        self.assertEqual(failures, [])
        # Mostly rows a bank prints twice for two rooms (Travel Club ×2 at Chennai T1).
        self.assertLess(reviewed, 90)

    def test_international_twins_match_without_identity_clash(self):
        # The '(International)' lounges: an international listing under its raw name finds
        # the renamed lounge (by alias name and zone), never the domestic one.
        for lid in ("hyd-t1-encalm-lounge-international", "gox-t1-encalm-lounge-international",
                    "del-t3-encalm-lounge-international", "vtz-t1-encalm-international"):
            x = next(y for y in self.ds.lounges if y.id == lid)
            for l in x.listings:
                d = self.plan(l, x.terminal).decision
                self.assertEqual((d.outcome, d.lounge_id), ("match", lid), l.where())

    def test_source_terminal_text_normalises_to_seed_terminal(self):
        # Where the scraper can read the source's terminal text itself, it reads it as the
        # seed does (T1B stays T1B). Rows whose terminal we chose say so in `inferred`.
        for x in self.ds.lounges:
            for l in x.listings:
                got = s_normalise_terminal(l.raw_terminal)
                if got is not None and "terminal" not in l.inferred:
                    self.assertEqual(got, x.terminal, l.where())


if __name__ == "__main__":
    unittest.main()
