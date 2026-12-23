"""Fixtures for publish tests. Reuses the synthetic ``World`` of tests/reconcile."""

from __future__ import annotations

import base64
import importlib.util
from collections.abc import Iterator
from pathlib import Path

import psycopg
import pytest
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

_spec = importlib.util.spec_from_file_location(
    "reconcile_world", Path(__file__).resolve().parents[1] / "reconcile" / "conftest.py"
)
assert _spec and _spec.loader
_world_mod = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_world_mod)
World = _world_mod.World
NOW = _world_mod.NOW
NIGHT = _world_mod.NIGHT


@pytest.fixture
def world(pg_conn: psycopg.Connection) -> Iterator[object]:
    yield World(pg_conn)


@pytest.fixture
def signing_key(test_signing_key: dict[str, str]) -> Ed25519PrivateKey:
    seed = base64.b64decode(test_signing_key["private_seed_base64"])
    return Ed25519PrivateKey.from_private_bytes(seed)
