"""Validate every template in db/seeds/templates-more/cards against
docs/specs/template.schema.json (JSON Schema draft 2020-12, rule T01).

Run from the repository root:
    uv run --no-project --python 3.15 --with jsonschema python db/seeds/templates-more/cards/tools/schema_check.py
"""

import json
import pathlib
import sys

from jsonschema import Draft202012Validator

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent
SCHEMA = HERE.parents[4] / "docs" / "specs" / "template.schema.json"


def main() -> int:
    schema = json.loads(SCHEMA.read_text(encoding="utf-8"))
    Draft202012Validator.check_schema(schema)
    validator = Draft202012Validator(schema)

    checked = 0
    errors = 0

    def check(template: dict, where: str) -> None:
        nonlocal checked, errors
        checked += 1
        for err in validator.iter_errors(template):
            errors += 1
            print(f"{where}: {template.get('id')}: {err.json_path}: {err.message}")

    for path in sorted((ROOT / "templates").glob("*.json")):
        for template in json.loads(path.read_text(encoding="utf-8")):
            check(template, str(path.relative_to(ROOT)))
    for path in sorted((ROOT / "fixtures").rglob("*.json")):
        for template in json.loads(path.read_text(encoding="utf-8"))["templates"]:
            check(template, str(path.relative_to(ROOT)))

    print(f"schema check: {checked} template objects, {errors} error(s)")
    return 1 if errors or checked == 0 else 0


if __name__ == "__main__":
    sys.exit(main())
