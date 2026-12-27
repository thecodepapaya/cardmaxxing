"""The nightly look at the operators' list of SMS headers (server-interfaces.md 4.4,
headers): when it downloads, what it refuses, what it stores. Every bank, shop and header
is invented; the list is a small PDF laid out like the real one."""

from __future__ import annotations

import base64
import hashlib
import json
import shutil
import tempfile
import zlib
from dataclasses import replace
from datetime import UTC, date, datetime, timedelta

import httpx
import pytest
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

from scraper.core.models import Run
from scraper.headers import lists, parts, stage
from scraper.headers.stage import refresh_headers
from scraper.pack import check_part
from scraper.pack.assemble import assemble_pack
from tests.conftest import SPECS_DIR

X = ("28.35", "73.23", "207.88", "387.40")
TITLES = ("S.No", "Header", "Entity Name", "Purpose")
T = "Transactional"
ALIASES = {
    "format": 1,
    "issuers": {"northwind": ["NORTHWIND BANK LTD"], "tidewater": ["TIDEWATER BANK"]},
    "not_the_issuers": {"NWMICR": "a subsidiary's"},
}
BANKS = [(f"NWBK{c}{d}", "Northwind Bank Ltd", T) for c in "ABCD" for d in "ABCDE"]
BANKS += [("NWMICR", "Northwind Bank Ltd", T), ("TDWTRB", "Tidewater  Bank", T)]
SHOPS = [(f"SHOP{c}{d}", "Acme Stores", T) for c in "ABCDEFGHIJ" for d in "ABCDEFGHIJ"]
UNCLEAR = [(f"UNCL{c}{d}", "Acme Enterprises", T) for c in "ABCDEFGHIJ" for d in "ABCDEFGHIJ"]
ROWS = [*BANKS, *SHOPS, *UNCLEAR, ("567678", "Acme Stores", "Promotional")]


def pdf(rows, titles=TITLES, first=1, end=b"%%EOF\n") -> bytes:
    lines = [titles] + [(str(n), *row) for n, row in enumerate(rows, start=first)]
    out = bytearray(b"%PDF-1.3\n")
    for at in range(0, len(lines), 40):
        ops = "\n".join(
            f"BT {x} {700 - 12 * y}.00 Td ({text}) Tj ET"
            for y, cells in enumerate(lines[at : at + 40])
            for x, text in zip(X, cells, strict=True)
        )
        page = zlib.compress(ops.encode("latin-1"))
        out += (
            b"<</Filter /FlateDecode /Length %d>>\nstream\n" % len(page) + page + b"\nendstream\n"
        )
    return bytes(out) + end


class Site:
    """The operator's site: one file, and the requests it got."""

    def __init__(self, content: bytes, day: str = "26-12-2026"):
        self.content, self.name = content, f"DLT_HEADERS_{day}.pdf"
        self.requests: list[str] = []
        self.head_status = 200
        self.headers: dict[str, str] = {}

    def __call__(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request.method)
        headers = {
            "Content-Length": str(len(self.content)),
            "Content-Disposition": f"attachment; filename={self.name}",
            **self.headers,
        }
        if request.method == "HEAD":
            return httpx.Response(self.head_status, headers=headers)
        # An iterator, so that httpx takes the headers as they are.
        return httpx.Response(200, headers=headers, content=iter([self.content]))


@pytest.fixture(autouse=True)
def tmp_is_left_empty(tmp_path, monkeypatch):
    """Whatever happens to a list, no file of it stays."""
    directory = tmp_path / "tmp"
    directory.mkdir()
    monkeypatch.setattr(tempfile, "tempdir", str(directory))
    yield
    assert list(directory.iterdir()) == []


@pytest.fixture
def aliases(tmp_path, monkeypatch):
    path = tmp_path / "aliases.json"
    monkeypatch.setattr(parts, "_ALIASES", (path,))

    def write(doc):
        path.write_text(json.dumps(doc))
        parts.inputs_sha256.cache_clear()

    write(ALIASES)
    yield write
    parts.inputs_sha256.cache_clear()


