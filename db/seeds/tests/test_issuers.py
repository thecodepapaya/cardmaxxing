"""Tests for the issuer registry: issuers/registry.py, check_rbi.py, check_urls.py and its
wiring in build.py (standard library only; no network, no database).

    python3 -m unittest discover -s db/seeds/tests

Every bank here is invented. The real registry is only checked as a whole (it validates,
and the generated files are current). Loading the files twice into Postgres is
db/seeds/verify.sh.
"""
from __future__ import annotations

import contextlib
import copy
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path

SEEDS = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(SEEDS))
sys.path.insert(0, str(SEEDS / "issuers"))

import build  # noqa: E402
import check_rbi  # noqa: E402
import check_urls  # noqa: E402
import registry as reg  # noqa: E402


def source(url: str, covers: str = "credit", verified: bool = True, **kw) -> dict:
    s = {"url": url, "covers": covers, "found_via": "home page link", "checked_on": "2026-12-25",
         "http_status": 200 if verified else 403, "result": "ok" if verified else "refused (403)",
         "verified": verified}
    s.update(kw)
    return s


def issuer(iid: str, name: str, rbi_name: str | None, host: str, **kw) -> dict:
    i = {"id": iid, "name": name, "short_name": name[:24], "issuer_type": "private", "rbi_name": rbi_name,
         "website": f"https://{host}", "domains": [host],
         "index_sources": [source(f"https://{host}/cards")]}
    i.update(kw)
    return i


def table(*rows: tuple[str, int, int]) -> list[dict]:
    return [{"bank": b, "bank_group": "private", "credit_cards": c, "debit_cards": d} for b, c, d in rows]


def registry(*issuers: dict, skipped: list[dict] | None = None) -> dict:
    return {"format": 1, "issuers": list(issuers), "skipped": skipped or []}


NORTHWIND = issuer("northwind", "Northwind Bank", "NORTHWIND BANK LTD", "northwind.example")
TIDEWATER = issuer("tidewater", "Tidewater Bank", "TIDEWATER BANK", "www.tidewater.example")
TABLE = table(("NORTHWIND BANK LTD", 500, 9000), ("TIDEWATER BANK", 0, 40), ("MERIDIAN BANK", 0, 0))


class CheckRbiTest(unittest.TestCase):
    def test_covered_table_passes_and_a_bank_with_no_cards_needs_no_entry(self):
        self.assertEqual(reg.check_rbi(registry(NORTHWIND, TIDEWATER), TABLE), [])

    def test_a_bank_with_cards_missing_from_both_lists_fails(self):
        errors = reg.check_rbi(registry(NORTHWIND), TABLE)
        self.assertEqual(len(errors), 1)
        self.assertIn("TIDEWATER BANK", errors[0])
        self.assertIn("neither in the registry nor in its skipped list", errors[0])

    def test_a_skipped_bank_passes_only_with_a_reason(self):
        ok = registry(NORTHWIND, skipped=[{"rbi_name": "TIDEWATER BANK", "reason": "Forty cards, no listing page."}])
        self.assertEqual(reg.check_rbi(ok, TABLE), [])
        for reason in ("", "   ", None):
            bad = registry(NORTHWIND, skipped=[{"rbi_name": "TIDEWATER BANK", "reason": reason}])
            self.assertTrue(any("has no reason" in e for e in reg.check_rbi(bad, TABLE)), reason)

    def test_a_name_the_table_does_not_have_fails(self):
        renamed = issuer("northwind", "Northwind Bank", "NORTHWIND BANK LIMITED", "northwind.example")
        errors = reg.check_rbi(registry(renamed, TIDEWATER), TABLE)
        self.assertTrue(any("'NORTHWIND BANK LIMITED' is not a bank in the regulator's table" in e for e in errors))
        self.assertTrue(any("'NORTHWIND BANK LTD' has" in e for e in errors))  # and the real row is now uncovered

    def test_listed_and_skipped_or_claimed_twice_fails(self):
        both = registry(NORTHWIND, TIDEWATER, skipped=[{"rbi_name": "TIDEWATER BANK", "reason": "x"}])
        self.assertTrue(any("both in the registry (tidewater) and skipped" in e for e in reg.check_rbi(both, TABLE)))
        twin = issuer("northwind-2", "Northwind Cards", "NORTHWIND BANK LTD", "cards.northwind.example")
        self.assertTrue(any("both claim the table row" in e for e in reg.check_rbi(registry(NORTHWIND, TIDEWATER, twin), TABLE)))

    def test_an_issuer_outside_the_table_is_allowed(self):
        nbfc = issuer("lakeshore-card", "Lakeshore Card", None, "lakeshore.example", issuer_type="nbfc",
                      counted_under="NORTHWIND BANK LTD")
        self.assertEqual(reg.check_rbi(registry(NORTHWIND, TIDEWATER, nbfc), TABLE), [])
        nbfc["counted_under"] = "NO SUCH BANK"
        self.assertTrue(any("counted_under" in e for e in reg.check_rbi(registry(NORTHWIND, TIDEWATER, nbfc), TABLE)))

    def test_command_line(self):
        tmp = Path(tempfile.mkdtemp())
        csv_path = tmp / "t.csv"
        csv_path.write_text("# source: https://regulator.example/table, 2026-08\n"
                            "sr_no,bank_group,bank,credit_cards,debit_cards\n"
                            "1,private,NORTHWIND BANK LTD,500,9000.75\n2,private,TIDEWATER BANK,0,40\n")
        self.assertEqual(reg.load_rbi(csv_path)[0]["debit_cards"], 9000)  # a printed decimal is rounded down
        path = tmp / "r.json"
        for reg_doc, code in ((registry(NORTHWIND, TIDEWATER), 0), (registry(NORTHWIND), 1)):
            path.write_text(json.dumps(reg_doc))
            out, err = io.StringIO(), io.StringIO()
            with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
                self.assertEqual(check_rbi.main(["--registry", str(path), "--table", str(csv_path)]), code)
            self.assertIn("TIDEWATER BANK" if code else "2 with cards outstanding", err.getvalue() + out.getvalue())


