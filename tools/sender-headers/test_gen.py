"""Tests for gen.py (standard library only).

    python3 -m unittest discover -s tools/sender-headers

Entities and headers in the unit tests are invented. The real list is only checked as a whole,
and only when it is there (it is not in the repository).
"""
from __future__ import annotations

import hashlib
import json
import sys
import tempfile
import unittest
import zlib
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import gen  # noqa: E402

RULES = gen.load_rules()
NAMES = {"northwind": "Northwind", "acme": "Acme"}
X = {0: "28.35", 1: "73.23", 2: "207.88", 3: "387.40"}
TITLES = ("S.No", "Header", "Entity Name", "Purpose")


def pdf(path: Path, rows: list[tuple[str, ...]], per_page: int = 3, titles: tuple[str, ...] = TITLES,
        first: int = 1) -> Path:
    """A file laid out like the operators' list: one deflated stream a page, a cell a `BT x y Td
    (text) Tj`. A row of more than three cells continues its entity name in a second string."""
    lines = [titles] + [(str(n), *row) for n, row in enumerate(rows, start=first)]
    out = bytearray(b"%PDF-1.4\n")
    for at in range(0, len(lines), per_page):
        ops = []
        for y, cells in enumerate(lines[at:at + per_page]):
            serial, header, entity, purpose, *more = cells
            for column, text in ((0, serial), (1, header), (2, entity), (3, purpose), *((2, m) for m in more)):
                text = text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
                ops.append(f"BT {X[column]} {700 - 12 * y}.00 Td ({text}) Tj ET")
        # A string the table has no column for (a page number) is ignored.
        ops.append("BT 300.00 20.00 Td (Page) Tj ET")
        stream = zlib.compress("\n".join(ops).encode("latin-1"))
        out += b"1 0 obj\n<< /Filter /FlateDecode /Length %d >>\nstream\n" % len(stream) + stream + b"\nendstream\nendobj\n"
    out += b"2 0 obj\n<< /Length 4 >>\nstream\nq Q \nendstream\nendobj\n%%EOF\n"
    path.write_bytes(bytes(out))
    return path


def rules_without_overrides(d: Path) -> Path:
    """The real rules for an invented list: the overrides name entities of the real one."""
    doc = json.loads(gen.RULES.read_text(encoding="utf-8"))
    doc["overrides"]["entities"] = {}
    (d / "rules.json").write_text(json.dumps(doc))
    return d / "rules.json"


class ReadTest(unittest.TestCase):
    def read(self, rows, **kw):
        with tempfile.TemporaryDirectory() as d:
            return list(gen.iter_rows(pdf(Path(d) / "l.pdf", rows, **kw)))

    def test_rows_are_read_as_written_across_pages(self):
        rows = [("NWBANK", "Northwind  Bank Ltd", "Transactional"), ("567678", "ACME STORES", "Promotional"),
                ("AcmeSt", "ACME (INDIA) & SONS", "Service Implicit"), ("TDWTRB", "Tidewater Bank", "Others"),
                ("ACMEHO", "Acme Hospital", "Transactional")]
        self.assertEqual(self.read(rows), rows)

    def test_a_long_entity_name_runs_on(self):
        got = self.read([("ACMEST", "ACME STORES AND TRADING ", "Transactional", "COMPANY LIMITED")])
        self.assertEqual(got, [("ACMEST", "ACME STORES AND TRADING COMPANY LIMITED", "Transactional")])

    def test_another_table_is_refused(self):
        with self.assertRaises(gen.GenError) as cm:
            self.read([("NWBANK", "Northwind Bank", "Others")], titles=("S.No", "Header", "Principal Entity", "Purpose"))
        self.assertIn("not the operators' header list", str(cm.exception))
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "l.pdf"
            p.write_bytes(b"%PDF-1.4\nnothing\n")
            with self.assertRaises(gen.GenError):
                list(gen.iter_rows(p))

    def test_a_gap_in_the_serial_numbers_is_refused(self):
        with self.assertRaises(gen.GenError) as cm:
            self.read([("NWBANK", "Northwind Bank", "Others")], first=2)
        self.assertIn("the layout changed", str(cm.exception))


