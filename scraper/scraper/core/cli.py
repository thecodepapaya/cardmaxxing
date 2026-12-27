"""Command line: ``scraper <command>`` or ``python -m scraper <command>``.

Commands (server-interfaces.md 4.3):

  run (alias nightly)  start_run -> fetch -> discover -> extract -> reconcile
                       -> publish -> lounges -> headers -> snapshot -> pack
                       -> finish_run, in one run record
  fetch | discover | extract | reconcile | publish | lounges | headers | snapshot
                       one stage against tonight's run record
  fetch --retry-failed [--issuer ID ...] [--dry-run]
                       ask once, now, for every page whose last fetch failed,
                       through ScrapingBee when the direct request fails again
  run | fetch --paid   with the paid fetch steps whatever SCRAPINGBEE_WEEKDAY says
                       (--retry-failed always has them)
  headers --accept     take a header list that was refused for differing too much
                       from the last one (the reason is on the Runs page)
  pack                 assemble, sign and store the data pack when it changed,
                       with no run record (after a deploy, or to publish an
                       owner's decision at once)
  rollback --to N --reason TEXT
                       re-issue snapshot N as a new, higher version, then pack
  requeue --source ID [--source ID ...] [--dry-run]
                       have the next extract ask the model again about these
                       sources' current documents (one or more calls each)
  keygen --key-id LABEL
                       print a fresh Ed25519 key pair as JSON
  pack-bundle [--check] | pack-refresh --api URL --keys SPEC
                       the data pack the app ships (scraper.pack.cli); need no
                       database and no setting
  fx-rates [--history] bring data/pack/fx_rates.json up to date from the ECB
                       (scraper.fx.cli); needs no database and no setting

Stage packages are imported lazily inside each command, so a broken or
missing stage only breaks the commands that need it.

Exit codes: 0 success, 1 a stage or command failed, 2 bad configuration or usage,
3 partial: every stage ran, but discover or extract left work for the next run, or
the database has reached its size limit (DATABASE_MAX_MB) and fetch stored nothing more.

RUN_TIME_LIMIT_S bounds the whole run: fetch, discover and extract stop starting work
early enough that reconcile, publish, lounges, headers, snapshot and pack run inside it.

The nightly model budget (LLM_MAX_COST_USD) covers discover and extract
together: extract is told what discover spent tonight.
"""

from __future__ import annotations

import argparse
import importlib
import json
import sys
import time
from collections.abc import Callable, Mapping, Sequence
from dataclasses import asdict, dataclass, field, is_dataclass
from datetime import UTC, datetime
from typing import Any

import httpx
import psycopg

from scraper.core.config import ConfigError, Settings, load_settings
from scraper.core.db import REQUIRED_MIGRATIONS, SchemaNotReady, connect, end_read, require_schema
from scraper.core.deadline import stage_deadline
from scraper.core.keys import generate_key_pair, load_signing_key
from scraper.core.llm import stated_spend
from scraper.core.log import configure_logging, get_logger
from scraper.core.models import Run, summarise_result
from scraper.core.runs import finish_run, lock_pipeline, night_of, start_run

log = get_logger(__name__)

PIPELINE: tuple[str, ...] = (
    "fetch",
    "discover",
    "extract",
    "reconcile",
    "publish",
    "lounges",
    "headers",
    "snapshot",
    "pack",
)
NEEDS_LLM = frozenset({"discover", "extract"})
NEEDS_SIGNING_KEY = frozenset({"pack"})
HTTP_TIMEOUT_S = 60.0
EXIT_PARTIAL = 3
# StageContext.extras key: what discover's model calls cost tonight, in US dollars.
DISCOVER_COST = "discover_cost_usd"
# StageContext.extras key: fetch asks only for the sources whose last fetch failed.
RETRY_FAILED = "retry_failed"
# StageContext.extras key: fetch may use the paid steps whatever the weekday.
PAID = "paid"
# StageContext.extras key: with RETRY_FAILED, only the pages of these issuers.
ISSUERS = "issuers"
# StageContext.extras key: the owner vouches for a header list the stage refused.
ACCEPT_LIST = "accept_list"


@dataclass
class StageContext:
    """What a stage runner gets."""

    conn: psycopg.Connection
    run: Run
    settings: Settings
    now: datetime
    extras: dict[str, Any] = field(default_factory=dict)
    stats: dict[str, Any] = field(default_factory=dict)  # the run's; a stage may add a key
    names: Sequence[str] = ()  # the stages of this command, in order
    started: float = field(default_factory=time.monotonic)

    def deadline(self, stage: str) -> float | None:
        """The time.monotonic() value after which `stage` starts nothing new."""
        return stage_deadline(
            stage,
            self.names or (stage,),
            started=self.started,
            limit_s=self.settings.run_time_limit_s,
        )


