"""Tests for db/seeds/build.py and load.py (standard library only).

    python3 -m unittest discover -s db/seeds/tests
"""
from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

SEEDS = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(SEEDS))

import build  # noqa: E402
import load  # noqa: E402


def template(tid: str, pattern: str, senders: list[str], **kw) -> dict:
    t = {"format_version": 1, "id": tid, "version": 1, "senders": senders, "event_type": "spend",
         "rail": "card", "funding_source": "credit_card", "pattern": pattern,
         "fields": {"amount": {"group": "amt"}}, "priority": 100, "status": "active",
         "origin": "curated", "description": "Synthetic test template."}
    t.update(kw)
    return t


class MergeTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        (self.tmp / "catalog.json").write_text(json.dumps({"issuers": [
            {"id": "cat-bank", "name": "Catalog Bank Limited", "short_name": "Catalog Bank", "website": None}]}))

    def lib(self, name: str, issuers: list[dict], senders: list[dict], templates: list[dict]):
        d = self.tmp / name
        (d / "t").mkdir(parents=True)
        (d / "senders.json").write_text(json.dumps({"issuers": issuers, "senders": senders}))
        (d / "t" / "x.json").write_text(json.dumps(templates))
        return (name, d / "senders.json", d / "t")

    def merge(self, *libs):
        return build.merge(list(libs), self.tmp / "catalog.json")

    def test_shared_issuers_senders_and_templates_are_emitted_once(self):
        iss = {"id": "zed", "name": "Zed Bank", "short_name": "Zed"}
        snd = {"id": "ZEDBNK", "issuer_id": "zed", "display_name": "Zed alerts", "kind": "transactional"}
        cat_snd = {"id": "CATBNK", "issuer_id": "cat-bank", "display_name": "Cat", "kind": "transactional"}
        cat_iss = {"id": "cat-bank", "name": "Catalog Bank Limited", "short_name": "Catalog Bank"}
        a = self.lib("a", [iss, cat_iss], [snd, cat_snd], [template("zed-spend-v1", "^A (?<amt>[0-9]+)", ["ZEDBNK"])])
        b = self.lib("b", [iss], [snd, {"id": "ZEDOTH", "issuer_id": "zed", "display_name": "Zed other",
                                         "kind": "transactional"}],
                     [template("zed-spend-v1", "^A (?<amt>[0-9]+)", ["ZEDOTH"], version=7),
                      template("zed-spend-v2", "^B (?<amt>[0-9]+)", ["ZEDBNK"])])
        m = self.merge(a, b)
        self.assertEqual([i["id"] for i in m["issuers"]], ["zed"])  # catalog issuer left to the catalog
        self.assertEqual([s["id"] for s in m["senders"]], ["ZEDBNK", "CATBNK", "ZEDOTH"])
        ts = {t["id"]: t for _, t in m["templates"]}
        self.assertEqual(sorted(ts), ["zed-spend-v1", "zed-spend-v2"])  # several per sender kept
        self.assertEqual(ts["zed-spend-v1"]["senders"], ["ZEDBNK", "ZEDOTH"])
        self.assertEqual(m["catalog_issuers_used"], ["cat-bank"])
        sql = build.render_sms_sql(m)
        self.assertEqual(sql.count("INSERT INTO sms_templates"), 2)
        self.assertIn("apply the catalog seed", sql)

    def test_disagreeing_copies_fail(self):
        a = self.lib("a", [{"id": "zed", "name": "Zed Bank", "short_name": "Zed"}],
                     [{"id": "ZEDBNK", "issuer_id": "zed", "display_name": "Zed", "kind": "transactional"}],
                     [template("zed-spend-v1", "^A (?<amt>[0-9]+)", ["ZEDBNK"])])
        b = self.lib("b", [{"id": "zed", "name": "Zed Bank Ltd", "short_name": "Zed"}],
                     [{"id": "ZEDBNK", "issuer_id": "zed", "display_name": "Zed", "kind": "service"}],
                     [template("zed-other-v1", "^A (?<amt>[0-9]+)", ["ZEDBNK"]),
                      template("zed-spend-v1", "^C (?<amt>[0-9]+)", ["ZEDBNK"])])
        with self.assertRaises(build.BuildError) as cm:
            self.merge(a, b)
        text = "\n".join(cm.exception.errors)
        self.assertIn("issuer zed differs", text)
        self.assertIn("sender ZEDBNK differs", text)
        self.assertIn("zed-other-v1 clashes with zed-spend-v1", text)  # same event type and pattern
        self.assertIn("zed-spend-v1 clashes with zed-spend-v1", text)  # same id, other pattern

    def test_unknown_sender_and_catalog_name_reuse_fail(self):
        a = self.lib("a", [{"id": "cat2", "name": "Catalog Bank", "short_name": "CB"}],
                     [{"id": "ZEDBNK", "issuer_id": "nobody", "display_name": "Zed", "kind": "transactional"}],
                     [template("zed-spend-v1", "^A (?<amt>[0-9]+)", ["NOSUCH"])])
        with self.assertRaises(build.BuildError) as cm:
            self.merge(a)
        text = "\n".join(cm.exception.errors)
        self.assertIn("catalog issuer cat-bank under another id", text)
        self.assertIn("unknown issuer nobody", text)
        self.assertIn("unknown sender NOSUCH", text)

    def test_sql_quoting_and_skip_existing(self):
        m = {"issuers": [], "senders": [], "catalog_issuers_used": [], "issuer_names": {},
             "templates": [("a/x.json", template("o-v1", r"^O'Brien Rs\.(?<amt>[0-9]+)", ["ZEDBNK"], rail=None,
                                                 event_type="balance_update"))]}
        sql = build.render_sms_sql(m)
        self.assertIn(r"'^O''Brien Rs\.(?<amt>[0-9]+)'", sql)
        self.assertIn("'balance_update', NULL, 'credit_card'", sql)
        self.assertIn("WHERE NOT EXISTS (SELECT 1 FROM sms_templates WHERE id = 'o-v1'", sql)


