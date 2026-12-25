"""The pack stage (data-pack.md section 5), over the golden pack of fixtures/pack."""

from __future__ import annotations

import base64
import hashlib
import io
import json
import shutil
from concurrent.futures import ThreadPoolExecutor
from datetime import UTC, date, datetime, timedelta
from pathlib import Path

import psycopg
import pytest
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

from scraper.core import cli
from scraper.core.db import Jsonb, connect
from scraper.core.models import Run
from scraper.core.runs import lock_pipeline
from scraper.pack import PackError
from scraper.pack import assemble as stage
from scraper.pack.fx_rates import read_part
from tests.conftest import SPECS_DIR

GOLDEN = SPECS_DIR / "fixtures" / "pack"
KEY_ID = "test-2026-01"
NO_RATES = "http://127.0.0.1:1/none.xml"  # nothing listens: a night without rates
NOW = datetime(2026, 12, 25, 21, 40, 5, 123456, tzinfo=UTC)  # created_at of the golden pack


@pytest.fixture
def key(test_signing_key) -> Ed25519PrivateKey:
    seed = base64.b64decode(test_signing_key["private_seed_base64"])
    return Ed25519PrivateKey.from_private_bytes(seed)


@pytest.fixture
def pack_dir(tmp_path) -> Path:
    shutil.copytree(GOLDEN / "parts", tmp_path / "pack")
    # Both come from the database: a file here must not be read.
    for name in ("catalog.json", "templates.json"):
        (tmp_path / "pack" / name).write_text("not used")
    return tmp_path / "pack"


def add_snapshot(conn, version: int, *, spaced: bool = False) -> None:
    doc = json.loads((GOLDEN / "parts" / "catalog.json").read_bytes())
    doc["snapshot_version"] = version
    content = json.dumps(doc, indent=2 if spaced else None).encode()
    conn.execute(
        "INSERT INTO catalog_snapshots (version, schema_version, content, size_bytes, sha256)"
        " VALUES (%s, 1, %s, %s, %s)",
        (version, content, len(content), hashlib.sha256(content).hexdigest()),
    )
    conn.commit()


@pytest.fixture
def db(pg_conn) -> psycopg.Connection:
    """A database whose next pack is the golden one: snapshot 128, one active template
    (version 7), one withdrawn, and a candidate that no pack may name."""
    c = pg_conn
    [active] = json.loads((GOLDEN / "parts" / "templates.json").read_bytes())["active"]
    c.execute("INSERT INTO issuers (id, name, short_name) VALUES ('nwb', 'Northwind', 'NWB')")
    c.execute("INSERT INTO senders (id, issuer_id, display_name) VALUES ('NWBCRD', 'nwb', 'NWB')")
    c.execute("SELECT setval('sms_template_version_seq', 6)")
    for tid, status, pattern in (
        (active["id"], "active", active["pattern"]),
        ("nwb-cc-spend-old", "withdrawn", "^old"),
        ("nwb-cc-spend-new", "candidate", "^new"),
    ):
        c.execute(
            "INSERT INTO sms_templates (id, senders, event_type, rail, funding_source, pattern,"
            " fields, priority, status, origin, description, scrubbed_sample)"
            " VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, 'a note', 'a sample')",
            (
                tid,
                active["senders"],
                active["event_type"],
                active["rail"],
                active["funding_source"],
                pattern,
                Jsonb(active["fields"]),
                active["priority"],
                status,
                active["origin"],
            ),
        )
    add_snapshot(c, 127)
    add_snapshot(c, 128, spaced=True)  # as stored before the pack: any whitespace
    return c


@pytest.fixture
def pack(db, pack_dir, key):
    def run(now=NOW, *, run=None, key_id=KEY_ID, fetched=None):
        return stage.assemble_pack(
            db,
            run,
            pack_dir=pack_dir,
            signing_key=key,
            key_id=key_id,
            now=now,
            fx_fetched=fetched,
        )

    return run


def rows(conn, query: str) -> list:
    out = [tuple(r.values()) for r in conn.execute(query).fetchall()]
    conn.rollback()
    return out


def counts(conn) -> tuple[int, int, int]:
    [row] = rows(
        conn,
        "SELECT (SELECT count(*) FROM packs) AS packs, (SELECT count(*) FROM pack_contents) AS contents,"
        " (SELECT count(*) FROM pack_parts) AS parts",
    )
    return row