StageRunner = Callable[[StageContext], Any]


def _stage_module(name: str) -> Any:
    return importlib.import_module(f"scraper.{name}")


def _run_fetch(ctx: StageContext) -> Any:
    mod = _stage_module("fetch")
    with (
        httpx.Client(
            headers={"User-Agent": ctx.settings.user_agent},
            timeout=HTTP_TIMEOUT_S,
        ) as http,
        httpx.Client() as scrapingbee,  # its own, so no bank's cookie can reach it
    ):
        return mod.fetch_sources(
            ctx.conn,
            ctx.run,
            http=http,
            now=ctx.now,
            settings=ctx.settings,
            deadline=ctx.deadline("fetch"),
            scrapingbee=scrapingbee,
            retry_failed=bool(ctx.extras.get(RETRY_FAILED)),
            paid=bool(ctx.extras.get(PAID)),
            issuers=ctx.extras.get(ISSUERS),
        )


def _run_discover(ctx: StageContext) -> Any:
    from scraper.core.llm import OpenRouterClient

    mod = _stage_module("discover")
    with OpenRouterClient(ctx.settings) as llm:
        result = mod.discover_products(
            ctx.conn,
            ctx.run,
            llm=llm,
            settings=ctx.settings,
            now=ctx.now,
            deadline=ctx.deadline("discover"),
        )
    ctx.extras[DISCOVER_COST] = _cost_of(result)
    return result


def _run_extract(ctx: StageContext) -> Any:
    from scraper.core.llm import OpenRouterClient

    mod = _stage_module("extract")
    spent = discover_cost_tonight(ctx)
    # Every document still to be extracted, whichever run fetched it. This also
    # recomputes sources.priority in its own transaction, so the connection is idle.
    end_read(ctx.conn)
    pending = mod.pending_documents(ctx.conn)
    with OpenRouterClient(ctx.settings) as llm:
        return mod.extract_documents(
            ctx.conn,
            ctx.run,
            pending,
            llm=llm,
            settings=ctx.settings,
            cost_before_usd=spent,
            deadline=ctx.deadline("extract"),
        )


def _cost_of(result: Any) -> float:
    usage = getattr(result, "model_usage", None)
    return stated_spend(asdict(usage)) if is_dataclass(usage) else 0.0


def discover_cost_tonight(ctx: StageContext) -> float:
    """What discover spent on the model tonight, so LLM_MAX_COST_USD is one cap
    over both stages. Within `scraper run` it comes from the discover stage that
    just ran; for a lone `scraper extract` it is read from tonight's run record.
    """
    if DISCOVER_COST in ctx.extras:
        return float(ctx.extras[DISCOVER_COST])
    row = ctx.conn.execute(
        "SELECT stats #> '{discover,model_usage}' AS usage FROM pipeline_runs WHERE id = %s",
        (ctx.run.id,),
    ).fetchone()
    end_read(ctx.conn)
    return stated_spend(row["usage"]) if row else 0.0


def _run_reconcile(ctx: StageContext) -> Any:
    return _stage_module("reconcile").reconcile(ctx.conn, ctx.run)


def _run_publish(ctx: StageContext) -> Any:
    return _stage_module("publish").publish(ctx.conn, ctx.run, now=ctx.now)


def _run_lounges(ctx: StageContext) -> Any:
    return _stage_module("lounges").merge_lounges(ctx.conn, ctx.run)


def _run_headers(ctx: StageContext) -> Any:
    limit = ctx.settings.run_time_limit_s
    with httpx.Client(
        headers={"User-Agent": ctx.settings.user_agent}, timeout=HTTP_TIMEOUT_S
    ) as http:
        return _stage_module("headers.stage").refresh_headers(
            ctx.conn,
            ctx.run,
            http=http,
            settings=ctx.settings,
            pack_dir=ctx.settings.pack_dir,
            time_left_s=ctx.started + limit - time.monotonic() if limit > 0 else None,
            accept=bool(ctx.extras.get(ACCEPT_LIST)),
        )


def _run_snapshot(ctx: StageContext) -> Any:
    return _stage_module("publish").build_snapshot(ctx.conn, ctx.run, now=ctx.now)


