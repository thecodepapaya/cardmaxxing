"""Write the signed fixtures again: `uv run python tests/pack/make_golden.py` in scraper/.

The inputs, edited by hand, are `fixtures/catalog/sample-snapshot.json` and the files of
`fixtures/pack/parts/` other than catalog.json; those a generator would write (such as
lounges.json) may be edited in any layout and are put in canonical form here. Written
with the published test key: `parts/catalog.json`, `pack.json`, its tampered copy and `data-pack/example-manifest.json`.
A second run changes nothing.
"""

from __future__ import annotations

import json
from pathlib import Path

from scraper.core.keys import private_key_from_seed_b64
from scraper.pack.canonical import canonical, load
from scraper.pack.manifest import PARTS, build_manifest, sign
from scraper.pack.parts import CANONICAL_PARTS, check_pack

SPECS = Path(__file__).resolve().parents[3] / "docs" / "specs"
CREATED_AT = "2026-12-25T21:40:05Z"


def main(specs: Path = SPECS) -> None:
    catalog_dir, pack_dir = specs / "fixtures" / "catalog", specs / "fixtures" / "pack"
    test_key = json.loads((catalog_dir / "test-signing-key.json").read_bytes())
    key, key_id = private_key_from_seed_b64(test_key["private_seed_base64"]), test_key["key_id"]

    sample = (catalog_dir / "sample-snapshot.json").read_bytes()
    parts = {}
    for name, (file, _, _) in PARTS.items():
        path = pack_dir / "parts" / file
        content = sample if name == "catalog" else path.read_bytes()
        parts[name] = canonical(load(content)) if name in CANONICAL_PARTS else content
        path.write_bytes(parts[name])
    check_pack(parts)
    manifest = build_manifest(parts, CREATED_AT, None)
    signed = sign(manifest, key, key_id)
    (specs / "data-pack" / "example-manifest.json").write_bytes(manifest)
    (pack_dir / "pack.json").write_bytes(signed)
    # The same signature over a manifest one version higher.
    doc = load(signed)
    doc["manifest"] = canonical(
        {**load(manifest), "version": load(manifest)["version"] + 1}
    ).decode()
    (pack_dir / "pack.tampered.json").write_bytes(canonical(doc))


if __name__ == "__main__":
    main()
