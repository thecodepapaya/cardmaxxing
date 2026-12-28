"""Tests for the fixture generator. Run: python3 -m unittest discover -s tools/sms-fixture-gen

The generator knows its expected values by construction. These tests read the generated text again with small
reference rules written from the spec (phone-data-model.md 8.5, template-format.md 5.1 and 7.1) and fail where
the two disagree, so a wording that accidentally contains a verb, a label or a second tail is caught here.
"""

from __future__ import annotations

import json
import re
import sys
import tempfile
import unittest
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import gen  # noqa: E402

# --- reference rules, from the spec text ---------------------------------------------------------------

FOREIGN = r"usd|eur|gbp|aed|sgd|jpy"
MONEY = re.compile(rf"(?:\b(?:rs[.:]?|inr|{FOREIGN})|[₹$€£]) ?[0-9]|(?:\b(?:rs|inr|{FOREIGN})) \.[0-9]{{2}}\b|[0-9] ?(?:inr|rs|{FOREIGN})\b")
VERB = re.compile(
    r"\b(?:spent|debited|credited|withdrawn|paid|sent|received|deposited|refunded|reversed|charged|purchase|"
    r"txn of|txn(?= rs)|transaction of|has a (?:debit|credit) by|thank you for using|withdrawal of|(?<!can be )used (?:for|at)|(?<=\d )has been processed(?= on)|"
    r"to [0-9x*-]+ usd [0-9.]+(?=\+)|from [0-9x*-]+ usd [0-9.]+(?=-)|(?<=reversal of payment )from [0-9x*-]+ usd [0-9.]+(?=\+)|(?:auto-)?debit of(?=.*\bwas successful))\b"
)
# A mask is x, X, * or • (one or more) or two or more dots; "Rs.500" is not a masked tail.
TAIL = re.compile(r"(?:[x*•]+|\.{2,}|\bending (?:with |in )?|[x*•]{2,} (?=[0-9]{4,6}\b))([0-9]+)(?![a-z0-9._-]*@)")
# "a/c 011-223***-566": the mask in the middle, only right after the account word.
# "to 011-xxx***-778 USD 5.00+": in a line of the account's book no word stands before it; one that names a card is the card's.
MIDDLE_MASK = re.compile(r"\b(?:a/c|to|from) [0-9x*-]*[x*]-([0-9]{3,18})\b(?!-)(?!.*\bby card\b)")
OUT = re.compile(r"\b(?:spent|debited|withdrawn|paid|sent|charged|purchase|txn of|txn(?= rs)|transaction of|used (?:for|at)|thank you for using)\b")
INSTRUMENT_WORD = re.compile(r"\b(?:card|cc|a/c|ac|acct|account)\b|\bacc x+[0-9]|[0-9]-x+\*+-[0-9]")
FAILED = re.compile(
    r"declined|failed|unsuccessful|not successful|not processed|could not be|couldn't be|unable to|was blocked|"
    r"is blocked|cancelled|canceled|rejected|not completed|insufficient"
)
NOT_YET = re.compile(
    r"(?:will be|to be|can be) (?:debited|credited|charged|deducted|processed|auto-debited|received|sent from)|is scheduled|scheduled for|"
    r"mandate\b.*\b(?:created|registered|set up|approved)|request\b.*\b(?:received|raised)|\binitiated\b"
)
OTP_WORD = r"(?:\botp\b|one[- ]time password|verification code|security code|\bpasscode\b|\bauth(?:entication)? code\b)"
CODE = r"[0-9]{4,8}\b"
OTP_DELIVERY = [
    re.compile(rf"\b{CODE} (?:is|as) (?:your |the |ur )?{OTP_WORD}"),
    re.compile(rf"{OTP_WORD} ?(?:is|:|-|=) ?{CODE}"),
    re.compile(rf"{OTP_WORD} (?:for|to) [^\n]{{0,100}}? is:? {CODE}"),
    re.compile(rf"\b(?:use|enter) (?:the |your )?{OTP_WORD}:? {CODE}"),
]
# Money that is only offered: an imperative or a promise opens the sentence that names it.
OFFER = re.compile(r"^(?:get|win|need) |^you are eligible|\bin [0-9]+ minutes\b")
PENDING = re.compile(r"\brequest for withdrawal\b.*\bpending\b")
PROMO = re.compile(r"pre-?approved|apply now|click here|offer valid|exclusive offer|\bwin\b|instant loan")
# The words the detector has always keyed on (KeywordEventDetector), reduced to "does some rule fire".
EVENT_WORDS = re.compile(
    r"\bstatement\b|\bemis?\b|\bpoints?\b|\bfee\b|\brefund|\brevers(?:ed|al)\b|due (?:on|by|date)|is due|pay(?:able)? by|\bstmt\b|"
    r"\breminder\b|\bspent\b|\bdebited\b|\bwithdrawn\b|\bsent\b|\bpaid\b|\bpurchase\b|\btxn of\b|\btxn rs|\bhas a (?:debit|credit) by\b|\btransaction of\b|"
    r"\bused (?:for|at)\b|\bthank you for using\b|\bwithdrawal\b|\bdebit of\b|"
    r"\bpayment of\b.*\bfor card\b.*\bhas been processed\b|\b(?:to|from) [0-9x*-]+ usd [0-9.]+[+-]|"
    r"\bcharged\b|\bcredited\b|\breceived\b|(?:avl|available) (?:bal|balance|(?:credit )?limit)\b|\bbalance is\b|\boutstanding\b"
)


