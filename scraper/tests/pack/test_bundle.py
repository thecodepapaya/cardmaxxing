"""pack-bundle and pack-refresh (data-pack.md 7)."""

from __future__ import annotations

import io
import json
import re
import shutil
from pathlib import Path

import httpx
import pytest

from scraper.core.cli import main
from scraper.pack import PARTS, PackError, bundle
from scraper.pack.parts import check_part

REPO = Path(__file__).resolve().parents[3]
FIXTURE = REPO / "docs" / "specs" / "fixtures" / "pack"
KEYS = {"test-2026-01": "rfL/sxersEFvXr6Kdoo4YglODHBHcsRXqV9ZWrHLEbE="}


def one_entry_a_line(content: bytes) -> str:
    doc = json.loads(content)

    def lines(entries):
        return ",\n".join("    " + json.dumps(e) for e in entries)

    return (
        '{\n  "format": 1,\n  "codes": [\n'
        + lines(doc["codes"])
        + '\n  ],\n  "ranges": [\n'
        + lines(doc["ranges"])
        + "\n  ]\n}\n"
    )


@pytest.fixture
def pack_dir(tmp_path: Path) -> Path:
    target = tmp_path / "data" / "pack"
    shutil.copytree(FIXTURE / "parts", target)
    (target / "mcc.json").write_text(one_entry_a_line((target / "mcc.json").read_bytes()))
    return target


def run(*argv: str) -> tuple[int, str]:
    out = io.StringIO()
    return main(list(argv), env={}, out=out), out.getvalue()


def test_the_committed_bundle_is_current():
    bundle.check_bundle(REPO / "data" / "pack")
    assert run("pack-bundle", "--check")[0] == 0


def test_a_bundle_without_production_is_version_one(pack_dir):
    assert run("pack-bundle", "--dir", str(pack_dir))[0] == 0
    manifest = json.loads((pack_dir / "manifest.json").read_bytes())
    assert (manifest["version"], manifest["created_at"]) == (1, "2026-01-01T00:00:00Z")
    assert [p["name"] for p in manifest["parts"]] == sorted(PARTS)
    assert run("pack-bundle", "--check", "--dir", str(pack_dir))[0] == 0


def test_the_version_comes_from_production(pack_dir):
    shutil.copy(FIXTURE / "pack.json", pack_dir.parent / "production-pack.json")
    bundle.write_bundle(pack_dir)
    manifest = json.loads((pack_dir / "manifest.json").read_bytes())
    assert (manifest["version"], manifest["created_at"]) == (1798234805, "2026-12-25T21:40:05Z")


@pytest.mark.parametrize("file", [file for file, _, _ in PARTS.values()])
def test_check_fails_on_a_changed_part(pack_dir, file):
    bundle.write_bundle(pack_dir)
    path = pack_dir / file
    content = path.read_bytes()
    path.write_bytes(content + b"\n" if file.endswith(".json") else content[:-1] + b"\x7f")
    with pytest.raises(PackError):
        bundle.check_bundle(pack_dir)


def test_check_fails_on_a_stale_or_missing_manifest(pack_dir):
    with pytest.raises(PackError, match="stale"):
        bundle.check_bundle(pack_dir)
    bundle.write_bundle(pack_dir)
    path = pack_dir / "manifest.json"
    path.write_bytes(path.read_bytes() + b"\n")
    assert run("pack-bundle", "--check", "--dir", str(pack_dir))[0] == 1
    (pack_dir / "mcc.json").unlink()
    assert run("pack-bundle", "--check", "--dir", str(pack_dir))[0] == 1


def test_mcc_is_one_entry_a_line(pack_dir):
    shutil.copy(FIXTURE / "parts" / "mcc.json", pack_dir / "mcc.json")
    with pytest.raises(PackError, match="line of its own"):
        bundle.write_bundle(pack_dir)


def test_keys_spec():
    assert bundle.parse_keys("a=x==, b=y;c=z") == {"a": "x==", "b": "y", "c": "z"}
    for bad in ("", "a", "a=", "=x", "a=x,a=y"):
        with pytest.raises(PackError):
            bundle.parse_keys(bad)


