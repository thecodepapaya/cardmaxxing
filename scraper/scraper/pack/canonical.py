"""Canonical JSON and strict parsing for the data pack (data-pack.md section 3).

Canonical JSON is RFC 8785 limited to what Python, Go and Kotlin write alike: no
whitespace, ASCII keys sorted by byte, integers only, no newline at the end.
"""

from __future__ import annotations

import json
from typing import Any

MAX_INTEGER = 2**53 - 1
MAX_DEPTH = 32


class PackError(ValueError):
    """A pack, a manifest or a part that breaks data-pack.md.

    `reason` is a fixed word a caller or a test can match on: too_large, not_json,
    not_canonical_value, signed_file, algorithm, key_id, signature, manifest,
    missing_part, size, sha256, part, keys.
    """

    def __init__(self, reason: str, detail: str) -> None:
        self.reason = reason
        self.detail = detail
        super().__init__(f"{reason}: {detail}")


def _check(value: Any, path: str = "", depth: int = 0) -> None:
    if value is None or isinstance(value, bool):
        return
    if isinstance(value, str):
        try:
            value.encode("utf-8")
        except UnicodeEncodeError as exc:
            raise PackError("not_canonical_value", f"{path}: an unpaired surrogate") from exc
        return
    if isinstance(value, int):
        if not -MAX_INTEGER <= value <= MAX_INTEGER:
            raise PackError("not_canonical_value", f"{path}: integer out of range")
        return
    if depth == MAX_DEPTH and isinstance(value, (dict, list, tuple)):
        raise PackError("not_canonical_value", f"nested deeper than {MAX_DEPTH} levels")
    if isinstance(value, dict):
        for key, item in value.items():
            if not isinstance(key, str) or not key.isascii():
                raise PackError("not_canonical_value", f"{path}: a key is not an ASCII string")
            _check(item, f"{path}/{key}", depth + 1)
        return
    if isinstance(value, (list, tuple)):
        for i, item in enumerate(value):
            _check(item, f"{path}/{i}", depth + 1)
        return
    raise PackError("not_canonical_value", f"{path}: {type(value).__name__} is not allowed")


def canonical(obj: Any) -> bytes:
    """The canonical bytes of `obj`. Raises PackError for a float, a non-ASCII key,
    an integer beyond 2^53 - 1, an unpaired surrogate, a non-JSON type or a value nested
    deeper than MAX_DEPTH."""
    _check(obj)
    text = json.dumps(obj, sort_keys=True, ensure_ascii=False, separators=(",", ":"))
    return text.encode("utf-8")


def _no_duplicates(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    out = dict(pairs)
    if len(out) != len(pairs):
        raise ValueError("an object has a key twice")
    return out


def _refuse(text: str) -> Any:
    raise ValueError(f"number {text[:20]!r} is not an integer")


def load(data: bytes) -> Any:
    """Parse UTF-8 JSON strictly: no byte-order mark, no key twice, no NaN, Infinity,
    fraction or exponent, and only values `canonical` can write."""
    try:
        text = data.decode("utf-8")
        if text.startswith("\ufeff"):
            raise ValueError("byte-order mark")
        value = json.loads(
            text,
            object_pairs_hook=_no_duplicates,
            parse_constant=_refuse,
            parse_float=_refuse,
        )
    except (ValueError, RecursionError) as exc:  # UnicodeDecodeError is a ValueError
        raise PackError("not_json", str(exc)) from exc
    _check(value)
    return value
