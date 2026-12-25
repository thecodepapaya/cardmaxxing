"""Headers stage: the operators' list of SMS headers, looked at every night (decisions.md
D111; server-interfaces.md 4.4, headers). No model is involved.

One HEAD request a night. The list (a PDF of 76 MB) is downloaded only when its size is new
(the site puts the day's date in the name of the same list, and gives no ETag and no
ranges) or was last compared a week ago, read only when its bytes are new, and changes what
phones get only when one of the two parts made from it says something else. A list that
looks wrong is refused whole; `scraper headers --accept` is the owner's word that it is right.

The list names people (sole traders register under their own name). It exists in a
temporary directory while it is read, and nowhere afterwards; no message quotes it.

Nothing here fails the night: what went wrong is in the result, and the parts in force stay.
"""

from __future__ import annotations

import hashlib
import json
import re
import tempfile
import time
from collections.abc import Mapping, Sequence
from dataclasses import dataclass, replace
from datetime import date, timedelta
from pathlib import Path
from typing import Any

import httpx
import psycopg
from psycopg.rows import dict_row

from scraper.core.config import Settings
from scraper.core.db import end_read, transaction
from scraper.core.log import get_logger
from scraper.core.models import HeadersResult, Run
from scraper.headers import lists
from scraper.headers.lists import GenError, Listing
from scraper.headers.parts import (
    InForce,
    check_sender_parts,
    in_force,
    inputs_sha256,
    load_aliases,
)
from scraper.pack.canonical import PackError
from scraper.pack.parts import pack_key, read_header_keys

log = get_logger(__name__)

# The container's /tmp holds 256 MB, counted in its 1 GB of memory, and reading takes about
# four times the file (deploy/docker-compose.yml): a larger list could end the whole night.
MAX_LIST_BYTES = 120 * 1024 * 1024
DOWNLOAD_LIMIT_S = 600.0
# Below this much of the run's time, the list waits for the next night.
MIN_TIME_LEFT_S = 600.0
# How long a file of the same size is taken for the same one without downloading it.
SAME_SIZE_DAYS = 7
# Rows whose header is no sender id. One in 968,169 on 2026-12-25.
MAX_MALFORMED_SHARE = 0.01
# Headers of the header-class file that are still registered and are no longer in it.
MAX_RECLASSED_SHARE = 0.01
# One bank's headers that may go in one night; a single one always may.
MAX_BANK_LOSS_SHARE = 0.25
# As db/seeds/senders/seed.py: marks the rows that came from the list.
LABEL = "DLT header list"


class Refused(Exception):
    """The list was read, or named, and is not to be trusted. The text is for the owner."""


class Failed(Exception):
    """The list could not be fetched tonight."""


@dataclass(frozen=True)
class RemoteFile:
    name: str  # as the site names the download; empty when it gives none
    size: int
    sha256: str = ""


@dataclass(frozen=True)
class Known:
    """What the database says about issuers and their senders."""

    names: Mapping[str, str]  # issuer id -> short name
    senders: Sequence[Mapping[str, Any]]  # id, issuer_id, kind, status


@dataclass(frozen=True)
class Derived:
    issuers: Mapping[str, list[str]]  # issuer id -> every header the list gives it
    banks: list[tuple[str, str, list[str]]]  # what part bank_senders holds
    others: list[str]  # what part sender_headers holds


def refresh_headers(
    conn: psycopg.Connection,
    run: Run,
    *,
    http: httpx.Client,
    settings: Settings,
    pack_dir: Path,
    time_left_s: float | None = None,
    accept: bool = False,
) -> HeadersResult:
    if not settings.header_list_refresh:
        return HeadersResult(outcome="off")
    try:
        return _refresh(conn, run, http, settings, pack_dir, time_left_s, accept)
    except (Refused, GenError, PackError) as exc:
        outcome, reason = "refused", str(exc)
    except (Failed, httpx.HTTPError) as exc:
        outcome, reason = "failed", str(exc) or type(exc).__name__
    except Exception as exc:  # the catalog does not wait for this list
        outcome, reason = "failed", type(exc).__name__
    if not conn.closed:
        conn.rollback()
    log.warning(f"headers.{outcome}", extra={"run_id": run.id, "reason": reason[:500]})
    return HeadersResult(outcome=outcome, reason=reason[:500])