def serve(
    signed: bytes, changed: str | None = None, instead: dict[str, bytes] | None = None
) -> httpx.Client:
    """The API with that pack: without the part `changed`, with other bytes for those of `instead`."""
    manifest = json.loads(json.loads(signed)["manifest"])
    parts = {
        e["sha256"]: (FIXTURE / "parts" / PARTS[e["name"]][0]).read_bytes()
        for e in manifest["parts"]
        if e["name"] != changed
    }
    for e in manifest["parts"]:
        if instead and e["name"] in instead:
            parts[e["sha256"]] = instead[e["name"]]

    def handle(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/v1/pack/manifest":
            return httpx.Response(200, content=signed)
        body = parts.get(request.url.path.removeprefix("/v1/pack/parts/"))
        return httpx.Response(404) if body is None else httpx.Response(200, content=body)

    return httpx.Client(transport=httpx.MockTransport(handle))


def files(root: Path) -> dict[str, bytes]:
    return {str(p.relative_to(root)): p.read_bytes() for p in root.rglob("*") if p.is_file()}


def test_refresh_takes_the_servers_parts_and_names_what_differs(pack_dir):
    (pack_dir / "templates.json").write_bytes(b'{"active":[],"format":1,"withdrawn":[]}')
    empty = b'{"documents":[],"format":1,"lounges":[],"places":[],"programmes":[]}'
    (pack_dir / "lounges.json").write_bytes(empty)
    # The bundle's header parts are of another list than the server's.
    (pack_dir / "sender_headers.bin").write_bytes(b"CMSH\x01" + (20260101).to_bytes(4) + bytes(4))
    (pack_dir / "bank_senders.json").write_bytes(b'{"as_on":"2026-01-01","format":1,"issuers":[]}')
    signed = (FIXTURE / "pack.json").read_bytes()
    done = bundle.refresh(pack_dir, "https://api.invalid/", KEYS, serve(signed))
    assert (done.version, done.differing) == (1798234805, ("mcc",))
    for name in (PARTS[part][0] for part in bundle.FROM_PRODUCTION):
        assert (pack_dir / name).read_bytes() == (FIXTURE / "parts" / name).read_bytes()
    assert (pack_dir.parent / "production-pack.json").read_bytes() == signed
    bundle.check_bundle(pack_dir)


@pytest.mark.parametrize("part", ["bank_senders", "sender_headers"])
@pytest.mark.parametrize("fault", ["size", "sha256"])
def test_refresh_refuses_a_header_part_that_is_not_the_signed_one(pack_dir, part, fault):
    good = (FIXTURE / "parts" / PARTS[part][0]).read_bytes()
    if fault == "size":
        bad = good[:-1]
    elif part == "bank_senders":
        bad = re.sub(rb'"as_on":"\d{4}', b'"as_on":"2025', good)
    else:
        bad = good[:5] + (20250101).to_bytes(4) + good[9:]
    if fault == "sha256":
        # A good part of the right size, so nothing but the hash gives it away.
        assert len(bad) == len(good) and bad != good
        check_part(part, bad)
    signed = (FIXTURE / "pack.json").read_bytes()
    before = files(pack_dir.parent)
    with pytest.raises(PackError) as refused:
        bundle.refresh(pack_dir, "https://api.invalid", KEYS, serve(signed, instead={part: bad}))
    assert refused.value.reason == fault
    assert files(pack_dir.parent) == before


def test_refresh_leaves_a_part_edited_by_hand(pack_dir):
    path = pack_dir / "merchant_rules.json"
    edited = path.read_bytes() + b"\n"
    path.write_bytes(edited)
    signed = (FIXTURE / "pack.json").read_bytes()
    done = bundle.refresh(pack_dir, "https://api.invalid", KEYS, serve(signed))
    assert "merchant_rules" in done.differing
    assert path.read_bytes() == edited


@pytest.mark.parametrize("fault", ["tampered", "unknown key", "part gone"])
def test_refresh_writes_nothing_unless_everything_verifies(pack_dir, fault):
    name = "pack.tampered.json" if fault == "tampered" else "pack.json"
    signed = (FIXTURE / name).read_bytes()
    keys = {"other": KEYS["test-2026-01"]} if fault == "unknown key" else KEYS
    http = serve(signed, changed="templates" if fault == "part gone" else None)
    before = files(pack_dir.parent)
    with pytest.raises(PackError):
        bundle.refresh(pack_dir, "https://api.invalid", keys, http)
    assert files(pack_dir.parent) == before
