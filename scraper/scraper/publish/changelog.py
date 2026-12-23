"""Changelog entries (catalog-schema.md section 2, changelog entry).

Entries are computed by comparing the previous snapshot's content with the new
one entity by entity, so ``op`` and ``fields`` are always exactly what a phone
will see change. Each entry is then explained from the change ledger: the
ledger row that caused it supplies ``reason`` and ``citation``. A difference no
ledger row explains (a seed-only change to an entity table) gets reason
``source_changed`` and no citation (server-interfaces.md 4.4, snapshot).
"""

from __future__ import annotations

from collections.abc import Callable, Iterable
from dataclasses import dataclass
from typing import Any

# snapshot collection -> (changelog entity, function giving the entry id)
COLLECTIONS: dict[str, tuple[str, Callable[[dict], str]]] = {
    "issuers": ("issuer", lambda x: x["id"]),
    "products": ("product", lambda x: x["id"]),
    "spend_categories": ("spend_category", lambda x: x["id"]),
    "benefit_rules": ("benefit_rule", lambda x: x["id"]),
    "lounge_programmes": ("lounge_programme", lambda x: x["id"]),
    "lounges": ("lounge", lambda x: x["id"]),
    "card_programmes": ("card_programme", lambda x: f"{x['product_id']}/{x['programme_id']}"),
    "senders": ("sender", lambda x: x["key"]),
}

CARD_RULES = ("issuers", "products", "spend_categories", "benefit_rules", "senders")
LOUNGES = ("lounge_programmes", "lounges", "card_programmes")

LABELS = {
    "issuer": "Issuer",
    "product": "Card product",
    "spend_category": "Spend category",
    "benefit_rule": "Benefit rule",
    "lounge_programme": "Lounge programme",
    "lounge": "Lounge",
    "card_programme": "Card lounge programme",
    "sender": "Sender",
}


@dataclass(frozen=True)
class Explanation:
    """Why an entity changed, from one ledger row."""

    reason: str
    citation: dict[str, Any] | None
    # Appended to the entry's summary, e.g. "Confirmed by owner review." for a change
    # that rests on the owner's review page rather than on a cited fact.
    note: str | None = None


def _item_key(collection: str, item: dict) -> tuple:
    entity_id = COLLECTIONS[collection][1](item)
    if collection == "card_programmes":
        return (entity_id, item["effective_from"])
    return (entity_id,)


def _summary(label: str, entity_id: str, op: str, paths: list[str], item: dict | None) -> str:
    name = ""
    if item:
        name = item.get("short_name") or item.get("title") or item.get("name") or ""
    who = f"{label} {entity_id}" + (f" ({name})" if name else "")
    if op == "add":
        text = f"{who} added."
    elif op == "remove":
        text = f"{who} removed."
    elif paths:
        text = f"{who}: {', '.join(paths)} changed."
    else:
        text = f"{who}: citations updated."
    if len(text) > 280:
        text = text[:277] + "..."
    return text


def diff_entries(
    old: dict[str, Any] | None,
    new: dict[str, Any],
    collections: Iterable[str] = tuple(COLLECTIONS),
) -> list[dict[str, Any]]:
    """Entity-level differences between two snapshot documents, without reason.

    Each entry has ``op``, ``entity``, ``id``, ``summary`` and, for updates of
    fields other than citations, ``fields`` (``path``, ``before``, ``after``).
    """
    out: list[dict[str, Any]] = []
    for coll in collections:
        entity, _ = COLLECTIONS[coll]
        before = {_item_key(coll, x): x for x in (old or {}).get(coll, [])}
        after = {_item_key(coll, x): x for x in new.get(coll, [])}
        for key in sorted(set(before) | set(after), key=lambda k: tuple(str(p) for p in k)):
            entity_id = key[0]
            b, a = before.get(key), after.get(key)
            if b == a:
                continue
            if b is None:
                op, fields = "add", []
            elif a is None:
                op, fields = "remove", []
            else:
                op = "update"
                fields = [
                    {"path": k, "before": b.get(k), "after": a.get(k)}
                    for k in dict.fromkeys([*b, *a])
                    if k != "citations" and b.get(k) != a.get(k)
                ]
            entry: dict[str, Any] = {
                "op": op,
                "entity": entity,
                "id": entity_id,
                "summary": _summary(
                    LABELS[entity], entity_id, op, [f["path"] for f in fields], a or b
                ),
            }
            if fields:
                entry["fields"] = fields
            out.append(entry)
    return out


def explain(
    entries: list[dict[str, Any]],
    explanations: dict[tuple[str, str], Explanation],
    default_reason: str = "source_changed",
) -> list[dict[str, Any]]:
    """Attach ``reason`` and ``citation`` to each entry, in schema key order."""
    out = []
    for e in entries:
        ex = explanations.get((e["entity"], e["id"]))
        summary = e["summary"]
        if ex and ex.note:
            summary = f"{summary} {ex.note}"
            if len(summary) > 280:
                summary = summary[:277] + "..."
        entry = {
            "op": e["op"],
            "entity": e["entity"],
            "id": e["id"],
            "summary": summary,
        }
        if "fields" in e:
            entry["fields"] = e["fields"]
        entry["reason"] = ex.reason if ex else default_reason
        if ex and ex.citation is not None:
            entry["citation"] = ex.citation
        out.append(entry)
    return out


def dataset_changed(
    old: dict[str, Any] | None, new: dict[str, Any], collections: Iterable[str]
) -> bool:
    if old is None:
        return True
    return any(old.get(c) != new.get(c) for c in collections)
