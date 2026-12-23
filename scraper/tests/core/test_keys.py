import base64
import hashlib

import pytest
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey

from scraper.core.config import ConfigError, Settings
from scraper.core.keys import (
    generate_key_pair,
    load_signing_key,
    private_key_from_seed_b64,
    public_key_b64,
)


def test_test_key_matches_published_public_key(test_signing_key):
    key = private_key_from_seed_b64(test_signing_key["private_seed_base64"])
    assert public_key_b64(key) == test_signing_key["public_key_base64"]


def test_generate_round_trip():
    pair = generate_key_pair("prod-2027-01")
    key = private_key_from_seed_b64(pair.private_seed_base64)
    assert public_key_b64(key) == pair.public_key_base64
    digest = hashlib.sha256(b"snapshot bytes").digest()
    sig = key.sign(digest)
    pub = Ed25519PublicKey.from_public_bytes(base64.b64decode(pair.public_key_base64))
    pub.verify(sig, digest)  # raises if invalid
    assert len(base64.b64encode(sig)) == 88
    assert pair.as_dict()["key_id"] == "prod-2027-01"


@pytest.mark.parametrize("seed", ["not base64!!", base64.b64encode(b"short").decode()])
def test_bad_seed(seed):
    with pytest.raises(ConfigError):
        private_key_from_seed_b64(seed)


def test_bad_key_id():
    with pytest.raises(ConfigError):
        generate_key_pair("has space")


def test_load_signing_key_requires_both(test_signing_key):
    base = Settings(database_url="x", openrouter_api_key="")
    with pytest.raises(ConfigError, match="SNAPSHOT_SIGNING_KEY"):
        load_signing_key(base)
    with pytest.raises(ConfigError, match="SNAPSHOT_KEY_ID"):
        load_signing_key(
            Settings(
                database_url="x",
                openrouter_api_key="",
                snapshot_signing_key=test_signing_key["private_seed_base64"],
            )
        )
    key, key_id = load_signing_key(
        Settings(
            database_url="x",
            openrouter_api_key="",
            snapshot_signing_key=test_signing_key["private_seed_base64"],
            snapshot_key_id="test-2026-01",
        )
    )
    assert key_id == "test-2026-01"
    assert public_key_b64(key) == test_signing_key["public_key_base64"]
