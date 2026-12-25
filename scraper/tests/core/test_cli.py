import io
import json
import subprocess
import sys
import time
import types
from datetime import UTC, date, datetime

import pytest

from scraper.core import cli
from scraper.core.keys import public_key_b64
from scraper.core.models import ChangedDocument, FetchResult, PackResult, ReconcileResult
from scraper.core.runs import get_run_row
from scraper.extract.stage import ExtractStageResult

NOW = datetime(2026, 12, 23, 20, 0, tzinfo=UTC)  # 2026-12-24 01:30 in India


@pytest.fixture
def env(settings, test_signing_key):
    return {
        "DATABASE_URL": settings.database_url,
        "OPENROUTER_API_KEY": "sk-not-real",
        "OPENROUTER_BASE_URL": "http://openrouter.invalid/api/v1",
        "SNAPSHOT_SIGNING_KEY": test_signing_key["private_seed_base64"],
        "SNAPSHOT_KEY_ID": test_signing_key["key_id"],
    }


def run_cli(argv, env, **kw):
    out = io.StringIO()
    code = cli.main(argv, env=env, now=lambda: NOW, out=out, **kw)
    return code, out.getvalue()


def recording_stages(calls, fail_at=None, partial_at=None):
    doc = ChangedDocument(source_id=1, sha256="a" * 64, tier=1)

    def make(name):
        def runner(ctx):
            calls.append((name, ctx.run.run_date))
            if name == fail_at:
                raise RuntimeError(f"{name} exploded")
            if name == "fetch":
                return FetchResult(changed=[doc], unchanged=2, errors=0, skipped=1, signals=0)
            if name == partial_at:
                return ExtractStageResult([], 0, 0, failed_documents=1, partial_reason="1 failed")
            if name == "snapshot":
                return None
            return ReconcileResult(auto_publishable=1, conflicts=0, unchanged=0)

        return runner

    return {name: make(name) for name in cli.PIPELINE}


@pytest.mark.parametrize("command", ["run", "nightly"])
def test_run_executes_stages_in_order(command, env, pg_conn):
    calls = []
    code, out = run_cli([command], env, stages=recording_stages(calls))
    assert code == 0
    assert [c[0] for c in calls] == list(cli.PIPELINE)
    assert all(c[1] == date(2026, 12, 24) for c in calls)
    printed = json.loads(out)
    assert printed["night"] == "2026-12-24" and printed["status"] == "succeeded"
    row = pg_conn.execute("SELECT status, stats, error FROM pipeline_runs").fetchone()
    pg_conn.rollback()
    assert row["status"] == "succeeded" and row["error"] is None
    assert row["stats"]["fetch"] == {
        "changed": 1,
        "unchanged": 2,
        "errors": 0,
        "skipped": 1,
        "signals": 0,
    }
    assert row["stats"]["snapshot"] == {"skipped": True}
    assert set(row["stats"]) == set(cli.PIPELINE)


def test_two_runs_at_once_are_refused(env, pg_conn, capsys):
    """A page would be asked for, and paid for, twice."""
    calls = []

    def second(ctx):
        calls.append(run_cli(["fetch", "--retry-failed"], env, stages=recording_stages(calls))[0])
        return None

    code, _ = run_cli(["fetch"], env, stages={**recording_stages([]), "fetch": second})
    assert (code, calls) == (0, [1])  # the second ran no stage
    assert "another scraper run is going" in capsys.readouterr().err
    assert run_cli(["fetch"], env, stages=recording_stages(calls))[0] == 0  # let go with it


def test_partial_extract_runs_later_stages_and_exits_3(env, pg_conn, capsys):
    calls = []
    code, out = run_cli(["run"], env, stages=recording_stages(calls, partial_at="extract"))
    assert code == cli.EXIT_PARTIAL == 3
    assert [c[0] for c in calls] == list(cli.PIPELINE)
    assert json.loads(out)["status"] == "partial"
    assert "run PARTIAL: extract: 1 failed" in capsys.readouterr().err
    row = pg_conn.execute("SELECT status, stats, error FROM pipeline_runs").fetchone()
    pg_conn.rollback()
    assert row["status"] == "partial" and row["error"] == "extract: 1 failed"
    assert row["stats"]["extract"]["failed_documents"] == 1