def sentences(text: str) -> list[str]:
    """8.5: a sentence ends at . ! or ? before a space or the end; not at a dot after rs, inr, no, a/c, ac, acct,
    ref, txn or a single letter (a dot inside a number is never before a space); and at a dot between a digit and a
    letter, where the space was left out."""
    out, start = [], 0
    for m in re.finditer(r"[.!?](?= |$)|(?<=[0-9])\.(?=[A-Za-z])", text):
        i = m.start()
        if text[i] == "." and re.search(r"(?:\b(?:rs|inr|no|a/c|ac|acct|ref|txn)|\b[a-z])$", text[:i].lower()):
            continue
        out.append(text[start : i + 1])
        start = i + 2 if text[i + 1 : i + 2] == " " else i + 1
    if start < len(text):
        out.append(text[start:])
    return out


def masked_tails(text: str) -> set[str]:
    out = set()
    for m in TAIL.finditer(text):
        run = m.group(1)
        if 3 <= len(run) <= 18 and gen.digit_isolated(text, m.start(1), m.end(1)):
            out.add(run)
    return out | {m.group(1) for m in MIDDLE_MASK.finditer(text)}


# 8.5, "The other side of a payment", for the wordings the generator uses.
CARD_OR_ACCOUNT = r"(?:your |the )?(?:credit card|debit card|card|a/c|account)\b"
OTHER_SIDE = [
    re.compile(rf"\breceived\b.* (?:from|via|using|by) {CARD_OR_ACCOUNT}"),
    re.compile(r"\breceived (?:for|towards|against) (?:your )?(?:a/c|account)\b(?!.*\b(?:neft|imps|rtgs)\b)"),
    re.compile(rf"\b(?:paid|sent) (?:to|towards) {CARD_OR_ACCOUNT}"),
    re.compile(rf"\bbill paid\b.* (?:for|to|towards) {CARD_OR_ACCOUNT}"),
    re.compile(r"\b(?:consumer|customer|policy|order) (?:no\.?|id) x+[0-9]"),
    re.compile(r"\bcredited to your (?:wallet|loan|gift card|policy|folio)\b"),
    re.compile(r"\busing your gift card\b|\bwithdrawal of\b.* from your folio\b"),
]


# Shops of the fixtures named with a word that decides elsewhere (8.5, "Names"): a name decides nothing.
NAMES = re.compile(r"\bat (?:declined cafe|failed state books|win big games|apply now store)\b")


# 8.5, "Wallets": money moved in a wallet, with no ending but the wallet's own, is never kept.
WALLET_MOVED = re.compile(r"\b(?:credited to|deposited in) your (?:[a-z]+ ){0,4}wallet\b")
WALLET_NUMBER = re.compile(r"\bwallet (?:a/c )?[x*]+[0-9]+")