def test_writes_the_golden_pack_byte_for_byte(db, pack) -> None:
    golden = (GOLDEN / "pack.json").read_bytes()
    entries = json.loads(json.loads(golden)["manifest"])["parts"]
    result = pack()
    assert (result.version, result.key_id) == (1798234805, KEY_ID)
    [(version, signed, key_id, run_id)] = rows(
        db, "SELECT version, signed, key_id, run_id FROM packs"
    )
    assert bytes(signed) == golden
    assert (version, key_id, run_id) == (1798234805, KEY_ID, None)
    stored = {n: bytes(b) for n, b in rows(db, "SELECT name, content FROM pack_parts")}
    assert stored == {p.stem: p.read_bytes() for p in (GOLDEN / "parts").iterdir()}
    assert sorted(rows(db, "SELECT name, format, sha256 FROM pack_contents")) == [
        (e["name"], e["format"], e["sha256"]) for e in entries
    ]


def test_unchanged_parts_store_nothing(db, pack) -> None:
    pack()
    assert pack(NOW + timedelta(days=1)) is None
    # A new snapshot row with new content does.
    add_snapshot(db, 129)
    assert pack(NOW + timedelta(days=2)).version == 1798234805 + 2 * 86400
    # Every part but the catalog is shared.
    assert counts(db) == (2, 16, 9)


def test_changed_file_or_template_makes_a_pack(db, pack, pack_dir) -> None:
    first = pack().version
    mcc = pack_dir / "mcc.json"
    mcc.write_bytes(mcc.read_bytes().rstrip() + b"\n\n")  # shipped as committed, so bytes count
    assert pack().version == first + 1
    db.execute("UPDATE sms_templates SET status = 'withdrawn' WHERE id = 'nwb-cc-spend-v1'")
    db.commit()
    assert pack().version == first + 2
    [(content,)] = rows(
        db,
        "SELECT p.content FROM pack_contents c JOIN pack_parts p USING (sha256)"
        f" WHERE c.version = {first + 2} AND c.name = 'templates'",
    )
    assert json.loads(content) == {
        "format": 1,
        "active": [],
        "withdrawn": ["nwb-cc-spend-old", "nwb-cc-spend-v1"],
    }


def fx_days(db) -> dict[str, dict[str, int]]:
    [(content,)] = rows(
        db,
        "SELECT content FROM pack_contents JOIN pack_parts USING (sha256)"
        " WHERE pack_contents.name = 'fx_rates' ORDER BY version DESC LIMIT 1",
    )
    return {d.isoformat(): r for d, r in read_part(content).items()}


def test_fetched_rates_are_kept_by_the_packs_that_fetch_none(db, pack, pack_dir) -> None:
    pack()
    assert list(fx_days(db)) == ["2026-12-23", "2026-12-24"]
    tonight = {
        date(2026, 12, 24): {"EUR": 98_000_000, "USD": 94_000_000},
        date(2026, 12, 25): {"USD": 93_000_000},
        date(2026, 12, 26): {"USD": 1},
    }
    assert pack(fetched=tonight) is not None
    want = {
        "2026-12-23": {"EUR": 99_000_000, "USD": 95_000_000},
        "2026-12-24": {"EUR": 98_000_000, "USD": 94_000_000},
        "2026-12-25": {"USD": 93_000_000},
    }
    assert fx_days(db) == want, "a day fetched again is replaced, a day to come left out"
    # The same night again, a deploy, a failed fetch: nothing new, and nothing is lost.
    assert pack(fetched=tonight) is None and pack() is None
    (pack_dir / "mcc.json").write_bytes((pack_dir / "mcc.json").read_bytes() + b"\n")
    assert pack() is not None
    assert fx_days(db) == want


def test_new_key_id_makes_a_new_pack(db, pack) -> None:
    pack()
    assert pack(NOW + timedelta(days=1), key_id="prod-2027-01").key_id == "prod-2027-01"
    assert counts(db) == (2, 16, 8)
    # Only the newest pack is compared: going back to the old key id is a change too.
    assert pack(NOW + timedelta(days=2)) is not None


def test_version_rises_when_the_clock_does_not(pack) -> None:
    first = pack().version
    assert pack(NOW - timedelta(days=9), key_id="b").version == first + 1
    assert pack(NOW - timedelta(days=9), key_id="c").version == first + 2


