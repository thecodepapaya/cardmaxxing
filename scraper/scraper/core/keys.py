"""Ed25519 key handling for snapshot signing (catalog-schema.md section 6).

Signing itself (sha256 of the snapshot bytes, then Ed25519) lives in
scraper.publish; this module only loads and generates keys.
"""

from __future__ import annotations

import base64
import binascii
from dataclasses import dataclass

from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import (
    Encoding,
    NoEncryption,
    PrivateFormat,
    PublicFormat,
)

from scraper.core.config import KEY_ID_RE, ConfigError, Settings


def _b64decode_strict(value: str) -> bytes:
    try:
        return base64.b64decode(value, validate=True)
    except (binascii.Error, ValueError) as exc:
        raise ConfigError("SNAPSHOT_SIGNING_KEY is not valid standard base64") from exc


def private_key_from_seed_b64(seed_b64: str) -> Ed25519PrivateKey:
    seed = _b64decode_strict(seed_b64.strip())
    if len(seed) != 32:
        raise ConfigError("SNAPSHOT_SIGNING_KEY must decode to exactly 32 bytes")
    return Ed25519PrivateKey.from_private_bytes(seed)


def public_key_b64(key: Ed25519PrivateKey) -> str:
    raw = key.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw)
    return base64.b64encode(raw).decode("ascii")


def load_signing_key(settings: Settings) -> tuple[Ed25519PrivateKey, str]:
    """Return (private key, key id). Raises ConfigError if either is missing."""
    if not settings.snapshot_signing_key:
        raise ConfigError("SNAPSHOT_SIGNING_KEY is required for snapshot and rollback")
    if not settings.snapshot_key_id:
        raise ConfigError("SNAPSHOT_KEY_ID is required for snapshot and rollback")
    return private_key_from_seed_b64(settings.snapshot_signing_key), settings.snapshot_key_id


@dataclass(frozen=True)
class KeyPair:
    key_id: str
    private_seed_base64: str
    public_key_base64: str

    def as_dict(self) -> dict[str, str]:
        return {
            "key_id": self.key_id,
            "algorithm": "ed25519",
            "private_seed_base64": self.private_seed_base64,
            "public_key_base64": self.public_key_base64,
        }


def generate_key_pair(key_id: str) -> KeyPair:
    if not KEY_ID_RE.match(key_id):
        raise ConfigError("key id must match ^[A-Za-z0-9._-]{1,64}$")
    key = Ed25519PrivateKey.generate()
    raw_seed = key.private_bytes(Encoding.Raw, PrivateFormat.Raw, NoEncryption())
    return KeyPair(
        key_id=key_id,
        private_seed_base64=base64.b64encode(raw_seed).decode("ascii"),
        public_key_base64=public_key_b64(key),
    )