@pytest.fixture
def world(pg_conn, settings, tmp_path, aliases):
    """The database with the two banks, and a committed bundle made from ROWS on 25 December."""
    pg_conn.execute(
        "INSERT INTO issuers (id, name, short_name) VALUES"
        " ('northwind', 'Northwind Bank Limited', 'Northwind'),"
        " ('tidewater', 'Tidewater Bank Limited', 'Tidewater')"
    )
    pg_conn.commit()
    bundle = tmp_path / "pack"
    bundle.mkdir()
    listing = lists.collect(ROWS)
    known = stage._known(pg_conn)
    pg_conn.rollback()
    made = stage.derive(listing, ALIASES, known)
    (bundle / "bank_senders.json").write_bytes(lists.render_bank_part(made.banks, "2026-12-25"))
    (bundle / "sender_headers.bin").write_bytes(lists.render_phone_asset(made.others, "2026-12-25"))

    class World:
        conn = pg_conn
        pack_dir = bundle
        run_no = 0

        def night(self, site, day=26, time_left_s=None, accept=False, **changes):
            on = replace(settings, **{"header_list_refresh": True, **changes})
            self.run_no += 1
            with httpx.Client(transport=httpx.MockTransport(site)) as http:
                night = date(2026, 12, 1) + timedelta(days=day - 1)
                return refresh_headers(
                    pg_conn, Run(self.run_no, night), http=http, settings=on,
                    pack_dir=bundle, time_left_s=time_left_s, accept=accept,
                )  # fmt: skip

        def row(self):
            row = pg_conn.execute("SELECT * FROM header_list").fetchone()
            pg_conn.rollback()
            return row

        def parts(self):
            out = parts.parts_in_force(pg_conn, bundle)
            pg_conn.rollback()
            return out

        def senders(self):
            rows = pg_conn.execute("SELECT * FROM senders ORDER BY id").fetchall()
            pg_conn.rollback()
            return {r["id"]: r for r in rows}

    return World()


def test_off_asks_for_nothing(world):
    site = Site(pdf(ROWS))
    assert world.night(site, header_list_refresh=False).outcome == "off"
    assert site.requests == [] and world.row() is None


def test_the_same_list_under_a_new_date_makes_no_new_part(world):
    """The site makes the PDF anew every day; the date in its name alone is no change."""
    bundled = world.parts()
    result = world.night(Site(pdf(ROWS)))
    assert (result.outcome, result.rows, result.as_on) == ("unchanged", len(ROWS), "2026-12-26")
    assert not result.bank_senders_changed and not result.sender_headers_changed
    assert world.parts() == bundled
    assert str(world.row()["as_on"]) == "2026-12-26"


def test_the_same_name_and_size_is_not_downloaded_again(world):
    site = Site(pdf(ROWS))
    world.night(site)
    assert site.requests == ["HEAD", "GET"]
    result = world.night(site, day=27)
    assert (result.outcome, result.rows) == ("same_file", len(ROWS))
    assert site.requests == ["HEAD", "GET", "HEAD"]


def test_the_same_bytes_under_another_name_are_not_read_again(world, monkeypatch):
    world.night(Site(pdf(ROWS)))
    monkeypatch.setattr(lists, "iter_rows", None)  # reading would fail
    site = Site(pdf(ROWS), day="28-12-2026")
    assert world.night(site, day=33).outcome == "same_bytes"
    assert world.row()["file_name"] == "DLT_HEADERS_28-12-2026.pdf"
    assert world.night(site, day=34).outcome == "same_file"


def test_only_the_date_in_the_name_is_new(world):
    """The site names the same list anew every day: for a week the size alone tells."""
    world.night(Site(pdf(ROWS)))
    nights = {}
    for day in range(27, 35):
        site = Site(pdf(ROWS), day=f"{day}-12-2026" if day < 32 else f"0{day - 31}-01-2027")
        nights[day] = (world.night(site, day=day).outcome, site.requests)
    downloaded = ("same_bytes", ["HEAD", "GET"])
    assert nights.pop(33) == downloaded
    assert set(map(str, nights.values())) == {str(("same_file", ["HEAD"]))}