class ValidateTest(unittest.TestCase):
    def errors(self, *issuers: dict, **kw) -> list[str]:
        return reg.validate(registry(*issuers), TABLE, **kw)

    def assertError(self, text: str, errors: list[str]):
        self.assertTrue(any(text in e for e in errors), f"{text!r} not in {errors}")

    def test_a_good_registry_has_no_errors(self):
        self.assertEqual(self.errors(NORTHWIND, TIDEWATER), [])

    def test_ids_and_names_of_issuers_an_earlier_seed_creates_are_permanent(self):
        existing = {"northwind": {"id": "northwind", "name": "Northwind Bank Limited", "short_name": "Northwind",
                                  "website": None}}
        self.assertError("name or short_name differs", self.errors(NORTHWIND, TIDEWATER, existing_issuers=existing))
        same = issuer("northwind", "Northwind Bank Limited", "NORTHWIND BANK LTD", "northwind.example",
                      short_name="Northwind")
        self.assertEqual(self.errors(same, TIDEWATER, existing_issuers=existing), [])
        existing["northwind"]["website"] = "https://old.northwind.example"
        self.assertError("website differs", self.errors(same, TIDEWATER, existing_issuers=existing))
        other_id = {"nw": {"id": "nw", "name": "northwind bank", "short_name": "NW"}}
        self.assertError("is the earlier seed's issuer nw under another id",
                         self.errors(NORTHWIND, TIDEWATER, existing_issuers=other_id))

    def test_an_index_source_must_be_on_the_issuers_domains(self):
        bad = copy.deepcopy(NORTHWIND)
        bad["index_sources"] = [source("https://aggregator.example/northwind-cards")]
        self.assertError("is not on one of the issuer's domains", self.errors(bad, TIDEWATER))
        bad["index_sources"] = [source("http://northwind.example/cards")]
        self.assertError("must be https", self.errors(bad, TIDEWATER))

    def test_one_to_three_index_sources_or_a_reason(self):
        none = copy.deepcopy(NORTHWIND)
        none["index_sources"] = []
        self.assertError("or a no_index_reason", self.errors(none, TIDEWATER))
        none["no_index_reason"] = "The site refuses automated requests."
        self.assertEqual(self.errors(none, TIDEWATER), [])
        many = copy.deepcopy(NORTHWIND)
        many["index_sources"] = [source(f"https://northwind.example/cards/{n}") for n in range(4)]
        self.assertError("more than 3 index sources", self.errors(many, TIDEWATER))

    def test_verified_means_it_answered_200(self):
        bad = copy.deepcopy(NORTHWIND)
        bad["index_sources"] = [source("https://northwind.example/cards", http_status=403)]
        self.assertError("verified needs http_status 200", self.errors(bad, TIDEWATER))
        bad["index_sources"] = [source("https://northwind.example/cards", verified="yes")]
        self.assertError("verified must be true or false", self.errors(bad, TIDEWATER))

    def test_a_refused_page_is_verified_only_with_what_confirms_it(self):
        bad = copy.deepcopy(NORTHWIND)
        refused = source("https://northwind.example/cards", http_status=403, result="refused (bot challenge)")
        bad["index_sources"] = [refused]
        self.assertError("confirmed_by must say", self.errors(bad, TIDEWATER))
        for result in ("refused (403)", "no answer", "redirect loop"):
            refused.update(result=result, confirmed_by="web search 2026-12-25, title: Cards")
            self.assertEqual(self.errors(bad, TIDEWATER), [], result)
        refused.update(confirmed_by="trust me")
        self.assertError("on which day", self.errors(bad, TIDEWATER))
        refused.update(confirmed_by="web search 2026-12-25, title: Cards")
        for result in ("no such host", "redirected off the issuer's domains (parked.example)", "refused (404)"):
            refused.update(result=result)
            self.assertError("or a refusal and confirmed_by", self.errors(bad, TIDEWATER))
        refused.update(http_status=404, result="refused (bot challenge)")
        self.assertError("or a refusal and confirmed_by", self.errors(bad, TIDEWATER))
        refused.update(http_status=404, result="http 404")  # an answer, and not the page
        self.assertError("or a refusal and confirmed_by", self.errors(bad, TIDEWATER))

    def test_former_urls(self):
        moved = copy.deepcopy(NORTHWIND)
        moved["index_sources"][0]["former_urls"] = ["https://northwind.example/old"]
        self.assertEqual(self.errors(moved, TIDEWATER), [])
        for bad in (["https://northwind.example/cards"], ["https://northwind.example/o"] * 2):
            moved["index_sources"][0]["former_urls"] = bad
            self.assertError("still in use or listed twice", self.errors(moved, TIDEWATER))
        moved["index_sources"][0]["former_urls"] = "https://northwind.example/old"
        self.assertError("must be a list", self.errors(moved, TIDEWATER))

    def test_a_url_is_used_once(self):
        twin = copy.deepcopy(TIDEWATER)
        twin["domains"] = twin["domains"] + ["northwind.example"]
        twin["index_sources"] = [source("https://northwind.example/cards")]
        self.assertError("is also an index source of northwind", self.errors(NORTHWIND, twin))
        self.assertError("already a source in an earlier seed file",
                         self.errors(NORTHWIND, TIDEWATER, seeded_urls={"https://northwind.example/cards"}))

    def test_fields(self):
        for change, text in (({"issuer_type": "bank"}, "issuer_type 'bank'"),
                             ({"short_name": "x" * 25}, "short_name must be 1 to 24"),
                             ({"website": "https://northwind.example/"}, "no trailing slash"),
                             ({"domains": ["Northwind.example"]}, "lower-case host names"),
                             ({"domains": ["other.example", "northwind.example"], "website": "https://w.example"},
                              "website's host is not in domains"),
                             ({"id": "North Wind"}, "id must match")):
            self.assertError(text, self.errors({**copy.deepcopy(NORTHWIND), **change}, TIDEWATER))
        self.assertError("listed twice", self.errors(NORTHWIND, NORTHWIND, TIDEWATER))
        not_an_issuer = issuer("programme", "Blue Kettle Card", None, "bluekettle.example", issuer_type=None)
        self.assertError("cannot have index sources", self.errors(NORTHWIND, TIDEWATER, not_an_issuer))