def test_run_stops_at_failed_stage(env, pg_conn):
    calls = []
    code, _ = run_cli(["run"], env, stages=recording_stages(calls, fail_at="reconcile"))
    assert code == 1
    assert [c[0] for c in calls] == ["fetch", "discover", "extract", "reconcile"]
    row = pg_conn.execute("SELECT status, stats, error, finished_at FROM pipeline_runs").fetchone()
    pg_conn.rollback()
    assert row["status"] == "failed" and row["finished_at"] is not None
    assert row["error"] == "reconcile: RuntimeError: reconcile exploded"
    assert row["stats"]["reconcile"] == {"error": "RuntimeError"}
    assert "publish" not in row["stats"]


def test_single_stage_lazy_import(env, pg_conn, monkeypatch):
    seen = {}
    fake = types.ModuleType("scraper.reconcile")

    def reconcile(conn, run):
        seen["run"] = run
        return ReconcileResult(auto_publishable=0, conflicts=3, unchanged=4)

    fake.reconcile = reconcile
    monkeypatch.setitem(sys.modules, "scraper.reconcile", fake)
    # reconcile needs no OpenRouter key
    env = {k: v for k, v in env.items() if k != "OPENROUTER_API_KEY"}
    code, _ = run_cli(["reconcile"], env)
    assert code == 0
    assert seen["run"].run_date == date(2026, 12, 24)
    row = get_run_row(pg_conn, seen["run"])
    assert row.status == "succeeded"
    assert row.stats == {
        "reconcile": {
            "auto_publishable": 0,
            "conflicts": 3,
            "unchanged": 4,
            "duplicate_benefits": 0,
            "released_conflicts": 0,
            "rekeyed_lounges": 0,
        }
    }


def test_extract_takes_the_pending_documents(env, pg_conn, monkeypatch):
    seen = {}
    fake = types.ModuleType("scraper.extract")

    def extract_documents(conn, run, changed, *, llm, settings, cost_before_usd, deadline):
        seen["changed"] = list(changed)
        seen["llm"] = llm
        seen["settings"] = settings
        seen["cost_before_usd"] = cost_before_usd
        return None

    doc = ChangedDocument(1, "a" * 64, 1)
    fake.extract_documents = extract_documents
    fake.pending_documents = lambda conn: [doc]
    monkeypatch.setitem(sys.modules, "scraper.extract", fake)
    code, _ = run_cli(["extract"], env)
    assert code == 0
    assert seen["changed"] == [doc]
    from scraper.core.llm import OpenRouterClient

    assert isinstance(seen["llm"], OpenRouterClient)
    # The env budgets reach the stage, and no discover ran tonight.
    assert seen["settings"].extract_max_calls == 150 and seen["cost_before_usd"] == 0.0


def _fake_discover_and_extract(monkeypatch, seen, discover_cost, estimated=0.0):
    from scraper.core.llm import LLMUsage
    from scraper.core.models import DiscoverResult

    discover = types.ModuleType("scraper.discover")

    def discover_products(conn, run, *, llm, settings, now, deadline):
        seen["discover_settings"] = settings
        seen["discover_deadline"] = deadline
        return DiscoverResult(
            pages=2,
            candidates=3,
            calls=2,
            model_usage=LLMUsage(calls=2, cost_usd=discover_cost, estimated_cost_usd=estimated),
        )

    discover.discover_products = discover_products
    extract = types.ModuleType("scraper.extract")

    def extract_documents(conn, run, changed, *, llm, settings, cost_before_usd, deadline):
        seen["cost_before_usd"] = cost_before_usd
        seen["max_cost_usd"] = settings.llm_max_cost_usd
        seen["extract_deadline"] = deadline
        return None

    extract.extract_documents = extract_documents
    extract.pending_documents = lambda conn: []
    monkeypatch.setitem(sys.modules, "scraper.discover", discover)
    monkeypatch.setitem(sys.modules, "scraper.extract", extract)