def test_a_list_without_a_name_is_downloaded_and_dated_tonight(world):
    site = Site(pdf(ROWS))
    site.headers = {"Content-Disposition": "attachment"}
    assert world.night(site).as_on == "2026-12-26"
    assert world.night(site, day=27).outcome == "same_file"
    assert world.night(site, day=33).outcome == "same_bytes"
    assert site.requests == ["HEAD", "GET", "HEAD", "HEAD", "GET"]


def test_a_new_shop_changes_one_part_only(world):
    before = world.parts()
    result = world.night(Site(pdf([*ROWS, ("SHOPZZ", "Acme Stores", T)])))
    assert result.outcome == "updated"
    assert (result.sender_headers_changed, result.bank_senders_changed) == (True, False)
    after = world.parts()
    assert after["bank_senders"] == before["bank_senders"]
    day, keys = lists.read_phone_asset(after["sender_headers"])
    assert day == "2026-12-26" and lists.pack("SHOPZZ") in keys and len(keys) == len(SHOPS) + 1


def test_a_new_bank_header_is_added_once_and_no_sender_is_changed(world):
    world.conn.execute(
        "INSERT INTO senders (id, issuer_id, display_name, kind, status) VALUES"
        " ('NWBKAA', 'northwind', 'By hand', 'promotional', 'active'),"
        " ('NWBKAB', 'northwind', 'Retired', 'transactional', 'retired'),"
        " ('NWBKAC', 'tidewater', 'Given away', 'transactional', 'active'),"
        " ('NWBKAD', NULL, 'NWBKAD', 'transactional', 'unverified'),"
        " ('SHOPAA', 'tidewater', 'A bank after all', 'transactional', 'active')"
    )
    world.conn.commit()
    by_hand = world.senders()
    result = world.night(Site(pdf([*ROWS, ("nw-new", "Northwind Bank Ltd", T)])))
    assert result.outcome == "updated"
    senders = world.senders()
    assert {k: senders[k] for k in by_hand} == by_hand
    assert "NWMICR" not in senders  # held for another company
    new = senders["NWNEW"]
    assert (new["issuer_id"], new["display_name"], new["kind"], new["status"]) == (
        "northwind", "Northwind (DLT header list)", "transactional", "active",
    )  # fmt: skip
    # 20 + NWNEW + TDWTRB, less the four that exist.
    assert result.senders_added == 18 == len(senders) - len(by_hand)
    # The owner's decisions hold in the parts too.
    banks = {i["id"]: i["headers"] for i in json.loads(world.parts()["bank_senders"])["issuers"]}
    assert "NWNEW" in banks["northwind"] and "NWBKAD" in banks["northwind"]
    assert not {"NWBKAA", "NWBKAB", "NWBKAC", "NWMICR"} & set(banks["northwind"])
    others = check_part("sender_headers", world.parts()["sender_headers"])
    assert lists.pack("SHOPAA") not in others and lists.pack("SHOPAB") in others

    again = Site(pdf([*ROWS, ("nwnew", "Northwind Bank Ltd", T)]), day="27-12-2026")
    assert world.night(again, day=27).senders_added == 0
    assert world.senders() == senders


def test_a_promotional_header_is_left_out_and_stops_nothing(world):
    """Anybody can register one; the refresh must not stop for good on it."""
    promo = [
        ("ACMEPR", "Acme Stores", "Promotional"),
        ("NWPROM", "Northwind Bank Ltd", "Promotional"),
    ]
    before = world.parts()
    assert world.night(Site(pdf([*ROWS, *promo]))).outcome == "unchanged"
    assert world.parts() == before and "NWPROM" not in world.senders()


def test_what_the_owner_decides_counts_although_the_list_is_the_same(world):
    site = Site(pdf(ROWS))
    world.night(site)
    world.conn.execute("UPDATE senders SET status = 'retired' WHERE id = 'NWBKAA'")
    world.conn.execute("UPDATE issuers SET short_name = 'Tidewater Co' WHERE id = 'tidewater'")
    world.conn.execute(
        "INSERT INTO senders (id, issuer_id, display_name) VALUES ('SHOPAA', 'tidewater', 'Its own')"
    )
    world.conn.commit()
    result = world.night(site, day=27)
    assert (result.outcome, result.senders_added) == ("updated", 0)
    parts = world.parts()
    assert b"NWBKAA" not in parts["bank_senders"] and b'"Tidewater Co"' in parts["bank_senders"]
    assert lists.pack("SHOPAA") not in check_part("sender_headers", parts["sender_headers"])
    assert world.senders()["NWBKAA"]["status"] == "retired"
    assert world.night(site, day=28).outcome == "same_file"