def test_overlapping_runs_make_one_pack(db, pack_dir, key, settings) -> None:
    """The nightly run, a deploy and `make pack` at once: the losers wait and find
    nothing left to do."""
    others = [connect(settings) for _ in range(4)]
    try:
        with ThreadPoolExecutor(len(others)) as pool:
            results = list(
                pool.map(
                    lambda conn: stage.assemble_pack(
                        conn, None, pack_dir=pack_dir, signing_key=key, key_id=KEY_ID, now=NOW
                    ),
                    others,
                )
            )
    finally:
        for conn in others:
            conn.close()
    assert sorted(r is not None for r in results) == [False, False, False, True]
    assert counts(db) == (1, 8, 8)


def test_pack_after_a_deploy_does_not_wait_for_a_run(db, pack, settings) -> None:
    """A run holds the pipeline lock to its end; `scraper pack` takes only its own, so
    neither can wait for the other in a circle."""
    with connect(settings) as nightly:
        assert lock_pipeline(nightly)
        db.execute("SET lock_timeout = '2s'")
        db.commit()
        assert pack() is not None


def test_run_is_recorded(db, pack) -> None:
    run_id = db.execute(
        "INSERT INTO pipeline_runs (run_date) VALUES ('2026-12-26') RETURNING id"
    ).fetchone()["id"]
    db.commit()
    pack(run=Run(id=run_id, run_date=NOW.date()))
    assert rows(db, "SELECT run_id FROM packs") == [(run_id,)]


def test_prunes_old_packs_and_the_parts_only_they_name(db, pack, monkeypatch) -> None:
    monkeypatch.setattr(stage, "KEEP_PACKS", 3)
    for n in range(5):
        add_snapshot(db, 200 + n)
        pack(NOW + timedelta(days=n))
    # Three packs: seven shared parts and one catalog each.
    assert counts(db) == (3, 24, 10)
    versions = [v for (v,) in rows(db, "SELECT version FROM packs ORDER BY version")]
    assert versions == [1798234805 + n * 86400 for n in (2, 3, 4)]
    catalogs = rows(db, "SELECT content FROM pack_parts WHERE name = 'catalog'")
    assert sorted(json.loads(c)["snapshot_version"] for (c,) in catalogs) == [202, 203, 204]


def test_no_snapshot_yet_stores_nothing(pg_conn, pack_dir, key) -> None:
    result = stage.assemble_pack(
        pg_conn, None, pack_dir=pack_dir, signing_key=key, key_id=KEY_ID, now=NOW
    )
    assert result is None and counts(pg_conn) == (0, 0, 0)


def _wrong_format(pack_dir: Path) -> None:
    doc = json.loads((pack_dir / "mcc.json").read_bytes())
    (pack_dir / "mcc.json").write_text(json.dumps({**doc, "format": 2}))


def _too_large(pack_dir: Path) -> None:
    file = pack_dir / "merchant_rules.json"
    file.write_bytes(file.read_bytes() + b" " * 256 * 1024)


def _missing(pack_dir: Path) -> None:
    (pack_dir / "sender_headers.bin").unlink()


@pytest.mark.parametrize("spoil", [_wrong_format, _too_large, _missing])
def test_invalid_file_stores_nothing(db, pack, pack_dir, spoil) -> None:
    spoil(pack_dir)
    with pytest.raises((PackError, OSError)):
        pack()
    assert counts(db) == (0, 0, 0)


# --- the command ------------------------------------------------------------


@pytest.fixture
def run_cli(db, pack_dir, settings, test_signing_key):
    env = {
        "DATABASE_URL": settings.database_url,
        "SNAPSHOT_SIGNING_KEY": test_signing_key["private_seed_base64"],
        "SNAPSHOT_KEY_ID": KEY_ID,
        "PACK_DIR": str(pack_dir),
        "FX_RATES_URL": NO_RATES,
    }

    def run(*argv, now=NOW, **kw):
        out = io.StringIO()
        code = cli.main(argv, env={**env, **kw.pop("env", {})}, now=lambda: now, out=out, **kw)
        return code, out.getvalue()

    return run


def test_pack_command_needs_no_run(db, run_cli) -> None:
    code, out = run_cli("pack")
    assert code == 0 and json.loads(out) == {"new_version": 1798234805}
    code, out = run_cli("pack")
    assert code == 0 and json.loads(out) == {"new_version": None}
    assert rows(db, "SELECT run_id FROM packs") == [(None,)]
    assert rows(db, "SELECT id FROM pipeline_runs") == []
    assert run_cli("pack", env={"SNAPSHOT_SIGNING_KEY": ""})[0] == 2