class SizeRankTest(unittest.TestCase):
    def test_deciles_of_cards_outstanding(self):
        rows = table(*[(f"BANK {n}", 0, 10 ** n) for n in range(1, 11)])
        issuers = [issuer(f"b{n}", f"Bank {n}", f"BANK {n}", f"b{n}.example") for n in range(1, 11)]
        ranks = reg.size_ranks(registry(*issuers), rows)
        self.assertEqual([ranks[f"b{n}"] for n in range(1, 11)], list(range(10)))

    def test_parent_row_credit_cards_and_unknown(self):
        rows = table(("NORTHWIND BANK LTD", 500, 9000), ("TIDEWATER BANK", 0, 40), ("MERIDIAN BANK", 0, 600),
                     ("LAKESHORE BANK", 0, 0))
        card_co = issuer("northwind-card", "Northwind Card", None, "card.northwind.example",
                         counted_under="NORTHWIND BANK LTD")
        unknown = issuer("zz", "Zed Programme", None, "zz.example")
        ranks = reg.size_ranks(registry(NORTHWIND, TIDEWATER, card_co, unknown), rows)
        # Banks with cards: 40, 600, 9500. The card company counts the parent's 500 credit cards.
        self.assertEqual(ranks, {"northwind": 6, "tidewater": 0, "northwind-card": 3, "zz": 0})
        self.assertTrue(all(0 <= r <= 9 for r in ranks.values()))