def _refresh(
    conn: psycopg.Connection,
    run: Run,
    http: httpx.Client,
    settings: Settings,
    pack_dir: Path,
    time_left_s: float | None,
    accept: bool,
) -> HeadersResult:
    if time_left_s is not None and time_left_s < MIN_TIME_LEFT_S:
        raise Failed("too little of the run's time is left")
    current = in_force(conn, pack_dir)
    known = _known(conn)
    end_read(conn)
    # A list is skipped only as the one last accepted: a refused one is looked at again.
    last = current.accepted
    if last is not None and (
        last["inputs_sha256"] != inputs_sha256() or _behind_registry(current.parts, known)
    ):
        last = None

    url = settings.header_list_url
    seen = _head(http, url)
    if not accept:
        _raise_any(_date_problem(_list_date(seen, run), current, run))
    if last and _same_file(seen, last, run):
        return HeadersResult(outcome="same_file", as_on=str(last["as_on"]), rows=last["row_count"])

    limit_s = DOWNLOAD_LIMIT_S if time_left_s is None else min(DOWNLOAD_LIMIT_S, time_left_s / 2)
    with tempfile.TemporaryDirectory(prefix="header-list-") as directory:
        path = Path(directory) / "list.pdf"
        file = _download(http, url, path, limit_s)
        as_on = _list_date(file, run)
        problems = _date_problem(as_on, current, run)
        if problems and accept:
            as_on = max(run.run_date, current.as_on)
        elif problems:
            raise Refused(problems[0])
        done = HeadersResult(outcome="same_bytes", as_on=str(as_on), downloaded_bytes=file.size)
        if last and file.sha256 == last["file_sha256"]:
            with transaction(conn):
                conn.execute(
                    "UPDATE header_list SET file_name = %s, as_on = %s, checked_on = %s",
                    (file.name, as_on, run.run_date),
                )
            return replace(done, rows=last["row_count"])
        listing = lists.collect(lists.iter_rows(path))

    aliases = load_aliases()
    new = derive(listing, aliases, known)
    problems += check_list(listing, new, aliases, current, settings.header_list_tolerance_pct)
    if not accept:
        _raise_any(problems)
    parts = {
        "bank_senders": _part(
            current.parts["bank_senders"], as_on, lambda day: lists.render_bank_part(new.banks, day)
        ),
        "sender_headers": _part(
            current.parts["sender_headers"],
            as_on,
            lambda day: lists.render_phone_asset(new.others, day),
        ),
    }
    check_sender_parts(parts)
    changed = {name for name in parts if parts[name] != current.parts[name]}
    added = _store(conn, run, file, as_on, listing.rows, parts, bool(changed), new, known)
    return replace(
        done,
        outcome="updated" if changed else "unchanged",
        reason=f"accepted by hand: {'; '.join(problems)}"[:500] if problems else None,
        rows=listing.rows,
        bank_headers=sum(len(headers) for _, _, headers in new.banks),
        other_headers=len(new.others),
        bank_senders_changed="bank_senders" in changed,
        sender_headers_changed="sender_headers" in changed,
        senders_added=added,
    )


# ---------------------------------------------------------------- the file


def _file_name(response: httpx.Response) -> str:
    m = re.search(
        r'filename="?([^";]{1,200})', response.headers.get("Content-Disposition", ""), re.I
    )
    return m.group(1).strip() if m else ""


def _answer(response: httpx.Response) -> RemoteFile:
    if response.status_code != 200:
        raise Failed(f"the list's site answered {response.status_code}")
    size = response.headers.get("Content-Length", "")
    if not re.fullmatch(r"[0-9]{1,12}", size) or int(size) == 0:
        raise Failed("the list's site did not say how large the list is")
    if int(size) > MAX_LIST_BYTES:
        raise Refused(f"the list has {size} bytes, limit {MAX_LIST_BYTES}")
    return RemoteFile(_file_name(response), int(size))


def _head(http: httpx.Client, url: str) -> RemoteFile:
    return _answer(http.head(url, headers={"Accept-Encoding": "identity"}))


def _download(http: httpx.Client, url: str, path: Path, limit_s: float) -> RemoteFile:
    end = time.monotonic() + limit_s
    digest, size = hashlib.sha256(), 0
    first = last = b""
    with (
        http.stream("GET", url, headers={"Accept-Encoding": "identity"}) as response,
        path.open("wb") as out,
    ):
        file = _answer(response)
        for chunk in response.iter_bytes(1024 * 1024):
            size += len(chunk)
            if size > file.size:
                raise Failed("the download is longer than the site said")
            if time.monotonic() > end:
                raise Failed(f"the download took more than {limit_s:.0f} seconds")
            digest.update(chunk)
            out.write(chunk)
            first = first or chunk[:5]
            last = (last + chunk)[-1024:]
    if size != file.size:
        raise Failed("the download was cut short")
    if not first.startswith(b"%PDF"):
        raise Refused("the download is no PDF")
    if b"%%EOF" not in last:
        raise Refused("the PDF is cut short")
    return replace(file, sha256=digest.hexdigest())