def _run_pack(ctx: StageContext) -> Any:
    """The nightly run asks once for the day's exchange rates; a pack made after a
    deploy or a rollback keeps the ones there are."""
    known = _stage_module("pack.assemble").known_rates(ctx.conn, ctx.settings.pack_dir)
    with httpx.Client(timeout=HTTP_TIMEOUT_S) as http:
        rates, report = _stage_module("fx").nightly(http, ctx.settings.fx_rates_url, known)
    ctx.stats["fx_rates"] = report
    return assemble_pack(ctx.conn, ctx.run, ctx.settings, ctx.now, fx_fetched=rates)


def assemble_pack(
    conn: psycopg.Connection,
    run: Run | None,
    settings: Settings,
    now: datetime,
    *,
    fx_fetched: Any = None,
) -> Any:
    key, key_id = load_signing_key(settings)
    return _stage_module("pack.assemble").assemble_pack(
        conn,
        run,
        pack_dir=settings.pack_dir,
        signing_key=key,
        key_id=key_id,
        now=now,
        fx_fetched=fx_fetched,
    )


DEFAULT_STAGES: dict[str, StageRunner] = {
    "fetch": _run_fetch,
    "discover": _run_discover,
    "extract": _run_extract,
    "reconcile": _run_reconcile,
    "publish": _run_publish,
    "lounges": _run_lounges,
    "headers": _run_headers,
    "snapshot": _run_snapshot,
    "pack": _run_pack,
}


class StageFailed(RuntimeError):
    def __init__(self, stage: str, cause: BaseException):
        super().__init__(f"{stage}: {type(cause).__name__}: {cause}")
        self.stage = stage
        self.cause = cause


def run_stages(
    conn: psycopg.Connection,
    settings: Settings,
    names: Sequence[str],
    *,
    now: datetime,
    stages: Mapping[str, StageRunner] = DEFAULT_STAGES,
    extras: Mapping[str, Any] | None = None,
) -> tuple[Run, dict[str, Any], str | None]:
    """Run `names` in order inside tonight's run record.

    Opens (or reopens) the pipeline_runs row for night_of(now), runs each stage,
    then closes the row: failed at the first stage that raises (later stages do
    not run), partial when a stage's result has a ``partial_reason`` (later
    stages do run), else succeeded. Stats hold one summary per stage that ran.
    Returns the run, the stats and the partial reason, None when complete.
    Raises StageFailed after recording the failure.
    """
    run = start_run(conn, night_of(now))
    ctx = StageContext(conn=conn, run=run, settings=settings, now=now, names=tuple(names))
    ctx.extras.update(extras or {})
    stats = ctx.stats
    partial: list[str] = []
    log.info(
        "run.start",
        extra={
            "run_id": run.id,
            "night": run.run_date.isoformat(),
            "stages": list(names),
            "time_limit_s": settings.run_time_limit_s,
        },
    )
    for name in names:
        runner = stages[name]
        started = datetime.now(UTC)
        try:
            result = runner(ctx)
        except Exception as exc:
            if not conn.closed:
                conn.rollback()
            stats[name] = {"error": type(exc).__name__}
            error = str(StageFailed(name, exc))[:2000]
            log.error("stage.failed", extra={"run_id": run.id, "stage": name, "error": error})
            finish_run(conn, run, status="failed", stats=stats, error=error)
            raise StageFailed(name, exc) from exc
        summary = summarise_result(result)
        stats[name] = summary if summary is not None else {"skipped": True}
        if reason := getattr(result, "partial_reason", None):
            partial.append(f"{name}: {reason}")
            log.warning("stage.partial", extra={"run_id": run.id, "stage": name, "reason": reason})
        log.info(
            "stage.done",
            extra={
                "run_id": run.id,
                "stage": name,
                "result": stats[name],
                "seconds": round((datetime.now(UTC) - started).total_seconds(), 3),
            },
        )
    status = "partial" if partial else "succeeded"
    error = "; ".join(partial)[:2000] or None
    finish_run(conn, run, status=status, stats=stats, error=error)
    log.info("run.done", extra={"run_id": run.id, "status": status, "stats": stats})
    return run, stats, error


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="scraper", description="Nightly CardMaxxing catalog pipeline."
    )
    sub = parser.add_subparsers(dest="command", required=True)
    paid = argparse.ArgumentParser(add_help=False)
    paid.add_argument(
        "--paid", action="store_true",
        help="use the paid fetch steps (ScrapingBee) whatever SCRAPINGBEE_WEEKDAY says",
    )  # fmt: skip
    sub.add_parser(
        "run", aliases=["nightly"], help="run every stage in order for tonight", parents=[paid]
    )
    for name in PIPELINE:
        what = f"run only the {name} stage against tonight's run"
        if name == "pack":
            what = "assemble, sign and store the data pack when it changed"
        stage = sub.add_parser(name, help=what, parents=[paid] if name == "fetch" else [])
        if name == "fetch":
            stage.add_argument(
                "--retry-failed", action="store_true",
                help="ask once, now, for every page whose last fetch failed, blocked ones too",
            )  # fmt: skip
            stage.add_argument(
                "--dry-run", action="store_true", help="with --retry-failed: only list the pages"
            )
            stage.add_argument(
                "--issuer", dest="issuers", action="append", metavar="ID",
                help="with --retry-failed: only this bank's pages; repeat for more",
            )  # fmt: skip
        if name == "headers":
            stage.add_argument(
                "--accept", action="store_true",
                help="take the list although it differs too much from the last one",
            )  # fmt: skip
    rb = sub.add_parser("rollback", help="re-issue an older snapshot as a new version")
    rb.add_argument("--to", dest="to_version", type=int, required=True, metavar="N")
    rb.add_argument("--reason", required=True, metavar="TEXT")
    rq = sub.add_parser("requeue", help="extract the current documents of chosen sources again")
    rq.add_argument(
        "--source", dest="sources", type=int, action="append", required=True, metavar="ID",
        help="sources.id; repeat for more",
    )  # fmt: skip
    rq.add_argument("--dry-run", action="store_true", help="only show which documents these are")
    kg = sub.add_parser("keygen", help="print a fresh Ed25519 signing key pair as JSON")
    kg.add_argument("--key-id", required=True, metavar="LABEL")
    pb = sub.add_parser(
        "pack-bundle", help="write data/pack/manifest.json from the files beside it"
    )
    pb.add_argument("--check", action="store_true", help="fail if it is stale or a part is bad")
    pr = sub.add_parser(
        "pack-refresh",
        help="take the parts the server makes (catalog, templates, senders...) from the live pack",
    )
    pr.add_argument("--api", required=True, metavar="URL", help="the API's base URL")
    pr.add_argument("--keys", required=True, metavar="SPEC", help="keyId=base64, as ccCatalogKeys")
    fx = sub.add_parser("fx-rates", help="bring data/pack/fx_rates.json up to date from the ECB")
    fx.add_argument("--history", action="store_true", help="read the file since 1999, not 90 days")
    for p in (pb, pr, fx):
        p.add_argument("--dir", metavar="DIR", help="default: PACK_DIR, else data/pack")
    return parser


