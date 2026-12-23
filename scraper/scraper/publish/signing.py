"""Snapshot signing (catalog-schema.md section 6).

The snapshot is serialised once to bytes; those exact bytes are stored, served
and hashed. ``digest = SHA-256(bytes)`` (32 raw bytes) and the signature is
pure Ed25519 (RFC 8032) over that digest, encoded as standard padded base64.
"""

from __future__ import annotations

import base64
import binascii
import hashlib
from dataclasses import dataclass
from typing import Any

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives.asymmetric.ed25519 import (
    Ed25519PrivateKey,
    Ed25519PublicKey,
)

ALGORITHM = "ed25519-sha256"
ENVELOPE_FORMAT = 1


@dataclass(frozen=True)
class Signed:
    sha256: str  # lower-case hex of the digest
    signature: str  # standard base64 of the 64-byte signature
    size_bytes: int


def sign_snapshot(content: bytes, key: Ed25519PrivateKey) -> Signed:
    digest = hashlib.sha256(content).digest()
    signature = key.sign(digest)
    return Signed(
        sha256=digest.hex(),
        signature=base64.b64encode(signature).decode("ascii"),
        size_bytes=len(content),
    )


def public_key_from_b64(value: str) -> Ed25519PublicKey:
    raw = base64.b64decode(value, validate=True)
    if len(raw) != 32:
        raise ValueError("an Ed25519 public key is 32 bytes")
    return Ed25519PublicKey.from_public_bytes(raw)


def verify_snapshot(
    content: bytes, env: dict[str, Any], public_key: Ed25519PublicKey, key_id: str
) -> bool:
    """The phone's verification order (section 6, steps 1 to 5). True if all pass."""
    if env.get("format") != ENVELOPE_FORMAT or env.get("algorithm") != ALGORITHM:
        return False
    if env.get("key_id") != key_id:
        return False
    if env.get("size_bytes") != len(content):
        return False
    digest = hashlib.sha256(content).digest()
    if env.get("sha256") != digest.hex():
        return False
    try:
        signature = base64.b64decode(str(env.get("signature", "")), validate=True)
        public_key.verify(signature, digest)
    except (InvalidSignature, binascii.Error, ValueError):
        return False
    return True


def envelope(*, version: int, key_id: str, signed: Signed) -> dict[str, Any]:
    """The detached signature envelope served next to the snapshot."""
    return {
        "format": ENVELOPE_FORMAT,
        "algorithm": ALGORITHM,
        "key_id": key_id,
        "snapshot_version": version,
        "size_bytes": signed.size_bytes,
        "sha256": signed.sha256,
        "signature": signed.signature,
    }
