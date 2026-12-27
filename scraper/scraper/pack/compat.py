"""The writer's check that released apps can read a pack (data-pack.md section 4).

`scraper.pack.released` says what they read, format by format; until a release has users
(D117) it is taken again with every change of a format. A pack
must hold every format there, and a part of such a format must keep its rules, whatever
the current schemas and `parts.py` allow. A new format of a part gets its schema and rules
there and a line in RELEASED here.
"""

from __future__ import annotations

from collections.abc import Callable, Mapping
from functools import cache
from importlib import resources
from itertools import islice
from typing import Any

from scraper.pack.released import catalog, manifest, parts, reader

# (name, format) -> the rules beyond the schema, over the parsed part (bytes for the
# binary one).
RELEASED: dict[tuple[str, int], Callable[[Any], list[str]]] = {
    ("catalog", 1): catalog.problems,
    **{(name, 1): rules for name, rules in parts.RULES.items()},
}
BINARY = ("sender_headers", 1)


@cache
def _validator(name: str, number: int) -> Any:
    file = resources.files("scraper.pack.released").joinpath(f"{name}.{number}.schema.json")
    return reader.Validator(reader.load(file.read_bytes()))


def released_problems(name: str, number: int, content: bytes) -> list[str]:
    """Why a released app would refuse this part. Nothing for a format none of them reads."""
    rules = RELEASED.get((name, number))
    if rules is None:
        return []
    if len(content) > parts.MAX_BYTES[name]:
        return [f"{len(content)} bytes are too many"]
    if (name, number) == BINARY:
        return rules(content)
    try:
        doc = reader.load(content)
    except ValueError as exc:
        return [str(exc)]
    errors = islice(_validator(name, number).iter_errors(doc), 20)
    shape = [f"{e.json_path}: {e.message[:200]}" for e in errors]
    return shape or rules(doc)


def released_pack_problems(held: Mapping[str, tuple[int, int]]) -> list[str]:
    """`held` maps a part's name to its format and size. An app finds every part it needs
    in a format it reads, and no more bytes than it takes."""
    out = [
        f"no {name} of format {number}, which released apps read"
        for name, number in RELEASED
        if held.get(name, (0, 0))[0] != number
    ]
    if sum(size for _, size in held.values()) > parts.MAX_PARTS_BYTES:
        out.append("all parts together are too large")
    return out


def released_manifest_problems(signed: bytes) -> list[str]:
    """Why a released app would refuse this signed manifest, whatever its key."""
    return manifest.problems(signed)
