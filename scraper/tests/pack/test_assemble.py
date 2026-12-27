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
    # These come from the database: a file here must not be read.
    for name in ("catalog.json", "lounges.json", "templates.json"):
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


LIST = b"LoungeClub list 2026"  # the content of the golden part's document 1


def add_fact(conn, entity: str, field: str, *, page=None, quote="q", source=1, content=LIST) -> int:
    """A published fact cited from `content`, first read on 2026-12-23 in India."""
    sha = hashlib.sha256(content).hexdigest()
    conn.execute(
        "INSERT INTO raw_documents (sha256, content, content_type, byte_size, first_seen_at)"
        " VALUES (%s, %s, 'application/pdf', %s, '2026-12-22T18:30:00Z') ON CONFLICT DO NOTHING",
        (sha, content, len(content)),
    )
    run = conn.execute(
        "INSERT INTO pipeline_runs (run_date, status, finished_at) VALUES ('2020-01-01', 'succeeded',"
        " now()) ON CONFLICT (run_date) DO UPDATE SET error = NULL RETURNING id"
    ).fetchone()["id"]
    return conn.execute(
        "INSERT INTO extracted_facts (run_id, entity_type, entity_id, field, value, source_id, tier,"
        " citation_document_sha256, citation_page, citation_quote, citation_verified, status,"
        " published_at) VALUES (%s, 'lounge_listing', %s, %s, '{}', %s, 3, %s, %s, %s, true,"
        " 'published', now()) RETURNING id",
        (run, entity, field, source, sha, page, quote),
    ).fetchone()["id"]


def add_golden_lounges(c) -> None:
    """The rows behind parts/lounges.json: most stated by a document, one membership (of the
    second list) copied from a seed and confirmed by the owner."""
    part = json.loads((GOLDEN / "parts" / "lounges.json").read_bytes())
    for p in part["programmes"]:
        c.execute(
            "INSERT INTO lounge_programmes (id, name, operator, website) VALUES (%s, %s, %s, %s)",
            (p["id"], p["name"], p["operator"], p["finder_url"] or "http://example.com/no-https"),
        )
    for d in part["documents"]:
        c.execute(
            "INSERT INTO sources (id, url, tier, source_type, format) OVERRIDING SYSTEM VALUE"
            " VALUES (%s, %s, 3, 'lounge_programme_page', 'pdf')",
            (int(d["id"]), d["url"]),
        )
    c.execute(
        "INSERT INTO seed_documents (source_id, document_sha256, retrieved_at)"
        " VALUES (2, %s, '2026-12-23T18:29:59Z')",
        (part["documents"][1]["sha256"],),
    )
    for x in part["lounges"]:
        normal = x["name"].lower().replace("(", "").replace(")", "")
        c.execute(
            "INSERT INTO lounges (id, kind, location_code, location_name, city, terminal, zone, name,"
            " normalised_name) VALUES (%s, %s, %s, 'as the list says', %s, %s, %s, %s, %s)",
            (x["id"], x["kind"], x["place"], "bangalore" if x["place"] == "BLR" else "New Delhi",
             x["terminal"], x["zone"], x["name"], normal),
        )  # fmt: skip
        for a in x["access"]:
            if a["document"] == "1":
                fact = add_fact(c, f"{a['programme']}:{x['id']}", "listing", page=a["page"],
                                quote=a["quote"].replace(" - ", "  -\n"))  # fmt: skip
                c.execute(
                    "INSERT INTO programme_lounges (programme_id, lounge_id, fact_id)"
                    " VALUES (%s, %s, %s)",
                    (a["programme"], x["id"], fact),
                )
            else:
                c.execute(
                    "INSERT INTO lounge_aliases (lounge_id, programme_id, source_id, raw_name,"
                    " location_code, normalised_name, match_method)"
                    " VALUES (%s, %s, 2, %s, %s, %s, 'exact')",
                    (x["id"], a["programme"], a["quote"], x["place"], normal),
                )
                c.execute(
                    "INSERT INTO programme_lounges (programme_id, lounge_id, owner_decision,"
                    " owner_decided_at, owner_decided_by)"
                    " VALUES (%s, %s, 'confirmed', now(), 'owner-review')",
                    (a["programme"], x["id"]),
                )
    c.commit()