class KeyTest(unittest.TestCase):
    def test_business_keys_only(self):
        self.assertEqual(gen.header_key(" nwbank "), "NWBANK")
        self.assertEqual(gen.header_key("NW-BANK"), "NWBANK")
        self.assertEqual(gen.header_key("NW1234"), "NW1234")
        for bad in ("567678", "8", "N", "NW BNK", "NW9000000001", "", "NWBANK" * 4):
            self.assertIsNone(gen.header_key(bad), bad)

    def test_entity_names_are_folded(self):
        self.assertEqual(gen.entity_name("  Northwind   Bank\tLtd "), "NORTHWIND BANK LTD")


class ClassifyTest(unittest.TestCase):
    def test_financial_by_name(self):
        for name in ("NORTHWIND BANK LTD", "TIDEWATER CO OPERATIVE BANK", "MERIDIAN CARDS AND PAYMENT SERVICES",
                     "LAKESHORE FINANCE LIMITED", "LAKESHORE FINSERV", "ACME CREDIT SOCIETY", "ACME EPAYMENT INDIA",
                     "ACMEPAY PRIVATE LIMITED", "ACME WALLET", "ACME SAHAKARI PATSANSTHA", "ACME NIDHI LIMITED",
                     "ACME CAPITAL SERVICES", "ACME BANKING CORP", "DEPARTMENT OF POSTS", "NORTHWINDBANK", "NWCARD LIMITED",
                     # Co-operative credit in its many spellings, kuries and chit funds, small lenders.
                     "ACME PATTINA SAHAKARA SANGHA NIYAMITA", "ACME SAMABAY KRISHI UNNAYAN SAMITY LIMITED",
                     "SHRI ACME GRAMIN BIGARSHETI SAH PAT LTD", "ACME TEACHERS SCHOOL CO - OP SOCIETY", "ACME KURIES PVT LTD",
                     "ACME CHITFUNDS", "ACME EMI PRIVATE LIMITED", "ACME FINCAP LIMITED", "ACME SECURITIES LIMITED",
                     # A financial word wins over a software or telecom word, and over a shop's.
                     "ACME MOTORS FINANCE", "ACME JEWELLERS LOAN COMPANY",
                     "ACME FINTECH SOLUTIONS", "ACME PAYMENT TECHNOLOGIES"):
            self.assertEqual(RULES.classify(name), gen.FINANCIAL, name)

    def test_unclear_names_may_act_for_others(self):
        for name in ("ACME TECHNOLOGIES PRIVATE LIMITED", "ACME SOFTWARE", "ACME INFOTECH", "ACME TELE SERVICES",
                     "ACME MOBILE LIMITED", "ACME DIGITAL MEDIA", "ACME SOLUTIONS", "ACME CONSULTANCY SERVICES",
                     "ACME INTERNET PRIVATE LIMITED", "ACME INNOVATIONS", "ACME IT SERVICES",
                     # Cut short by the list, too short to say anything, or one word (perhaps a brand).
                     "THE ACME URBAN CO", "ACME E", "V", "A B", "ACME", "ACMESTORES"):
            self.assertEqual(RULES.classify(name), gen.UNCLEAR, name)

    def test_a_name_that_says_nothing_is_never_other(self):
        # A bank, a lender or a wallet may be registered under any plain name, and the phone never reads an "other" header.
        for name in ("ACME INDIA PRIVATE LIMITED", "ACME NEW WAVES PRIVATE LIMITED", "ACME SERVICES LIMITED", "ACME ENTERPRISES",
                     "ACME COMPANY LIMITED", "ACME INDIA COM LIMITED", "TIDE WATER EXPRESS INDIA PRIVATE LIMITED",
                     "DIRECTORATE OF ACME", "A PERSON NAME", "ACME PETROLEUM CORPORATION LIMITED"):
            self.assertEqual(RULES.classify(name), gen.UNCLEAR, name)

    def test_other_needs_a_word_that_says_so(self):
        for name in ("ACME STORES", "ACME RETAIL LIMITED", "ACME PUBLIC SCHOOL", "ACME HOSPITAL", "ACME MOTORS PVT LTD",
                     "ACME JEWELLERS", "ACME LIFE INSURANCE COMPANY", "HOTEL ACME", "ACME TOURS AND TRAVELS",
                     "ACME REALTY LLP", "ACME MUNICIPAL CORPORATION"):
            self.assertEqual(RULES.classify(name), gen.OTHER, name)
        # The word has to stand alone, and a software or telecom word still wins.
        for name in ("ACME RESTORES LIMITED", "ACME SCHOOL SOFTWARE", "ACME HOTEL SOLUTIONS"):
            self.assertEqual(RULES.classify(name), gen.UNCLEAR, name)

    def test_an_override_wins_and_needs_a_reason(self):
        doc = json.loads(gen.RULES.read_text(encoding="utf-8"))
        doc["overrides"]["entities"] = {"ACME STORES": {"class": "unclear", "reason": "holds headers for banks"}}
        self.assertEqual(gen.Rules(doc).classify("ACME STORES"), gen.UNCLEAR)
        doc["overrides"]["entities"] = {"ACME STORES": {"class": "unclear"}}
        with self.assertRaises(gen.GenError):
            gen.Rules(doc)

    def test_no_bank_is_named_in_the_rules(self):
        doc = json.loads(gen.RULES.read_text(encoding="utf-8"))
        for group in ("financial", "unclear", "other"):
            for pattern in doc[group]["patterns"]:
                self.assertNotRegex(pattern, r"HDFC|ICICI|SBI|AXIS|KOTAK|PAYTM|AMEX")
        for name, o in doc["overrides"]["entities"].items():
            self.assertNotEqual(o["class"], gen.OTHER, name)  # an override only ever takes a header out of the phone's file