def main(
    argv: Sequence[str] | None = None,
    *,
    env: Mapping[str, str] | None = None,
    stages: Mapping[str, StageRunner] | None = None,
    now: Callable[[], datetime] | None = None,
    out: Any = None,
) -> int:
    """Entry point. Keyword arguments exist for tests; production passes none."""
    import os

    args = build_parser().parse_args(argv)
    env = os.environ if env is None else env
    out = out or sys.stdout
    clock = now or (lambda: datetime.now(UTC))

    if args.command == "keygen":
        try:
            pair = generate_key_pair(args.key_id)
        except ConfigError as exc:
            print(f"scraper: {exc}", file=sys.stderr)
            return 2
        print(json.dumps(pair.as_dict(), indent=2), file=out)
        return 0

    if args.command in ("pack-bundle", "pack-refresh"):
        return importlib.import_module("scraper.pack.cli").run_command(args, env, out)
    if args.command == "fx-rates":
        return importlib.import_module("scraper.fx.cli").run_command(args, env, out)

    command = "run" if args.command == "nightly" else args.command
    names = PIPELINE if command == "run" else (command,) if command in PIPELINE else ()
    try:
        settings = load_settings(env, require_llm=command == "run" or bool(NEEDS_LLM & set(names)))
        configure_logging(settings.log_level)
        if command == "rollback" or NEEDS_SIGNING_KEY & set(names):
            load_signing_key(settings)  # fail fast, before any stage runs
    except ConfigError as exc:
        print(f"scraper: configuration error: {exc}", file=sys.stderr)
        return 2

    if getattr(args, "paid", False) and not settings.scrapingbee_api_key:
        print("scraper: --paid needs SCRAPINGBEE_API_KEY", file=sys.stderr)
        return 2

    try:
        conn = connect(settings)
    except psycopg.OperationalError as exc:
        log.error("db.connect_failed", extra={"error": type(exc).__name__})
        return 1
    try:
        try:
            require_schema(conn, *REQUIRED_MIGRATIONS)
        except SchemaNotReady as exc:
            log.error("db.schema_not_ready", extra={"error": str(exc)})
            return 1

        if command == "rollback":
            return _rollback(conn, settings, args.to_version, args.reason, clock(), out)

        if command == "pack":
            return _pack(conn, settings, clock(), out)

        if command == "requeue":
            return _requeue(conn, args.sources, args.dry_run, out)

        retry_failed = getattr(args, "retry_failed", False)
        issuers = getattr(args, "issuers", None)
        if issuers:
            if not retry_failed:
                print("scraper: --issuer needs --retry-failed", file=sys.stderr)
                return 2
            known = conn.execute("SELECT id FROM issuers WHERE id = ANY(%s)", (issuers,)).fetchall()
            conn.commit()
            unknown = sorted(set(issuers) - {row["id"] for row in known})
            if unknown:
                print(f"scraper: no such issuer: {', '.join(unknown)}", file=sys.stderr)
                return 2
        if command == "fetch" and args.dry_run:
            if not retry_failed:
                print("scraper: --dry-run needs --retry-failed", file=sys.stderr)
                return 2
            pages = _stage_module("fetch").failed_sources(conn, issuers)
            print(json.dumps(pages, indent=2), file=out)
            return 0

        if not lock_pipeline(conn):
            log.error("run.locked")
            print("scraper: another scraper run is going; nothing was done", file=sys.stderr)
            return 1
        try:
            run, stats, partial = run_stages(
                conn,
                settings,
                names,
                now=clock(),
                stages=stages or DEFAULT_STAGES,
                extras={
                    RETRY_FAILED: retry_failed,
                    PAID: getattr(args, "paid", False),
                    ISSUERS: issuers,
                    ACCEPT_LIST: getattr(args, "accept", False),
                },
            )
        except StageFailed:
            return 1
        print(
            json.dumps(
                {
                    "run_id": run.id,
                    "night": run.run_date.isoformat(),
                    "status": "partial" if partial else "succeeded",
                    "stats": stats,
                },
                default=str,
            ),
            file=out,
        )
        if partial:
            print(f"scraper: run PARTIAL: {partial}", file=sys.stderr)
            return EXIT_PARTIAL
        return 0
    finally:
        conn.close()