RENAMED = [(h, e.replace("Tidewater  Bank", "Tidewater Banking Co"), p) for h, e, p in ROWS]
RECLASSED = [(h, "Acme Enterprises" if h in ("SHOPAA", "SHOPAB") else e, p) for h, e, p in ROWS]
BANK_CUT = [r for r in ROWS if r[0] not in {b[0] for b in BANKS[:5]}]
MALFORMED = [
    (f"NOT A HEADER {i}", "Acme", T) if i < 4 else r for i, r in enumerate([*UNCLEAR[:4], *ROWS])
]


@pytest.mark.parametrize(
    ("content", "why"),
    [
        (pdf(ROWS[:180]), "rows: 180"),
        (pdf([*ROWS, *((f"XTRA{n}", "Acme India", T) for n in range(40))]), "rows: 263"),
        (pdf([r for r in ROWS if r not in SHOPS[:12]] + UNCLEAR[:12]), "headers of other businesses"),
        (pdf(MALFORMED), "have no valid header"),
        (pdf(RENAMED), "no header any more for tidewater"),
        (pdf(RECLASSED), "would change class"),
        (pdf(BANK_CUT), "banks' headers still there"),
        (pdf(ROWS, titles=("S.No", "Header", "Principal", "Purpose")), "not the operators' header list"),
        (pdf(ROWS, first=2), "the layout changed"),
        (pdf(ROWS, end=b""), "cut short"),
        (b"<html>maintenance</html>", "no PDF"),
        (b"%PDF-1.3\n%%EOF", "not the operators' header list"),
    ],
)  # fmt: skip
def test_a_list_that_looks_wrong_changes_nothing(world, content, why):
    assert world.night(Site(pdf(ROWS))).outcome == "unchanged"
    before = (world.row(), world.parts(), world.senders())
    site = Site(content, day="27-12-2026")
    result = world.night(site, day=27)
    assert result.outcome == "refused"
    assert why in result.reason
    assert (world.row(), world.parts(), world.senders()) == before
    # Refused is not seen: the next night looks again.
    assert world.night(site, day=28).outcome == "refused"
    assert site.requests == ["HEAD", "GET"] * 2


def test_one_bank_may_not_lose_most_of_its_headers(world, aliases):
    """The totals hardly move, so the 10% on all banks together lets it pass."""
    aliases(
        {
            **ALIASES,
            "issuers": {**ALIASES["issuers"], "tidewater": ["TIDEWATER BANK", "TIDEWATER CARDS"]},
        }
    )
    cards = [(f"TDCRD{c}", "Tidewater Cards", T) for c in "ABC"]
    many = [(f"NWMOR{c}{d}", "Northwind Bank Ltd", T) for c in "ABCDE" for d in "ABCDEFGH"]
    rows = [*ROWS, *many, *cards]
    world.night(Site(pdf(rows)), header_list_tolerance_pct=500)
    renamed = [(h, e.replace("Tidewater Cards", "Tidewater Payments"), p) for h, e, p in rows]
    result = world.night(Site(pdf(renamed), day="27-12-2026"), day=27)
    assert (result.outcome, result.reason) == ("refused", "tidewater would lose 3 of its 4 headers")
    one_less = Site(pdf([r for r in rows if r[0] != "TDCRDA"]), day="28-12-2026")
    assert world.night(one_less, day=28).outcome == "updated"


def test_the_owner_can_accept_a_refused_list(world):
    world.night(Site(pdf(ROWS)))
    site = Site(pdf(RENAMED[:180]), day="27-12-2026")
    reason = world.night(site, day=27).reason
    assert "rows: 180" in reason and "no header any more for tidewater" in reason
    result = world.night(site, day=27, accept=True)
    assert result.outcome == "updated" and result.reason == f"accepted by hand: {reason}"
    # It is the measure from now on.
    assert world.night(site, day=28).outcome == "same_file"
    more = Site(pdf([*RENAMED[:180], ("SHOPZZ", "Acme Stores", T)]), day="29-12-2026")
    assert world.night(more, day=29).outcome == "updated"