T, P = "Transactional", "Promotional"
ROWS = [("NWBANK", "Northwind Bank Ltd", T), ("NWCARD", "NORTHWIND BANK LTD", "Service Implicit"),
        ("567678", "Northwind Bank Ltd", P), ("TDWTRB", "Tidewater Bank", T), ("ACMEST", "Acme Stores", T),
        ("ACMETK", "Acme Technologies", T), ("SHARED", "Acme Stores", T), ("Shared", "Tidewater Bank", T),
        ("ONESHP", "Acme Stores", T), ("ACMELONGHEADER", "Acme Stores", T), ("NwBank", "NORTHWIND  BANK LTD", T),
        ("TWOSHP", "Acme Stores", T), ("twoshp", "Acme Public School", "Service Explicit")]


class DeriveTest(unittest.TestCase):
    def setUp(self):
        self.keys = gen.by_key(ROWS)

    def test_keys_fold_case_and_collect_every_entity(self):
        self.assertEqual(self.keys["SHARED"], {"ACME STORES", "TIDEWATER BANK"})
        self.assertEqual(self.keys["NWBANK"], {"NORTHWIND BANK LTD"})
        self.assertNotIn("567678", self.keys)

    def test_other_keys_need_every_entity_to_be_other(self):
        self.assertEqual(gen.other_keys(self.keys, RULES), ["ACMEST", "ONESHP", "TWOSHP"])
        # SHARED is also a bank's, ACMETK is unclear, ACMELONGHEADER does not fit the packing.

    def test_a_seeded_key_is_never_other(self):
        self.assertEqual(gen.other_keys(self.keys, RULES, seeded={"ONESHP"}), ["ACMEST", "TWOSHP"])

    def test_an_issuer_whose_name_says_nothing_keeps_its_headers_out_of_the_phone_file(self):
        with tempfile.TemporaryDirectory() as d:
            src = pdf(Path(d) / "l.pdf", ROWS)
            aliases = Path(d) / "aliases.json"
            aliases.write_text(json.dumps({"format": 1, "issuers": {"acme": ["ACME STORES"]}}))
            out = gen.derive(src, rules_without_overrides(Path(d)), aliases, seeded=(), as_on="2026-12-25", names=NAMES)
            self.assertEqual(gen.read_phone_asset(out[gen.PACK_HEADERS])[1], [])

    def test_promotional_only_business_keys_are_found(self):
        self.assertEqual(gen.promotional_only(ROWS), set())
        rows = ROWS + [("ACMEPR", "Acme Stores", P), ("ACMEBO", "Acme Stores", P), ("acmebo", "Acme Stores", T)]
        self.assertEqual(gen.promotional_only(rows), {"ACMEPR"})

    def test_issuer_headers_by_exact_name_only(self):
        aliases = {"format": 1, "issuers": {"northwind": ["NORTHWIND BANK LTD"], "tidewater": ["TIDEWATER BANK"]}}
        got = gen.issuer_headers(self.keys, aliases)
        self.assertEqual(got["northwind"], {"entities": ["NORTHWIND BANK LTD"], "headers": ["NWBANK", "NWCARD"]})
        # SHARED is also another entity's, so it is nobody's.
        self.assertEqual(got["tidewater"]["headers"], ["TDWTRB"])

    def test_a_header_of_two_names_of_one_issuer_is_its(self):
        keys = gen.by_key([("NWBANK", "Northwind Bank Ltd", T), ("nwbank", "Northwind Bank Limited", T)])
        aliases = {"format": 1, "issuers": {"northwind": ["NORTHWIND BANK LTD", "NORTHWIND BANK LIMITED"]}}
        self.assertEqual(gen.issuer_headers(keys, aliases)["northwind"]["headers"], ["NWBANK"])
        aliases = {"format": 1, "issuers": {"northwind": ["NORTHWIND BANK LTD"]}}
        self.assertEqual(gen.issuer_headers(keys, aliases)["northwind"]["headers"], [])

    def test_a_header_held_for_another_company_is_left_out(self):
        aliases = {"format": 1, "issuers": {"northwind": ["NORTHWIND BANK LTD"]}, "not_the_issuers": {"NWCARD": "a subsidiary's"}}
        self.assertEqual(gen.issuer_headers(self.keys, aliases)["northwind"]["headers"], ["NWBANK"])
        aliases["not_the_issuers"] = {"TDWTRB": "no issuer here holds it"}
        with self.assertRaises(gen.GenError) as cm:
            gen.issuer_headers(self.keys, aliases)
        self.assertIn("no issuer holds ['TDWTRB']", str(cm.exception))

    def test_wrong_alias_tables_fail(self):
        for issuers, want in (
            ({"northwind": ["NORTHWIND BANK"]}, "no entity 'NORTHWIND BANK' in the list"),
            ({"northwind": ["Northwind Bank Ltd"]}, "not upper case"),
            ({"northwind": ["NORTHWIND BANK LTD"], "other": ["NORTHWIND BANK LTD"]}, "is named for northwind and other"),
            ({"northwind": []}, "names no entity"),
        ):
            with self.assertRaises(gen.GenError) as cm:
                gen.issuer_headers(self.keys, {"format": 1, "issuers": issuers})
            self.assertIn(want, str(cm.exception))