# 8.5: money back told under a condition is not yet; money back that came overrides a failed marker.
CONDITIONAL = re.compile(r"^(?:if|once|in case) .*\b(?:credited|refunded)\b|\b(?:credited|refunded)\b.* if the\b|\bis (?:credited|refunded)\b.* on cancellation\b")
CAME_BACK = re.compile(r"(?<!be )\b(?:credited|refunded|reversed)\b")


def reference_gate(body: str) -> bool:
    t = NAMES.sub("at a shop", body.lower())
    if any(p.search(t) for p in OTP_DELIVERY):
        return False
    # An offer's line after a payment from the card or account hides nothing; an offer is not admitted.
    if PROMO.search(t) and not any(OUT.search(s) and MONEY.search(s) and masked_tails(s) and not PROMO.search(s) for s in sentences(t)):
        return False
    if any(p.search(s) for s in sentences(t) for p in OTHER_SIDE):
        return False
    stated = [s for s in sentences(t) if VERB.search(s)]
    if stated and all(OFFER.search(s) or PENDING.search(s) for s in stated):
        return False
    # A marker counts unless another money sentence states a completed payment.
    money = [re.split(r", if ", s)[0] for s in sentences(t) if MONEY.search(s)]
    came_back = any(CAME_BACK.search(s) and not CONDITIONAL.search(s) for s in sentences(t))
    clean = [s for s in money if (came_back or not FAILED.search(s)) and not NOT_YET.search(s) and not CONDITIONAL.search(s)]
    if len(clean) < len(money) and not any(VERB.search(s) for s in clean):
        return False
    return bool(MONEY.search(t) and VERB.search(t) and masked_tails(t) and INSTRUMENT_WORD.search(t))


def all_cases():
    for group, cases in gen.build().items():
        for i, case in enumerate(cases):
            yield group, case, case.to_json(group, i + 1)


class Determinism(unittest.TestCase):
    def test_two_runs_are_identical(self):
        self.assertEqual(gen.render_all(), gen.render_all())

    def test_checked_in_files_are_current(self):
        self.assertEqual(gen.main(["--check"]), 0)

    def test_check_fails_on_a_changed_a_missing_and_an_extra_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            self.assertEqual(gen.main(["--out", tmp]), 0)
            self.assertEqual(gen.main(["--check", "--out", tmp]), 0)
            target = out / "headers.json"
            original = target.read_text(encoding="utf-8")
            target.write_text(original.replace("NWBANK", "NWBANQ", 1), encoding="utf-8")
            self.assertEqual(gen.main(["--check", "--out", tmp]), 1)
            target.unlink()
            self.assertEqual(gen.main(["--check", "--out", tmp]), 1)
            target.write_text(original, encoding="utf-8")
            (out / "extra.json").write_text("{}", encoding="utf-8")
            self.assertEqual(gen.main(["--check", "--out", tmp]), 1)

    def test_rng_is_the_documented_splitmix64(self):
        rng = gen.Rng("x")
        rng.state = 0
        # First outputs of SplitMix64 from state 0 (the reference implementation's test vector).
        self.assertEqual([rng.next() for _ in range(3)], [0xE220A8397B1DCDAF, 0x6E789E6AA1B965F4, 0x06C45D188009454F])


class Format(unittest.TestCase):
    def test_shape_ids_and_size(self):
        files = gen.render_all()
        self.assertEqual(set(files), {name + ".json" for name in gen.GROUPS})
        ids = []
        for name, text in files.items():
            doc = json.loads(text)
            self.assertEqual(list(doc), ["fixture_format", "generator", "group", "cases"])
            self.assertEqual(doc["fixture_format"], 1)
            self.assertEqual(doc["generator"], {"seed": 20261225, "version": 1})
            self.assertEqual(doc["group"] + ".json", name)
            for case in doc["cases"]:
                self.assertEqual(list(case), ["id", "header", "directory", "received_at", "body", "expected"])
                self.assertEqual(
                    list(case["expected"]), ["header", "verdict", "admitted", "likely_event", "stored", "structural"]
                )
                self.assertTrue(case["id"].startswith(doc["group"] + "-"))
                self.assertRegex(case["id"], r"^[a-z0-9-]+$")
                ids.append(case["id"])
        self.assertEqual(len(ids), len(set(ids)))
        self.assertGreaterEqual(len(ids), 880)


