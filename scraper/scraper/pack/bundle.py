"""The pack the app ships: `data/pack/` (data-pack.md section 7).

An unsigned `manifest.json` beside the seven part files. Its version and time come
from `data/production-pack.json` (the signed manifest production served), and are 1
and 2026-01-01T00:00:00Z while that file does not exist.
"""

from __future__ import annotations

import hashlib
from collections.abc import Mapping
from dataclasses import dataclass
from pathlib import Path

import httpx

from scraper.pack.canonical import PackError, load
from scraper.pack.manifest import (
    MAX_SIGNED_BYTES,
    PARTS,
    check_part_bytes,
    manifest_bytes,
    read_manifest,
    read_signed,
    select_entries,
    verify,
)
from scraper.pack.parts import check_pack, check_part

MANIFEST = "manifest.json"
PRODUCTION = "production-pack.json"
NO_PRODUCTION = (1, "2026-01-01T00:00:00Z")
# The parts only production can give: the rest are committed by hand or by a generator.
FROM_PRODUCTION = ("catalog", "templates")


def default_pack_dir(env: Mapping[str, str]) -> Path:
    """PACK_DIR, else data/pack of the repository this code runs from."""
    if env.get("PACK_DIR"):
        return Path(env["PACK_DIR"])
    return Path(__file__).resolve().parents[3] / "data" / "pack"


def production_path(pack_dir: Path) -> Path:
    return pack_dir.resolve().parent / PRODUCTION


def read_parts(pack_dir: Path) -> dict[str, bytes]:
    parts = {}
    for name, (file, _, _) in PARTS.items():
        try:
            parts[name] = (pack_dir / file).read_bytes()
        except FileNotFoundError as exc:
            raise PackError("missing_part", f"{pack_dir / file} does not exist") from exc
    return parts


def _stamp(pack_dir: Path) -> tuple[int, str]:
    path = production_path(pack_dir)
    if not path.exists():
        return NO_PRODUCTION
    manifest = read_manifest(read_signed(path.read_bytes())["manifest"].encode("utf-8"))
    return manifest["version"], manifest["created_at"]


def render_manifest(pack_dir: Path) -> bytes:
    """The manifest the files in `pack_dir` call for. Checks every part first."""
    parts = read_parts(pack_dir)
    check_pack(parts)
    _check_mcc_lines(parts["mcc"])
    version, created_at = _stamp(pack_dir)
    return manifest_bytes(parts, version, created_at)


def _check_mcc_lines(content: bytes) -> None:
    """data-pack.md section 9: one entry a line, so a diff names what changed. A rule
    of the committed file, not of the part."""
    doc = load(content)
    lines = []
    for line in content.decode("utf-8").splitlines():
        text = line.strip().rstrip(",")
        if text.startswith("{") and text.endswith("}"):
            try:
                lines.append(load(text.encode("utf-8")))
            except PackError:
                continue
    if lines != [*doc["codes"], *doc["ranges"]]:
        raise PackError("part", "mcc: write every entry of codes and ranges on a line of its own")


def write_bundle(pack_dir: Path) -> Path:
    """Write manifest.json."""
    content = render_manifest(pack_dir)
    path = pack_dir / MANIFEST
    path.write_bytes(content)
    return path


def check_bundle(pack_dir: Path) -> None:
    """Raise PackError unless every part is good and manifest.json is current."""
    want = render_manifest(pack_dir)
    path = pack_dir / MANIFEST
    if not path.exists() or path.read_bytes() != want:
        raise PackError(
            "manifest", f"{path} is stale; run `uv run scraper pack-bundle` in scraper/"
        )


def parse_keys(spec: str) -> dict[str, str]:
    """`ccCatalogKeys` syntax: keyId=base64 pairs separated by commas, semicolons or
    white space."""
    keys: dict[str, str] = {}
    for item in spec.replace(",", " ").replace(";", " ").split():
        key_id, eq, value = item.partition("=")
        if not eq or not key_id or not value:
            raise PackError("keys", "a key is not keyId=base64")
        if key_id in keys:
            raise PackError("keys", f"key id {key_id!r} is listed twice")
        keys[key_id] = value
    if not keys:
        raise PackError("keys", "no key given")
    return keys


@dataclass(frozen=True)
class Refreshed:
    version: int
    created_at: str
    differing: tuple[str, ...]  # committed parts that are not the ones production serves


def _get(http: httpx.Client, url: str, limit: int) -> bytes:
    """The body, read no further than `limit` bytes after decompression."""
    body = bytearray()
    with http.stream("GET", url) as response:
        if response.status_code != 200:
            raise PackError("missing_part", f"GET {url} answered {response.status_code}")
        for chunk in response.iter_bytes():
            body += chunk
            if len(body) > limit:
                raise PackError("too_large", f"GET {url}: more than {limit} bytes")
    return bytes(body)


def refresh(pack_dir: Path, api: str, keys: Mapping[str, str], http: httpx.Client) -> Refreshed:
    """Take `catalog`, `templates` and production-pack.json from the live pack, then
    rebuild manifest.json. Nothing is written unless everything verifies."""
    base = api.rstrip("/")
    signed = _get(http, f"{base}/v1/pack/manifest", MAX_SIGNED_BYTES)
    manifest = verify(signed, keys)
    entries = select_entries(manifest)
    fetched = {}
    for name in FROM_PRODUCTION:
        entry = entries[name]
        content = _get(http, f"{base}/v1/pack/parts/{entry['sha256']}", entry["size"])
        check_part_bytes(entry, content)
        check_part(name, content)
        fetched[name] = content
    parts = {**read_parts(pack_dir), **fetched}
    check_pack(parts)
    _check_mcc_lines(parts["mcc"])
    for name, content in fetched.items():
        (pack_dir / PARTS[name][0]).write_bytes(content)
    production_path(pack_dir).write_bytes(signed)
    write_bundle(pack_dir)
    differing = tuple(
        sorted(n for n, c in parts.items() if hashlib.sha256(c).hexdigest() != entries[n]["sha256"])
    )
    return Refreshed(manifest["version"], manifest["created_at"], differing)