def test_a_wrong_date_can_be_accepted_and_becomes_tonights(world):
    site = Site(pdf(ROWS), day="24-12-2062")
    assert world.night(site, accept=True).as_on == "2026-12-26"


@pytest.mark.parametrize(
    "content", [pdf(ROWS, end=b""), pdf(ROWS, first=2), pdf(MALFORMED), b"<html>maintenance</html>"]
)
def test_what_is_no_list_cannot_be_accepted(world, content):
    assert world.night(Site(content), accept=True).outcome == "refused"
    assert world.row() is None


def test_the_next_pack_carries_the_accepted_parts(world, test_signing_key):
    golden = SPECS_DIR / "fixtures" / "pack" / "parts"
    for name in (
        "fx_rates.json",
        "mcc.json",
        "merchant_rules.json",
        "parse_rules.json",
        "scrub_rules.json",
        "wallets.json",
    ):
        shutil.copy(golden / name, world.pack_dir / name)
    catalog = (golden / "catalog.json").read_bytes()
    for link in json.loads(catalog)["card_programmes"]:  # a linked list is always a row
        world.conn.execute(
            "INSERT INTO lounge_programmes (id, name, operator) VALUES (%(p)s, %(p)s, 'issuer')"
            " ON CONFLICT DO NOTHING",
            {"p": link["programme_id"]},
        )
    world.conn.execute(
        "INSERT INTO catalog_snapshots (version, schema_version, content, size_bytes, sha256)"
        " VALUES (%s, 1, %s, %s, %s)",
        (
            json.loads(catalog)["snapshot_version"],
            catalog,
            len(catalog),
            hashlib.sha256(catalog).hexdigest(),
        ),
    )
    world.conn.commit()
    key = Ed25519PrivateKey.from_private_bytes(
        base64.b64decode(test_signing_key["private_seed_base64"])
    )

    def pack(day):
        assemble_pack(
            world.conn, None, pack_dir=world.pack_dir, signing_key=key, key_id="test",
            now=datetime(2026, 12, day, 21, tzinfo=UTC),
        )  # fmt: skip
        rows = world.conn.execute(
            "SELECT p.name, p.content FROM pack_contents c JOIN pack_parts p USING (sha256)"
            " WHERE c.version = (SELECT max(version) FROM packs)"
        ).fetchall()
        packs = world.conn.execute("SELECT count(*) AS n FROM packs").fetchone()["n"]
        world.conn.rollback()
        return packs, {r["name"]: bytes(r["content"]) for r in rows}

    committed = world.parts()
    packs, held = pack(25)
    assert packs == 1 and {n: held[n] for n in committed} == committed

    more = [*ROWS, ("NWNEW", "Northwind Bank Ltd", T), ("SHOPZZ", "Acme Stores", T)]
    assert world.night(Site(pdf(more))).outcome == "updated"
    packs, held = pack(26)
    assert packs == 2 and {n: held[n] for n in committed} == world.parts() != committed
    assert b"NWNEW" in held["bank_senders"]

    # The same content under another day and other bytes: no new pack.
    again = Site(pdf([*more, ("UNCLZZ", "Acme Enterprises", T)]), day="27-12-2026")
    assert world.night(again, day=27).outcome == "unchanged"
    assert pack(27)[0] == 2

    # Stored parts a later release refuses: the committed ones, never no pack.
    world.conn.execute("UPDATE header_list SET bank_senders = '{\"format\":2}'")
    world.conn.commit()
    packs, held = pack(28)
    assert packs == 3 and {n: held[n] for n in committed} == committed


def test_the_first_list_is_measured_against_the_committed_parts(world):
    assert "headers of other businesses" in world.night(Site(pdf([*BANKS, *UNCLEAR]))).reason
    assert world.row() is None and world.senders() == {}


def test_the_tolerance_is_a_setting(world):
    world.night(Site(pdf(ROWS)))
    fewer = Site(pdf([*BANKS, *SHOPS, *UNCLEAR[:60]]), day="27-12-2026")
    assert world.night(fewer, day=27).outcome == "refused"
    assert world.night(fewer, day=27, header_list_tolerance_pct=30).outcome == "unchanged"