class Headers(unittest.TestCase):
    def test_spec_examples(self):
        # template-format.md 5.1
        self.assertEqual(gen.parse_header("AD-HDFCBK-S"), ("HDFCBK", "S"))
        self.assertEqual(gen.parse_header("VM-ICICIT"), ("ICICIT", None))
        self.assertEqual(gen.parse_header("jd-axisbk-t"), ("AXISBK", "T"))
        self.assertEqual(gen.parse_header("AD-HDFCBK-X"), ("HDFCBK", "X"))
        self.assertEqual(gen.parse_header("JM-HDFC-BK"), ("HDFCBK", None))
        self.assertIsNone(gen.parse_header("+919000000001"))
        self.assertIsNone(gen.parse_header(""))
        self.assertIsNone(gen.parse_header("-S"))

    def test_verdict_table(self):
        body = gen.HEADER_GROUP_BODY
        e = lambda header, directory: gen.expect(header, directory, body)  # noqa: E731
        self.assertEqual(e("9000000001", "none")["verdict"], "rejected_unregistered")
        self.assertEqual(e("AD-NWBANK-P", "listed")["verdict"], "rejected_promotional")
        for directory in gen.KNOWN:
            self.assertEqual(e("AD-NWBANK-G", directory)["verdict"], "known")
            self.assertIsNone(e("NWBANK", directory)["admitted"])
        self.assertEqual(e("AD-NWBANK-G", "none")["verdict"], "rejected_unregistered")
        self.assertEqual(e("AD-NWBANK-X", "none")["verdict"], "unknown")
        self.assertIs(e("AD-NWBANK-X", "none")["admitted"], True)

    def test_matrix_is_complete(self):
        seen = Counter()
        for group, case, js in all_cases():
            if group != "headers" or case.slug.startswith("not-a-business"):
                continue
            seen[case.slug] += 1
            parsed = gen.parse_header(case.header)
            self.assertIsNotNone(parsed, case.header)
        self.assertEqual(len(seen), 2 * 4 * 6 * 2)
        self.assertEqual(set(seen.values()), {1})

    def test_same_text_under_any_header_variant_of_one_key(self):
        by_key = {}
        for group, case, js in all_cases():
            e = js["expected"]
            if e["header"] is None or e["verdict"].startswith("rejected"):
                continue
            key = (e["header"]["key"], case.directory, case.body.text)
            rest = {k: v for k, v in e.items() if k != "header"}
            self.assertEqual(by_key.setdefault(key, rest), rest, js["id"])

    def test_promotional_and_personal_never_stored(self):
        promotional = 0
        for _, case, js in all_cases():
            e = js["expected"]
            if e["header"] and e["header"]["category"] == "P":
                promotional += 1
                self.assertEqual((e["verdict"], e["stored"]), ("rejected_promotional", False))
            if e["header"] is None or not re.search("[A-Z]", e["header"]["key"]):
                self.assertEqual((e["verdict"], e["stored"]), ("rejected_unregistered", False))
        self.assertGreaterEqual(promotional, 16)


