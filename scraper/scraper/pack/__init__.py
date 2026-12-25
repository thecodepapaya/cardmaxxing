"""The data pack (docs/specs/data-pack.md): formats, checks, signing and the bundle.

    canonical(obj) -> bytes
    check_pack(parts)                                    parts: name -> bytes
    build_manifest(parts, created_at, previous_version) -> bytes
    sign(manifest, key, key_id) -> bytes                 the signed file
    verify(signed, keys) -> dict                         the manifest
    check_parts(manifest, parts)                         sizes and hashes

Every refusal is a PackError with a `reason`.
"""

from scraper.pack.canonical import PackError, canonical
from scraper.pack.manifest import PARTS, build_manifest, check_parts, sign, verify
from scraper.pack.parts import check_pack, check_part

__all__ = [
    "PARTS",
    "PackError",
    "build_manifest",
    "canonical",
    "check_pack",
    "check_part",
    "check_parts",
    "sign",
    "verify",
]
