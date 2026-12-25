"""What app 0.1.3 refuses in the signed file of `GET /v1/pack/manifest` and in the manifest
in it: `pack/PackManifest.kt`, all but the signature itself and the keys of the build.

Frozen: see the package. The app ignores properties of the manifest and of its entries, and
entries of a name or format, that it does not know. The signed file has these five
properties and no other.
"""

from __future__ import annotations

import base64
import re
from datetime import datetime
from typing import Any

from scraper.pack.released.parts import MAX_BYTES, MAX_PARTS_BYTES
from scraper.pack.released.reader import MAX_INTEGER, load

MAX_SIGNED_BYTES = 64 * 1024
_SIGNED_KEYS = {"algorithm", "format", "key_id", "manifest", "signature"}
_TIME = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")
_HASH = re.compile(r"[0-9a-f]{64}")


def _number(value: Any) -> bool:
    return type(value) is int and 1 <= value <= MAX_INTEGER


def _is_time(value: Any) -> bool:
    if not isinstance(value, str) or not _TIME.fullmatch(value):
        return False
    try:
        return bool(datetime(*(int(n) for n in re.findall("[0-9]+", value))))
    except ValueError:
        return False


def _is_entry(e: Any) -> bool:
    return (
        isinstance(e, dict)
        and isinstance(e.get("name"), str)
        and _number(e.get("format"))
        and _number(e.get("size"))
        and isinstance(e.get("sha256"), str)
        and bool(_HASH.fullmatch(e["sha256"]))
    )


def _manifest(text: str) -> list[str]:
    if not text.isascii():
        return ["the manifest is not ASCII"]
    doc = load(text.encode())
    if not isinstance(doc, dict) or type(doc.get("format")) is not int or doc["format"] != 1:
        return ["not a manifest of format 1"]
    if not _number(doc.get("version")) or not _is_time(doc.get("created_at")):
        return ["a bad version or created_at"]
    entries = doc.get("parts")
    if not isinstance(entries, list) or not all(map(_is_entry, entries)):
        return ["a malformed entry, or no parts"]
    sizes = {(e["name"], e["format"]): e["size"] for e in entries}
    if len(sizes) != len(entries):
        return ["a part is listed twice in one format"]
    out = [f"no {name} of format 1" for name in MAX_BYTES if (name, 1) not in sizes]
    out += [
        f"{name} is too large" for name, most in MAX_BYTES.items() if sizes.get((name, 1), 0) > most
    ]
    if sum(sizes.get((name, 1), 0) for name in MAX_BYTES) > MAX_PARTS_BYTES:
        out.append("all parts together are too large")
    return out


def problems(signed: bytes) -> list[str]:
    """Why the app refuses `signed`, whatever its key; empty when it reads it."""
    if len(signed) > MAX_SIGNED_BYTES:
        return [f"{len(signed)} bytes are too many"]
    try:
        doc = load(signed)
        if not isinstance(doc, dict) or set(doc) != _SIGNED_KEYS:
            return ["not the five properties of a signed file"]
        if type(doc["format"]) is not int or doc["format"] != 1:
            return ["a signed file of another format"]
        if not all(isinstance(doc[k], str) for k in _SIGNED_KEYS - {"format"}):
            return ["a property is not a string"]
        if doc["algorithm"] != "ed25519-sha256":
            return ["another algorithm"]
        raw = base64.b64decode(doc["signature"], validate=True)
        if len(raw) != 64 or base64.b64encode(raw).decode() != doc["signature"]:
            return ["the signature is not 64 bytes of base64"]
        return _manifest(doc["manifest"])
    except ValueError as exc:
        return [str(exc)]