class RealDataTest(unittest.TestCase):
    def test_sms_seed_is_current(self):
        self.assertEqual(build.SMS_SQL.read_text(encoding="utf-8"), build.render_sms_sql(build.merge()))
        self.assertEqual(build.EXAMPLES_JSON.read_text(encoding="utf-8"), build.render_examples(build.merge()))

    def test_a_template_without_a_sample_message_fails(self):
        m = build.merge()
        m["templates"].append(("x", {"id": "no-sample-v1"}))
        with self.assertRaisesRegex(build.BuildError, "no-sample-v1 has no sample"):
            build.render_examples(m)

    def test_only_generated_sql_and_in_order(self):
        names = [p.name for p in load.seed_files()]
        self.assertEqual(names, sorted(names))
        self.assertEqual(names[:7], ["0100_catalog_spend_categories.sql",
                                     "0101_catalog_spend_categories_d85.sql",
                                     "0102_catalog_spend_categories_d86.sql", "0110_catalog_issuers.sql",
                                     "0120_catalog_card_products.sql", "0130_catalog_lounge_programmes.sql",
                                     "0140_catalog_sources.sql"])
        self.assertEqual(names[7:], ["0200_lounges.sql", "0210_lounge_seed_documents.sql",
                                     "0300_sms_senders_templates.sql",
                                     "0310_issuer_registry.sql", "0311_blocked_sources_inactive.sql",
                                     "0312_moved_source_urls.sql", "0313_header_list_senders.sql",
                                     "0314_index_sources_update.sql", "0315_issuer_sitemap_rules.sql",
                                     "0316_lounge_lists.sql"])
        nested = [p for p in SEEDS.rglob("*.sql") if p.parent != SEEDS]
        self.assertEqual(nested, [], "SQL below the top level is never applied by the API runner")

    def test_known_cross_library_duplicates_are_folded(self):
        dupes = {(k, i) for k, i, _, _ in build.merge()["duplicates"]}
        self.assertIn(("sender", "SBICRD"), dupes)
        self.assertIn(("sender", "FEDBNK"), dupes)
        self.assertIn(("issuer", "federal"), dupes)


if __name__ == "__main__":
    unittest.main()