@pytest.fixture
def db(pg_conn) -> psycopg.Connection:
    """A database whose next pack is the golden one: snapshot 128, one active template
    (version 7), one withdrawn, and a candidate that no pack may name; its four lounges."""
    c = pg_conn
    add_golden_lounges(c)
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
    assert counts(db) == (2, 20, 11)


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


def lounges_part(db) -> dict:
    [(content,)] = rows(
        db,
        "SELECT content FROM pack_contents JOIN pack_parts USING (sha256)"
        " WHERE pack_contents.name = 'lounges' ORDER BY version DESC LIMIT 1",
    )
    return json.loads(content)


SKY = "programme_id = 'visa-domestic-lounges' AND lounge_id = 'blr-t1-sky-lounge'"


@pytest.mark.parametrize(
    "change",
    [
        f"UPDATE programme_lounges SET owner_decision = NULL, owner_decided_at = NULL,"
        f" owner_decided_by = NULL WHERE {SKY}",
        f"UPDATE programme_lounges SET owner_decision = 'rejected' WHERE {SKY}",
        f"UPDATE programme_lounges SET effective_to = '2026-12-26' WHERE {SKY}",
        f"UPDATE programme_lounges SET effective_from = '2026-12-27' WHERE {SKY}",
        "DELETE FROM seed_documents",
    ],
    ids=["not confirmed", "rejected", "ended today", "from tomorrow", "nothing to cite"],
)
def test_a_seeded_lounge_is_in_the_pack_only_while_the_owner_confirms_it(db, pack, change) -> None:
    """D70. NOW is 2026-12-26 in India."""
    db.execute(change)
    db.commit()
    pack()
    part = lounges_part(db)
    [sky] = [x for x in part["lounges"] if x["id"] == "blr-t1-sky-lounge"]
    assert [a["programme"] for a in sky["access"]] == ["loungeclub"]
    assert [d["id"] for d in part["documents"]] == ["1"]
    # The catalog links a card to that list, so it stays, with the rooms left.
    assert "visa-domestic-lounges" in {p["id"] for p in part["programmes"]}


def test_a_list_a_card_links_to_is_there_whatever_happened_to_it(db, pack) -> None:
    db.execute("UPDATE lounge_programmes SET lifecycle = 'rejected'")
    db.commit()
    pack()
    part = lounges_part(db)
    assert part["lounges"] == part["places"] == part["documents"] == []
    linked = {
        link["programme_id"]
        for link in json.loads((GOLDEN / "parts" / "catalog.json").read_bytes())["card_programmes"]
    }
    assert {p["id"] for p in part["programmes"]} == linked


@pytest.mark.parametrize(
    "change",
    [
        "UPDATE lounges SET status = 'closed' WHERE id = 'ndls-railrest'",
        "UPDATE programme_lounges SET owner_decision = 'rejected', owner_decided_at = now(),"
        " owner_decided_by = 'owner-review' WHERE lounge_id = 'ndls-railrest'",
        "UPDATE extracted_facts SET status = 'rejected' WHERE entity_id = 'railrest:ndls-railrest'",
        "UPDATE lounges SET location_code = 'ZZZ' WHERE id = 'ndls-railrest'",
        "UPDATE lounges SET city = 'Agra' WHERE id = 'ndls-railrest'",
    ],
    ids=["closed", "taken back", "fact rejected", "unknown code", "another city's code"],
)
def test_a_lounge_that_must_not_be_shown_leaves_with_its_place(db, pack, change) -> None:
    db.execute(change)
    db.commit()
    pack()
    part = lounges_part(db)
    assert "ndls-railrest" not in {x["id"] for x in part["lounges"]}
    assert "NDLS" not in {p["code"] for p in part["places"]}