class RenderTest(unittest.TestCase):
    def setUp(self):
        blocked = copy.deepcopy(TIDEWATER)
        blocked["index_sources"] = [source("https://www.tidewater.example/debit", "debit", verified=False),
                                    source("https://www.tidewater.example/it's", "cards")]
        self.sql = reg.render_registry_sql(registry(NORTHWIND, blocked), TABLE)

    def test_issuers_and_index_sources(self):
        self.assertIn("('northwind', 'Northwind Bank', 'Northwind Bank', 'https://northwind.example', 'private', "
                      "'{northwind.example}', 5)", self.sql)
        self.assertIn("(1, 'https://northwind.example/cards', 'northwind', "
                      "'Northwind Bank credit card listing page (index source)', true)", self.sql)
        self.assertIn("(2, 'https://www.tidewater.example/debit', 'tidewater', "
                      "'[not fetched on 2026-12-25: refused (403)] Tidewater Bank debit card listing page "
                      "(index source)', false)", self.sql)
        self.assertIn("'https://www.tidewater.example/it''s'", self.sql)  # quotes are doubled
        self.assertIn("SELECT v.url, 2, 'issuer_page', 'html', 'weekly', v.issuer_id, v.description, 'index', v.active",
                      self.sql)

    def test_it_is_idempotent_by_construction(self):
        self.assertIn("WHERE NOT EXISTS (SELECT 1 FROM issuers i WHERE i.id = v.id OR lower(i.name) = lower(v.name))",
                      self.sql)
        self.assertIn("WHERE NOT EXISTS (SELECT 1 FROM sources s WHERE s.url = v.url)", self.sql)
        self.assertIn("i.issuer_type IS DISTINCT FROM v.issuer_type", self.sql)  # no UPDATE of an equal row
        self.assertIn("website = COALESCE(i.website, v.website)", self.sql)  # a website is only filled in

    def test_the_update_moves_adds_and_turns_on(self):
        moved = copy.deepcopy(NORTHWIND)
        moved["index_sources"][0]["former_urls"] = ["https://northwind.example/old"]
        off = copy.deepcopy(TIDEWATER)
        off["index_sources"][0].update(verified=False, result="http 404")
        doc = registry(moved, off)
        move = "SET url = 'https://northwind.example/cards'\n WHERE url = 'https://northwind.example/old'"
        sql = reg.render_index_update_sql(doc)
        self.assertLess(sql.index(move), sql.index("INSERT INTO sources"))  # else the insert makes a second row
        full = reg.render_registry_sql(doc, TABLE)
        self.assertLess(full.index(move), full.index("INSERT INTO sources"))
        turned_on = sql[sql.index("-- Turned on."):]
        self.assertIn("https://northwind.example/cards", turned_on)
        self.assertNotIn("tidewater", turned_on)
        self.assertIn("AND s.description LIKE '[not fetched on %'", turned_on)

    def test_no_card_and_no_card_source(self):
        for sql in (self.sql, reg.render_registry_sql(reg.load_registry(), reg.load_rbi())):
            self.assertNotIn("card_products", sql)
            self.assertNotIn("card_product_id", sql)

    def test_an_entry_that_is_not_an_issuer(self):
        programme = {"id": "programme", "name": "Blue Kettle Card", "short_name": "Blue Kettle", "issuer_type": None,
                     "rbi_name": None, "website": "https://bluekettle.example", "domains": [], "index_sources": [],
                     "no_index_reason": "Not an issuer."}
        self.assertEqual(reg.validate(registry(NORTHWIND, TIDEWATER, programme), TABLE), [])
        sql = reg.render_registry_sql(registry(programme), TABLE)
        self.assertIn("('programme', 'Blue Kettle Card', 'Blue Kettle', 'https://bluekettle.example', NULL, '{}', 0)", sql)
        self.assertNotIn("INSERT INTO sources", sql)

    def test_blocked_sources(self):
        seed = {"sources": [{"url": "https://a.example/1", "url_status": "ok"},
                            {"url": "https://a.example/2", "url_status": "blocked"},
                            {"url": "https://a.example/3"},
                            {"url": "https://b.example/x", "url_status": "blocked"}]}
        urls = reg.blocked_seed_urls(seed)
        self.assertEqual(urls, ["https://a.example/2", "https://b.example/x"])
        sql = reg.render_blocked_sql(urls)
        self.assertIn("SET active = false,\n       fetch_state = 'blocked'", sql)
        self.assertIn("'https://a.example/2',\n    'https://b.example/x'\n", sql)
        self.assertNotIn("a.example/1", sql)
        self.assertIn("AND (active OR fetch_state <> 'blocked')", sql)  # a second run updates nothing
        self.assertIn("AND last_sha256 IS NULL", sql)  # one that was ever fetched stays on
        self.assertNotIn("UPDATE", reg.render_blocked_sql([]))