def test_cost_cap_is_shared_by_discover_and_extract(env, pg_conn, monkeypatch):
    """LLM_MAX_COST_USD is one cap a night: extract is told what discover spent."""
    seen = {}
    _fake_discover_and_extract(monkeypatch, seen, discover_cost=1.25)
    stages = {**recording_stages([]), "discover": cli._run_discover, "extract": cli._run_extract}
    env = {**env, "LLM_MAX_COST_USD": "1.50", "DISCOVER_MAX_CALLS": "7"}
    code, _ = run_cli(["run"], env, stages=stages)
    assert code == 0
    assert seen["discover_settings"].discover_max_calls == 7
    assert (seen["cost_before_usd"], seen["max_cost_usd"]) == (1.25, 1.5)
    stats = pg_conn.execute("SELECT stats FROM pipeline_runs").fetchone()["stats"]
    pg_conn.rollback()
    assert stats["discover"]["candidates"] == 3
    assert stats["discover"]["model_usage"]["cost_usd"] == 1.25


def test_lone_extract_counts_what_discover_spent_earlier_tonight(env, pg_conn, monkeypatch):
    seen = {}
    _fake_discover_and_extract(monkeypatch, seen, discover_cost=0.4)
    assert run_cli(["discover"], env)[0] == 0
    assert run_cli(["extract"], env)[0] == 0
    assert seen["cost_before_usd"] == 0.4
    # A discover whose replies stated no cost counts at its estimate, not as nothing.
    _fake_discover_and_extract(monkeypatch, seen, discover_cost=None, estimated=0.3)
    assert run_cli(["discover"], env)[0] == 0
    assert run_cli(["extract"], env)[0] == 0
    assert seen["cost_before_usd"] == 0.3


def test_run_time_limit_is_shared_by_the_stages(env, pg_conn, monkeypatch):
    """RUN_TIME_LIMIT_S: discover must stop before extract, and extract while there is
    still time to publish; 0 means no limit."""
    seen = {}
    _fake_discover_and_extract(monkeypatch, seen, discover_cost=0.0)
    stages = {**recording_stages([]), "discover": cli._run_discover, "extract": cli._run_extract}
    before = time.monotonic()
    assert run_cli(["run"], {**env, "RUN_TIME_LIMIT_S": "10800"}, stages=stages)[0] == 0
    assert before < seen["discover_deadline"] < seen["extract_deadline"]
    assert seen["extract_deadline"] <= time.monotonic() + 10800 - 1800
    assert run_cli(["run"], {**env, "RUN_TIME_LIMIT_S": "0"}, stages=stages)[0] == 0
    assert seen["discover_deadline"] is None and seen["extract_deadline"] is None


def test_discover_is_a_stage_after_fetch_and_needs_the_model_key(env):
    assert cli.PIPELINE.index("discover") == cli.PIPELINE.index("fetch") + 1
    assert cli.PIPELINE.index("discover") < cli.PIPELINE.index("extract")
    no_llm = {k: v for k, v in env.items() if k != "OPENROUTER_API_KEY"}
    assert run_cli(["discover"], no_llm)[0] == 2


def test_fetch_retry_failed_reaches_the_stage_and_dry_run_only_lists(env, pg_conn):
    seen = []
    stages = {**recording_stages([]), "fetch": lambda ctx: seen.append(dict(ctx.extras))}
    assert run_cli(["fetch", "--retry-failed"], env, stages=stages)[0] == 0
    assert run_cli(["fetch"], env, stages=stages)[0] == 0
    assert [e[cli.RETRY_FAILED] for e in seen] == [True, False]
    code, out = run_cli(["fetch", "--retry-failed", "--dry-run"], env, stages=stages)
    assert code == 0 and len(seen) == 2 and isinstance(out, list | str)
    assert run_cli(["fetch", "--dry-run"], env, stages=stages)[0] == 2


def test_issuer_narrows_retry_failed_and_must_exist(env, pg_conn, capsys):
    pg_conn.execute(
        "INSERT INTO issuers (id, name, short_name) VALUES ('nw', 'Northwind', 'NW'), ('tw', 'T', 'T')"
    )
    pg_conn.execute(
        "INSERT INTO sources (url, tier, source_type, format, cadence, issuer_id, consecutive_errors)"
        " VALUES ('https://nw.test/c', 2, 'issuer_page', 'html', 'daily', 'nw', 1),"
        " ('https://tw.test/c', 2, 'issuer_page', 'html', 'daily', 'tw', 1)"
    )
    pg_conn.commit()
    seen = []
    stages = {**recording_stages([]), "fetch": lambda ctx: seen.append(ctx.extras[cli.ISSUERS])}
    retry = ["fetch", "--retry-failed", "--issuer", "nw"]
    assert run_cli(retry, env, stages=stages)[0] == 0 and seen == [["nw"]]
    code, out = run_cli([*retry, "--dry-run"], env, stages=stages)
    assert code == 0 and "nw.test" in str(out) and "tw.test" not in str(out)
    assert run_cli([*retry, "--issuer", "nope"], env, stages=stages)[0] == 2
    assert "no such issuer: nope" in capsys.readouterr().err
    assert run_cli(["fetch", "--issuer", "nw"], env, stages=stages)[0] == 2
    assert len(seen) == 1