class PhoneFileTest(unittest.TestCase):
    def test_the_bytes_are_the_documented_format(self):
        # CMSH, format 1, 20261225, two keys: "0" packs to 1, "A" to 11 (difference 10).
        want = bytes([0x43, 0x4D, 0x53, 0x48, 1, 0x01, 0x35, 0x29, 0x69, 0, 0, 0, 2, 1, 10])
        self.assertEqual(gen.render_phone_asset(["A", "0", "A"], "2026-12-25"), want)
        self.assertEqual(gen.read_phone_asset(want), ("2026-12-25", [1, 11]))

    def test_keys_come_back_in_order_and_no_name_is_in_the_file(self):
        keys = ["ACMEST", "ONESHP", "AC", "ZZZZZZZZZZZZ", "A1B2C3"]
        data = gen.render_phone_asset(keys, "2026-12-25")
        date, values = gen.read_phone_asset(data)
        self.assertEqual(date, "2026-12-25")
        self.assertEqual(values, sorted(gen.pack(k) for k in keys))
        self.assertLess(max(values), 2 ** 63)
        self.assertEqual(len({gen.pack(k) for k in ("0A", "00A", "A0", "A00", "A")}), 5)
        self.assertNotIn(b"ACME", data)

    def test_another_file_is_refused(self):
        good = gen.render_phone_asset(["ACMEST", "AC"], "2026-12-25")
        for bad in (b"", b"ACMEST\n", b"X" + good[1:], good[:4] + b"\x02" + good[5:], good + b"\x01", good[:-1]):
            with self.assertRaises(gen.GenError, msg=bad[:16]):
                gen.read_phone_asset(bad)