def _list_date(file: RemoteFile, run: Run) -> date:
    """The date in the file's name; tonight's when it carries none."""
    named = lists.date_in_name(file.name)
    return date.fromisoformat(named) if named else run.run_date


def _date_problem(as_on: date, current: InForce, run: Run) -> list[str]:
    if as_on < current.as_on:
        return [f"the list is of {as_on}, older than the one in use ({current.as_on})"]
    if as_on > run.run_date + timedelta(days=1):
        return [f"the list is dated {as_on}, which is still to come"]
    return []


def _raise_any(problems: Sequence[str]) -> None:
    if problems:
        raise Refused("; ".join(problems))


def _same_file(seen: RemoteFile, last: Mapping[str, Any], run: Run) -> bool:
    """Another size is another list. The same size is the same list when the name, date
    included, is the same too, else for a week: then its bytes are compared."""
    if seen.size != last["file_size"]:
        return False
    if lists.date_in_name(seen.name) and seen.name == last["file_name"]:
        return True
    return run.run_date - last["checked_on"] < timedelta(days=SAME_SIZE_DAYS)


# ---------------------------------------------------------------- deriving and checking


def _known(conn: psycopg.Connection) -> Known:
    with conn.cursor(row_factory=dict_row) as cur:
        issuers = cur.execute("SELECT id, short_name FROM issuers").fetchall()
        senders = cur.execute("SELECT id, issuer_id, kind, status FROM senders").fetchall()
    return Known({r["id"]: r["short_name"] for r in issuers}, senders)


def _behind_registry(parts: Mapping[str, bytes], known: Known) -> bool:
    """Whether an issuer's name or a sender the owner decided on since says otherwise than the
    parts in force: the list is then read again although it is the same."""
    issuers = json.loads(parts["bank_senders"])["issuers"]
    bank_of = {h: i["id"] for i in issuers for h in i["headers"]}
    others = set(read_header_keys(parts["sender_headers"]))
    return any(known.names.get(i["id"]) != i["name"] for i in issuers) or any(
        (
            s["id"] in bank_of
            and (
                (s["status"], s["issuer_id"]) != ("active", bank_of[s["id"]])
                or s["kind"] == "promotional"
            )
        )
        or (s["status"] == "active" and pack_key(s["id"]) in others)
        for s in known.senders
        if s["status"] != "unverified"
    )


def derive(listing: Listing, aliases: Mapping[str, Any], known: Known) -> Derived:
    """What the list gives, by the rules gen.py uses for the committed files. Where gen.py
    reads the seeds, this reads the sender registry, and what the owner decided there holds:
    a header retired, or given to another issuer, is not shipped as this one's. A header
    registered for promotional messages alone is in neither part: the phone has no rule for one."""
    keys = {k: v for k, v in listing.keys.items() if k not in listing.promotional_only}
    entities = lists.issuer_headers(keys, dict(aliases), strict=False)
    listed = {s["id"]: s for s in known.senders if s["status"] != "unverified"}

    def is_its(key: str, issuer: str) -> bool:
        s = listed.get(key)
        return s is None or (s["status"] == "active" and s["issuer_id"] == issuer)

    kept = {
        issuer: {"headers": [k for k in entry["headers"] if is_its(k, issuer)]}
        for issuer, entry in entities.items()
    }
    banks = lists.bank_senders(kept, dict(known.names), listed.values())
    never = lists.held_by_issuers(keys, entities)
    never |= {k for k, s in listed.items() if s["status"] == "active"}
    others = lists.other_keys(keys, lists.load_rules(), never)
    return Derived({i: e["headers"] for i, e in entities.items()}, banks, others)


