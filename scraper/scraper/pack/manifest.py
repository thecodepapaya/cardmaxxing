"""The manifest and the signed file (data-pack.md sections 2 to 4).

`build_manifest` writes, `sign` signs, `verify` and `check_parts` read. Content rules
of the parts are in `parts.py`; a writer runs `check_pack` before it signs.
"""

from __future__ import annotations

import base64
import binascii
import hashlib
import re
from collections.abc import Mapping
from datetime import UTC, datetime
from typing import Any

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives.asymmetric.ed25519 import (
    Ed25519PrivateKey,
    Ed25519PublicKey,
)

from scraper.core.config import KEY_ID_RE
from scraper.pack.canonical import MAX_INTEGER, PackError, canonical, load
from scraper.pack.compat import released_manifest_problems

ALGORITHM = "ed25519-sha256"
FORMAT = 1

# name -> (file name, the property in which the part states its format, size limit).
# `sender_headers` is binary: its format is the version byte.
PARTS: dict[str, tuple[str, str | None, int]] = {
    "bank_senders": ("bank_senders.json", "format", 64 * 1024),
    "catalog": ("catalog.json", "schema_version", 8 * 1024 * 1024),
    "fx_rates": ("fx_rates.json", "format", 256 * 1024),
    "lounges": ("lounges.json", "format", 1024 * 1024),
    "mcc": ("mcc.json", "format", 128 * 1024),
    "merchant_rules": ("merchant_rules.json", "format", 256 * 1024),
    "parse_rules": ("parse_rules.json", "format", 64 * 1024),
    "scrub_rules": ("scrub_rules.json", "format_version", 64 * 1024),
    "sender_headers": ("sender_headers.bin", None, 1024 * 1024),
    "templates": ("templates.json", "format", 1024 * 1024),
    "wallets": ("wallets.json", "format", 64 * 1024),
}
# The formats this code writes and reads, per name.
FORMATS: dict[str, frozenset[int]] = dict.fromkeys(PARTS, frozenset({1}))
HEADERS_MAGIC = b"CMSH"

MAX_SIGNED_BYTES = 64 * 1024
MAX_PARTS_BYTES = 10 * 1024 * 1024

_TIME = "%Y-%m-%dT%H:%M:%SZ"
_TIME_RE = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")
_HASH_RE = re.compile(r"[0-9a-f]{64}")


def _int(value: Any) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def part_format(name: str, content: bytes) -> int:
    """The format number the part states about itself."""
    prop = PARTS[name][1]
    if prop is None:
        if not content.startswith(HEADERS_MAGIC) or len(content) <= len(HEADERS_MAGIC):
            raise PackError("part", f"{name}: not a header-class file")
        return content[len(HEADERS_MAGIC)]
    doc = load(content)
    value = doc.get(prop) if isinstance(doc, dict) else None
    if not _int(value):
        raise PackError("part", f"{name}: no integer {prop!r}")
    return value


def check_sizes(parts: Mapping[str, bytes]) -> None:
    """Exactly the names of PARTS, each within its limit, all within 10 MiB."""
    if set(parts) != set(PARTS):
        missing, extra = sorted(set(PARTS) - set(parts)), sorted(set(parts) - set(PARTS))
        raise PackError("missing_part" if missing else "part", f"missing {missing}, extra {extra}")
    for name, content in parts.items():
        if not 0 < len(content) <= PARTS[name][2]:
            raise PackError("too_large", f"{name}: {len(content)} bytes, limit {PARTS[name][2]}")
    total = sum(len(c) for c in parts.values())
    if total > MAX_PARTS_BYTES:
        raise PackError("too_large", f"all parts: {total} bytes, limit {MAX_PARTS_BYTES}")