class BankPartTest(unittest.TestCase):
    ISSUERS = {"tidewater": {"headers": ["TDWTRB"]}, "northwind": {"headers": ["NWCARD", "NWBANK"]}, "meridian": {"headers": []}}
    NAMES = {"northwind": "Northwind", "tidewater": "Tidewater", "meridian": "Meridian"}

    def test_the_part_is_canonical_json(self):
        self.assertEqual(gen.render_bank_part([("cd", "C", ["X"]), ("ab", "A&B é", ["A", "0"])], "2026-12-25").decode(),
                         '{"as_on":"2026-12-25","format":1,"issuers":[{"headers":["0","A"],"id":"ab","name":"A&B é"},'
                         '{"headers":["X"],"id":"cd","name":"C"}]}')

    def test_issuers_by_id_with_their_headers_and_none_that_is_empty(self):
        banks = gen.bank_senders(self.ISSUERS, self.NAMES, ())
        self.assertEqual(banks, [("northwind", "Northwind", ["NWBANK", "NWCARD"]), ("tidewater", "Tidewater", ["TDWTRB"])])

    def test_a_header_the_seeds_call_promotional_is_left_out(self):
        seeded = [{"id": "NWCARD", "issuer_id": "northwind", "kind": "promotional"},
                  {"id": "NWBANK", "issuer_id": "northwind", "kind": "service"}]
        self.assertEqual(gen.bank_senders(self.ISSUERS, self.NAMES, seeded)[0][2], ["NWBANK"])
        # So is one too long for the phone's packing.
        self.assertEqual(gen.bank_senders({"northwind": {"headers": ["NWBANK", "NWBANKNWBANKX"]}}, self.NAMES, ())[0][2], ["NWBANK"])

    def test_what_stops_the_build(self):
        for issuers, names, seeded, want in (
            (self.ISSUERS, {}, (), "not an issuer of the registry"),
            (self.ISSUERS, self.NAMES, [{"id": "NWBANK", "issuer_id": "tidewater", "kind": "transactional"}], "the seeds to tidewater"),
            ({"northwind": {"headers": ["NWBANK"]}, "tidewater": {"headers": ["NWBANK"]}}, self.NAMES, (), "northwind and tidewater"),
            ({"northwind": {"headers": ["9000000001"]}}, self.NAMES, (), "no business sender key"),
        ):
            with self.assertRaises(gen.GenError) as cm:
                gen.bank_senders(issuers, names, seeded)
            self.assertIn(want, str(cm.exception))
        with self.assertRaises(gen.GenError):
            gen.check_disjoint([("n", "N", ["ACMEST"])], gen.render_phone_asset(["ACMEST"], "2026-12-25"))


class EndToEndTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        d = Path(self.dir.name)
        self.source = pdf(d / "l.pdf", ROWS)
        self.rules = rules_without_overrides(d)
        self.aliases = d / "aliases.json"
        self.aliases.write_text(json.dumps({"format": 1, "issuers": {"northwind": ["NORTHWIND BANK LTD"]}}))

    def test_from_a_list_to_every_file(self):
        out = gen.derive(self.source, self.rules, self.aliases, seeded=(), as_on="2026-12-25", names=NAMES)
        doc = json.loads(out[gen.ISSUER_HEADERS])
        self.assertEqual(doc["issuers"]["northwind"]["headers"], ["NWBANK", "NWCARD"])
        self.assertEqual(doc["source"]["rows"], len(ROWS))
        self.assertEqual(doc["source"]["as_on"], "2026-12-25")
        date, values = gen.read_phone_asset(out[gen.PACK_HEADERS])
        self.assertEqual((date, values), ("2026-12-25", sorted(gen.pack(k) for k in ("ACMEST", "ONESHP", "TWOSHP"))))
        # No entity name leaves the list except an issuer's, which aliases.json already holds.
        self.assertNotIn("ACME", out[gen.ISSUER_HEADERS].upper())

        d = Path(self.dir.name)
        (d / "i.json").write_text(out[gen.ISSUER_HEADERS])
        (d / "a.bin").write_bytes(out[gen.PACK_HEADERS])
        (d / "b.json").write_bytes(out[gen.PACK_BANKS])
        (d / "c.json").write_text('{"senders":[]}')
        self.assertEqual(out[gen.PACK_BANKS],
                         b'{"as_on":"2026-12-25","format":1,"issuers":[{"headers":["NWBANK","NWCARD"],'
                         b'"id":"northwind","name":"Northwind"}]}')

        def check(seeded=(), names=NAMES):
            gen.check_derived(d / "i.json", d / "a.bin", seeded=seeded, banks_at=d / "b.json", names=names,
                              catalog_at=d / "c.json")

        check()
        # The bank-sender part is compared with its inputs without the list too.
        with self.assertRaises(gen.GenError) as cm:
            check(names={"northwind": "Northwind Bank"})
        self.assertIn("--banks", str(cm.exception))
        (d / "b.json").write_bytes(out[gen.PACK_BANKS] + b"\n")
        with self.assertRaises(gen.GenError):
            check()
        (d / "b.json").write_bytes(out[gen.PACK_BANKS])
        with self.assertRaises(gen.GenError) as cm:
            check(seeded={"ACMEST"})
        self.assertIn("(the seeds)", str(cm.exception))
        with self.assertRaises(gen.GenError):
            (d / "a.bin").write_bytes(b"not a header file")
            check()

    def test_parts_of_another_list_are_still_checked_for_issuers_headers(self):
        d = Path(self.dir.name)
        out = gen.derive(self.source, self.rules, self.aliases, seeded=(), as_on="2026-12-25", names=NAMES)
        issuers, asset, banks, catalog = (d / n for n in ("i.json", "a.bin", "b.json", "c.json"))
        issuers.write_text(out[gen.ISSUER_HEADERS])
        catalog.write_text('{"senders":[{"key":"CATBNK"}]}')

        def newer(others=("ACMEST",), bank="NEWBNK"):
            asset.write_bytes(gen.render_phone_asset(list(others), "2027-01-01"))
            banks.write_bytes(gen.render_bank_part([("northwind", "Northwind", [bank])], "2027-01-01"))

        def check(seeded=()):
            gen.check_derived(issuers, asset, seeded=seeded, banks_at=banks, names=NAMES, catalog_at=catalog)

        newer()
        self.assertEqual(gen.of_another_list(issuers, asset, banks), {asset, banks})
        check()  # neither equals what issuer_headers.json gives, and neither has to
        for header, where in (("NWCARD", "i.json"), ("NEWBNK", "b.json"), ("CATBNK", "c.json")):
            newer(others=sorted(("ACMEST", header), key=gen.pack))
            with self.assertRaises(gen.GenError) as cm:
                check()
            self.assertIn(f"({where}): ['{header}']", str(cm.exception))
        newer()
        with self.assertRaises(gen.GenError) as cm:
            check(seeded={"ACMEST"})
        self.assertIn("(the seeds)", str(cm.exception))
        # Each part goes by its own date: a bank part of the same list is still compared.
        banks.write_bytes(out[gen.PACK_BANKS])
        self.assertEqual(gen.of_another_list(issuers, asset, banks), {asset})
        check()
        banks.write_bytes(out[gen.PACK_BANKS] + b"\n")
        with self.assertRaises(gen.GenError) as cm:
            check()
        self.assertIn("--banks", str(cm.exception))

    def test_the_recorded_list_is_known_by_its_bytes(self):
        d = Path(self.dir.name)
        sha = hashlib.sha256(self.source.read_bytes()).hexdigest()
        (d / "i.json").write_text(json.dumps({"source": {"sha256": sha}}))
        self.assertTrue(gen.is_recorded(self.source, d / "i.json"))
        (d / "i.json").write_text(json.dumps({"source": {"sha256": "ab"}}))
        self.assertFalse(gen.is_recorded(self.source, d / "i.json"))

    def test_a_business_header_registered_only_as_promotional_stops_the_build(self):
        pdf(self.source, ROWS + [("ACMEPR", "Acme Stores", P)])
        with self.assertRaises(gen.GenError) as cm:
            gen.derive(self.source, self.rules, self.aliases, seeded=(), as_on="2026-12-25", names=NAMES)
        self.assertIn("promotional only", str(cm.exception))

    def test_an_override_for_an_entity_the_list_lacks_stops_the_build(self):
        doc = json.loads(gen.RULES.read_text(encoding="utf-8"))
        doc["overrides"]["entities"] = {"ACME STORES": {"class": "unclear", "reason": "a wallet"}}
        rules = Path(self.dir.name) / "rules2.json"
        rules.write_text(json.dumps(doc))
        out = gen.derive(self.source, rules, self.aliases, seeded=(), as_on="2026-12-25", names=NAMES)
        self.assertEqual(gen.read_phone_asset(out[gen.PACK_HEADERS])[1], [])
        doc["overrides"]["entities"] = {"ACME WALLETS": {"class": "unclear", "reason": "a wallet"}}
        rules.write_text(json.dumps(doc))
        with self.assertRaises(gen.GenError) as cm:
            gen.derive(self.source, rules, self.aliases, seeded=(), as_on="2026-12-25", names=NAMES)
        self.assertIn("no entity 'ACME WALLETS'", str(cm.exception))

    def test_a_new_list_needs_its_date_once(self):
        d = Path(self.dir.name)
        with self.assertRaises(gen.GenError):
            gen.list_date("ab", None, d / "none.json")
        with self.assertRaises(gen.GenError):
            gen.list_date("ab", "25-12-2026", d / "none.json")
        self.assertEqual(gen.list_date("ab", "2026-12-25", d / "none.json"), "2026-12-25")
        (d / "i.json").write_text(json.dumps({"source": {"sha256": "ab", "as_on": "2026-12-25"}}))
        self.assertEqual(gen.list_date("ab", None, d / "i.json"), "2026-12-25")
        with self.assertRaises(gen.GenError):
            gen.list_date("cd", None, d / "i.json")