def _pack(conn: psycopg.Connection, settings: Settings, now: datetime, out: Any) -> int:
    """`scraper pack`: the stage without a run record, so it neither counts as a
    night's run nor touches the status of one."""
    try:
        result = assemble_pack(conn, None, settings, now)
    except Exception as exc:
        log.error("pack.failed", extra={"error": f"{type(exc).__name__}: {exc}"[:2000]})
        return 1
    print(json.dumps({"new_version": result.version if result else None}), file=out)
    return 0


def _requeue(conn: psycopg.Connection, sources: Sequence[int], dry_run: bool, out: Any) -> int:
    mod = _stage_module("extract")
    try:
        documents = mod.requeue(conn, sources, dry_run=dry_run)
    except mod.RequeueError as exc:
        print(f"scraper: nothing requeued: {exc}", file=sys.stderr)
        return 2
    if not dry_run:
        log.info("requeue.done", extra={"source_ids": [d["source_id"] for d in documents]})
    print(json.dumps({"dry_run": dry_run, "documents": documents}, indent=2), file=out)
    return 0


def _rollback(
    conn: psycopg.Connection,
    settings: Settings,
    to_version: int,
    reason: str,
    now: datetime,
    out: Any,
) -> int:
    if not reason.strip():
        print("scraper: --reason must not be empty", file=sys.stderr)
        return 2
    try:
        new_version = _stage_module("publish").rollback_snapshot(
            conn, to_version=to_version, reason=reason, now=now
        )
    except Exception as exc:
        conn.rollback()
        log.error(
            "rollback.failed",
            extra={"to_version": to_version, "error": f"{type(exc).__name__}: {exc}"},
        )
        return 1
    log.info("rollback.done", extra={"to_version": to_version, "new_version": new_version})
    try:
        pack = assemble_pack(conn, None, settings, now)
    except Exception as exc:
        log.error("pack.failed", extra={"error": f"{type(exc).__name__}: {exc}"[:2000]})
        print(
            f"scraper: snapshot {new_version} is stored, but no pack carries it yet:"
            " fix the error above and run `scraper pack`",
            file=sys.stderr,
        )
        return 1
    print(
        json.dumps(
            {
                "rolled_back_to": to_version,
                "new_version": new_version,
                "pack_version": pack.version if pack else None,
            }
        ),
        file=out,
    )
    return 0


if __name__ == "__main__":  # pragma: no cover
    raise SystemExit(main())
