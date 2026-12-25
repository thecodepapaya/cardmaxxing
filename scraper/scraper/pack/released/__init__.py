"""What released apps read, frozen (data-pack.md section 4). App 0.1.3 is the first.

`<name>.<format>.schema.json` is the shape of a JSON part as that app decodes it;
`reader.py` is its strict JSON reader; `catalog.py` and `parts.py` hold the rules of its
readers that a schema cannot state, and its size limits; `manifest.py` is how it reads the
signed manifest around them. Phones do not change, so **no file here is ever edited**
(`tests/pack/test_released.py` holds their hashes): a wider shape is a new format, with
files of its own and an entry in `scraper/pack/compat.py`.
"""