class CheckedInFilesTest(unittest.TestCase):
    def test_the_derived_files_agree_with_each_other(self):
        gen.check_derived()

    def test_the_phone_file_is_within_its_budget(self):
        data = gen.PACK_HEADERS.read_bytes()
        self.assertLess(len(data), 1_500_000)
        self.assertGreater(len(gen.read_phone_asset(data)[1]), 100_000)

    def test_the_bank_file_is_small_and_holds_the_issuer_file(self):
        data = gen.PACK_BANKS.read_bytes()
        self.assertLess(len(data), 64_000)
        if gen.PACK_BANKS in gen.of_another_list():
            self.skipTest("the bank-sender part is the server's, of another list")
        held = {i["id"]: set(i["headers"]) for i in json.loads(data)["issuers"]}
        doc = json.loads(gen.ISSUER_HEADERS.read_text(encoding="utf-8"))
        promotional = {s["id"] for s in gen.seeded_senders() if s["kind"] == "promotional"}
        self.assertEqual(held, {i: set(e["headers"]) - promotional for i, e in doc["issuers"].items()})

    def test_the_issuer_file_names_issuers_only(self):
        doc = json.loads(gen.ISSUER_HEADERS.read_text(encoding="utf-8"))
        aliases = json.loads(gen.ALIASES.read_text(encoding="utf-8"))
        self.assertEqual({i: e["entities"] for i, e in doc["issuers"].items()}, aliases["issuers"])
        for entry in doc["issuers"].values():
            for key in entry["headers"]:
                self.assertEqual(gen.header_key(key), key)


@unittest.skipUnless(gen.SOURCE.exists(), "the operators' list is not here (it is not in the repository)")
class RealListTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.rows = list(gen.iter_rows(gen.SOURCE))

    def test_derived_files_are_current(self):
        if not gen.is_recorded(gen.SOURCE):
            self.skipTest("the list here is not the one the derived files were made from")
        outputs = gen.derive()
        for path in gen.of_another_list():
            del outputs[path]
        for path, content in outputs.items():
            self.assertEqual(gen._read(path), content, path.name)

    def test_promotional_headers_are_numeric(self):
        self.assertEqual(gen.promotional_only(self.rows), set())
        self.assertGreater(sum(1 for r in self.rows if r[2] == gen.PROMOTIONAL), 0)

    def test_no_issuer_header_is_in_the_phone_file(self):
        # By the name rules alone, with no guard: an issuer the rules class "other" is a rule to fix.
        other = set(gen.other_keys(gen.by_key(self.rows), RULES))
        seeded = json.loads(gen.ISSUER_HEADERS.read_text(encoding="utf-8"))["issuers"]
        for issuer, entry in seeded.items():
            self.assertFalse(other & set(entry["headers"]), issuer)
        gen.check_derived()


if __name__ == "__main__":
    unittest.main()
