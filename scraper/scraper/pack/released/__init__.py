"""What the app reads (data-pack.md section 4), as a snapshot of 2026-12-27.

`<name>.<format>.schema.json` is the shape of a JSON part as the app decodes it;
`reader.py` is its strict JSON reader; `catalog.py` and `parts.py` hold the rules of its
readers that a schema cannot state, and its size limits; `manifest.py` is how it reads the
signed manifest around them. No release is protected yet (D117): a format may change in
place, and this snapshot is taken again in the same commit, with the hashes in
`tests/pack/test_released.py`. Once the owner says that a release has users, no file here is
edited any more: a wider shape is then a new format, with files of its own and an entry in
`scraper/pack/compat.py`.
"""
