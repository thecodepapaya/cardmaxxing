"""How app 0.1.3 reads JSON: `core-model` `serialization/StrictJson.kt`, and what a schema's
pattern means to it.

Frozen: see the package. A reader that `canonical.py` widens later must not widen this one.
"""

from __future__ import annotations

import json
import re
from collections.abc import Iterator
from typing import Any

from jsonschema import Draft202012Validator, ValidationError, validators

MAX_INTEGER = 2**53 - 1
MAX_DEPTH = 32


def _pattern(_: Any, pattern: str, value: Any, schema: Any) -> Iterator[ValidationError]:
    """JSON Schema's `$` is the end of the text; Python's also matches before a last
    newline, which Go and Kotlin readers would then refuse."""
    if isinstance(value, str) and not re.search(re.sub(r"(?<!\\)\$\Z", r"\\Z", pattern), value):
        yield ValidationError(f"{value[:80]!r} does not match {pattern!r}")


Validator = validators.extend(Draft202012Validator, {"pattern": _pattern})


def _object(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    out = dict(pairs)
    if len(out) != len(pairs):
        raise ValueError("an object has a key twice")
    if not all(key.isascii() for key in out):
        raise ValueError("a key is not ASCII")
    return out


def _refuse(text: str) -> Any:
    raise ValueError(f"number {text[:20]!r} is not an integer")


def _check(value: Any, depth: int) -> None:
    if isinstance(value, str):
        value.encode("utf-8")  # fails on an unpaired surrogate
    elif isinstance(value, int) and not -MAX_INTEGER <= value <= MAX_INTEGER:
        raise ValueError("an integer out of range")
    elif isinstance(value, (dict, list)):
        if depth == MAX_DEPTH:
            raise ValueError(f"nested deeper than {MAX_DEPTH} levels")
        for item in value.values() if isinstance(value, dict) else value:
            _check(item, depth + 1)


def load(content: bytes) -> Any:
    """The value in `content`. ValueError for what the app does not read: a byte-order mark,
    a key twice, a fraction, an exponent, text after the value and so on."""
    text = content.decode("utf-8")
    if text.startswith("\ufeff"):
        raise ValueError("a byte-order mark")
    try:
        value = json.loads(
            text, object_pairs_hook=_object, parse_constant=_refuse, parse_float=_refuse
        )
    except RecursionError as exc:
        raise ValueError("nested too deep") from exc
    _check(value, 0)
    return value