def test_versions_of_one_document_get_ids_by_age(db, pack) -> None:
    for i, first_seen in enumerate(("2026-12-25", "2026-12-20")):
        fact = add_fact(db, f"loungeclub:v{i}", "listing", content=f"version {i}".encode())
        db.execute(
            "UPDATE raw_documents SET first_seen_at = %s WHERE content = %s",
            (first_seen, f"version {i}".encode()),
        )
        db.execute(
            "UPDATE programme_lounges SET fact_id = %s WHERE programme_id = 'loungeclub'"
            " AND lounge_id = %s",
            (fact, ("blr-t1-sky-lounge", "blr-t2-intl-horizon")[i]),
        )
    db.commit()
    pack()
    days = {d["id"]: d["read_on"] for d in lounges_part(db)["documents"]}
    assert days == {"1": "2026-12-20", "1-2": "2026-12-23", "1-3": "2026-12-25", "2": "2026-12-23"}


def test_a_decision_on_a_lounge_alone_makes_a_pack(db, pack) -> None:
    first = pack().version
    db.execute("UPDATE lounges SET status = 'closed' WHERE id = 'ndls-railrest'")
    db.commit()
    assert pack().version == first + 1


def test_a_snapshot_from_before_the_part_still_makes_a_pack(db, pack) -> None:
    """The deploy that brings the part packs the newest snapshot, which has the lounges."""
    doc = json.loads((GOLDEN / "parts" / "catalog.json").read_bytes())
    moved = {"op": "add", "id": "x", "summary": "x", "reason": "new_source"}
    doc |= {"snapshot_version": 129, "datasets": {}, "lounge_programmes": [{}], "lounges": [{}]}
    doc["changelog"] += [{**moved, "entity": "lounge"}, {**moved, "entity": "lounge_programme"}]
    content = json.dumps(doc).encode()
    db.execute(
        "INSERT INTO catalog_snapshots (version, schema_version, content, size_bytes, sha256)"
        " VALUES (129, 1, %s, %s, %s)",
        (content, len(content), hashlib.sha256(content).hexdigest()),
    )
    db.commit()
    assert pack() is not None


def test_new_key_id_makes_a_new_pack(db, pack) -> None:
    pack()
    assert pack(NOW + timedelta(days=1), key_id="prod-2027-01").key_id == "prod-2027-01"
    assert counts(db) == (2, 20, 10)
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
    assert counts(db) == (1, 10, 10)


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
    # Three packs: nine shared parts and one catalog each.
    assert counts(db) == (3, 30, 12)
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

# Not the run behind the facts of the golden lounges.
TONIGHT = " WHERE run_date > '2020-01-01'"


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
    assert rows(db, f"SELECT id FROM pipeline_runs{TONIGHT}") == []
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
    assert rows(db, f"SELECT id FROM pipeline_runs{TONIGHT}") == []
    stages = {name: lambda ctx: None for name in cli.PIPELINE} | {"pack": cli._run_pack}
    code, _ = run_cli("run", stages=stages, env={"OPENROUTER_API_KEY": "x"})
    assert code == 1
    [(status, error)] = rows(db, f"SELECT status, error FROM pipeline_runs{TONIGHT}")
    assert status == "failed" and error.startswith("pack: ")
    assert counts(db) == (0, 0, 0)


def test_run_ends_with_a_pack(db, run_cli) -> None:
    assert cli.PIPELINE[-2:] == ("snapshot", "pack")
    stages = {name: lambda ctx: None for name in cli.PIPELINE} | {"pack": cli._run_pack}
    assert run_cli("run", stages=stages, env={"OPENROUTER_API_KEY": "x"})[0] == 0
    [(stats,)] = rows(db, f"SELECT stats FROM pipeline_runs{TONIGHT}")
    assert stats["pack"] == {"version": 1798234805, "key_id": KEY_ID}
    assert rows(db, f"SELECT p.run_id = r.id FROM packs p, pipeline_runs r{TONIGHT}") == [(True,)]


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
    assert rows(db, f"SELECT stats->'fx_rates' FROM pipeline_runs{TONIGHT}") == [(report,)]


def test_a_night_without_rates_is_told_and_fails_nothing(db, run_cli) -> None:
    stages = {name: lambda ctx: None for name in cli.PIPELINE} | {"pack": cli._run_pack}
    assert run_cli("run", stages=stages, env={"OPENROUTER_API_KEY": "x"})[0] == 0
    [(report,)] = rows(db, f"SELECT stats->'fx_rates' FROM pipeline_runs{TONIGHT}")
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