@pytest.mark.parametrize(("day", "why"), [("24-12-2026", "older"), ("24-12-2062", "still to come")])
def test_a_list_of_a_wrong_day_is_not_downloaded(world, day, why):
    site = Site(pdf(ROWS), day=day)
    result = world.night(site)
    assert result.outcome == "refused" and why in result.reason
    assert site.requests == ["HEAD"]


def test_no_message_quotes_the_list(world):
    """A shifted column would put a person's name where a number belongs."""
    shifted = pdf([("JDOEXX", "Jane Doe", T)], first=7)
    assert "Jane" not in world.night(Site(shifted)).reason
    swapped = pdf([("Jane Doe", "JDOEXX", T)] * len(ROWS))
    assert "Jane" not in world.night(Site(swapped)).reason


def test_what_goes_wrong_on_the_way_fails_softly(world, monkeypatch):
    down = Site(pdf(ROWS))
    down.head_status = 503
    assert world.night(down).reason == "the list's site answered 503"
    assert down.requests == ["HEAD"]

    cut = Site(pdf(ROWS))
    cut.headers = {"Content-Length": str(len(cut.content) + 9)}
    assert world.night(cut).reason == "the download was cut short"
    huge = Site(pdf(ROWS))
    huge.headers = {"Content-Length": str(stage.MAX_LIST_BYTES + 1)}
    assert world.night(huge).outcome == "refused" and huge.requests == ["HEAD"]

    def refuse(request):
        raise httpx.ConnectTimeout("timed out")

    result = world.night(refuse)
    assert (result.outcome, result.reason) == ("failed", "timed out")
    late = Site(pdf(ROWS))
    assert world.night(late, time_left_s=60).outcome == "failed" and late.requests == []
    monkeypatch.setattr(stage, "DOWNLOAD_LIMIT_S", -1.0)
    assert "took more than" in world.night(Site(pdf(ROWS))).reason

    assert not hasattr(result, "partial_reason")  # so the night is not partial either


def test_an_unexpected_error_is_named_without_its_text(world, monkeypatch):
    def crash(*args):
        raise RuntimeError("Jane Doe")

    monkeypatch.setattr(stage, "derive", crash)
    result = world.night(Site(pdf(ROWS)))
    assert (result.outcome, result.reason) == ("failed", "RuntimeError")
    assert world.row() is None


def test_changed_aliases_have_the_same_list_read_again(world, aliases):
    site = Site(pdf(ROWS))
    world.night(site)
    aliases({**ALIASES, "not_the_issuers": {**ALIASES["not_the_issuers"], "NWBKAA": "another's"}})
    result = world.night(site, day=27)
    assert (result.outcome, result.bank_senders_changed) == ("updated", True)
    assert b"NWBKAA" not in world.parts()["bank_senders"]
    assert world.night(site, day=28).outcome == "same_file"


def test_which_parts_are_in_force(world, aliases):
    """The accepted list's, unless the committed ones are of a newer list, or of the same
    day's with rules changed since."""
    committed = world.parts()
    world.night(Site(pdf([*ROWS, ("SHOPZZ", "Acme Stores", T)])))
    accepted = world.parts()
    assert accepted != committed

    def commit(day):
        for file, name in (("bank_senders.json", "b"), ("sender_headers.bin", "s")):
            data = (world.pack_dir / file).read_bytes()
            if name == "b":
                data = json.dumps({**json.loads(data), "as_on": day}).encode()
            else:
                data = data[:5] + int(day.replace("-", "")).to_bytes(4, "big") + data[9:]
            (world.pack_dir / file).write_bytes(data)

    commit("2026-12-26")
    assert world.parts() == accepted
    aliases({**ALIASES, "about": "edited"})
    assert world.parts() != accepted
    commit("2026-12-25")
    assert world.parts() == accepted
    commit("2026-12-27")
    assert world.parts() != accepted


def test_the_aliases_are_found_in_a_checkout():
    assert parts.aliases_path().as_posix().endswith("db/seeds/senders/aliases.json")
    assert parts.load_aliases()["format"] == 1
