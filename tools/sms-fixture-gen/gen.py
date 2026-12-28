#!/usr/bin/env python3
"""Generates docs/specs/fixtures/generic/: a matrix of synthetic bank SMS for the "any bank, any card" rules.

Contract: docs/specs/phone-data-model.md 8.5 (sender admission), 8.6 (structural extractor, "Conformance") and
docs/specs/template-format.md 5.1, 7.1. Every message is composed here from invented bank and shop names and the
sample digits of template-format.md 9.3; nothing is copied from a real SMS. The expected values are known by
construction (the generator knows which parts it put in), not computed by a second parser.

    python3 tools/sms-fixture-gen/gen.py            write the fixture files
    python3 tools/sms-fixture-gen/gen.py --check    fail when the checked-in files differ from a fresh run

Standard library only. The output depends on SEED and VERSION alone: the random numbers come from the small
generator below, not from the `random` module, whose helpers have changed between Python versions.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path

SEED = 20261225
VERSION = 1
FIXTURE_FORMAT = 1

ROOT = Path(__file__).resolve().parents[2]
OUT_DIR = ROOT / "docs" / "specs" / "fixtures" / "generic"

DIRECTORIES = ("listed", "template", "learned", "none")
KNOWN = ("listed", "template", "learned")

# ---------------------------------------------------------------- random numbers

_MASK = (1 << 64) - 1


class Rng:
    """SplitMix64, seeded from the fixture seed and a label, so each group has its own stream."""

    def __init__(self, label: str) -> None:
        digest = hashlib.sha256(f"{SEED}/{VERSION}/{label}".encode()).digest()
        self.state = int.from_bytes(digest[:8], "big")

    def next(self) -> int:
        self.state = (self.state + 0x9E3779B97F4A7C15) & _MASK
        z = self.state
        z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & _MASK
        z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & _MASK
        return z ^ (z >> 31)

    def below(self, n: int) -> int:
        return self.next() % n

    def pick(self, values):
        return values[self.below(len(values))]

    def chance(self, num: int, den: int) -> bool:
        return self.below(den) < num

    def shuffled(self, values) -> list:
        out = list(values)
        for i in range(len(out) - 1, 0, -1):
            j = self.below(i + 1)
            out[i], out[j] = out[j], out[i]
        return out


class Cycle:
    """Hands out values in shuffled rounds, so every value of a grammar is used about equally often."""

    def __init__(self, rng: Rng, values) -> None:
        self.rng = rng
        self.values = list(values)
        self.queue: list = []

    def __call__(self, ok=None):
        for _ in range(3):
            for i, v in enumerate(self.queue):
                if ok is None or ok(v):
                    return self.queue.pop(i)
            self.queue.extend(self.rng.shuffled(self.values))
        raise ValueError("no value of the cycle is allowed here")


# ---------------------------------------------------------------- vocabulary (invented names, 9.3 digits)

BANK_OF_KEY = {
    "NWBANK": "Northwind Bank",
    "TDWTRB": "Tidewater Bank",
    "MRDNBK": "Meridian Bank",
    "LKSHOR": "Lakeshore Bank",
    "ZZTEST": None,
}
# Raw registered headers used outside the header group. TDW-TRB is the inner-hyphen form of TDWTRB.
BODY_RAW_KEYS = ("NWBANK", "TDWTRB", "TDW-TRB", "MRDNBK", "LKSHOR", "ZZTEST")
PREFIXES = ("AD", "VM", "JD", "BX", "TM")

SHOPS = ("ACME STORE", "Blue Kettle Cafe", "Blue Kettle Cafe Pvt Ltd")
PEOPLE = ("TEST USER", "Sample Person")
VPAS = ("merchant01@ybl", "sample.payee-2@oksbi")
REFS = ("600112345678", "700298765431")
CARD_DIGITS = ("4321", "9087")
HELPLINE = "18000000002"

# Sample sets A and B of template-format.md 9.3: (date, time, received_at just after it).
MOMENTS = {
    "A": ((2026, 11, 5), (9, 5, 7), "2026-11-05T09:06:00+05:30"),
    "B": ((2027, 1, 28), (21, 47, 30), "2027-01-28T21:48:00+05:30"),
}
# Bills: (due date, statement date, received_at between the two).
BILL_MOMENTS = {
    "A": ((2026, 11, 5), (2026, 10, 16), "2026-10-18T10:00:00+05:30"),
    "B": ((2027, 1, 28), (2027, 1, 8), "2027-01-10T10:00:00+05:30"),
}

MONTHS = ("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

# The fixed date and time lists of phone-data-model.md 8.6. A format with a space or without a year is used
# only where the date ends its sentence and no time follows, so the date can be read one way only.
DATE_FORMATS_ANYWHERE = (
    "dd-MM-yy", "dd-MM-yyyy", "dd/MM/yy", "dd/MM/yyyy", "dd-MMM-yy", "dd-MMM-yyyy",
    "ddMMMyy", "ddMMMyyyy", "yyyy-MM-dd", "dd.MM.yy", "dd.MM.yyyy",
)  # fmt: skip
DATE_FORMATS_SENTENCE_END = ("dd MMM yyyy", "dd MMM yy", "dd MMM", "dd-MMM")
TIME_FORMATS = ("HH:mm:ss", "HH:mm", "hh:mm a", "hh:mm:ss a")


def render_date(fmt: str, ymd) -> str:
    y, m, d = ymd
    out = fmt.replace("yyyy", f"{y:04d}").replace("yy", f"{y % 100:02d}")
    out = out.replace("dd", f"{d:02d}")
    # MMM before MM: the month name holds no further token letters once it is in place.
    if "MMM" in out:
        return out.replace("MMM", MONTHS[m - 1])
    return out.replace("MM", f"{m:02d}")


def render_time(fmt: str, hms) -> tuple[str, str]:
    """Returns (text, value). The value has seconds 00 when the format has none (template-format.md 7.1)."""
    h, mi, s = hms
    has_s = "ss" in fmt
    if "a" in fmt:
        h12 = h % 12 or 12
        text = f"{h12:02d}:{mi:02d}" + (f":{s:02d}" if has_s else "") + (" AM" if h < 12 else " PM")
    else:
        text = f"{h:02d}:{mi:02d}" + (f":{s:02d}" if has_s else "")
    return text, f"{h:02d}:{mi:02d}:{s if has_s else 0:02d}"


def iso(ymd) -> str:
    return f"{ymd[0]:04d}-{ymd[1]:02d}-{ymd[2]:02d}"


# ---------------------------------------------------------------- amounts


@dataclass(frozen=True)
class Style:
    """How a money figure is written: the currency mark, where it stands, and the space between."""

    mark: str
    trailing: bool
    space: bool

    @property
    def name(self) -> str:
        mark = {"Rs.": "rs_dot", "Rs": "rs", "INR": "inr", "₹": "rupee"}[self.mark]
        return ("trailing_" if self.trailing else "") + mark + ("_space" if self.space else "")

    def fig(self, number: str) -> str:
        gap = " " if self.space else ""
        return f"{number}{gap}{self.mark}" if self.trailing else f"{self.mark}{gap}{number}"


STYLES = tuple(
    Style(mark, trailing, space)
    for mark, trailing in (("Rs.", False), ("Rs", False), ("INR", False), ("₹", False), ("INR", True))
    for space in (False, True)
)
PLAIN_STYLE = STYLES[0]  # Rs.500

NUMBER_FORMS = {
    "no_decimals": ("50", "125", "2400"),
    "two_decimals": ("50.00", "1234.56", "2400.00"),
    "indian_grouping": ("1,23,456", "7,00,000.00"),
    "western_grouping": ("1,234.56", "2,400", "123,456", "700,000.00"),
}
BALANCE_NUMBERS = ("98,765.43", "7,00,000.00")
BILL_NUMBERS = (("1,234.56", "50"), ("2,400", "125"), ("98,765.43", "2,400"), ("7,00,000.00", "1,234.56"))

_AMOUNT_RE = re.compile(r"(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)(?:\.[0-9]{1,2})?|\.[0-9]{2}")


def paise(number: str) -> int:
    """template-format.md 7.1, amount, and the cents with no digit before the point of 8.4."""
    if not _AMOUNT_RE.fullmatch(number):
        raise ValueError(f"not an amount: {number}")
    whole, _, frac = number.replace(",", "").partition(".")
    return int(whole or 0) * 100 + (int(frac) * (10 if len(frac) == 1 else 1) if frac else 0)


def hundredths(number: str) -> int:
    """A figure in another currency (phone-data-model.md 8.8), for the unambiguous ways the fixtures write one."""
    if re.fullmatch(r"\.[0-9]{2}", number):
        return int(number[1:])
    m = re.fullmatch(r"([0-9]{1,3}(?:[.,][0-9]{3})*)(?:[.,]([0-9]{2}))?", number)
    if not m:
        raise ValueError(f"not a figure: {number}")
    return int(re.sub(r"[.,]", "", m.group(1))) * 100 + int(m.group(2) or 0)


# ---------------------------------------------------------------- instrument tails


@dataclass(frozen=True)
class Ending:
    """A masked tail as printed. `raw` is the whole digit run, `value` its conversion (7.1)."""

    name: str
    kind: str  # card | acct | none
    text: str
    raw: str
    value: str


def _last4(raw: str) -> str:
    return raw[-4:]


def _acct(raw: str) -> str:
    return raw if len(raw) <= 6 else raw[-4:]


def card_endings() -> list[Ending]:
    out = []
    for name, shape in (("xx", "XX{}"), ("x", "x{}"), ("star", "*{}"), ("star2", "**{}"),
                        ("ending", "ending {}"), ("ending_with", "ending with {}")):  # fmt: skip
        for digits in CARD_DIGITS:
            out.append(Ending(name, "card", shape.format(digits), digits, digits))
    # A bank that prints five digits of the card: the card is still known by the last four.
    out.append(Ending("five_digits", "card", "XX65431", "65431", _last4("65431")))
    out.append(Ending("five_digits", "card", "ending 12345", "12345", _last4("12345")))
    return out


def acct_endings() -> list[Ending]:
    return [
        Ending("acct_xx3", "acct", "XX778", "778", _acct("778")),
        Ending("acct_no_masked", "acct", "no. XXXXXXXX5566", "5566", _acct("5566")),
        Ending("acct_16_chars", "acct", "XXXXXXXXXXXX5566", "5566", _acct("5566")),
        Ending("acct_xx", "acct", "XX5566", "5566", _acct("5566")),
        Ending("acct_star", "acct", "*5566", "5566", _acct("5566")),
        Ending("acct_ending", "acct", "ending 5566", "5566", _acct("5566")),
        Ending("acct_long_run", "acct", "XX600112345678", "600112345678", _acct("600112345678")),
    ]


NO_ENDING = Ending("none", "none", "", "", "")
CARD_ENDINGS = card_endings()
ACCT_ENDINGS = acct_endings()
CARD_ENDING_NAMES = tuple(dict.fromkeys(e.name for e in CARD_ENDINGS))
ACCT_ENDING_NAMES = tuple(e.name for e in ACCT_ENDINGS)


def instrument(inst: str, ending: Ending) -> str:
    """The instrument as worded: 'credit card XX4321', 'A/c no. XXXXXXXX5566', 'your debit card'."""
    word = {"credit": "credit card", "debit": "debit card", "bare": "card", "acct": "A/c"}[inst]
    return f"your {word}" if ending.kind == "none" else f"{word} {ending.text}"


def cap(text: str) -> str:
    return text[0].upper() + text[1:]


# ---------------------------------------------------------------- message bodies


@dataclass
class Body:
    """One message and what the rules must make of it, known from how it was put together.

    gate:   the admission gate of 8.5 passes (asked only for a sender in no directory).
    event:  the event detector says "likely event" for a sender the phone knows.
    learned: a learned sender's message passes the body test of 8.5: the gate's, or a bill or balance. None: as gate.
    structural: the structural extractor's answer (8.6), or None when it must decline.
    raws:   field -> the printed substring a digit value was read from; used only by the self-check.
    """

    text: str
    gate: bool
    event: bool
    structural: dict | None = None
    raws: dict = field(default_factory=dict)
    moment: str = "A"
    meta: dict = field(default_factory=dict)
    learned: bool | None = None

    @property
    def kept_from_learned(self) -> bool:
        return self.gate if self.learned is None else self.learned


def structural(event_type: str, rail: str | None, funding: str, fields: dict) -> dict:
    return {"event_type": event_type, "rail": rail, "funding_source": funding, "fields": fields}


FOOTERS = {
    "none": None,
    "not_you": f"Not you? Call {HELPLINE}.",
    "never_share": "Never share your OTP or PIN with anyone.",
}

# Rail and funding wording (template-format.md 4). `via` is printed after the instrument or the verb.
WORDINGS = {
    "credit_card": dict(inst="credit", rail="card", funding="credit_card", via=None, ref=None),
    "debit_card": dict(inst="debit", rail="card", funding="bank_account", via=None, ref=None),
    "account": dict(inst="acct", rail="other", funding="bank_account", via=None, ref=None),
    "upi_account": dict(inst="acct", rail="upi", funding="bank_account", via="UPI", ref="always"),
    "upi_credit_card": dict(inst="credit", rail="upi", funding="credit_card", via="UPI", ref="always"),
    "neft": dict(inst="acct", rail="bank_transfer", funding="bank_account", via="NEFT", ref="sometimes"),
    "imps": dict(inst="acct", rail="bank_transfer", funding="bank_account", via="IMPS", ref="sometimes"),
    "atm_account": dict(inst="acct", rail="atm", funding="bank_account", via="ATM", ref=None),
    "atm_debit_card": dict(inst="debit", rail="atm", funding="bank_account", via="ATM", ref=None),
}

_SPEND_ALL = ("credit_card", "debit_card", "account", "upi_account", "upi_credit_card", "neft", "imps")
_IN = ("account", "upi_account", "neft", "imps", "credit_card")
_BACK = ("credit_card", "debit_card", "account", "upi_account", "upi_credit_card")

# Verb -> event type, the preposition before the instrument, and the words that introduce the other party.
# In a spend or refund only "at", "to", "towards" and "for" introduce the merchant, in a payment received only
# "from" and "by" (8.6). So each sentence uses exactly one of those words, and only before the party.
VERBS = {
    "spent": dict(type="spend", prep=("on", "from"), cues=("at",),
                  wordings=("credit_card", "debit_card", "account", "upi_account", "upi_credit_card")),
    "debited": dict(type="spend", prep=("from", "from"), cues=("to", "at", "for", "towards"), wordings=_SPEND_ALL),
    "paid": dict(type="spend", prep=("using", "from"), cues=("to", "towards"), wordings=_SPEND_ALL),
    "sent": dict(type="spend", prep=("from", "from"), cues=("to",), wordings=("account", "upi_account", "neft", "imps")),
    "withdrawn": dict(type="spend", prep=("using", "from"), cues=(), wordings=("atm_account", "atm_debit_card")),
    "purchase": dict(type="spend", prep=("on", "on"), cues=("at",),
                     wordings=("credit_card", "debit_card", "upi_credit_card")),
    "credited": dict(type="payment_received", prep=("to", "to"), cues=("from", "by"), wordings=_IN),
    "received": dict(type="payment_received", prep=("on", "in"), cues=("from",), wordings=_IN),
    "refunded": dict(type="refund", prep=("on", "in"), cues=("at",), wordings=_BACK),
    "reversed": dict(type="refund", prep=("on", "in"), cues=("at",), wordings=_BACK),
}  # fmt: skip
ORDERS = ("amount_first", "ending_first", "merchant_first")

BANK_BALANCE_LABELS = (("Avl bal", "available_balance"), ("Available balance", "available_balance"),
                       ("Bal", "available_balance"))  # fmt: skip
CREDIT_BALANCE_LABELS = (("Avl limit", "available_limit"), ("Available limit", "available_limit"),
                         ("Total outstanding", "total_outstanding"))  # fmt: skip
# Labels that may follow the merchant without a full stop: " avl" and " bal" end a merchant name (8.6).
SAME_SENTENCE_LABELS = ("Avl bal", "Bal", "Avl limit")


class Sampler:
    """The independent grammars of one group, each handed out in shuffled rounds."""

    def __init__(self, label: str) -> None:
        self.rng = Rng(label)
        c = lambda values: Cycle(self.rng, values)  # noqa: E731
        self.style = c(STYLES)
        self.number_form = c(tuple(NUMBER_FORMS))
        self.numbers = {form: c(values) for form, values in NUMBER_FORMS.items()}
        self.card_ending = c(CARD_ENDINGS)
        self.acct_ending = c(ACCT_ENDINGS)
        self.shop = c(SHOPS)
        self.person = c(PEOPLE)
        self.date_any = c(DATE_FORMATS_ANYWHERE)
        self.date_all = c(DATE_FORMATS_ANYWHERE + DATE_FORMATS_SENTENCE_END)
        self.time_format = c(TIME_FORMATS)
        self.footer = c(tuple(FOOTERS))
        self.moment = c(("A", "B"))
        self.ref = c(REFS)
        self.vpa = c(VPAS)
        self.bank_label = c(BANK_BALANCE_LABELS)
        self.credit_label = c(CREDIT_BALANCE_LABELS)
        self.balance_number = c(BALANCE_NUMBERS)
        self.bill_numbers = c(BILL_NUMBERS)
        self.directory = c(("none", "none", "none", "listed", "template", "learned"))
        self.directory_even = c(DIRECTORIES)
        self.known = c(KNOWN)
        self.prefix = c((None,) + PREFIXES)
        self.raw_key = c(BODY_RAW_KEYS)
        self.suffix = c((None, "S", "T", "X"))
        self.cues = {verb: c(spec["cues"]) for verb, spec in VERBS.items() if spec["cues"]}

    def ending(self, inst: str) -> Ending:
        return self.acct_ending() if inst == "acct" else self.card_ending()

    def number(self, form: str | None = None) -> tuple[str, str]:
        form = form or self.number_form()
        return form, self.numbers[form]()

    def header(self) -> str:
        """A header variant that is neither promotional nor a government notice."""
        return header_text(self.prefix(), self.raw_key(), self.suffix(), self.rng.chance(1, 6))


def transaction(s: Sampler, verb: str, wording: str, order: str, *, style: Style | None = None,
                number_form: str | None = None, ending: Ending | None = None) -> Body:  # fmt: skip
    """A completed payment, credit or refund, with the parts 8.6 reads and nothing that could be read two ways."""
    v, w = VERBS[verb], WORDINGS[wording]
    rng = s.rng
    style = style or s.style()
    form, number = s.number(number_form)
    ending = ending or s.ending(w["inst"])
    card = w["inst"] != "acct"
    inst = instrument(w["inst"], ending)
    prep = v["prep"][0 if card else 1]
    amount = style.fig(number)
    moment = s.moment()
    ymd, hms, _ = MOMENTS[moment]

    has_party = bool(v["cues"]) and (order == "merchant_first" or rng.chance(3, 4))
    cue = s.cues[verb]() if has_party else None
    person = v["type"] == "payment_received" or (
        v["type"] == "spend" and (w["rail"] == "bank_transfer" or (w["rail"] == "upi" and rng.chance(1, 2)))
    )
    party = (s.person() if person else s.shop()) if has_party else None

    has_date = order == "merchant_first" or rng.chance(2, 3)
    has_time = has_date and rng.chance(1, 3)
    ref_label = None
    if w["ref"] == "always" or (w["ref"] == "sometimes" and rng.chance(1, 2)):
        upi = w["rail"] == "upi"
        inline = order != "merchant_first" and (has_party or has_date) and rng.chance(1, 2)
        if inline:  # " ref" and " upi" end a merchant name; " rrn" and " utr" do not
            ref_label = rng.pick(("UPI Ref", "UPI Ref No") if upi else ("Ref No", "Ref"))
        else:
            ref_label = rng.pick(("UPI Ref", "RRN", "UPI Ref No") if upi else ("UTR", "Ref No", "Ref"))
    else:
        inline = False
    ref = s.ref() if ref_label else None
    vpa = s.vpa() if w["rail"] == "upi" and order != "merchant_first" and rng.chance(1, 4) else None

    balance = None
    if rng.chance(1, 2):
        label, balance_field = (s.credit_label if w["funding"] == "credit_card" else s.bank_label)()
        balance_number = s.balance_number(lambda n: n != number)
        same_sentence = order != "merchant_first" and label in SAME_SENTENCE_LABELS and rng.chance(1, 2)
        balance = (label, balance_field, balance_number, style.fig(balance_number), same_sentence)
    same_sentence = bool(balance and balance[4])

    date_text = time_text = time_value = None
    if has_date:
        sentence_end = order != "merchant_first" and not has_time and not (inline and ref_label) and not same_sentence
        date_format = s.date_all() if sentence_end else s.date_any()
        date_text = render_date(date_format, ymd)
        if has_time:
            time_text, time_value = render_time(s.time_format(), hms)
    when = (f" on {date_text}" + (f" {time_text}" if time_text else "")) if date_text else ""
    via = f" via {w['via']}" if w["via"] else ""
    vpa_part = f" (VPA {vpa})" if vpa else ""
    party_part = f" {cue} {party}" if party else ""

    if order == "amount_first":
        head = f"Purchase of {amount} {prep} {inst}" if verb == "purchase" else f"{amount} {verb} {prep} {inst}"
        main = head + via + vpa_part + party_part + when
    elif order == "ending_first":
        head = f"{cap(inst)}: " + (f"purchase of {amount}" if verb == "purchase" else f"{amount} {verb}")
        main = head + via + vpa_part + party_part + when
    else:
        main = f"{cap(verb)}{party_part}{when} {prep} {inst}{via}: {amount}"
    if inline and ref_label:
        main += f" {ref_label} {ref}"

    if same_sentence:
        main += f" {balance[0]} {balance[3]}"

    parts = [main + "."]
    if ref_label and not inline:
        parts.append(f"{ref_label} {ref}.")
    if balance and not balance[4]:
        parts.append(f"{balance[0]} {balance[3]}.")
    footer = s.footer()
    if FOOTERS[footer]:
        parts.append(FOOTERS[footer])
    text = " ".join(parts)

    fields: dict = {"amount": paise(number)}
    raws = {"amount": number}
    if ending.kind != "none":
        name = "card_last4" if card else "account_suffix"
        fields[name] = ending.value
        raws[name] = ending.raw
    if party:
        fields["merchant"] = party
    if vpa:
        fields["vpa"] = vpa
    if ref:
        fields["upi_ref" if w["rail"] == "upi" else "txn_ref"] = ref
    if date_text:
        fields["txn_date"] = iso(ymd)
    if time_value:
        fields["txn_time"] = time_value
    if balance:
        fields[balance[1]] = paise(balance[2])
        raws[balance[1]] = balance[2]

    has_tail = ending.kind != "none"
    return Body(
        text=text,
        gate=has_tail,  # an INR figure, a completed verb, and a masked tail beside a card or account word
        event=True,
        structural=structural(v["type"], w["rail"], w["funding"], fields) if has_tail else None,
        raws=raws if has_tail else {},
        moment=moment,
        meta=dict(kind="transaction", verb=verb, wording=wording, order=order, style=style.name, number_form=form,
                  ending=ending.name, footer=footer, date=bool(date_text), time=bool(time_text),
                  balance=bool(balance), merchant=bool(party), ref=bool(ref), vpa=bool(vpa)),  # fmt: skip
    )


def _bill_instrument(s: Sampler, inst: str) -> tuple[Ending, str]:
    """inst: credit (credit card + tail), bare (card + tail) or none (no digits; the wording says credit card)."""
    if inst == "none":
        return NO_ENDING, "your credit card"
    ending = s.card_ending()
    return ending, instrument(inst, ending)


def bill(s: Sampler, kind: str, inst: str) -> Body:
    """A statement or a due reminder. No transaction verb, so the admission gate never passes on it."""
    rng = s.rng
    style = s.style()
    ending, phrase = _bill_instrument(s, inst)
    total, minimum = s.bill_numbers()
    moment = s.moment()
    due_ymd, statement_ymd, _ = BILL_MOMENTS[moment]
    due = render_date(s.date_all(), due_ymd)  # every due date below ends its sentence
    statement_date = render_date(s.date_any(), statement_ymd)
    a, b = style.fig(total), style.fig(minimum)
    bare_phrase = phrase.removeprefix("your ")
    has = dict(total=False, minimum=False, due=False, statement=False)

    if kind == "statement_generated":
        has.update(total=True, minimum=rng.chance(1, 2), due=rng.chance(1, 2))
        text = f"Statement generated for {phrase}. Total due {a}."
        text += (f" Minimum due {b}." if has["minimum"] else "") + (f" Due on {due}." if has["due"] else "")
    elif kind == "statement_dated":
        has.update(total=True, minimum=True, due=True, statement=True)
        text = f"Your {bare_phrase} statement dated {statement_date} is generated. Total due {a}, minimum due {b}, pay by {due}."
    elif kind == "statement_ready":
        has.update(total=True, minimum=rng.chance(1, 2), due=rng.chance(1, 2))
        text = f"{cap(phrase)} statement is ready. Amount due {a}."
        text += (f" Min due {b}." if has["minimum"] else "") + (f" Due date {due}." if has["due"] else "")
    elif kind == "due_on":
        has.update(total=True, due=True)
        text = f"Reminder: total due {a} on {phrase} is due on {due}."
    elif kind == "due_payment":
        has.update(total=True, minimum=rng.chance(1, 2), due=True)
        text = f"Payment for {phrase} is due on {due}. Amount due {a}." + (f" Min due {b}." if has["minimum"] else "")
    elif kind == "minimum_due":
        has.update(minimum=True, due=True)
        text = f"Minimum due {b} on {phrase}, due by {due}."
    elif kind == "due_date_only":
        has.update(due=True)
        text = f"Payment for {phrase} is due on {due}."
    elif kind == "pay_by":
        has.update(total=True, due=True)
        text = f"Pay by {due}. Total due {a} on {phrase}."
    else:
        raise ValueError(kind)
    footer = s.footer(lambda f: f != "not_you")
    if FOOTERS[footer]:
        text += " " + FOOTERS[footer]

    fields: dict = {}
    raws = {}
    if ending.kind != "none":
        fields["card_last4"] = ending.value
        raws["card_last4"] = ending.raw
    if has["total"]:
        fields["total_due"] = paise(total)
        raws["total_due"] = total
    if has["minimum"]:
        fields["minimum_due"] = paise(minimum)
        raws["minimum_due"] = minimum
    if has["due"]:
        fields["due_date"] = iso(due_ymd)
    if has["statement"]:
        fields["statement_date"] = iso(statement_ymd)
    event_type = "statement_generated" if kind.startswith("statement") else "due_reminder"
    return Body(
        text=text, gate=False, event=True, learned=True,
        structural=structural(event_type, None, "credit_card", fields), raws=raws, moment="bill-" + moment,
        meta=dict(kind="bill", bill=kind, inst=inst, style=style.name, ending=ending.name, footer=footer),
    )  # fmt: skip


def balance_update(s: Sampler, inst: str) -> Body:
    """A message that only reports a balance, limit or outstanding."""
    style = s.style()
    ending = s.ending(inst)
    # A bare "Bal" is a label inside a payment alert; a message that only reports a balance says "Avl bal" or
    # "Available balance", which is what the event detector keys on.
    label, name = (s.credit_label if inst == "credit" else s.bank_label)(lambda pair: pair[0] != "Bal")
    number = s.balance_number()
    text = f"{cap(instrument(inst, ending))}: {label} {style.fig(number)}."
    tail = "account_suffix" if inst == "acct" else "card_last4"
    fields = {tail: ending.value, name: paise(number)}
    funding = "credit_card" if inst == "credit" else "bank_account"
    return Body(
        text=text, gate=False, event=True, learned=True, structural=structural("balance_update", None, funding, fields),
        raws={tail: ending.raw, name: number},
        meta=dict(kind="balance", inst=inst, style=style.name, ending=ending.name),
    )  # fmt: skip


def fixed(text: str, *, gate: bool, event: bool, read: dict | None = None, raws: dict | None = None, **meta) -> Body:
    return Body(text=text, gate=gate, event=event, structural=read, raws=raws or {}, meta=meta)


# Types the structural extractor leaves to the phone's model (8.6): stored, never answered by rule.
DECLINED_TYPES = (
    ("fee-late-payment", "Late payment fee of Rs.125 charged on credit card XX4321.", True),
    ("fee-annual", "Annual fee of Rs.2,400 debited from credit card XX9087.", True),
    ("emi-converted", "Txn of Rs.1,23,456 on credit card XX4321 converted to EMI.", True),
    ("emi-booked", "Your purchase of INR 2,400 on credit card XX9087 is booked as EMI.", True),
    ("points-credited", "125 reward points credited on credit card XX4321.", False),  # no money figure
    ("points-earned", "You earned 2,400 points on credit card XX9087.", False),
)

# Stored, but the extractor must return null: each breaks exactly one "→ null" rule of 8.6.
UNANSWERABLE = (
    ("two-amounts", "Rs.1,234.56 and Rs.50 spent on credit card XX4321 at ACME STORE.", True),
    ("two-endings-no-owner", "Rs.500 debited from a/c XX5566 and credited to a/c XX778. UPI Ref 600112345678", True),
    ("two-endings-both-yours", "Your a/c XX5566 is debited for Rs.500 and your a/c XX778 is credited.", True),
    # The only ending is the other party's.
    ("other-party-only-to", "A/c is debited with INR 50.00 on 05-11-26 as NEFT to TDWT A/c ***9087 Test User. Avl Bal is INR 2,400.00.", True),
    ("other-party-only-of", "Rs.500 credited to A/c XX9087 of TEST USER.", True),
    ("other-party-only-beneficiary", "Rs.500 credited to beneficiary A/c XX9087. Avl Bal Rs.2,400", True),
    ("other-party-only-transfer", "Rs.500 debited for transfer to A/c XX9087. Avl Bal Rs.2,400", True),
    ("sent-to-the-reader", "TEST USER sent you Rs.500 from A/c XX9087 to A/c XX5566. Avl Bal Rs.2,400", True),
    ("own-transfer-arrived", "Dear Customer, your NEFT transaction with reference number 600112345678 for INR 50.00 has been credited to the TDWT A/c XXXXXXXXXX9087 of TEST USER on 05-11-2026.", True),
    ("two-directions", "Rs.125 debited from A/c XX5566 and credited to TEST USER.", True),
    ("foreign-figure-unclear", "EUR 1.234 spent on credit card XX4321 at ACME STORE.", True),  # 1.234 or 1234
    ("foreign-and-rupee-amounts", "USD 50 and Rs.125 spent on credit card XX4321 at ACME STORE.", True),
    ("book-line-sign", "From NWBK: 05NOV26 TT Payment to 011-xxx***-778 USD 500.00- Your available balance is USD 2,400.00", False),
    ("no-tail-card", "Rs.500 spent on your credit card at ACME STORE.", False),
    ("no-tail-account", "Rs.500 credited to your A/c from TEST USER.", False),
)



def _spend(amount: str, tail: str = "4321", merchant: str | None = "ACME STORE", funding: str = "credit_card", rail: str = "card"):
    fields = {"amount": paise(amount), "card_last4": tail}
    if merchant:
        fields["merchant"] = merchant
    return structural("spend", rail, funding, fields), {"amount": amount, "card_last4": tail}


# A payment with a line about something else after it, and a card of no stated kind (8.6): read by the payment's own
# sentence. (slug, text, the answer and its raws)
FOOTED = (
    ("emi-offer", "Rs.2,400 spent on credit card XX4321 at ACME STORE. Convert to EMI now.", _spend("2,400")),
    ("emi-offer-figure", "Rs.2,400 spent on credit card XX4321 at ACME STORE. Convert into EMIs of Rs.125 a month.", _spend("2,400")),
    ("points-earned", "Rs.125 spent on credit card XX9087 at ACME STORE. You have earned 50 points.", _spend("125", "9087")),
    ("cashback-to-come", "Rs.125 spent on credit card XX4321 at ACME STORE. Rs.50 cashback will be credited.", _spend("125")),
    ("bare-card", "Rs.50 spent on card XX4321 at ACME STORE.", _spend("50")),
    ("bare-card-limit", "Rs.50 spent on card XX4321 at ACME STORE. Avl limit Rs.2,400.",
     (structural("spend", "card", "credit_card", {"amount": 5000, "card_last4": "4321", "merchant": "ACME STORE", "available_limit": 240000}),
      {"amount": "50", "card_last4": "4321", "available_limit": "2,400"})),
    # "Credit card" names the card; what the bank calls a balance beside it is not read.
    ("credit-card-with-balance", "Rs.50 spent on credit card XX4321 at ACME STORE. Avl bal Rs.98,765.43.", _spend("50")),
    ("statement-due-on", "Rs.50 spent on credit card XX4321 at ACME STORE. Your November statement payment due date is 28/01/2027. 0% instalments up to 12 months.", _spend("50")),
    ("bare-card-atm", "Rs.500 withdrawn from ATM using card XX4321.", _spend("500", merchant=None, funding="bank_account", rail="atm")),
)  # fmt: skip

# Messages of senders that are no bank (8.5, "The other side of a payment"), each naming the user's card or account:
# invented kinds, no names. (slug, text, passes the body test, likely event, the extractor's answer from a listed or
# template sender.) What passes is worded exactly as a bank words it; whose card it is decides then (8.7).
OTHER_SIDE = (
    ("telecom-received-via-card", "Payment of Rs.500 received for your mobile via Credit Card ending 4321. Thank you.", False, True, None),
    ("telecom-recharge-using-card", "Recharge of Rs.125 done. Payment received using credit card XX4321.", False, True, None),
    ("insurer-premium-from-account", "Premium of Rs.7,00,000.00 received for your policy from your account ending 5566.", False, True, None),
    ("fund-sip-from-account", "We have received Rs.2,400 from your a/c XX5566 towards SIP in your folio.", False, True, None),
    ("bill-pay-towards-card", "Rs.2,400 paid towards your Credit Card XX4321.", False, True, None),
    ("bill-pay-sent-to-card", "Rs.2,400 sent to your Credit Card XX4321.", False, True, None),
    ("utility-towards-account", "Rs.500 received towards your account XX5566.", False, True, None),
    ("bill-pay-label-first", "Credit card bill paid: Rs.2,400 for card ending 4321.", False, True, None),
    ("utility-consumer-number", "Rs.500 received towards consumer no. XX5566 for your account.", False, True, None),
    ("fund-units-from-account", "Rs.2,400 credited to your folio from a/c XX5566. NAV and units follow.", False, True, None),
    ("wallet-cashback", "Rs.50 cashback credited to your wallet a/c XX5566.", False, False, None),
    ("wallet-loaded-from-card", "Rs.500 credited to your wallet from credit card XX4321.", False, True, None),
    ("loan-instalment", "Rs.2,400 credited to your loan account no. XX5566.", False, True, None),
    ("shop-gift-card", "Rs.500 credited to your gift card XX4321.", False, True, None),
    ("fund-withdrawal-to-account", "Withdrawal of Rs.2,400 from your folio to a/c XX5566 is processed.", False, True, None),
    ("app-thanks-gift-card", "Thank you for using your gift card XX4321 for Rs.500 at ACME STORE.", False, True, None),
    ("utility-due-on-card", "Your ACME PLUS subscription of Rs.500 is due on 05-11-26 on your credit card XX4321.", False, True, None),
    ("shop-order-paid", "Rs.500 paid using credit card XX4321 at ACME STORE.", True, True, _spend("500")),
    ("cab-ride-charged", "Rs.125 charged on your credit card XX4321.", True, True, _spend("125", merchant=None)),
    ("app-bill-received", "Payment of Rs.2,400 received for your credit card XX4321.", True, True,
     (structural("payment_received", "card", "credit_card", {"amount": 240000, "card_last4": "4321"}), {"amount": "2,400", "card_last4": "4321"})),
    # Money moved in a wallet that is no card or account: never kept (8.5, "Wallets").
    ("wallet-with-a-handle", "Rs.500 deposited in your Digital Coin wallet *****5566@acme on date 05/11/2026.", False, False, None),
)  # fmt: skip



# Worded as a bill is, so a learned sender's passes the body test; what is due is not the card's, so it is never answered.
BILLED_ELSEWHERE = {"utility-due-on-card"}


def _read(event_type: str, rail: str | None, funding: str, *, date: str | None = None, time: str | None = None,
          statement_date: str | None = None, due_date: str | None = None, merchant: str | None = None,
          vpa: str | None = None, ref: str | None = None, card: str | None = None, acct: str | None = None, **money: str):
    """An answer written out by hand. [card] and [acct] are the printed runs; [money] is field -> printed number."""
    fields = {name: paise(raw) for name, raw in money.items()}
    raws = dict(money)
    if card:
        fields["card_last4"], raws["card_last4"] = _last4(card), card
    if acct:
        fields["account_suffix"], raws["account_suffix"] = _acct(acct), acct
    if ref:
        fields["upi_ref" if rail == "upi" else "txn_ref"] = ref
    given = dict(merchant=merchant, vpa=vpa, txn_date=date, txn_time=time, statement_date=statement_date, due_date=due_date)
    fields.update({name: value for name, value in given.items() if value})
    return structural(event_type, rail, funding, fields), raws


def _card(event_type: str = "spend", **kw):
    return _read(event_type, "card", "credit_card", card=kw.pop("card", "4321"), **kw)


def _acc(event_type: str = "spend", rail: str = "other", **kw):
    return _read(event_type, rail, "bank_account", **kw)


D = "2026-11-05"
SHOP = "ACME STORE"
TO_BLOCK = f"Call {HELPLINE}"



def _abroad(event_type: str = "spend", rail: str = "card", funding: str = "credit_card", *, amount: str, currency: str, **kw):
    """An answer in another currency: [amount] as printed, the value in hundredths of [currency] (8.8)."""
    read, raws = _read(event_type, rail, funding, **{"card": "4321", **kw})
    read["fields"] = {"amount": hundredths(amount), "currency": currency, **read["fields"]}
    return read, {"amount": amount, **raws}


# Payments in other currencies (8.8). Where the message states the rupees they are the amount and there is no currency.
OTHER_CURRENCIES = (
    ("code-first", f"USD 25.00 spent on credit card XX4321 at {SHOP} on 05-Nov-26.", _abroad(amount="25.00", currency="USD", date=D, merchant=SHOP)),
    ("code-touching", f"USD25 spent on credit card XX4321 at {SHOP}.", _abroad(amount="25", currency="USD", merchant=SHOP)),
    ("code-last", f"25.00 USD spent on credit card XX4321 at {SHOP}.", _abroad(amount="25.00", currency="USD", merchant=SHOP)),
    ("dollar-sign", f"You have spent $12.99 on your credit card XX4321 at {SHOP} on 05-Nov-26.", _abroad(amount="12.99", currency="USD", date=D, merchant=SHOP)),
    ("us-dollar-sign", f"US$ 25 spent on credit card XX4321 at {SHOP}.", _abroad(amount="25", currency="USD", merchant=SHOP)),
    ("euro-comma", f"Your credit card ending 4321 was used for EUR 14,50 at {SHOP}.", _abroad(amount="14,50", currency="EUR", merchant=SHOP)),
    ("euro-sign", f"€14.50 spent on credit card XX4321 at {SHOP}.", _abroad(amount="14.50", currency="EUR", merchant=SHOP)),
    ("euro-grouping", f"EUR 1.234,56 spent on credit card XX4321 at {SHOP}.", _abroad(amount="1.234,56", currency="EUR", merchant=SHOP)),
    ("pound-sign", f"£9.99 spent on credit card XX4321 at {SHOP}.", _abroad(amount="9.99", currency="GBP", merchant=SHOP)),
    ("yen", f"JPY 5,000 spent on credit card XX4321 at {SHOP}.", _abroad(amount="5,000", currency="JPY", merchant=SHOP)),
    ("rupee-limit", f"AED 300.00 spent on credit card XX4321 at {SHOP}. Avl limit INR 98,765.43.",
     _abroad(amount="300.00", currency="AED", merchant=SHOP, available_limit="98,765.43")),
    ("exchange-rate", f"USD 25.00 spent on credit card XX4321 at {SHOP}. 1 USD = INR 84.18.", _abroad(amount="25.00", currency="USD", merchant=SHOP)),
    ("debit-card", f"SGD 50.00 spent on debit card XX9087 at {SHOP}. Avl bal INR 2,400.",
     _abroad(funding="bank_account", amount="50.00", currency="SGD", card="9087", merchant=SHOP, available_balance="2,400")),
    ("cash-machine", "USD 100.00 withdrawn at ATM using debit card XX9087. Avl bal INR 2,400.",
     _abroad(rail="atm", funding="bank_account", amount="100.00", currency="USD", card="9087", available_balance="2,400")),
    ("refund", "Refund of USD 25.00 credited to your credit card XX4321 on 05-11-26.", _abroad("refund", amount="25.00", currency="USD", date=D)),
    ("reversed", "Transaction of USD 25.00 on credit card XX4321 has been reversed.", _abroad("refund", amount="25.00", currency="USD")),
    ("rupees-first", f"INR 2,104.55 (USD 25.00) spent on credit card XX4321 at {SHOP}.", _card(amount="2,104.55", merchant=SHOP)),
    ("rupees-beside", f"USD 25.00 (INR 2,104.55) spent on credit card XX4321 at {SHOP}.", _card(amount="2,104.55", merchant=SHOP)),
    ("converted-to", f"Txn of GBP 9.99 on credit card XX4321 at {SHOP} converted to INR 1,065.20.", _card(amount="1,065.20", merchant=SHOP)),
    ("cc-purchase-stacked", "Credit Card Purchase Card No XXXX4321 USD 25.00 ACME STORE 05/11/26 09:05 Avl Bal AED 2400.00 November statement due on 28/11/2026",
     _abroad(amount="25.00", currency="USD", date=D, time="09:05:00")),
    ("cc-purchase-offer", "Credit Card Purchase Card No XXXX4321 USD 25.00 ACME STORE 05/11/26 09:05 Available Balance AED 2400.00 0% instalments up to 12 months, NO fees on international purchases.",
     _abroad(amount="25.00", currency="USD", date=D, time="09:05:00")),
    ("rupees-international", f"Rs.2,104.55 spent on credit card XX4321 at {SHOP}. Intl txn.", _card(amount="2,104.55", merchant=SHOP)),
    # Cents with no digit before the point, lines of an account's book, and a card payment that was processed (P96).
    ("cents-only", f"USD .50 spent on credit card XX4321 at {SHOP} on 05-Nov-26.", _abroad(amount=".50", currency="USD", date=D, merchant=SHOP)),
    ("cents-reversed", "Transaction of EUR .50 on credit card XX4321 has been reversed.", _abroad("refund", amount=".50", currency="EUR")),
    ("book-line-in", "From NWBK: 05NOV26 TT Payment to 011-xxx***-778 USD 500.00+ Your available balance is USD 2,400.00",
     _abroad("payment_received", "other", "bank_account", card=None, acct="778", amount="500.00", currency="USD", date=D)),
    ("book-line-out", "From NWBK: 05NOV26 Online Money Transfer from 011-xxx***-778 USD 50.00- Your available balance is USD 2,400.00",
     _abroad("spend", "other", "bank_account", card=None, acct="778", amount="50.00", currency="USD", date=D)),
    ("book-line-back", "From NWBK: 05NOV26 Reversal of Payment from 011-xxx***-778 USD 50.00+ Your available balance is USD 2,400.00",
     _abroad("refund", "other", "bank_account", card=None, acct="778", amount="50.00", currency="USD", date=D)),
    ("book-line-by-card", "From NWBK: 05NOV26 ATM Cash Withdrawal from 011-xxx***-778 USD 500.00- by Card Ending with 9087. Your available balance is USD 2,400.00",
     _abroad("spend", "atm", "bank_account", card="9087", amount="500.00", currency="USD", date=D)),
    ("card-payment-processed", "Dear Customer, Your Payment of USD 500.00 for card XXXXXXXXXXXX4321 has been processed on 05/11/2026",
     _abroad("payment_received", amount="500.00", currency="USD", date=D)),
)  # fmt: skip

# The shapes Indian banks' alerts commonly have, written out one by one with invented names: greetings, run-together
# sentences, dispute lines with a phone number, an SMS keyword or a link, balance lines (8.5: no such word is a veto on
# its own). Every one is admitted and read. (slug, text, the answer and its raws)
ALERTS = (
    # Credit card, spent.
    ("cc-spent-plain", f"INR 1,234.56 spent on Northwind Bank Card XX4321 on 05-Nov-26 at {SHOP}. Avl Lmt: INR 7,00,000.00. To dispute, call {HELPLINE}/SMS BLOCK 4321 to 9000000001",
     _card(amount="1,234.56", date=D, merchant=SHOP, available_limit="7,00,000.00")),
    ("cc-spent-run-on", f"Rs.500 spent on Tidewater Bank Card x4321 at {SHOP} on 2026-11-05:09:05:07.Not you? To Block+Reissue {TO_BLOCK}/SMS BLOCK CC 4321 to 9000000001",
     _card(amount="500", merchant=SHOP)),
    ("cc-spent-report-link", f"Rs.500.00 spent on your Meridian Credit Card ending 4321 at {SHOP} on 05/11/26. Trxn. not done by you? Report at https://example.com/d",
     _card(amount="500.00", date=D, merchant=SHOP)),
    ("cc-spent-greeting", f"Dear Customer, Rs.2,400 spent on your credit card XX4321 at {SHOP} on 05-11-26.", _card(amount="2,400", date=D, merchant=SHOP)),
    ("cc-spent-you-have", f"Alert: You have spent Rs.500 on your Credit Card ending 4321 at {SHOP} on 05/11/26. If not done by you, call 9000000001.",
     _card(amount="500", date=D, merchant=SHOP)),
    ("cc-used-for-transaction", f"Dear Customer, Credit Card XX4321 has been used for a transaction of Rs.500 at {SHOP} on 05-11-26.", _card(amount="500", date=D, merchant=SHOP)),
    ("cc-charged", f"Dear Cardmember, Card ending 4321 was charged Rs.500 at {SHOP}.", _card(amount="500", merchant=SHOP)),
    ("cc-stacked", "Spent Card no. XX4321 INR 500 05-11-26 09:05:07 ACME STORE Avl Lmt INR 2,400 Not you? SMS BLOCK 4321 to 919000000001",
     _card(amount="500", date=D, time="09:05:07", available_limit="2,400")),
    ("cc-purchase-of", f"Dear Card Holder, purchase of Rs.2,400 done on Credit Card XX4321 at {SHOP}.", _card(amount="2,400", merchant=SHOP)),
    ("cc-dispute-click", f"Rs.500 spent on Credit Card XX4321 at {SHOP}. To dispute click here https://example.com/d", _card(amount="500", merchant=SHOP)),
    ("cc-dispute-link", f"Rs.500 spent on Credit Card XX4321 at {SHOP}. To dispute click https://example.com/d", _card(amount="500", merchant=SHOP)),
    ("cc-loan-line", f"Rs.500 spent on Credit Card XX4321 at {SHOP}. Get a loan on your card, apply now", _card(amount="500", merchant=SHOP)),
    ("cc-emi-line", f"Dear Member, Rs.2,400 spent on Credit Card XX4321 at {SHOP}. Convert to EMI now.", _card(amount="2,400", merchant=SHOP)),
    ("cc-rewards-card", f"INR 2,400 spent on Lakeshore Rewards Card XX4321 at {SHOP}. Avl Limit INR 7,00,000.00", _card(amount="2,400", merchant=SHOP, available_limit="7,00,000.00")),
    ("cc-account-word", f"Your Credit Card a/c XX4321 has been charged Rs.500 at {SHOP}.", _card(amount="500", merchant=SHOP)),
    ("cc-refund", "Dear Customer, refund of Rs.500 from ACME STORE has been credited to your Credit Card XX4321 on 05-11-26.", _card("refund", amount="500", date=D)),
    ("cc-reversed", "Dear Cardmember, transaction of Rs.500 on Credit Card XX4321 has been reversed.", _card("refund", amount="500")),
    # Credit card, paid.
    ("cc-payment-towards", "DEAR CARDMEMBER, PAYMENT OF Rs. 2,400.00 RECEIVED TOWARDS YOUR CREDIT CARD ENDING WITH 4321 ON 05-11-2026.YOUR AVAILABLE LIMIT IS RS. 7,00,000.00",
     _card("payment_received", amount="2,400.00", date=D, available_limit="7,00,000.00")),
    ("cc-payment-on", "Dear Customer, Payment of Rs.2,400 has been received on your Credit Card XX4321 through NEFT on 05-Nov-26.",
     _read("payment_received", "bank_transfer", "credit_card", card="4321", amount="2,400", date=D)),
    ("cc-payment-thank-you", "We have received payment of Rs.2,400 for your credit card ending 4321. Thank you.", _card("payment_received", amount="2,400")),
    ("cc-payment-credited", "Dear Sir/Madam, thank you. Payment of Rs.2,400 credited to your Credit Card XX4321.", _card("payment_received", amount="2,400")),
    ("cc-payment-upi", "Hi, Rs.2,400 received on Credit Card XX4321 via UPI on 05-11-26. Not you? Call 9000000001",
     _read("payment_received", "upi", "credit_card", card="4321", amount="2,400", date=D)),
    # Debit card: shop and cash machine.
    ("dc-spent", f"Dear Customer, Rs.500 spent on Debit Card XX9087 at {SHOP} on 05-Nov-26. Avl Bal Rs.2,400", _acc(rail="card", card="9087", amount="500", date=D, merchant=SHOP, available_balance="2,400")),
    ("dc-purchase", f"Dear Customer, Debit Card XX9087 used: purchase of Rs.500 at {SHOP}.", _acc(rail="card", card="9087", amount="500", merchant=SHOP)),
    ("dc-paid-via", f"Rs.500 paid via your Debit Card XX9087 at {SHOP}. Not you? {TO_BLOCK}", _acc(rail="card", card="9087", amount="500", merchant=SHOP)),
    ("dc-atm", "Dear Customer, Rs.500 withdrawn at ATM using Debit Card XX9087 on 05-11-26. Avl Bal Rs.2,400.", _acc(rail="atm", card="9087", amount="500", date=D, available_balance="2,400")),
    ("acct-atm", f"Rs.500 withdrawn from A/c XX5566 on 05-11-26 at ATM. If not done by you, {TO_BLOCK}.", _acc(rail="atm", acct="5566", amount="500", date=D)),
    ("acct-atm-branch", "Hello Member, account XX5566 debited with Rs.500 by cash withdrawal.", _acc(rail="atm", acct="5566", amount="500")),
    # Account, debited.
    ("ac-debited-by", "Dear Customer, A/c XX5566 debited by Rs.500.00 on 05-Nov-26. Avl Bal Rs.2,400.00", _acc(acct="5566", amount="500.00", date=D, available_balance="2,400.00")),
    ("ac-debited-no-comma", "Dear Customer Rs.500 debited from a/c XX5566", _acc(acct="5566", amount="500")),
    ("ac-greeting-touches", "Dear Customer A/c XX5566 debited with INR 500.00 on 05-11-26. Avl Bal INR 2,400.00", _acc(acct="5566", amount="500.00", date=D, available_balance="2,400.00")),
    ("ac-greeting-name", "Dear TEST USER, A/c XX5566 is debited for Rs.500 on 05-11-26.", _acc(acct="5566", amount="500", date=D)),
    ("ac-greeting-sir", "Dear Sir/Madam, Acct XX778 debited Rs.500 on 05-Nov-26.", _acc(acct="778", amount="500", date=D)),
    ("ac-has-been-debited", "An amount of INR 500.00 has been DEBITED to your account XXX778 on 05/11/2026. Total Avail.bal INR 2,400.00.", _acc(acct="778", amount="500.00", date=D, available_balance="2,400.00")),
    ("ac-colon-figure", f"A/c *5566 Debited Rs:500.00 on 05-11-2026 09:05:07 ref no 600112345678 Avl Bal Rs:2,400.00.If not you, {TO_BLOCK} -Meridian Bank",
     _acc(acct="5566", amount="500.00", date=D, time="09:05:07", ref="600112345678", available_balance="2,400.00")),
    ("ac-premium", "Rs.2,400 debited from a/c XX5566 towards LIFE COVER premium. Avl bal Rs.500", _acc(acct="5566", amount="2,400", merchant="LIFE COVER premium")),
    ("ac-sip", "Dear Investor, Rs.2,400 debited from a/c XX5566 on 05-11-26 by SIP mandate. Avl bal Rs.500", _acc(acct="5566", amount="2,400", date=D)),
    ("ac-recharge", "Dear Subscriber, A/c XX5566 debited Rs.125 on 05-11-26. Avl bal Rs.500", _acc(acct="5566", amount="125", date=D, available_balance="500")),
    ("ac-customer-account", "Alert: Customer A/c XX5566 debited Rs.500.", _acc(acct="5566", amount="500")),
    ("ac-linked-mobile", "Rs.500 debited from your Savings A/c XX5566 linked to mobile. Avl Bal Rs.2,400", _acc(acct="5566", amount="500", available_balance="2,400")),
    ("ac-unable-to-recognise", "Rs.500 debited from A/c XX5566 on 05-11-26, if unable to recognise call 9000000001.", _acc(acct="5566", amount="500", date=D)),
    # UPI.
    ("upi-sent", f"Sent Rs.500.00 from Tidewater Bank AC X5566 to shop@oksample on 05-11-26.UPI Ref 600112345678. Not you, https://example.com/d",
     _acc(rail="upi", acct="5566", amount="500.00", date=D, vpa="shop@oksample", ref="600112345678")),
    ("upi-debited-vpa", f"INR 500.00 debited from A/c XX5566 on 05-11-26 to VPA shop@oksample. UPI Ref 600112345678. Not you? {TO_BLOCK}/SMS BLOCK 5566 to 9000000001",
     _acc(rail="upi", acct="5566", amount="500.00", date=D, vpa="shop@oksample", ref="600112345678")),
    ("upi-semicolon", f"Northwind Bank Acct XX778 debited for Rs 500.00 on 05-Nov-26; ACME STORE credited. UPI:600112345678. Call {HELPLINE} for dispute. SMS BLOCK 778 to 9000000001.", _acc(rail="upi", acct="778", amount="500.00", date=D, ref="600112345678")),
    ("upi-user", "Dear UPI user, A/c X5566 debited by Rs.500 on 05Nov26 trf to TEST USER Ref no 600112345678. If not you? call 9000000001",
     _acc(rail="upi", acct="5566", amount="500", date=D, merchant="TEST USER", ref="600112345678")),
    ("upi-stacked", f"INR 500.00 debited A/c no. XX5566 05-11-26, 09:05:07 UPI Not you? SMS BLOCKUPI to 919000000001", _acc(rail="upi", acct="5566", amount="500.00", date=D, time="09:05:07")),
    ("upi-forward-this", "A/c XX5566 debited INR 500.00 on 05-11-26 09:05 thru UPI:600112345678.Bal INR 2,400.00 Not u?Fwd this SMS to 9000000001 to block UPI",
     _acc(rail="upi", acct="5566", amount="500.00", date=D, time="09:05:00", ref="600112345678", available_balance="2,400.00")),
    ("upi-received-in", "Received Rs.500.00 in your Lakeshore Bank AC X5566 from user@oksample on 05-11-26.UPI Ref 600112345678.",
     _acc("payment_received", "upi", acct="5566", amount="500.00", date=D, vpa="user@oksample", ref="600112345678")),
    ("upi-credited-from", "Dear Customer, Acct XX778 is credited with Rs 500.00 on 05-Nov-26 from TEST USER. UPI Ref 600112345678",
     _acc("payment_received", "upi", acct="778", amount="500.00", date=D, merchant="TEST USER", ref="600112345678")),
    # NEFT, IMPS and other credits.
    ("neft-credited", "Dear Customer, Account XX5566 has been credited with INR 2,400.00 on 05-Nov-26. Info: NEFT. Avl Bal INR 7,00,000.00",
     _acc("payment_received", acct="5566", amount="2,400.00", date=D, available_balance="7,00,000.00")),
    ("neft-deposited", "Update! INR 2,400.00 deposited in Tidewater Bank A/c XX5566 on 05-NOV-26 for NEFT Cr. Avl bal INR 7,00,000.00. Cheque deposits in A/C are subject to clearing",
     _acc("payment_received", "bank_transfer", acct="5566", amount="2,400.00", date=D, available_balance="7,00,000.00")),
    ("neft-received-for", "Rs.500 received for a/c XX5566 by NEFT", _acc("payment_received", "bank_transfer", acct="5566", amount="500")),
    ("neft-claim", "Rs.2,400 credited to your a/c XX5566 by NEFT from EPFO PF claim",
     _acc("payment_received", "bank_transfer", acct="5566", amount="2,400", merchant="EPFO PF claim")),
    ("neft-maturity", "Dear Customer, Rs.2,400 credited to your a/c XX5566 towards policy maturity", _acc("payment_received", acct="5566", amount="2,400")),
    ("neft-salary", "Dear Customer, salary of Rs.7,00,000.00 credited to your a/c XX5566 by NEFT on 05-11-26.", _acc("payment_received", "bank_transfer", acct="5566", amount="7,00,000.00", date=D)),
    ("imps-received-to", "Rs.500 received from TEST USER to your a/c XX5566 via IMPS", _acc("payment_received", "bank_transfer", acct="5566", amount="500", merchant="TEST USER")),
    ("imps-you-have", "You have received Rs.500 to your a/c XX5566 from TEST USER", _acc("payment_received", acct="5566", amount="500", merchant="TEST USER")),
    ("imps-debited", f"Dear Customer, Rs.500 debited from A/c XX5566 on 05-11-26 for IMPS. Ref no 600112345678. Not you? {TO_BLOCK}.",
     _acc(rail="bank_transfer", acct="5566", amount="500", date=D, ref="600112345678")),
    ("cash-deposited", "Dear Member, Rs.2,400 deposited in A/c XX5566 on 05-11-26. Avl Bal Rs.7,00,000.00", _acc("payment_received", acct="5566", amount="2,400", date=D, available_balance="7,00,000.00")),
    ("cheque-credited", "Your a/c no. XXXXXXXX5566 is credited by Rs.2,400 on 05-11-26 by cheque.", _acc("payment_received", acct="5566", amount="2,400", date=D)),
    # Payments told without "spent" or "debited": the passive, the thanks, the noun.
    ("cc-used-for", f"Dear Customer, your Northwind Bank Credit Card ending 4321 has been used for Rs 500 at {SHOP} on 05/11/26 09:05:07. If not done by you, call 9000000001.",
     _card(amount="500", date=D, time="09:05:07", merchant=SHOP)),
    ("cc-used-at", f"Your Credit Card XX4321 was used at {SHOP} for Rs.500 on 05-Nov-26", _card(amount="500", date=D, merchant=SHOP)),
    ("cc-thank-you-for-using", f"Thank you for using your Tidewater Bank Credit Card ending 4321 for Rs.500 at {SHOP} on 05-11-2026.", _card(amount="500", date=D, merchant=SHOP)),
    ("dc-thank-you-for-using", f"Dear Customer, Thank you for using Debit Card ending 9087 for Rs.500 at {SHOP} on 05-11-2026. Avl Bal Rs.2,400",
     _acc(rail="card", card="9087", amount="500", date=D, merchant=SHOP, available_balance="2,400")),
    ("acct-cash-withdrawal", "Cash withdrawal of Rs.500 from A/c no. XXXXXXXX5566 at ATM on 05/11/2026. Available balance Rs.2,400.",
     _acc(rail="atm", acct="5566", amount="500", date=D, available_balance="2,400")),
    ("cc-auto-debit", "Auto-debit of Rs.500 from your Credit Card XX4321 towards ACME PLUS subscription was successful on 05-Nov-26.",
     _card(amount="500", date=D, merchant="ACME PLUS subscription")),
    ("ac-interest-credited", "Interest of Rs.125 credited to your A/c XX5566 on 05-Nov-26. Avl Bal Rs.2,400", _acc("payment_received", acct="5566", amount="125", date=D, available_balance="2,400")),
    # Two endings: the user's is the one the message calls "your".
    ("upi-two-endings-payer", "Your a/c no. XXXXXXXX5566 is debited for Rs.500 on 05-11-26 and credited to a/c no. XXXXXXXX9087 (UPI Ref no 600112345678)",
     _acc(rail="upi", acct="5566", amount="500", date=D, ref="600112345678")),
    ("upi-two-endings-payee", "Rs.500 debited from a/c XX5566 and credited to your a/c XX778. UPI Ref 600112345678", _acc("payment_received", "upi", acct="778", amount="500", ref="600112345678")),
    # Two endings, none called "your": the one after "to" or "from" is the other party's.
    ("two-endings-sent", "Rs.2,400 sent from A/c XX5566 to A/c XX778.", _acc(acct="5566", amount="2,400")),
    ("two-endings-neft-out", "NWBK: A/c 011-223***-566 is debited with INR 50.00- on 05-11-26 with UTR 600112345678 as NEFT via Online to TDWT A/c ***9087 Test User . Avl Bal is INR 2,400.00 .",
     _acc(rail="bank_transfer", acct="566", amount="50.00", date=D, ref="600112345678", available_balance="2,400.00")),
    ("two-endings-neft-in", "NWBK: A/c 011-223***-566 is credited with INR 50.00+ on 05-11-26 with UTR 600112345678 as NEFT from TDWT A/c ***9087 of TEST USER . Your Avl Bal is INR 2,400.00 .",
     _acc("payment_received", "bank_transfer", acct="566", amount="50.00", date=D, ref="600112345678", available_balance="2,400.00")),
    ("own-transfer-from", "Your NEFT transaction from A/c XX5566 for INR 50.00 has been credited to the TDWT A/c XX9087 of TEST USER on 05-11-2026.",
     _acc(rail="bank_transfer", acct="5566", amount="50.00", date=D)),
    # A masked payment address is no ending; a mask may stand apart from its digits; a card may have no mask at all.
    ("ac-masked-vpa", "Credit Alert! Rs.500.00 credited to A/c XX5566 on 05-11-26 from VPA *9087@nwb (UPI Ref 600112345678)",
     _acc("payment_received", "upi", acct="5566", amount="500.00", date=D, vpa="9087@nwb", ref="600112345678")),
    ("cc-mask-apart", f"Alert: You've spent INR 50.00 on your card ** 12345 at {SHOP} on 05-11-26.", _card(card="12345", amount="50.00", date=D, merchant=SHOP)),
    ("cc-bare-ending", f"Rs.50.00 spent on Northwind Bank Card 4321 at {SHOP} on 05-11-26.", _card(amount="50.00", date=D, merchant=SHOP)),
    # A shop named with a word that decides elsewhere: it is a name there.
    ("name-points", "INR 500 spent on Card XX4321 at ACME POINTS on 05-Nov-26", _card(amount="500", date=D, merchant="ACME POINTS")),
    ("name-point", "INR 500 spent on Card XX4321 on 05-Nov-26 at ACME POINT. Avl Lmt: INR 2,400", _card(amount="500", date=D, merchant="ACME POINT", available_limit="2,400")),
    ("name-fee", "Rs.500 debited from A/c XX5566 towards FEE BAZAAR on 05-Nov-26", _acc(acct="5566", amount="500", date=D, merchant="FEE BAZAAR")),
    ("name-emi", "Rs.500 spent on Credit Card XX4321 at EMI STORE on 05-Nov-26", _card(amount="500", date=D, merchant="EMI STORE")),
    ("name-interest", "Rs.500 spent on Credit Card XX4321 at INTEREST BOOKS. Avl Lmt Rs.2,400", _card(amount="500", merchant="INTEREST BOOKS", available_limit="2,400")),
    ("name-voucher", "Rs.500 spent on Credit Card XX4321 at VOUCHER WORLD on 05-Nov-26", _card(amount="500", date=D, merchant="VOUCHER WORLD")),
    ("name-declined", "Rs.500 spent on Credit Card XX4321 at DECLINED CAFE on 05-Nov-26", _card(amount="500", date=D, merchant="DECLINED CAFE")),
    ("name-failed", "Rs.500 spent on Credit Card XX4321 at FAILED STATE BOOKS on 05-Nov-26", _card(amount="500", date=D, merchant="FAILED STATE BOOKS")),
    ("name-win", "Rs.500 spent on Credit Card XX4321 at WIN BIG GAMES on 05-Nov-26", _card(amount="500", date=D, merchant="WIN BIG GAMES")),
    ("name-apply-now", "Rs.500 spent on Credit Card XX4321 at APPLY NOW STORE on 05-Nov-26", _card(amount="500", date=D, merchant="APPLY NOW STORE")),
    # An offer after the payment takes nothing from it.
    ("cc-offer-after-comma", f"Rs.500 spent on Credit Card XX4321 at {SHOP} on 05-Nov-26, get up to 10% off next time", _card(amount="500", date=D, merchant=SHOP)),
    ("cc-offer-link", f"Rs.500 spent on Credit Card XX4321 at {SHOP}. Get a loan of up to Rs.7,00,000 instantly. Click https://example.com/l", _card(amount="500", merchant=SHOP)),
    ("ac-credited-instantly", "Rs.500 credited to your A/c XX5566 instantly via IMPS from TEST USER on 05-Nov-26",
     _acc("payment_received", "bank_transfer", acct="5566", amount="500", date=D, merchant="TEST USER")),
    # A payment told by a noun and its figure, an entry, "@" for "at", and what became of a payment (P91).
    ("cc-txn-figure", f"Txn Rs.500.00 On Northwind Bank Card XX4321 At merchant01@ybl by UPI 600112345678 On 05-11 Not You? {TO_BLOCK}/SMS BLOCK CC 4321 to 9000000001",
     _read("spend", "upi", "credit_card", card="4321", amount="500.00", vpa="merchant01@ybl", ref="600112345678")),
    ("cc-spent-at-sign", f"INR500.00 spent @ {SHOP} on Tidewater Bank Credit Card XX4321 05-11-2026 09:05:07 AM. Avl Lmt: https://example.com/l Not u?{TO_BLOCK}",
     _card(amount="500.00", date=D, time="09:05:07", merchant=SHOP)),
    ("cc-credited-back", "Alert! INR 50.00 spent on Lakeshore Bank Credit Card XX4321 is credited back to your Card. Available credit limit is INR 2,400.00.",
     _card("refund", amount="50.00", available_limit="2,400.00")),
    ("cc-refund-adjusted", f"Alert! INR 50.00 credited to Lakeshore Bank Credit Card XX4321 from {SHOP} on 05-11-2026. Refund adjusted against total Outstanding.",
     _card("refund", amount="50.00", date=D)),
    ("cc-refund-revised-due", f"{SHOP} refund of Rs 500 credited to Meridian Bank Credit Card XX4321 on 05-NOV-26. Revised total due Rs 2,400, minimum due Rs 125",
     _card("refund", amount="500", date=D)),
    ("ac-has-a-debit", "Dear Customer, Your A/C XXXXX5566 has a debit by NACH of Rs 500.00 on 05/11/26. Avl Bal Rs 2,400.00.", _acc(acct="5566", amount="500.00", date=D, available_balance="2,400.00")),
    ("ac-has-a-credit", "Dear Customer, Your A/C XXXXX5566 has a credit by NACH- ACME DIV 24 25 of Rs 50.00 on 05/11/26. Avl Bal Rs 2,400.00.",
     _acc("payment_received", acct="5566", amount="50.00", date=D, available_balance="2,400.00")),
    ("neft-dotted-time", "Northwind: A/c XX5566 is credited with INR 2,400.00+ on 05NOV26 at 09.05.07 with UTR 600112345678 as NEFT. Your Avl Bal is INR 7,00,000.00 .",
     _acc("payment_received", "bank_transfer", acct="5566", amount="2,400.00", date=D, time="09:05:07", ref="600112345678", available_balance="7,00,000.00")),
    # Money a shop gave back, a payment with the dues after it, a refund named by its transaction, "Acc", four bare digits (P96).
    ("cc-shop-credit-dues", f"An amount of INR 500 received on your Northwind Bank Credit Card ending 4321 from {SHOP} on 05-11-26. Current Total Amount Due is INR 50 and Min Amount Due INR 50 due on 28-01-27.",
     _card("refund", amount="500", date=D, merchant=SHOP)),
    ("cc-payment-dues", "Payment of INR 500 received on your Northwind Bank Credit Card ending 4321 on 05-11-26. Current Total Amount Due is INR 50 and Min Amount Due INR 50 due on 28-01-27.",
     _card("payment_received", amount="500", date=D)),
    ("cc-refund-for-transaction", f"Refund for your transaction of Rs 500 at {SHOP} has been credited to your Card XX4321 on 05-11-26.", _card("refund", amount="500", date=D, merchant=SHOP)),
    ("cc-refund-as-cancelled", "Rs 500 credited back to Credit Card XX4321 as the order was cancelled.", _card("refund", amount="500")),
    ("cc-refund-on-cancellation", "Rs 500 refunded to Credit Card XX4321 on cancellation of your order.", _card("refund", amount="500")),
    ("cc-refund-next-log-in", "Rs 500 refunded to Credit Card XX4321, check it when you next log in.", _card("refund", amount="500")),
    ("cc-refund-if-not-received", f"Refund of Rs 500 credited to your Credit Card XX4321. If not received in 3 days contact us on {HELPLINE}.", _card("refund", amount="500")),
    ("cc-refund-in-case-of-queries", f"Rs 500 refunded to your Credit Card XX4321, in case of queries call {HELPLINE}.", _card("refund", amount="500")),
    ("ac-acc-word", "Your Northwind Acc XXXXXX5566 is credited for INR 500.00 on 05-Nov-26 from TEST USER. UPI Ref No 600112345678",
     _acc("payment_received", "upi", acct="5566", amount="500.00", date=D, merchant="TEST USER", ref="600112345678")),
    ("ac-bare-ending", f"UPI Mandate: Sent Rs.500.00 from Northwind Bank A/c 5566 To {SHOP} 05/11/26 Ref 600112345678 Not You? {TO_BLOCK}",
     _acc(rail="upi", acct="5566", amount="500.00", date=D, ref="600112345678")),
    ("ac-cents-only", "Rs .50 debited from A/c XX5566 on 05-11-26. Avl Bal Rs 2,400.00", _acc(acct="5566", amount=".50", date=D, available_balance="2,400.00")),
)  # fmt: skip



# Figures with no currency mark (8.8): rupees where the place in the sentence is certain. (slug, text, the answer and its raws)
UNMARKED = (
    ("debited-by-upi", f"Dear UPI user A/C X5566 debited by 500.0 on date 05Nov26 trf to TEST USER Refno 600112345678. If not u? call {HELPLINE}. -Northwind Bank",
     _acc(rail="upi", acct="5566", amount="500.0", merchant="TEST USER", date=D, ref="600112345678")),
    ("debited-for", "Your A/c XX5566 is debited for 1,234.56 on 05-11-26.", _acc(acct="5566", amount="1,234.56", date=D)),
    ("debited-with", "Your A/c XX5566 has been debited with 2,400 on 05-11-26.", _acc(acct="5566", amount="2,400", date=D)),
    ("credited-by", "A/c XX5566 credited by 500 on 05-11-26.", _acc("payment_received", acct="5566", amount="500", date=D)),
    ("credited-with", "Your A/c XX5566 is credited with 2,400.00 on 05-11-26. Avl Bal 98,765.43",
     _acc("payment_received", acct="5566", amount="2,400.00", date=D, available_balance="98,765.43")),
    ("figure-debited-from", "500.00 debited from A/c XX5566 on 05-11-26. Bal 2,400.00.", _acc(acct="5566", amount="500.00", date=D, available_balance="2,400.00")),
    ("spent", f"You have spent 1,234.56 on credit card XX4321 at {SHOP} on 05-11-26. Avl Lmt 7,00,000.00",
     _card(amount="1,234.56", date=D, merchant=SHOP, available_limit="7,00,000.00")),
    ("limit-is", f"Rs.500 spent on credit card XX4321 at {SHOP} on 05-11-26. Available limit is 98,765.43.",
     _card(amount="500", date=D, merchant=SHOP, available_limit="98,765.43")),
    ("balance-is", "Rs.500 credited to your A/c XX5566 on 05-11-26. Your available Bal is 98,765.43 .",
     _acc("payment_received", acct="5566", amount="500", date=D, available_balance="98,765.43")),
)  # fmt: skip
# The same places with something else in them, a number elsewhere, an unclear decimal mark, another currency beside. None is
# admitted from an unknown sender.
UNMARKED_NOT = (
    ("not-otp", "5566 is your OTP. A/c XX5566 login."),
    ("not-emis", "A/c XX5566 debited by 3 EMIs on 05-11-26."),
    ("not-a-date", "A/c XX5566 credited by 12-12-26."),
    ("not-a-reference", "A/c XX5566 debited by NEFT 600112345678."),
    ("not-a-long-number", "A/c XX5566 debited by 600112345678 on 05-11-26."),
    ("not-days", "A/c XX5566 debited. Bal 5 days."),
    ("not-points", "Card XX4321 credited with 500 points."),
    ("not-a-percentage", "A/c XX5566 credited with 7% on 05-11-26."),
    ("not-an-ending", "Paid from A/c XX5566 to card 4321."),
    ("not-unclear-thousands", "A/c XX5566 debited by 1.234 on 05-11-26."),
    ("not-unclear-comma", "A/c XX5566 debited by 1,23 on 05-11-26."),
    ("not-too-many-decimals", "A/c XX5566 debited by 12.345 on 05-11-26."),
    ("not-a-year", "A/c XX5566 debited for 2026."),
    ("not-a-complaint-number", "A/c XX5566: complaint received 1234 on 05-11-26."),
    ("not-books", "Library card XX4321: books received 2 on 05-11-26. Please return."),
    ("not-ringgit", "A/c XX5566 debited by RM 500 on 05-11-26. Bal 2,400."),
)


def _bill(event_type: str, **kw):
    return _read(event_type, None, "credit_card", card="4321", **kw)



DUE, SAID = "2026-11-05", "2026-10-16"
# Bills and balances of the same style: a learned sender's are read. They open no sender, except by a word such as
# "sent to your email" or "ignore if paid", which passes for a payment's verb and does no harm.
MOVES_WORDS = {"statement-email", "reminder-greeting", "statement-stmt"}
BILL_ALERTS = (
    ("statement-greeting", "Dear Customer, Credit Card XX4321 statement is generated. Total due Rs.2,400. Min due Rs.125. Pay by 05-Nov-26.",
     _bill("statement_generated", total_due="2,400", minimum_due="125", due_date=DUE)),
    ("statement-colon", "Statement for Credit Card XX4321: total due Rs.2,400, minimum due Rs.125, due on 05-Nov-26.",
     _bill("statement_generated", total_due="2,400", minimum_due="125", due_date=DUE)),
    ("statement-email", f"Dear Cardmember, your Northwind Bank Credit Card XX4321 statement dated 16-10-26 has been sent to your email. Total Amount Due: Rs.2,400, Minimum Amount Due: Rs.125, due date: 05-11-26. {TO_BLOCK}",
     _bill("statement_generated", total_due="2,400", minimum_due="125", statement_date=SAID, due_date=DUE)),
    ("reminder-greeting", "Dear Cardholder, amount due on Credit Card XX4321 is Rs.2,400, due by 05-11-26. Ignore if paid.",
     _bill("due_reminder", total_due="2,400", due_date=DUE)),
    ("reminder-link", "Reminder: total due on Credit Card XX4321: Rs.2,400, min due Rs.125, pay by 05/11/2026. Pay at https://example.com/p",
     _bill("due_reminder", total_due="2,400", minimum_due="125", due_date=DUE)),
    ("reminder-bare-card", "Dear Customer, payment for card XX4321 is due on 05-Nov-26. Total due: INR 2,400.00. Min due: INR 125.00",
     _bill("due_reminder", total_due="2,400.00", minimum_due="125.00", due_date=DUE)),
    ("limit-on-card", "Dear Customer, your available credit limit on Credit Card XX4321 is Rs.2,400.", _bill("balance_update", available_limit="2,400")),
    ("limit-colon", "Available limit on Credit Card XX4321: Rs.2,400", _bill("balance_update", available_limit="2,400")),
    ("balance-in", "Avl bal in A/c XX5566 is Rs.2,400 as on 05-11-26.", _read("balance_update", None, "bank_account", acct="5566", available_balance="2,400", date=DUE)),
    ("balance-greeting", "Dear Customer, A/c XX5566 balance is Rs.2,400.", _read("balance_update", None, "bank_account", acct="5566", available_balance="2,400")),
    ("statement-stmt", "Stmt for Credit Card XX4321: Total due Rs.2,400. Min due Rs.125. Payment due date 05-Nov-26. Ignore if paid.",
     _bill("statement_generated", total_due="2,400", minimum_due="125", due_date=DUE)),
    ("due-is-due", "Reminder: Rs.2,400 is due on 05-Nov-26 for your Credit Card XX4321. Minimum due Rs.125. Please pay to avoid charges.",
     _bill("due_reminder", total_due="2,400", minimum_due="125", due_date=DUE)),
    ("due-payment-of", "Dear Cardmember, payment of Rs.2,400 for Credit Card ending 4321 is due on 05-Nov-26.", _bill("due_reminder", total_due="2,400", due_date=DUE)),
    ("due-bill-of", "Your Credit Card XX4321 bill of Rs.2,400 is due by 05-Nov-26. Min due Rs.125. Pay now to avoid late fee.",
     _bill("due_reminder", total_due="2,400", minimum_due="125", due_date=DUE)),
    ("due-payable", "Total amount due of INR 2,400 on Credit Card XX4321 is payable by 05-Nov-26. Minimum amount due INR 125.00.",
     _bill("due_reminder", total_due="2,400", minimum_due="125.00", due_date=DUE)),
    ("balance-yesterday", "Available Bal in Northwind Bank A/c XX5566 as on yesterday:05-NOV-26 is INR 2,400.00. Cheques are subject to clearing.",
     _read("balance_update", None, "bank_account", acct="5566", available_balance="2,400.00", date=DUE)),
    ("statement-dr", "Your statement for Northwind Bank Credit Card no. XX4321 is generated. Due on: 05-11-26 Total amt: INR Dr. 2,400.00 Min amt due: INR Dr. 125.00 Pay at example.com To view fees & charges: https://example.com/f",
     _bill("statement_generated", total_due="2,400.00", minimum_due="125.00", due_date=DUE)),
    ("statement-of", "Statement for your Northwind Bank Credit Card XX4321 of INR 2,400.00 has been generated with due date 05-11-26. View it at example.com & to view the fees & charges, visit example.com ; Minimum amount due is INR 125.",
     _bill("statement_generated", total_due="2,400.00", minimum_due="125", due_date=DUE)),
    ("statement-due-amt", "Northwind Bank Credit Card XX4321 Statement: Total due amt: Rs.2,400.00 Min due amt: Rs.125.00 Due by:05-11-2026.",
     _bill("statement_generated", total_due="2,400.00", minimum_due="125.00", due_date=DUE)),
    ("statement-bank-owes", "Northwind Bank Credit Card XX4321 Statement: Total due amt: Rs.-500.00 Min due amt: Rs.0.00 Due by:Nil.",
     _bill("statement_generated", total_due="0.00", minimum_due="0.00")),
    # The total stands in its own currency's hundredths; the event keeps no rupee total from it (8.8).
    ("statement-other-currency", "Your statement of the card ending with 4321 is ready. The total amount due is USD 500.00. Minimum due is USD 50.00. Due date is 05Nov26",
     _bill("statement_generated", total_due="500.00", due_date=DUE)),
    ("balance-as-on", "Dear Customer, Avl Bal in A/c XX5566 as on 05-Nov-26 is Rs.2,400.", _read("balance_update", None, "bank_account", acct="5566", available_balance="2,400", date=DUE)),
)  # fmt: skip

# Not events for any sender (8.5): codes, payments that failed, payments that have not happened, offers.
# Each failed or not-yet marker stands in the sentence that holds the money figure.
NEGATIVES_EVERY_DIRECTORY = (
    ("otp-for-txn", "OTP for txn of Rs.1,234.56 on credit card XX4321 is 9087. Never share it with anyone."),
    ("otp-is-your", "5566 is your OTP for transaction of Rs.50 on debit card XX9087 at ACME STORE."),
    ("declined", "Txn of Rs.1,234.56 on credit card XX4321 at ACME STORE declined."),
    ("failed", "Payment of Rs.50 from A/c XX5566 to ACME STORE failed."),
    ("will-be-debited", "Rs.1,234.56 will be debited from A/c XX5566 on 05-11-26."),
    ("mandate-created", "Mandate created for Rs.1,234.56 on credit card XX4321 towards ACME STORE."),
    ("pre-approved-offer", "You have a pre-approved loan of up to Rs.7,00,000.00 on credit card XX4321. Apply now."),
    ("offer-beside-money-event", "Pre-approved offer on credit card XX4321: Rs.125 cashback credited on your next purchase. Apply now."),
    ("declined-txn-figure", "Txn Rs.500 on Northwind Bank Card XX4321 at ACME STORE declined."),
    ("offer-loan-link", "Get a loan of Rs.7,00,000 credited to your A/c XX5566 instantly. Click https://example.com/l"),
)
NEGATIVES_TWO_DIRECTORIES = (
    ("failed-unsuccessful", "UPI txn of Rs.125 from A/c XX5566 was unsuccessful."),
    ("failed-not-successful", "Your transaction of Rs.50 on debit card XX4321 was not successful."),
    ("failed-not-processed", "Purchase of Rs.2,400 on credit card XX9087 was not processed."),
    ("failed-could-not-be", "Txn of INR 50 on credit card XX4321 could not be completed."),
    ("failed-couldnt-be", "Rs.125 couldn't be debited from A/c XX778."),
    ("failed-unable-to", "We were unable to process your txn of Rs.50 on credit card XX4321."),
    ("failed-was-blocked", "Txn of Rs.1,234.56 on credit card XX4321 at ACME STORE was blocked."),
    ("failed-is-blocked", "Purchase of Rs.50 on debit card XX9087 is blocked."),
    ("failed-cancelled", "Transaction of Rs.2,400 on credit card XX4321 cancelled."),
    ("failed-canceled", "Transaction of Rs.2,400 on credit card XX4321 canceled."),
    ("failed-rejected", "Txn of ₹125 from A/c XX5566 rejected."),
    ("failed-not-completed", "Transaction of Rs.50 on credit card ending 4321 not completed."),
    ("failed-insufficient", "Txn of Rs.7,00,000.00 from A/c XX5566 not done, insufficient funds."),
    ("failed-with-footer", f"Txn of Rs.50 on credit card XX4321 at ACME STORE declined. Not you? Call {HELPLINE}."),
    ("not-yet-will-be-credited", "Rs.50 will be credited to A/c XX5566 on 05-11-26."),
    ("not-yet-will-be-charged", "Rs.125 will be charged on credit card XX4321 on 28-01-27."),
    ("not-yet-will-be-deducted", "INR 2,400 will be deducted from A/c XX778 on 28-01-27."),
    ("not-yet-will-be-processed", "Your payment of Rs.50 from A/c XX5566 will be processed on 05-11-26."),
    ("not-yet-will-be-auto-debited", "Rs.1,234.56 will be auto-debited from credit card XX4321 on 28-01-27."),
    ("not-yet-to-be-debited", "Rs.50 is to be debited from A/c XX5566 on 05-11-26."),
    ("not-yet-instruction", "Payment of INR 500 towards Merchant ACME STORE to be debited from Northwind Bank Credit Card XX4321, as per Standing Instruction AB12, is due by 05/11/2026."),
    ("not-yet-txn-figure", "Txn Rs.500 on Card XX4321 will be debited on 05-11-26."),
    ("not-yet-credited-back", "Rs.500 spent on credit card XX4321 will be credited back to your card."),
    ("failed-spent-at", "INR500 spent @ ACME STORE on Northwind Bank Credit Card XX4321 was declined."),
    ("not-yet-will-be-sent", "Rs.500 will be sent from A/c XX5566 to ACME STORE on 05-11-26."),
    ("not-yet-will-be-received", "Rs.500 will be received in your A/c XX5566 on 05-11-26."),
    ("not-yet-card-payment", "Your payment of Rs.500 for Card XX4321 will be processed on 05-11-26."),
    ("not-yet-refund-for", "Refund for your transaction of Rs.500 at ACME STORE will be credited to your Card XX4321."),
    ("failed-card-payment", "Your payment of Rs.500 for Card XX4321 was not processed."),
    # Money back told under a condition (P99).
    ("conditional-after", "Rs.500 credited back to Card XX4321 if the order is cancelled."),
    ("conditional-before", "In case of cancellation, Rs.500 is refunded to your A/c XX5566."),
    ("conditional-on-cancellation", "Rs.500 is refunded to Card XX4321 on cancellation of your order."),
    ("conditional-once", "Once the return is picked up, Rs.500 is credited to your credit card XX4321."),
    ("conditional-other-sentence", "Txn of Rs.500 on credit card XX4321 declined. If debited, the amount is credited back in 3 days."),
    ("not-yet-is-scheduled", "Payment of Rs.2,400 from A/c XX5566 to ACME STORE is scheduled."),
    ("not-yet-scheduled-for", "Payment of Rs.2,400 from A/c XX5566 scheduled for 28-01-27."),
    ("not-yet-mandate-registered", "UPI mandate of Rs.125 on A/c XX5566 registered."),
    ("not-yet-mandate-set-up", "Mandate of Rs.50 set up on A/c XX5566."),
    ("not-yet-mandate-approved", "Mandate of Rs.50 on credit card XX9087 approved."),
    ("not-yet-request-received", "Your request to pay Rs.50 from A/c XX5566 is received."),
    ("not-yet-request-raised", "Request raised for a payment of Rs.125 from A/c XX778."),
    ("not-yet-can-be", "Rs.7,00,000 can be credited to your A/c XX5566 today."),
    ("offer-eligible", "You are eligible for Rs.7,00,000 credited to A/c XX5566."),
    ("offer-need-money", "Need money? Rs.7,00,000 credited to your A/c XX5566 in 10 minutes. Click https://example.com/l"),
    ("offer-win", "Win Rs.2,400 credited to your credit card XX4321 this week. Click https://example.com/w"),
    ("declined-after-name", "Txn of Rs.500 on credit card XX4321 at ACME STORE DECLINED due to insufficient funds."),
    ("declined-named-shop", "Txn of Rs.500 on credit card XX4321 at DECLINED CAFE declined."),
    ("auto-debit-unsuccessful", "Auto-debit of Rs.500 from your credit card XX4321 was unsuccessful."),
    ("not-yet-initiated", "Payment of Rs.2,400 from A/c XX5566 to ACME STORE initiated."),
    ("declined-foreign", "Your transaction of USD 25.00 on credit card XX4321 at ACME STORE was declined."),
    ("forex-card-loaded", "Your Forex Card XX4321 has been loaded with USD 500.00."),
)
# Dropped by the admission gate only: from a sender the phone knows these are ordinary messages.
NEGATIVES_UNKNOWN_SENDER = (
    ("withdrawal-pending", "Your request for withdrawal of Rs.500 from A/c XX5566 is pending."),
    ("card-can-be-used", "Credit card XX4321 can be used for Rs.500 at ACME STORE."),
    ("shop-order-no-ending", "Order confirmed. Rs.500 paid at ACME STORE. Thank you."),
    ("shop-order-card-word-no-ending", "Order confirmed. Rs.500 paid by card at ACME STORE."),
)
PERSONAL_BODY = "Hi, I sent you Rs 500 from my A/c XX5566 for lunch."

HEADER_GROUP_BODY = Body(
    text="Rs.1,234.56 spent on credit card XX4321 at ACME STORE on 05-11-26.",
    gate=True,
    event=True,
    structural=structural("spend", "card", "credit_card",
                          {"amount": 123456, "card_last4": "4321", "merchant": "ACME STORE", "txn_date": "2026-11-05"}),  # fmt: skip
    raws={"amount": "1,234.56", "card_last4": "4321"},
)

# ---------------------------------------------------------------- headers and expectations


def header_text(prefix: str | None, raw_key: str, suffix: str | None, lower: bool) -> str:
    text = (f"{prefix}-" if prefix else "") + raw_key + (f"-{suffix}" if suffix else "")
    return text.lower() if lower else text


def parse_header(header: str) -> tuple[str, str | None] | None:
    """template-format.md 5.1 with the suffix letter kept: (key, category), or None when invalid."""
    s = "".join(chr(ord(c) - 32) if "a" <= c <= "z" else c for c in header.strip(" \t"))
    m = re.fullmatch(r"[A-Z0-9]{2}-(.+)", s)
    if m:
        s = m.group(1)
    category = None
    m = re.fullmatch(r"(.+)-([A-Z])", s)
    if m:
        s, category = m.group(1), m.group(2)
    s = s.replace("-", "")
    if not re.fullmatch(r"[A-Z0-9]{2,20}", s):
        return None
    return s, category


def expect(header: str, directory: str, body: Body) -> dict:
    """What the pipeline of 8.1 does with the message, stage by stage. A stage that is not reached reads as
    admitted null, likely_event false, structural null."""
    parsed = parse_header(header)
    header_out = None if parsed is None else {"key": parsed[0], "category": parsed[1]}
    rejected = dict(admitted=None, likely_event=False, stored=False, structural=None)
    if parsed is None or not re.search(r"[A-Z]", parsed[0]):
        return dict(header=header_out, verdict="rejected_unregistered", **rejected)
    key, category = parsed
    if category == "P":
        return dict(header=header_out, verdict="rejected_promotional", **rejected)
    if directory in KNOWN:
        verdict, admitted, reached = "known", None, True
    elif category == "G":
        return dict(header=header_out, verdict="rejected_unregistered", **rejected)
    else:
        verdict, admitted, reached = "unknown", body.gate, body.gate
    # Every message of a learned sender passes a body test first (8.5): being known opens nothing by itself.
    if directory == "learned":
        reached = body.kept_from_learned
    likely = reached and body.event
    return dict(header=header_out, verdict=verdict, admitted=admitted, likely_event=likely, stored=likely,
                structural=body.structural if likely else None)  # fmt: skip


RECEIVED_AT = {
    "A": MOMENTS["A"][2], "B": MOMENTS["B"][2],
    "bill-A": BILL_MOMENTS["A"][2], "bill-B": BILL_MOMENTS["B"][2],
}  # fmt: skip


@dataclass
class Case:
    slug: str
    header: str
    directory: str
    body: Body

    def to_json(self, group: str, index: int) -> dict:
        return {
            "id": f"{group}-{index:03d}-{self.slug}",
            "header": self.header,
            "directory": self.directory,
            "received_at": RECEIVED_AT[self.body.moment],
            "body": self.body.text,
            "expected": expect(self.header, self.directory, self.body),
        }


# ---------------------------------------------------------------- the groups


def group_headers() -> list[Case]:
    """Every header shape of 8.5 over one message, so the header alone decides the outcome."""
    s = Sampler("headers")
    other_lengths = Cycle(s.rng, ("NWB", "MRDN", "LKSHR", "TDWATER", "MERIDIAN", "LAKESHORE"))
    prefix = Cycle(s.rng, PREFIXES)
    cases = []
    for with_prefix in (False, True):
        for shape in ("six_letters", "three_to_nine_letters", "letters_and_digits", "inner_hyphen"):
            for suffix in (None, "S", "T", "P", "G", "X"):
                for lower in (False, True):
                    raw_key = {"six_letters": "NWBANK", "letters_and_digits": "MRDN24", "inner_hyphen": "TDW-TRB"}.get(shape)
                    raw_key = raw_key or other_lengths()
                    header = header_text(prefix() if with_prefix else None, raw_key, suffix, lower)
                    slug = "-".join((
                        "prefix" if with_prefix else "bare", shape.replace("_", "-"),
                        f"suffix-{suffix.lower()}" if suffix else "no-suffix", "lower" if lower else "upper",
                    ))  # fmt: skip
                    cases.append(Case(slug, header, s.directory_even(), HEADER_GROUP_BODY))
    for slug, header in (
        ("ten-digit-number", "9000000001"),
        ("plus-91-number", "+919000000001"),
        ("numeric-short-code", "5566"),
        ("numeric-short-code-prefix-suffix", "AD-5566-S"),
        ("empty", ""),
        ("blank", " "),
        ("suffix-only", "-S"),
        ("too-long", "AD-NORTHWINDTIDEWATERBANK-S"),
    ):
        cases.append(Case("not-a-business-" + slug, header, "none", HEADER_GROUP_BODY))
    return cases


def _txn_case(s: Sampler, verb: str, wording: str, order: str, slug: str | None = None, **kw) -> Case:
    body = transaction(s, verb, wording, order, **kw)
    header = s.header()
    bank = BANK_OF_KEY[parse_header(header)[0]]
    if bank and s.rng.chance(1, 3):  # the sign-off many banks end with; it follows a finished sentence
        body.text += f" - {bank}"
        body.meta["sign_off"] = True
    return Case(slug or f"{verb}-{wording}-{order}".replace("_", "-"), header, s.directory(), body)


def _orders_for(verb: str):
    return ORDERS if VERBS[verb]["cues"] else ORDERS[:2]


def group_amounts() -> list[Case]:
    """Every way of writing the money figure: mark × decimals and grouping × space."""
    s = Sampler("amounts")
    shapes = Cycle(s.rng, (("spent", "credit_card"), ("debited", "account"), ("credited", "account"),
                           ("purchase", "debit_card"), ("refunded", "credit_card"), ("paid", "upi_account")))  # fmt: skip
    order = Cycle(s.rng, ORDERS)
    cases = []
    for style in STYLES:
        for form in NUMBER_FORMS:
            verb, wording = shapes()
            slug = f"{style.name}-{form}".replace("_", "-")
            cases.append(_txn_case(s, verb, wording, order(), slug, style=style, number_form=form))
    return cases


def group_endings() -> list[Case]:
    """Every way of printing the card or account tail, and no tail at all."""
    s = Sampler("endings")
    order = Cycle(s.rng, ORDERS[:2])
    cases = []
    for ending in CARD_ENDINGS:
        for verb, wording in (("spent", "credit_card"), ("purchase", "debit_card"), ("received", "credit_card"),
                              ("refunded", "credit_card"), ("withdrawn", "atm_debit_card")):  # fmt: skip
            slug = f"{ending.name}-{ending.raw}-{verb}-{wording}".replace("_", "-")
            cases.append(_txn_case(s, verb, wording, order(), slug, ending=ending))
    for ending in ACCT_ENDINGS:
        for verb, wording in (("debited", "account"), ("credited", "account"), ("sent", "upi_account"),
                              ("withdrawn", "atm_account"), ("paid", "neft")):  # fmt: skip
            slug = f"{ending.name}-{verb}-{wording}".replace("_", "-")
            cases.append(_txn_case(s, verb, wording, order(), slug, ending=ending))
    for verb, wording in (("spent", "credit_card"), ("debited", "account"), ("credited", "account"),
                          ("refunded", "debit_card"), ("sent", "upi_account")):  # fmt: skip
        for directory in ("none", s.known()):
            body = transaction(s, verb, wording, order(), ending=NO_ENDING)
            slug = f"none-{verb}-{wording}".replace("_", "-")
            cases.append(Case(slug, s.header(), directory, body))
    return cases


def group_transactions() -> list[Case]:
    """Verb × rail and funding wording × word order, with dates, times, balances, references and footers."""
    s = Sampler("transactions")
    cases = []
    pairs = [(verb, wording) for verb, spec in VERBS.items() for wording in spec["wordings"]]
    for verb, wording in pairs:
        for order in _orders_for(verb):
            cases.append(_txn_case(s, verb, wording, order))
    extra = Cycle(s.rng, pairs)
    for _ in range(70):
        verb, wording = extra()
        cases.append(_txn_case(s, verb, wording, s.rng.pick(_orders_for(verb))))
    return cases


BILL_KINDS = ("statement_generated", "statement_dated", "statement_ready", "due_on", "due_payment",
              "minimum_due", "due_date_only", "pay_by")  # fmt: skip


def group_bills() -> list[Case]:
    """Statements, due reminders and balance messages: kept from a known sender, never enough to learn one."""
    s = Sampler("bills")
    cases = []
    for kind in BILL_KINDS:
        for inst in ("credit", "bare", "none"):
            for _ in range(2):
                body = bill(s, kind, inst)
                slug = f"{kind}-{'no-tail' if inst == 'none' else inst + '-card'}".replace("_", "-")
                cases.append(Case(slug, s.header(), s.directory_even(), body))
    for inst in ("acct", "debit", "credit"):
        for _ in range(4):
            body = balance_update(s, inst)
            slug = "balance-" + {"acct": "account", "debit": "debit-card", "credit": "credit-card"}[inst]
            cases.append(Case(slug, s.header(), s.directory_even(), body))
    return cases


def _fixed_cases(s: Sampler, rows, *, event: bool, kind: str, directories) -> list[Case]:
    cases = []
    for slug, text, *rest in rows:
        gate = rest[0] if rest else False
        for directory in directories(s):
            body = fixed(text, gate=gate, event=event, kind=kind, name=slug)
            cases.append(Case(slug, s.header(), directory, body))
    return cases


def group_declined_types() -> list[Case]:
    s = Sampler("declined-types")
    return _fixed_cases(s, DECLINED_TYPES, event=True, kind="declined_type", directories=lambda s: ("none",) + KNOWN)


def group_unanswerable() -> list[Case]:
    s = Sampler("unanswerable")
    return _fixed_cases(s, UNANSWERABLE, event=True, kind="unanswerable", directories=lambda s: ("none", s.known()))


def group_footers() -> list[Case]:
    s = Sampler("footers")
    return [Case(slug, s.header(), directory, fixed(text, gate=True, event=True, read=read, raws=raws, kind="footer", name=slug))
            for slug, text, (read, raws) in FOOTED for directory in ("none", s.known())]  # fmt: skip


def group_other_currencies() -> list[Case]:
    s = Sampler("other-currencies")
    return [Case(slug, s.header(), directory, fixed(text, gate=True, event=True, read=read, raws=raws, kind="other_currency", name=slug))
            for slug, text, (read, raws) in OTHER_CURRENCIES for directory in ("none", s.known())]  # fmt: skip


# A bare ending is read from a bank the phone knows; it opens no unknown sender (8.5).
NO_MASK = {"cc-bare-ending", "ac-bare-ending"}


def group_bank_alerts() -> list[Case]:
    s = Sampler("bank-alerts")
    cases = []
    for slug, text, (read, raws) in ALERTS:
        for directory in ("none", s.known()):
            cases.append(Case(slug, s.header(), directory, fixed(text, gate=slug not in NO_MASK, event=True, read=read, raws=raws, kind="alert", name=slug)))
    for slug, text, (read, raws) in BILL_ALERTS:
        for directory in ("learned", "listed", "none"):
            body = fixed(text, gate=slug in MOVES_WORDS, event=True, read=read, raws=raws, kind="alert", name=slug)
            body.learned, body.moment = True, "bill-A"
            cases.append(Case(slug, s.header(), directory, body))
    return cases


def unmarked_alert(slug: str, text: str, read: dict, raws: dict) -> Body:
    """Only a marked figure opens an unknown sender; a learned one is read."""
    body = fixed(text, gate="Rs." in text, event=True, read=read, raws=raws, kind="unmarked", name=slug)
    body.learned = True
    return body


def group_no_currency_mark() -> list[Case]:
    s = Sampler("no-currency-mark")
    cases = [Case(slug, s.header(), directory, unmarked_alert(slug, text, read, raws))
             for slug, text, (read, raws) in UNMARKED for directory in ("none", "learned", s.known())]  # fmt: skip
    return cases + _fixed_cases(s, UNMARKED_NOT, event=False, kind="negative", directories=lambda s: ("none", "learned"))


def group_other_side() -> list[Case]:
    s = Sampler("other-side")
    cases = []
    for slug, text, gate, event, read in OTHER_SIDE:
        answer, raws = read or (None, None)
        for directory in DIRECTORIES:
            body = fixed(text, gate=gate, event=event, read=answer, raws=raws, kind="other_side", name=slug)
            body.learned = True if slug in BILLED_ELSEWHERE else None
            cases.append(Case(slug, s.header(), directory, body))
    return cases


def group_negatives() -> list[Case]:
    s = Sampler("negatives")
    cases = _fixed_cases(s, NEGATIVES_EVERY_DIRECTORY, event=False, kind="negative", directories=lambda s: DIRECTORIES)
    cases += _fixed_cases(s, NEGATIVES_TWO_DIRECTORIES, event=False, kind="negative",
                          directories=lambda s: ("none", s.known()))  # fmt: skip
    # From a known sender these would be events; only the unknown-sender outcome is fixed here.
    cases += _fixed_cases(s, NEGATIVES_UNKNOWN_SENDER, event=True, kind="negative", directories=lambda s: ("none",))
    personal = fixed(PERSONAL_BODY, gate=True, event=True, kind="negative", name="personal-number")
    cases.append(Case("personal-ten-digit-number", "9000000001", "none", personal))
    cases.append(Case("personal-plus-91-number", "+919000000002", "none", personal))
    return cases


GROUPS = {
    "headers": ("Header shapes of template-format.md 5.1 and the verdicts of phone-data-model.md 8.5, over one message.", group_headers),
    "amounts": ("Currency mark, decimals, grouping and spacing of the money figure.", group_amounts),
    "endings": ("Masked card and account tails as banks print them, and messages with no tail.", group_endings),
    "transactions": ("Completed payments, credits and refunds: verb, rail and funding wording, word order, trailers.", group_transactions),
    "bills": ("Statements, due reminders and balance messages.", group_bills),
    "declined-types": ("Fee, EMI and reward-point messages: stored, left to the phone's model by the structural extractor.", group_declined_types),
    "unanswerable": ("Stored messages the structural extractor must not answer: one ambiguity each.", group_unanswerable),
    "footers": ("Payments with a line about something else after them, and cards of no stated kind.", group_footers),
    "bank-alerts": ("Alerts in the shapes Indian banks use: greetings, dispute lines, balance lines, run-together sentences.", group_bank_alerts),
    "other-currencies": ("Payments in other currencies, with and without the rupees they came to.", group_other_currencies),
    "no-currency-mark": ("Figures with no currency mark: rupees where their place is certain, else nothing.", group_no_currency_mark),
    "other-side": ("Messages of senders that are no bank about the user's card or account.", group_other_side),
    "negatives": ("Messages that must store nothing: codes, failed and not-yet payments, offers, shop and personal messages.", group_negatives),
}  # fmt: skip


def build() -> dict[str, list[Case]]:
    return {name: make() for name, (_, make) in GROUPS.items()}


def render(name: str, cases: list[Case]) -> str:
    doc = {
        "fixture_format": FIXTURE_FORMAT,
        "generator": {"seed": SEED, "version": VERSION},
        "group": name,
        "cases": [case.to_json(name, i + 1) for i, case in enumerate(cases)],
    }
    return json.dumps(doc, ensure_ascii=False, indent=2) + "\n"


def render_all() -> dict[str, str]:
    groups = build()
    for name, cases in groups.items():
        for case in cases:
            self_check(name, case)
    return {f"{name}.json": render(name, cases) for name, cases in groups.items()}


# ---------------------------------------------------------------- self-check

_DIGIT_RUN = re.compile(r"[0-9]+")


def digit_isolated(text: str, start: int, end: int) -> bool:
    """template-format.md 7.1."""
    if start > 0:
        b = text[start - 1]
        if b.isdigit() or (b in ".," and start >= 2 and text[start - 2].isdigit()):
            return False
    if end < len(text):
        b = text[end]
        if b.isdigit() or (b in ".," and end + 1 < len(text) and text[end + 1].isdigit()):
            return False
    return True


def literal_and_isolated(text: str, raw: str) -> bool:
    start = text.find(raw)
    while start >= 0:
        if digit_isolated(text, start, start + len(raw)):
            return True
        start = text.find(raw, start + 1)
    return False


def self_check(group: str, case: Case) -> None:
    """A generator bug must not become a wrong fixture: the body is already canonical text, every digit value
    was read from a literal, digit-isolated run, and what is claimed is consistent."""
    body = case.body
    where = f"{group}/{case.slug}"
    if body.text != " ".join(body.text.split()) or not body.text:
        raise AssertionError(f"{where}: body is not canonical text")
    if body.gate and not body.event:
        raise AssertionError(f"{where}: a message the gate admits is always a likely event")
    if body.structural is None:
        return
    fields = body.structural["fields"]
    for name, raw in body.raws.items():
        if not literal_and_isolated(body.text, raw):
            raise AssertionError(f"{where}: {name} raw {raw!r} is not a digit-isolated substring")
        value = fields[name]
        want = _last4(raw) if name == "card_last4" else _acct(raw) if name == "account_suffix" else (
            hundredths(raw) if name == "amount" and "currency" in fields else paise(raw)
        )
        if value != want:
            raise AssertionError(f"{where}: {name} is {value!r}, its raw {raw!r} converts to {want!r}")
    for name in ("merchant", "vpa", "upi_ref", "txn_ref"):
        if name in fields and fields[name] not in body.text:
            raise AssertionError(f"{where}: {name} {fields[name]!r} is not in the body")


# ---------------------------------------------------------------- command line


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--check", action="store_true", help="fail when the checked-in files differ from a fresh run")
    parser.add_argument("--out", type=Path, default=OUT_DIR, help="output directory (default: docs/specs/fixtures/generic)")
    args = parser.parse_args(argv)
    files = render_all()
    total = sum(text.count('"id": ') for text in files.values())
    if args.check:
        problems = []
        for name, text in files.items():
            path = args.out / name
            if not path.exists():
                problems.append(f"{name}: missing")
            elif path.read_text(encoding="utf-8") != text:
                problems.append(f"{name}: differs from a fresh run")
        present = {p.name for p in args.out.glob("*.json")} if args.out.is_dir() else set()
        problems += [f"{name}: not written by the generator" for name in sorted(present - set(files))]
        if problems:
            print("sms-fixture-gen: fixtures are stale; run python3 tools/sms-fixture-gen/gen.py", file=sys.stderr)
            for p in problems:
                print("  " + p, file=sys.stderr)
            return 1
        print(f"sms-fixture-gen: OK ({len(files)} files, {total} cases, seed {SEED}, version {VERSION})")
        return 0
    args.out.mkdir(parents=True, exist_ok=True)
    for name, text in files.items():
        (args.out / name).write_text(text, encoding="utf-8")
    print(f"sms-fixture-gen: wrote {len(files)} files, {total} cases to {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