def test_paid_reaches_the_fetch_stage_and_needs_a_key(env, pg_conn, capsys):
    seen = []
    stages = {**recording_stages([]), "fetch": lambda ctx: seen.append(ctx.extras[cli.PAID])}
    keyed = {**env, "SCRAPINGBEE_API_KEY": "bee-test"}
    for args in (["fetch", "--paid"], ["run", "--paid"], ["fetch"]):
        assert run_cli(args, keyed, stages=stages)[0] == 0
    assert seen == [True, True, False]
    assert run_cli(["fetch", "--paid"], env, stages=stages)[0] == 2
    assert "needs SCRAPINGBEE_API_KEY" in capsys.readouterr().err


def fake_module(monkeypatch, name, **functions):
    module = types.ModuleType(name)
    module.__dict__.update(functions)
    monkeypatch.setitem(sys.modules, name, module)


def test_headers_accept_reaches_the_stage_and_only_that_night(env, pg_conn):
    seen = []
    stages = {"headers": lambda ctx: seen.append(ctx.extras[cli.ACCEPT_LIST])}
    assert cli.main(["headers"], env=env, stages=stages, out=io.StringIO()) == 0
    assert cli.main(["headers", "--accept"], env=env, stages=stages, out=io.StringIO()) == 0
    assert seen == [False, True]
    assert cli.PIPELINE.index("headers") < cli.PIPELINE.index("snapshot")
    assert cli.PIPELINE[-1] == "pack"


def test_snapshot_needs_no_signing_key(env, monkeypatch):
    seen = {}
    fake_module(
        monkeypatch,
        "scraper.publish",
        build_snapshot=lambda conn, run, *, now: seen.update(now=now),
    )
    no_key = {k: v for k, v in env.items() if not k.startswith("SNAPSHOT_")}
    assert run_cli(["snapshot"], no_key)[0] == 0
    assert seen == {"now": NOW}


def test_rollback_then_pack(env, monkeypatch, test_signing_key):
    seen = {}

    def rollback_snapshot(conn, *, to_version, reason, now):
        seen.update(to_version=to_version, reason=reason)
        return 7

    def assemble_pack(conn, run, *, pack_dir, signing_key, key_id, now, fx_fetched):
        assert fx_fetched is None
        seen.update(run=run, dir=str(pack_dir), pub=public_key_b64(signing_key), key_id=key_id)
        return PackResult(version=9, key_id=key_id)

    fake_module(monkeypatch, "scraper.publish", rollback_snapshot=rollback_snapshot)
    fake_module(monkeypatch, "scraper.pack.assemble", assemble_pack=assemble_pack)
    argv = ["rollback", "--to", "3", "--reason", "bad lounge data"]
    code, out = run_cli(argv, {**env, "PACK_DIR": "/srv/pack"})
    assert code == 0
    assert seen == {
        "to_version": 3,
        "reason": "bad lounge data",
        "run": None,
        "dir": "/srv/pack",
        "pub": test_signing_key["public_key_base64"],
        "key_id": test_signing_key["key_id"],
    }
    assert json.loads(out) == {"rolled_back_to": 3, "new_version": 7, "pack_version": 9}


def test_rollback_without_a_key_changes_nothing(env, monkeypatch):
    calls = []
    fake_module(monkeypatch, "scraper.publish", rollback_snapshot=lambda *a, **k: calls.append(a))
    no_key = {k: v for k, v in env.items() if k != "SNAPSHOT_SIGNING_KEY"}
    assert run_cli(["rollback", "--to", "3", "--reason", "x"], no_key)[0] == 2
    assert calls == []