class CheckUrlsTest(unittest.TestCase):
    def test_classify(self):
        domains = ["northwind.example", "www.northwind.example"]
        c = check_urls.classify
        self.assertEqual(c(200, "https://www.northwind.example/cards", "Northwind cards", domains), ("ok", True))
        self.assertEqual(c(None, "https://northwind.example/cards", "", domains), ("no answer", False))
        self.assertEqual(c(403, "https://northwind.example/cards", "", domains), ("refused (403)", False))
        self.assertEqual(c(200, "https://northwind.example/cards", "Just a moment...", domains),
                         ("refused (bot challenge)", False))
        self.assertEqual(c(302, "https://northwind.example/cards", "", domains), ("redirect loop", False))
        self.assertEqual(c(404, "https://northwind.example/cards", "", domains), ("http 404", False))
        self.assertFalse(c(200, "https://challenge.example/?to=northwind", "Welcome", domains)[1])
        self.assertFalse(c(200, "https://northwind.example/Page-Not-Found.html", "Page Not Found | Northwind", domains)[1])

    def test_a_dead_or_foreign_address_is_not_a_refusal(self):
        domains = ["northwind.example"]
        url = "https://northwind.example/cards"
        parked = "https://parked.example/"
        for answer in ((404, url, "Access Denied"), (410, url, ""), (check_urls.NO_SUCH_HOST, url, ""),
                       (200, parked, "Captcha"), (403, parked, ""), (302, parked, "")):
            result, ok = check_urls.classify(*answer, domains)
            self.assertFalse(check_urls.verified_with(result, ok, {"confirmed_by": "web search"}), answer)
        # A bot-protection vendor's own page is a refusal.
        self.assertEqual(check_urls.classify(200, "https://validate.perfdrive.com/?x", "Radware Captcha Page", domains),
                         ("refused (bot challenge)", False))

    def test_a_refusal_keeps_a_confirmed_page_verified_and_a_404_does_not(self):
        v = check_urls.verified_with
        self.assertTrue(v("ok", True, {}))
        self.assertFalse(v("refused (403)", False, {}))
        self.assertTrue(v("refused (403)", False, {"confirmed_by": "web search"}))
        self.assertFalse(v("http 404", False, {"confirmed_by": "web search"}))