class Bodies(unittest.TestCase):
    def test_gate_agrees_with_the_reference_rules(self):
        for group, case, js in all_cases():
            self.assertEqual(case.body.gate, reference_gate(case.body.text), f"{js['id']}: {case.body.text}")

    def test_likely_events_carry_a_detector_word_and_no_negative_marker(self):
        for group, case, js in all_cases():
            t = case.body.text.lower()
            if case.body.meta.get("kind") == "negative":
                continue
            if WALLET_MOVED.search(t) and not masked_tails(WALLET_NUMBER.sub("", t)):
                self.assertFalse(case.body.event, js["id"])
                continue
            self.assertTrue(case.body.event, js["id"])
            self.assertTrue(EVENT_WORDS.search(t), js["id"])
            if group not in ("footers", "bank-alerts"):  # there the marker is the footer's
                self.assertFalse(FAILED.search(t) or NOT_YET.search(t), f"{js['id']}: {t}")
            self.assertFalse(any(p.search(t) for p in OTP_DELIVERY), js["id"])
            if group != "bank-alerts":
                self.assertFalse(PROMO.search(t), js["id"])

    def test_negatives_store_nothing(self):
        n = 0
        for group, case, js in all_cases():
            if group != "negatives":
                continue
            n += 1
            e = js["expected"]
            self.assertFalse(e["stored"], js["id"])
            self.assertFalse(e["likely_event"], js["id"])
            self.assertIsNone(e["structural"], js["id"])
            if e["verdict"] == "unknown":
                self.assertIs(e["admitted"], False, js["id"])
        self.assertGreaterEqual(n, 80)

    def test_every_failed_and_not_yet_marker_of_the_spec_has_a_case(self):
        texts = " | ".join(case.body.text.lower() for group, case, _ in all_cases() if group == "negatives")
        for marker in (
            "declined", "failed", "unsuccessful", "not successful", "not processed", "could not be", "couldn't be",
            "unable to", "was blocked", "is blocked", "cancelled", "canceled", "rejected", "not completed",
            "insufficient", "will be debited", "will be credited", "will be charged", "will be deducted",
            "will be processed", "will be auto-debited", "to be debited", "is scheduled", "scheduled for",
            "mandate created", "registered", "set up", "approved", "is received", "request raised", "initiated",
            "if the order is cancelled", "in case of cancellation", "once the return", "if debited",
            "otp", "pre-approved",
        ):  # fmt: skip
            self.assertIn(marker, texts)

    def test_structural_answers_follow_template_format_sections_3_and_4(self):
        required = {
            "spend": {"amount"}, "refund": {"amount"}, "payment_received": {"amount"},
            "statement_generated": {"total_due"}, "due_reminder": {"due_date"}, "balance_update": set(),
        }  # fmt: skip
        money = {"spend", "refund", "payment_received"}
        seen_types = Counter()
        for _, case, js in all_cases():
            st = js["expected"]["structural"]
            if st is None:
                continue
            f, kind = st["fields"], st["event_type"]
            seen_types[kind] += 1
            self.assertLessEqual(required[kind], set(f), js["id"])
            tail = {"card_last4", "account_suffix"} & set(f)
            self.assertLessEqual(len(tail), 1, js["id"])
            if kind in money or kind == "balance_update":
                self.assertEqual(len(tail), 1, js["id"])
            self.assertEqual(st["rail"] is not None, kind in money, js["id"])
            if st["rail"] == "atm":
                self.assertEqual((kind, st["funding_source"]), ("spend", "bank_account"), js["id"])
            if st["funding_source"] == "credit_card":
                self.assertFalse({"account_suffix", "available_balance"} & set(f), js["id"])
            else:
                self.assertEqual(st["funding_source"], "bank_account")
                self.assertFalse(
                    {"available_limit", "total_outstanding", "total_due", "minimum_due", "statement_date", "due_date"}
                    & set(f),
                    js["id"],
                )
            if "currency" in f:  # 8.8: only where the message has no rupees for the same sum
                self.assertEqual(js["id"].split("-")[:2], ["other", "currencies"])
                self.assertRegex(f["currency"], r"^[A-Z]{3}$")
                self.assertNotEqual(f["currency"], "INR")
        self.assertEqual(set(seen_types), set(required))

    def test_tails_are_the_only_masked_runs_and_convert_by_7_1(self):
        for _, case, js in all_cases():
            st = case.body.structural
            if st is None:
                continue
            tails = masked_tails(case.body.text.lower())
            raw = case.body.raws.get("card_last4") or case.body.raws.get("account_suffix")
            if case.slug.startswith("upi-two-endings"):  # the user's side is the one called "your"
                self.assertEqual(len(tails), 2, js["id"])
                self.assertRegex(case.body.text, rf"[Yy]our a/c (?:no\. )?X+{raw}\b", js["id"])
            elif case.slug.startswith(("two-endings", "own-transfer")):  # the first; the other is where it went or came from
                self.assertEqual(len(tails), 2, js["id"])
                self.assertRegex(case.body.text, rf"^[^@]*?A/c [0-9X*-]*{raw}\b.* (?:to|from) (?:the )?(?:TDWT )?A/c [X*]+[0-9]+", js["id"])
            elif case.slug in gen.NO_MASK:
                self.assertEqual(tails, set(), js["id"])
                self.assertRegex(case.body.text, rf"(?:Card|Sent Rs\.500\.00 from Northwind Bank A/c) {raw} ", js["id"])
            else:
                self.assertEqual(tails, {raw} if raw else set(), js["id"])
            if raw:
                value = st["fields"].get("card_last4") or st["fields"].get("account_suffix")
                self.assertTrue(raw.endswith(value), js["id"])
        self.assertEqual(gen._last4("65431"), "5431")
        self.assertEqual(gen._acct("778"), "778")
        self.assertEqual(gen._acct("600112345678"), "5678")

    def test_merchant_reads_one_way_only(self):
        """In the main clause the party follows the only cue word of its kind and runs to an ending 8.6 lists."""
        ends = (" on ", " ref", " upi", " avl", " bal", " not you")
        checked = 0
        for group, case, js in all_cases():
            st = case.body.structural
            # The alerts are written as banks write them, not composed to be easy; their answers are by hand.
            if group in ("bank-alerts", "other-currencies", "no-currency-mark") or st is None or st["event_type"] not in ("spend", "refund", "payment_received"):
                continue
            amount = case.body.raws["amount"]
            main = [s for s in sentences(case.body.text) if gen.literal_and_isolated(s, amount)][0]
            cues = ("from", "by") if st["event_type"] == "payment_received" else ("at", "to", "towards", "for")
            found = re.findall(rf"\b(?:{'|'.join(cues)})\b", main.lower())
            merchant = st["fields"].get("merchant")
            if merchant is None:
                self.assertEqual(found, [], f"{js['id']}: {main}")
                continue
            checked += 1
            self.assertEqual(len(found), 1, f"{js['id']}: {main}")
            after = main.split(f" {found[0]} {merchant}", 1)
            self.assertEqual(len(after), 2, js["id"])
            rest = after[1].lower()
            self.assertTrue(rest.startswith(ends) or rest == ".", f"{js['id']}: {main}")
        self.assertGreater(checked, 150)

    def test_sentence_split(self):
        self.assertEqual(sentences("Rs. 50 paid. A/c no. XX778 ok? Yes."), ["Rs. 50 paid.", "A/c no. XX778 ok?", "Yes."])
        self.assertEqual(sentences("Paid 50 INR. Bal 1,234.56 INR."), ["Paid 50 INR. Bal 1,234.56 INR."])

    def test_amounts(self):
        self.assertEqual(gen.paise("1,234.56"), 123456)
        self.assertEqual(gen.paise("50"), 5000)
        self.assertEqual(gen.paise("7,00,000.00"), 70000000)
        self.assertEqual(gen.paise("500.5"), 50050)
        with self.assertRaises(ValueError):
            gen.paise("1,2")
        for number, value in (("25", 2500), ("14,50", 1450), ("14.50", 1450), ("1.234,56", 123456), ("5,000", 500000)):
            self.assertEqual(gen.hundredths(number), value)
        with self.assertRaises(ValueError):
            gen.hundredths("1.2")

    def test_dates_and_times_render(self):
        self.assertEqual(gen.render_date("dd-MMM-yy", (2026, 11, 5)), "05-Nov-26")
        self.assertEqual(gen.render_date("ddMMMyyyy", (2027, 1, 28)), "28Jan2027")
        self.assertEqual(gen.render_date("yyyy-MM-dd", (2026, 11, 5)), "2026-11-05")
        self.assertEqual(gen.render_date("dd MMM", (2026, 11, 5)), "05 Nov")
        self.assertEqual(gen.render_time("hh:mm a", (21, 47, 30)), ("09:47 PM", "21:47:00"))
        self.assertEqual(gen.render_time("HH:mm:ss", (9, 5, 7)), ("09:05:07", "09:05:07"))