def check_list(
    listing: Listing,
    new: Derived,
    aliases: Mapping[str, Any],
    current: InForce,
    tolerance_pct: int,
) -> list[str]:
    """Why the list may not replace the one in use: a cut or changed PDF must never shrink what
    phones know. The owner may overrule these; one that is no list at all raises. The checks against the parts in force are left out when
    those were made with other rules or aliases, whose change is a reviewed commit."""

    problems: list[str] = []

    def near(what: str, count: int, before: int) -> None:
        if abs(count - before) * 100 > before * tolerance_pct:
            problems.append(f"{what}: {count}, before {before}; more than {tolerance_pct}% apart")

    if current.accepted is not None:
        near("rows", listing.rows, current.accepted["row_count"])
    if listing.malformed > listing.rows * MAX_MALFORMED_SHARE:
        raise Refused(f"{listing.malformed} of {listing.rows} rows have no valid header")

    before = {
        i["id"]: set(i["headers"]) for i in json.loads(current.parts["bank_senders"])["issuers"]
    }
    empty = sorted(i for i in before if i in aliases["issuers"] and not new.issuers.get(i))
    if empty:
        problems.append(f"no header any more for {', '.join(empty[:10])}: renamed in the list?")
    if current.from_database and current.accepted["inputs_sha256"] != inputs_sha256():
        return problems

    cut = {
        i: len(headers.difference(new.issuers.get(i, ())))
        for i, headers in before.items()
        if i in aliases["issuers"] and i not in empty
    }
    problems += [
        f"{i} would lose {lost} of its {len(before[i])} headers"
        for i, lost in sorted(cut.items())
        if lost > 1 and lost > len(before[i]) * MAX_BANK_LOSS_SHARE
    ]
    held = set().union(*new.issuers.values())
    known = set().union(*before.values())
    near("banks' headers still there", len(known & held), len(known))
    near("banks' headers", sum(len(headers) for _, _, headers in new.banks), len(known))
    others = set(read_header_keys(current.parts["sender_headers"]))
    near("headers of other businesses", len(new.others), len(others))
    gone = others.difference(lists.pack(k) for k in new.others)
    reclassed = sum(
        1 for k in listing.keys if len(k) <= lists.PHONE_KEY_MAX and pack_key(k) in gone
    )
    if reclassed > len(others) * MAX_RECLASSED_SHARE:
        problems.append(f"{reclassed} of {len(others)} headers would change class in one night")
    return problems


def _part(current: bytes, as_on: date, render: Any) -> bytes:
    """The part for tonight's list; the current bytes when only the date would differ."""
    old_day = (
        json.loads(current)["as_on"]
        if current.startswith(b"{")
        else lists.read_phone_asset(current)[0]
    )
    return current if render(old_day) == current else render(as_on.isoformat())


# ---------------------------------------------------------------- storing


def _store(
    conn: psycopg.Connection,
    run: Run,
    file: RemoteFile,
    as_on: date,
    rows: int,
    parts: Mapping[str, bytes],
    changed: bool,
    new: Derived,
    known: Known,
) -> int:
    """The accepted list's row, and the banks' headers the registry lacks. Returns how many
    those were. Insert only, as seed 0313: a sender that exists stays as it is."""
    have = {s["id"] for s in known.senders}
    fresh = [
        (key, issuer, f"{known.names[issuer]} ({LABEL})")
        for issuer, headers in new.issuers.items()
        for key in headers
        if key not in have
    ]
    added = 0
    with transaction(conn), conn.cursor() as cur:
        cur.execute(
            "INSERT INTO header_list (file_name, file_size, file_sha256, as_on, row_count,"
            " inputs_sha256, bank_senders, sender_headers, checked_on)"
            " VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s)"
            " ON CONFLICT (id) DO UPDATE SET file_name = excluded.file_name,"
            " file_size = excluded.file_size, file_sha256 = excluded.file_sha256,"
            " as_on = excluded.as_on, row_count = excluded.row_count,"
            " inputs_sha256 = excluded.inputs_sha256, bank_senders = excluded.bank_senders,"
            " sender_headers = excluded.sender_headers, checked_on = excluded.checked_on,"
            " accepted_at = now(),"
            " changed_at = CASE WHEN %s THEN now() ELSE header_list.changed_at END",
            (
                file.name, file.size, file.sha256, as_on, rows, inputs_sha256(),
                parts["bank_senders"], parts["sender_headers"], run.run_date, changed,
            ),
        )  # fmt: skip
        for row in fresh:
            cur.execute(
                "INSERT INTO senders (id, issuer_id, display_name, kind, status)"
                " VALUES (%s, %s, %s, 'transactional', 'active') ON CONFLICT (id) DO NOTHING",
                row,
            )
            added += cur.rowcount
    return added