def test_config_errors_exit_2(env):
    assert run_cli(["run"], {"OPENROUTER_API_KEY": "x"})[0] == 2
    no_key = {k: v for k, v in env.items() if k != "SNAPSHOT_SIGNING_KEY"}
    assert run_cli(["pack"], no_key)[0] == 2
    assert run_cli(["run"], no_key)[0] == 2
    no_llm = {k: v for k, v in env.items() if k != "OPENROUTER_API_KEY"}
    assert run_cli(["extract"], no_llm)[0] == 2


def test_schema_not_ready_exit_1(pg_server):
    env = {"DATABASE_URL": pg_server, "OPENROUTER_API_KEY": "x"}
    calls = []
    code, _ = run_cli(["reconcile"], env, stages=recording_stages(calls))
    assert code == 1 and calls == []


@pytest.mark.parametrize("missing", cli.REQUIRED_MIGRATIONS)
def test_missing_required_migration_exit_1(env, pg_conn, missing):
    """A database without one of them is refused before any stage runs, also when a later
    migration is there."""
    pg_conn.execute("DELETE FROM schema_migrations WHERE name = %s", (missing,))
    pg_conn.commit()
    calls = []
    code, _ = run_cli(["run"], env, stages=recording_stages(calls))
    assert code == 1 and calls == []


def test_keygen():
    code, out = run_cli(["keygen", "--key-id", "prod-2027-01"], {})
    assert code == 0
    data = json.loads(out)
    assert data["key_id"] == "prod-2027-01" and data["algorithm"] == "ed25519"
    assert len(data["public_key_base64"]) == 44 and len(data["private_seed_base64"]) == 44
    assert run_cli(["keygen", "--key-id", "bad id"], {})[0] == 2


def test_python_dash_m_entry_point():
    proc = subprocess.run(
        [sys.executable, "-m", "scraper", "--help"], capture_output=True, text=True, timeout=60
    )
    assert proc.returncode == 0
    for command in ("run", "nightly", "fetch", "pack", "rollback", "keygen"):
        assert command in proc.stdout


def test_requeue_makes_chosen_documents_pending(env, pg_conn, capsys):
    from scraper.extract import pending_documents

    run = pg_conn.execute(
        "INSERT INTO pipeline_runs (run_date) VALUES ('2026-12-23') RETURNING id"
    ).fetchone()["id"]
    ids = []
    for n, (tier, kind) in enumerate([(1, "issuer_document"), (1, "issuer_document"),
                                      (4, "community")]):  # fmt: skip
        body = f"doc {n}".encode()
        sha = pg_conn.execute(
            "INSERT INTO raw_documents (sha256, content, content_type, byte_size)"
            " VALUES (encode(sha256(%s), 'hex'), %s, 'text/html', %s) RETURNING sha256",
            (body, body, len(body)),
        ).fetchone()["sha256"]
        sid = pg_conn.execute(
            "INSERT INTO sources (url, tier, source_type, format, last_sha256)"
            " VALUES (%s, %s, %s, 'html', %s) RETURNING id",
            (f"https://example.test/{n}", tier, kind, sha),
        ).fetchone()["id"]
        pg_conn.execute(
            "INSERT INTO document_extractions (source_id, document_sha256, status, last_run_id)"
            " VALUES (%s, %s, 'succeeded', %s)",
            (sid, sha, run),
        )
        ids.append(sid)
    pg_conn.commit()
    # Needs neither the model key nor the signing key.
    env = {"DATABASE_URL": env["DATABASE_URL"]}

    code, out = run_cli(["requeue", "--source", str(ids[0]), "--dry-run"], env)
    assert code == 0 and json.loads(out)["documents"][0]["url"] == "https://example.test/0"
    assert pending_documents(pg_conn) == []

    # One bad id and nothing is requeued.
    for bad in (ids[2], 999999):
        code, out = run_cli(["requeue", "--source", str(ids[0]), "--source", str(bad)], env)
        assert code == 2 and out == ""
        assert f"source {bad}" in capsys.readouterr().err
    assert pending_documents(pg_conn) == []

    code, out = run_cli(["requeue", "--source", str(ids[0])], env)
    assert code == 0
    assert json.loads(out)["documents"][0]["was"] == "succeeded"
    assert [d.source_id for d in pending_documents(pg_conn)] == [ids[0]]