def test_pack_command_without_a_snapshot_succeeds(pg_conn, settings, test_signing_key) -> None:
    out = io.StringIO()
    env = {
        "DATABASE_URL": settings.database_url,
        "SNAPSHOT_SIGNING_KEY": test_signing_key["private_seed_base64"],
        "SNAPSHOT_KEY_ID": KEY_ID,
    }
    assert cli.main(["pack"], env=env, out=out) == 0
    assert json.loads(out.getvalue()) == {"new_version": None}


def test_invalid_part_exits_1_and_fails_the_run(db, run_cli, pack_dir) -> None:
    _wrong_format(pack_dir)
    assert run_cli("pack")[0] == 1
    assert rows(db, "SELECT id FROM pipeline_runs") == []
    stages = {name: lambda ctx: None for name in cli.PIPELINE} | {"pack": cli._run_pack}
    code, _ = run_cli("run", stages=stages, env={"OPENROUTER_API_KEY": "x"})
    assert code == 1
    [(status, error)] = rows(db, "SELECT status, error FROM pipeline_runs")
    assert status == "failed" and error.startswith("pack: ")
    assert counts(db) == (0, 0, 0)


def test_run_ends_with_a_pack(db, run_cli) -> None:
    assert cli.PIPELINE[-2:] == ("snapshot", "pack")
    stages = {name: lambda ctx: None for name in cli.PIPELINE} | {"pack": cli._run_pack}
    assert run_cli("run", stages=stages, env={"OPENROUTER_API_KEY": "x"})[0] == 0
    [(stats,)] = rows(db, "SELECT stats FROM pipeline_runs")
    assert stats["pack"] == {"version": 1798234805, "key_id": KEY_ID}
    assert rows(db, "SELECT p.run_id = r.id FROM packs p, pipeline_runs r") == [(True,)]


def test_only_the_nightly_run_asks_for_rates(db, run_cli, monkeypatch) -> None:
    asked = []

    def fetch(http, url):
        asked.append(url)
        return {date(2026, 12, 25): {"EUR": 9, "USD": 93_000_000}}

    monkeypatch.setattr("scraper.fx.ecb.fetch", fetch)
    assert run_cli("pack")[0] == 0 and asked == []
    stages = {name: lambda ctx: None for name in cli.PIPELINE} | {"pack": cli._run_pack}
    assert run_cli("run", stages=stages, env={"OPENROUTER_API_KEY": "x"})[0] == 0
    assert asked == [NO_RATES] and fx_days(db)["2026-12-25"] == {"USD": 93_000_000}
    report = {"error": None, "newest": "2026-12-25", "refused": {"EUR": "2026-12-25"}}
    assert rows(db, "SELECT stats->'fx_rates' FROM pipeline_runs") == [(report,)]


def test_a_night_without_rates_is_told_and_fails_nothing(db, run_cli) -> None:
    stages = {name: lambda ctx: None for name in cli.PIPELINE} | {"pack": cli._run_pack}
    assert run_cli("run", stages=stages, env={"OPENROUTER_API_KEY": "x"})[0] == 0
    [(report,)] = rows(db, "SELECT stats->'fx_rates' FROM pipeline_runs")
    assert "ConnectError" in report["error"] and report["newest"] == "2026-12-24"
    assert list(fx_days(db)) == ["2026-12-23", "2026-12-24"]


def test_rollback_makes_a_pack_at_once(db, run_cli, pack_dir, capsys) -> None:
    run_cli("pack")
    code, out = run_cli("rollback", "--to", "127", "--reason", "bad lounge data")
    assert code == 0
    assert json.loads(out) == {
        "rolled_back_to": 127,
        "new_version": 129,
        "pack_version": 1798234806,
    }
    [(catalog,)] = rows(
        db,
        "SELECT content FROM pack_contents JOIN pack_parts USING (sha256)"
        " WHERE version = 1798234806 AND pack_contents.name = 'catalog'",
    )
    assert json.loads(catalog)["rollback_of"] == 127
    # The snapshot stays when its pack cannot be made, and the message says what to do.
    _missing(pack_dir)
    assert run_cli("rollback", "--to", "128", "--reason", "again")[0] == 1
    assert "snapshot 130 is stored" in capsys.readouterr().err
    assert counts(db)[0] == 2