def _timestamp(created_at: datetime | str) -> tuple[str, int]:
    """(the manifest's text, Unix seconds). A datetime must be aware; fractions are cut."""
    if isinstance(created_at, datetime):
        if created_at.tzinfo is None:
            raise PackError("manifest", "created_at has no time zone")
        text = created_at.astimezone(UTC).strftime(_TIME)
    else:
        text = created_at
    if not _TIME_RE.fullmatch(text):
        raise PackError("manifest", "created_at is not YYYY-MM-DDTHH:MM:SSZ")
    try:
        moment = datetime.strptime(text, _TIME).replace(tzinfo=UTC)
    except ValueError as exc:
        raise PackError("manifest", "created_at is not a date and time") from exc
    return text, int(moment.timestamp())


def manifest_bytes(parts: Mapping[str, bytes], version: int, created_at: datetime | str) -> bytes:
    """The canonical manifest of `parts` with a version given by the caller (the
    bundle's); a server uses `build_manifest`."""
    check_sizes(parts)
    if not _int(version) or not 1 <= version <= MAX_INTEGER:
        raise PackError("manifest", "version out of range")
    entries = [
        {
            "format": part_format(name, content),
            "name": name,
            "sha256": hashlib.sha256(content).hexdigest(),
            "size": len(content),
        }
        for name, content in sorted(parts.items())
    ]
    return canonical(
        {
            "created_at": _timestamp(created_at)[0],
            "format": FORMAT,
            "parts": entries,
            "version": version,
        }
    )


def build_manifest(
    parts: Mapping[str, bytes], created_at: datetime | str, previous_version: int | None
) -> bytes:
    """version = max(previous_version + 1, created_at in Unix seconds)."""
    seconds = _timestamp(created_at)[1]
    version = seconds if previous_version is None else max(previous_version + 1, seconds)
    return manifest_bytes(parts, version, created_at)


def read_manifest(manifest: bytes) -> dict[str, Any]:
    """Decode a manifest as a reader does: unknown properties and entries are kept
    and ignored, everything known is checked."""
    if not manifest.isascii():
        raise PackError("manifest", "not ASCII")
    doc = load(manifest)
    if not isinstance(doc, dict):
        raise PackError("manifest", "not an object")
    if not _int(doc.get("format")) or doc["format"] != FORMAT:
        raise PackError("manifest", "unknown manifest format")
    version = doc.get("version")
    if not _int(version) or not 1 <= version <= MAX_INTEGER:
        raise PackError("manifest", "version out of range")
    if not isinstance(doc.get("created_at"), str):
        raise PackError("manifest", "no created_at")
    _timestamp(doc["created_at"])
    entries = doc.get("parts")
    if not isinstance(entries, list):
        raise PackError("manifest", "no parts")
    seen: set[tuple[str, int]] = set()
    for e in entries:
        if not (
            isinstance(e, dict)
            and isinstance(e.get("name"), str)
            and _int(e.get("format"))
            and e["format"] >= 1
            and isinstance(e.get("sha256"), str)
            and _HASH_RE.fullmatch(e["sha256"])
            and _int(e.get("size"))
            and e["size"] >= 1
        ):
            raise PackError("manifest", "an entry is malformed")
        if (e["name"], e["format"]) in seen:
            raise PackError("manifest", f"{e['name']} format {e['format']} is listed twice")
        seen.add((e["name"], e["format"]))
    return doc


def select_entries(manifest: Mapping[str, Any]) -> dict[str, dict[str, Any]]:
    """For each name, the entry with the highest format this code reads
    (section 4), with the size limits checked before anything is fetched."""
    out: dict[str, dict[str, Any]] = {}
    for name, formats in FORMATS.items():
        known = [e for e in manifest["parts"] if e["name"] == name and e["format"] in formats]
        if not known:
            raise PackError("missing_part", f"the manifest has no {name} this code reads")
        entry = max(known, key=lambda e: e["format"])
        if entry["size"] > PARTS[name][2]:
            raise PackError("too_large", f"{name}: {entry['size']} bytes")
        out[name] = entry
    if sum(e["size"] for e in out.values()) > MAX_PARTS_BYTES:
        raise PackError("too_large", "all parts together")
    return out