class Coverage(unittest.TestCase):
    def test_every_value_of_every_grammar_is_used(self):
        seen = {k: set() for k in ("verb", "wording", "order", "style", "number_form", "ending", "footer", "bill")}
        flags = Counter()
        pairs = set()
        for _, case, _ in all_cases():
            meta = case.body.meta
            for k in seen:
                if k in meta:
                    seen[k].add(meta[k])
            if meta.get("kind") == "transaction":
                pairs.add((meta["verb"], meta["wording"], meta["order"]))
                for flag in ("date", "time", "balance", "merchant", "ref", "vpa", "sign_off"):
                    flags[(flag, bool(meta.get(flag)))] += 1
        self.assertEqual(seen["verb"], set(gen.VERBS))
        self.assertEqual(seen["wording"], set(gen.WORDINGS))
        self.assertEqual(seen["order"], set(gen.ORDERS))
        self.assertEqual(seen["style"], {s.name for s in gen.STYLES})
        self.assertEqual(seen["number_form"], set(gen.NUMBER_FORMS))
        self.assertEqual(seen["ending"], set(gen.CARD_ENDING_NAMES) | set(gen.ACCT_ENDING_NAMES) | {"none"})
        self.assertEqual(seen["footer"], set(gen.FOOTERS))
        self.assertEqual(seen["bill"], set(gen.BILL_KINDS))
        for verb, spec in gen.VERBS.items():
            for wording in spec["wordings"]:
                for order in gen._orders_for(verb):
                    self.assertIn((verb, wording, order), pairs)
        for flag in ("date", "time", "balance", "merchant", "ref", "vpa", "sign_off"):
            self.assertGreater(flags[(flag, True)], 5, flag)
            self.assertGreater(flags[(flag, False)], 5, flag)

    def test_every_date_and_time_format_of_8_6_is_used(self):
        bodies = [case.body.text for _, case, _ in all_cases() if case.body.structural]
        for fmt in gen.DATE_FORMATS_ANYWHERE + gen.DATE_FORMATS_SENTENCE_END:
            shown = {gen.render_date(fmt, ymd) for ymd in ((2026, 11, 5), (2027, 1, 28))}
            self.assertTrue(any(s in b for b in bodies for s in shown), fmt)
        for fmt in gen.TIME_FORMATS:
            shown = {gen.render_time(fmt, hms)[0] for hms in ((9, 5, 7), (21, 47, 30))}
            self.assertTrue(any(s in b for b in bodies for s in shown), fmt)


