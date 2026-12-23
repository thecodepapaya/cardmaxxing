"""Validate every template in templates/*.json and fixtures/*.json against
docs/specs/template.schema.json (JSON Schema draft 2020-12, rule T01).

Run from the repository root:
    uv run --no-project --python 3.12 --with jsonschema \
        python db/seeds/templates-more/banks/tools/schema_check.py
"""

import json
import pathlib
import sys

from jsonschema import Draft202012Validator

HERE = pathlib.Path(__file__).resolve().parent
BANKS = HERE.parent
REPO = BANKS.parents[2]
SCHEMA = REPO / "docs" / "specs" / "template.schema.json"


def main() -> int:
    schema = json.loads(SCHEMA.read_text(encoding="utf-8"))
    Draft202012Validator.check_schema(schema)
    validator = Draft202012Validator(schema)
    checked, failures = 0, 0
    sources = []
    for path in sorted((BANKS / "templates").glob("*.json")):
        sources.extend((path, i, t) for i, t in enumerate(json.loads(path.read_text(encoding="utf-8"))))
    for path in sorted((BANKS / "fixtures").glob("*.json")):
        fixture = json.loads(path.read_text(encoding="utf-8"))
        sources.extend((path, i, t) for i, t in enumerate(fixture["templates"]))
    for path, index, template in sources:
        checked += 1
        for err in validator.iter_errors(template):
            failures += 1
            where = "/".join(str(p) for p in err.absolute_path)
            print(f"FAIL {path.relative_to(REPO)}[{index}] {template.get('id')}: {where}: {err.message}")
    print(f"schema: {checked} templates checked, {failures} errors")
    return 1 if failures or checked == 0 else 0


if __name__ == "__main__":
    sys.exit(main())