def check_part_bytes(entry: Mapping[str, Any], content: bytes) -> None:
    """Size, hash, then the format the part states."""
    name = entry["name"]
    if len(content) != entry["size"]:
        raise PackError("size", f"{name}: {len(content)} bytes, manifest says {entry['size']}")
    if hashlib.sha256(content).hexdigest() != entry["sha256"]:
        raise PackError("sha256", f"{name}: the bytes are not the ones signed")
    if part_format(name, content) != entry["format"]:
        raise PackError("part", f"{name}: its own format is not its entry's")


def check_parts(manifest: Mapping[str, Any], parts: Mapping[str, bytes]) -> None:
    """Every part a reader needs, against a verified manifest."""
    for name, entry in select_entries(manifest).items():
        if name not in parts:
            raise PackError("missing_part", f"no bytes for {name}")
        check_part_bytes(entry, parts[name])


def sign(manifest: bytes, key: Ed25519PrivateKey, key_id: str) -> bytes:
    """The signed file: canonical JSON holding the manifest as a string. Refused when a
    released app could not read it."""
    if canonical(read_manifest(manifest)) != manifest:
        raise PackError("manifest", "not in canonical form")
    if not KEY_ID_RE.match(key_id) or key_id.endswith("\n"):
        raise PackError("key_id", "a key id must match ^[A-Za-z0-9._-]{1,64}$")
    signature = key.sign(hashlib.sha256(manifest).digest())
    signed = canonical(
        {
            "algorithm": ALGORITHM,
            "format": FORMAT,
            "key_id": key_id,
            "manifest": manifest.decode("ascii"),
            "signature": base64.b64encode(signature).decode("ascii"),
        }
    )
    if len(signed) > MAX_SIGNED_BYTES:
        raise PackError("too_large", f"signed manifest: {len(signed)} bytes")
    problems = released_manifest_problems(signed)
    if problems:
        raise PackError("manifest", f"a released app refuses it: {'; '.join(problems)}")
    return signed


_SIGNED_KEYS = {"algorithm", "format", "key_id", "manifest", "signature"}


def read_signed(signed: bytes) -> dict[str, Any]:
    """The signed file's five properties, not verified."""
    if len(signed) > MAX_SIGNED_BYTES:
        raise PackError("too_large", f"signed manifest: {len(signed)} bytes")
    doc = load(signed)
    if not isinstance(doc, dict) or set(doc) != _SIGNED_KEYS:
        raise PackError("signed_file", "not a signed manifest")
    if not _int(doc["format"]) or doc["format"] != FORMAT:
        raise PackError("signed_file", "unknown format")
    if not all(isinstance(doc[k], str) for k in ("algorithm", "key_id", "manifest", "signature")):
        raise PackError("signed_file", "a property is not a string")
    return doc


def _public_key(value: Ed25519PublicKey | str) -> Ed25519PublicKey:
    if not isinstance(value, str):
        return value
    try:
        raw = base64.b64decode(value, validate=True)
        return Ed25519PublicKey.from_public_bytes(raw)
    except (binascii.Error, ValueError) as exc:
        raise PackError("keys", "a public key is not 32 bytes of base64") from exc


def verify(signed: bytes, keys: Mapping[str, Ed25519PublicKey | str]) -> dict[str, Any]:
    """Check the signature with `keys` (key id -> public key, or its base64) and
    return the decoded manifest. Nothing in the manifest is read before that."""
    doc = read_signed(signed)
    if doc["algorithm"] != ALGORITHM:
        raise PackError("algorithm", "unknown algorithm")
    if doc["key_id"] not in keys:
        raise PackError("key_id", f"no key {doc['key_id'][:64]!r}")
    key = _public_key(keys[doc["key_id"]])
    manifest = doc["manifest"].encode("utf-8")
    try:
        signature = base64.b64decode(doc["signature"], validate=True)
        key.verify(signature, hashlib.sha256(manifest).digest())
    except (InvalidSignature, ValueError) as exc:  # binascii.Error is a ValueError
        raise PackError("signature", "the signature does not verify") from exc
    return read_manifest(manifest)
