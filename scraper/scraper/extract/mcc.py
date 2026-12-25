"""Merchant category codes: the table, and how the codes a document prints become spend
categories (data-pack.md section 9). No model is involved.

The table is ``mcc.json`` of the data pack, in ``PACK_DIR`` (default: the repo's
``data/pack``). A code stands for a whole category only when the table marks it ``main``:
"no points on parking (7523)" does not exclude cabs. Or a list stands for it, when it has
every one of the category's ``core`` codes (D109): all six kinds of school are education.

*Held* means the code joins the fact's unmapped terms, so the fact goes to review as one
with an unknown category does. The code itself always stays on the fact.
"""

from __future__ import annotations

import json
import os
import re
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from scraper.core.codes import RANGE_WORD, covers, find_code

REPO_PACK_DIR = Path(__file__).resolve().parents[3] / "data" / "pack"
_ITEM_RE = re.compile(rf"(?:MCCs?\s*)?([0-9]{{4}})(?:\s*{RANGE_WORD}\s*([0-9]{{4}}))?", re.I)


@dataclass(frozen=True)
class Kind:
    """What the table says about a printed code or range."""

    category: str | None
    main: bool


@dataclass(frozen=True)
class MccTable:
    codes: Mapping[str, Kind] = field(default_factory=dict)
    ranges: Sequence[tuple[str, str, Kind]] = ()
    core: Mapping[str, Sequence[str]] = field(default_factory=dict)

    def stand_for(self, items: Sequence[str]) -> dict[str, list[str]]:
        """The categories a document's list of codes names as a whole, each with the items
        that say so: a main code, or all of the category's core codes together."""
        out: dict[str, set[str]] = {}
        for i in items:
            if (k := self.find(i)) and k.main and k.category:
                out.setdefault(k.category, set()).add(i)
        for category, codes in self.core.items():
            if all(covers(items, code) for code in codes):
                having = {i for i in items if any(covers([i], code) for code in codes)}
                out.setdefault(category, set()).update(having)
        return {category: sorted(found) for category, found in sorted(out.items())}

    def find(self, item: str) -> Kind | None:
        """``item`` is a code or ``from-to``. None: the table does not know it.

        A range takes every entry it overlaps, and has a category only when all of them
        have that one."""
        first, _, last = item.partition("-")
        if not last:
            if first in self.codes:
                return self.codes[first]
            last = first
            found = set()
        else:
            found = {k for code, k in self.codes.items() if first <= code <= last}
        found |= {k for start, end, k in self.ranges if start <= last and first <= end}
        if not found:
            return None
        categories = {k.category for k in found}
        if len(categories) > 1:
            return Kind(None, False)
        return Kind(categories.pop(), all(k.main for k in found))


def load_table(directory: str | Path | None = None) -> MccTable:
    """The table from ``mcc.json`` in ``directory`` (default ``PACK_DIR``).

    Without it extract must not run: every code would be unknown."""
    path = Path(directory or os.environ.get("PACK_DIR") or REPO_PACK_DIR) / "mcc.json"
    try:
        doc = json.loads(path.read_text("utf-8"))
    except FileNotFoundError as exc:
        raise FileNotFoundError(
            f"the merchant code table {path} is missing: set PACK_DIR to the directory"
            " that holds the data pack's parts (data/pack in the repo)"
        ) from exc
    if doc["format"] != 1:
        raise ValueError(f"{path}: format {doc['format']} is not 1")
    if not doc["codes"]:
        raise ValueError(f"{path}: the merchant code table is empty")
    codes = {e["code"]: Kind(e["category"], e["main"]) for e in doc["codes"]}
    core = doc.get("core", {})
    for category, needed in core.items():
        # An empty set would be covered by every list.
        if not needed or any(c not in codes or codes[c].category != category for c in needed):
            raise ValueError(f"{path}: core codes of {category} are not codes of that category")
    return MccTable(
        codes,
        [(e["from"], e["to"], Kind(e["category"], e["main"])) for e in doc["ranges"]],
        core,
    )


def parse_items(raw: Any) -> tuple[list[str], list[str]]:
    """The model's list of codes as the catalog writes it (``"6513"``, ``"3000-3299"``,
    ascending and unique), and the items that are no code or range (``"30xx"``), which the
    owner has to see. ValueError when it is not a list of texts or numbers."""
    if raw is None:
        return [], []
    if not isinstance(raw, list):
        raise ValueError("must be a list of codes")
    codes, unreadable = set(), set()
    for item in raw:
        if isinstance(item, bool) or not isinstance(item, str | int):
            raise ValueError(f"{item!r} is not a merchant category code")
        text = " ".join(str(item).split())
        if m := _ITEM_RE.fullmatch(text):
            codes.add("-".join(sorted({m[1], m[2] or m[1]})))
        elif text:
            unreadable.add(text)
    return sorted(codes), sorted(unreadable)


def not_quoted(items: Iterable[str], *quotes: str) -> list[str]:
    """The items that no quote prints."""
    return [i for i in items if not any(find_code(i, quote) for quote in quotes)]


@dataclass(frozen=True)
class Mapped:
    eligible: list[str]
    excluded: list[str]
    held: tuple[tuple[str, str], ...]  # (list, "MCC 9999"), as unmapped terms
    added: dict[str, list[str]]  # category the codes added -> the items it came from


def map_codes(
    table: MccTable,
    categories: frozenset[str],
    *,
    include: Sequence[str] = (),
    exclude: Sequence[str] = (),
    eligible: Sequence[str] = (),
    excluded: Sequence[str] = (),
) -> Mapped:
    """Add the categories that ``include`` and ``exclude`` stand for to the two lists the
    document's words gave. ``categories``: every spend category id.

    A category the codes would put on both sides is added to neither."""
    kinds = {i: table.find(i) for i in (*include, *exclude)}
    add_in, add_out = (
        {c: found for c, found in table.stand_for(items).items() if c in categories}
        for items in (include, exclude)
    )
    both = (set(add_in) | set(eligible)) & (set(add_out) | set(excluded))
    now_in = [*eligible, *sorted(set(add_in) - both - set(eligible))]
    now_out = [*excluded, *sorted(set(add_out) - both - set(excluded))]

    refused = {i for c, found in add_out.items() if c not in now_out for i in found}
    held = []
    for i in include:
        k = kinds[i]
        if k is None or k.category not in now_in:
            held.append(("eligible", f"MCC {i}"))
    for i in exclude:
        if kinds[i] is None or i in refused:
            held.append(("excluded", f"MCC {i}"))
    added = {c: add_in[c] for c in now_in if c not in eligible}
    added |= {c: add_out[c] for c in now_out if c not in excluded}
    return Mapped(now_in, now_out, tuple(held), added)