class SitemapRulesTest(unittest.TestCase):
    def errors(self, **rules) -> list[str]:
        doc = {"format": 1, "issuers": {"northwind": {"why": "Cards are under /plastic.", **rules}}}
        return reg.validate_sitemap_rules(doc, registry(NORTHWIND))

    def test_good_rules(self):
        self.assertEqual(self.errors(sitemaps=["https://northwind.example/in.xml"],
                                     include=[{"path": "/plastic/*", "kind": "credit"}, {"path": "/x/*-card"}],
                                     exclude=["/old/**"]), [])
        self.assertEqual(self.errors(off="files are by month"), [])

    def test_bad_rules(self):
        for rules in ({}, {"exclud": ["/a"]}, {"off": ""}, {"off": "x", "exclude": ["/a"]},
                      {"sitemaps": ["https://elsewhere.example/s.xml"]}, {"sitemaps": ["http://northwind.example/s.xml"]},
                      {"exclude": ["a"]}, {"exclude": ["/A"]}, {"exclude": ["/a/**/b"]}, {"exclude": ["/a?b"]},
                      {"include": [{"path": "/a/*", "kind": "prepaid"}]}, {"include": [{"path": "/a", "name": "Aurora"}]}):
            with self.subTest(rules=rules):
                self.assertTrue(self.errors(**rules))
        self.assertTrue(reg.validate_sitemap_rules({"format": 1, "issuers": {"nobody": {"why": "x", "off": "y"}}},
                                                   registry(NORTHWIND)))

    def test_the_sql_writes_only_what_differs(self):
        sql = reg.render_sitemap_rules_sql({"issuers": {"northwind": {"why": "It's so.", "exclude": ["/old/**"]}}})
        self.assertIn("""('northwind', '{"exclude": ["/old/**"]}'::jsonb)""", sql)
        self.assertIn("WHERE issuer_sitemaps.rules IS DISTINCT FROM excluded.rules", sql)
        self.assertNotIn("It's so", sql)


class RepoRegistryTest(unittest.TestCase):
    """The real files, as a whole."""

    def test_the_registry_validates_and_the_generated_files_are_current(self):
        outputs = build.registry_outputs()
        self.assertEqual(sorted(outputs), ["0310_issuer_registry.sql", "0311_blocked_sources_inactive.sql",
                                           "0314_index_sources_update.sql", "0315_issuer_sitemap_rules.sql"])
        for name, text in outputs.items():
            self.assertEqual((SEEDS / name).read_text(encoding="utf-8"), text, f"{name} is stale")

    def test_every_issuer_of_the_earlier_seeds_is_in_the_registry_with_its_id(self):
        registry_ids = {i["id"] for i in reg.load_registry()["issuers"]}
        catalog = json.loads(build.CATALOG_SEED.read_text(encoding="utf-8"))
        earlier = {i["id"] for i in catalog["issuers"]} | {i["id"] for i in build.merge()["issuers"]}
        self.assertEqual(earlier - registry_ids, set())

    def test_the_blocked_file_covers_exactly_the_sources_the_hand_seed_marks_blocked(self):
        catalog = json.loads(build.CATALOG_SEED.read_text(encoding="utf-8"))
        blocked = {s["url"] for s in catalog["sources"] if s.get("url_status") == "blocked"}
        sql = (SEEDS / "0311_blocked_sources_inactive.sql").read_text(encoding="utf-8")
        in_file = {line.strip().strip(",").strip("'") for line in sql.splitlines() if line.strip().startswith("'http")}
        self.assertEqual(in_file, blocked)
        self.assertTrue(blocked)

    def test_an_unverified_index_source_is_seeded_inactive(self):
        registry_doc = reg.load_registry()
        sql = (SEEDS / "0310_issuer_registry.sql").read_text(encoding="utf-8")
        seen = 0
        for i in registry_doc["issuers"]:
            for s in i["index_sources"]:
                line = next(ln for ln in sql.splitlines() if f", '{s['url']}', '{i['id']}'" in ln)
                self.assertTrue(line.rstrip(",").endswith("true)" if s["verified"] else "false)"), line)
                seen += 1
        self.assertGreater(seen, 0)

    def test_a_registry_that_drops_a_bank_fails_the_build(self):
        tmp = Path(tempfile.mkdtemp())
        doc = reg.load_registry()
        dropped = next(i for i in doc["issuers"] if i.get("rbi_name"))
        doc["issuers"].remove(dropped)
        (tmp / "registry.json").write_text(json.dumps(doc))
        with self.assertRaises(build.BuildError) as ctx:
            build.registry_outputs(registry_json=tmp / "registry.json")
        self.assertTrue(any(dropped["rbi_name"] in e for e in ctx.exception.errors))


if __name__ == "__main__":
    unittest.main()