class SyntheticOnly(unittest.TestCase):
    ALLOWED_LONG_RUNS = {
        "4321", "9087", "5566", "65431", "12345", "600112345678", "700298765431", "18000000002", "9000000001",
        "919000000001", "919000000002", "1234", "2400", "2026", "2027",
    }  # fmt: skip
    ALLOWED_NAMES = {"Northwind Bank", "Tidewater Bank", "Meridian Bank", "Lakeshore Bank"}

    def test_digits_come_from_template_format_9_3_and_the_synthetic_phone_range(self):
        for _, case, js in all_cases():
            for run in re.findall(r"[0-9]{4,}", js["header"] + " " + js["body"]):
                self.assertIn(run, self.ALLOWED_LONG_RUNS, js["id"])

    def test_names_are_the_invented_ones(self):
        self.assertEqual({b for b in gen.BANK_OF_KEY.values() if b}, self.ALLOWED_NAMES)
        self.assertEqual(set(gen.SHOPS + gen.PEOPLE), {"ACME STORE", "Blue Kettle Cafe", "Blue Kettle Cafe Pvt Ltd", "TEST USER", "Sample Person"})
        for _, case, js in all_cases():
            m = re.search(r" - ([A-Z][a-z]+ Bank)$", js["body"])
            if m:
                self.assertIn(m.group(1), self.ALLOWED_NAMES)
                self.assertEqual(gen.BANK_OF_KEY[js["expected"]["header"]["key"]], m.group(1))


if __name__ == "__main__":
    unittest.main()
