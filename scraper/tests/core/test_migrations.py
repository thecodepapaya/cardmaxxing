"""0006_discovery, 0007_unverified_senders, 0008_sitemaps, 0009_pack, 0010_stepped_fetch,
0012_header_list and 0013_lounge_lists (server-interfaces.md section 6).

Two kinds of test: the migrations applied to a database that already holds the
seeds of the previous release (what production looks like when they run), and
the new constraints on the ordinary migrated test database. Issuer and card
names are invented.
"""

from __future__ import annotations

import hashlib
import io
import json
import uuid
from collections.abc import Iterator
from dataclasses import fields
from datetime import date

import psycopg
import pytest
from psycopg import sql
from psycopg.conninfo import make_conninfo

from scraper.core import cli
from scraper.core.db import REQUIRED_MIGRATIONS, Jsonb, require_schema, select_rows
from scraper.core.llm import LLMUsage
from scraper.core.models import (
    CardProductRow,
    CardProgrammeRow,
    DiscoverResult,
    FetchResult,
    FetchStageResult,
    IssuerRow,
    LoungeProgrammeRow,
    LoungeRow,
    ProgrammeLoungeRow,
    SenderRow,
    SourceRow,
    summarise_result,
)
from scraper.pack import check_parts, verify
from tests.conftest import MIGRATIONS_DIR, REPO_ROOT

SEEDS_DIR = REPO_ROOT / "db" / "seeds"
NEW_MIGRATIONS = (
    "0006_discovery", "0007_unverified_senders", "0008_sitemaps", "0009_pack", "0010_stepped_fetch",
    "0012_header_list",
    "0013_lounge_lists",
    "0014_same_lounge",
)  # fmt: skip
# Seed files of the release before these migrations; 0310 and later need them.
FIRST_NEW_SEED = "0310"


def _apply(conn: psycopg.Connection, path) -> None:
    with conn.transaction():
        conn.execute(path.read_text(encoding="utf-8"))


@pytest.fixture
def seeded_old_db(pg_server: str) -> Iterator[psycopg.Connection]:
    """A database at 0005 with the seeds that existed then, autocommit on."""
    name = f"scraper_mig_{uuid.uuid4().hex[:12]}"
    with psycopg.connect(pg_server, autocommit=True) as admin:
        admin.execute(sql.SQL("CREATE DATABASE {}").format(sql.Identifier(name)))
    conn = psycopg.connect(make_conninfo(pg_server, dbname=name), autocommit=True)
    try:
        for path in sorted(MIGRATIONS_DIR.glob("*.sql")):
            if path.stem < NEW_MIGRATIONS[0]:
                _apply(conn, path)
        for path in sorted(SEEDS_DIR.glob("*.sql")):
            if path.stem < FIRST_NEW_SEED:
                _apply(conn, path)
        yield conn
    finally:
        conn.close()
        with psycopg.connect(pg_server, autocommit=True) as admin:
            admin.execute(
                sql.SQL("DROP DATABASE IF EXISTS {} WITH (FORCE)").format(sql.Identifier(name))
            )


def _one(conn: psycopg.Connection, query: str, params=None):
    return conn.execute(query, params).fetchone()[0]


# ---------------------------------------------------------------------------
# On a database that holds the current seeds
# ---------------------------------------------------------------------------


def test_migrations_apply_on_seeded_database(seeded_old_db):
    conn = seeded_old_db
    before = {
        t: _one(conn, f"SELECT count(*) FROM {t}")
        for t in ("issuers", "card_products", "sources", "senders", "sms_templates")
    }
    assert before["card_products"] == 9  # the hand-typed card seed is closed (4.3)
    assert min(before.values()) > 0
    updated = _one(conn, "SELECT max(updated_at) FROM card_products")

    for name in NEW_MIGRATIONS:
        _apply(conn, MIGRATIONS_DIR / f"{name}.sql")

    after = {t: _one(conn, f"SELECT count(*) FROM {t}") for t in before}
    assert after == before  # no data added or removed
    # A column default does not fire the updated_at trigger, so no snapshot is rebuilt.
    assert _one(conn, "SELECT max(updated_at) FROM card_products") == updated

    # Every existing card behaves as before: listed, with its network.
    assert conn.execute(
        "SELECT lifecycle, count(*), count(network), count(product_url)"
        " FROM card_products GROUP BY lifecycle"
    ).fetchall() == [("listed", 9, 9, 0)]
    assert conn.execute(
        "SELECT DISTINCT issuer_type, domains, size_rank FROM issuers"
    ).fetchall() == [(None, [], 0)]
    assert conn.execute(
        "SELECT DISTINCT role, origin, discovered_from, priority, consecutive_errors,"
        " next_fetch_after, fetch_state, discovered_text_sha256 FROM sources"
    ).fetchall() == [("document", "seed", None, 0, 0, None, "ok", None)]
    assert (
        _one(conn, "SELECT count(*) FROM senders WHERE issuer_id IS NULL OR status = 'unverified'")
        == 0
    )


def test_card_links_get_their_series_in_the_id(seeded_old_db):
    """0013: a fact of the field rule_series is a link; the ledger row keeps its words."""
    conn = seeded_old_db
    sha = hashlib.sha256(b"terms").hexdigest()
    conn.execute(
        "INSERT INTO raw_documents (sha256, content, content_type, byte_size)"
        " VALUES (%s, 'terms', 'text/html', 5)",
        (sha,),
    )
    run = _one(conn, "INSERT INTO pipeline_runs (run_date) VALUES ('2026-12-23') RETURNING id")
    source, tier = conn.execute("SELECT id, tier FROM sources ORDER BY tier, id").fetchone()
    card = _one(conn, "SELECT id FROM card_products ORDER BY id LIMIT 1")
    programme = _one(conn, "SELECT id FROM lounge_programmes ORDER BY id LIMIT 1")
    series = f"{card}.dom-lounge"
    fact = _one(
        conn,
        "INSERT INTO extracted_facts (run_id, entity_type, entity_id, field, value, source_id,"
        " tier, citation_document_sha256, citation_quote, citation_verified, status, published_at)"
        " VALUES (%s, 'card_programme', %s, 'rule_series', %s, %s, %s, %s, 'q', true, 'published',"
        " now()) RETURNING id",
        (run, f"{card}:{programme}", Jsonb(series), source, tier, sha),
    )
    conn.execute(
        "INSERT INTO card_programmes (card_product_id, programme_id, rule_series, fact_id)"
        " VALUES (%s, %s, %s, %s)",
        (card, programme, series, fact),
    )
    for name in NEW_MIGRATIONS:
        _apply(conn, MIGRATIONS_DIR / f"{name}.sql")
    assert conn.execute(
        "SELECT entity_id, field, value, status FROM extracted_facts WHERE id = %s", (fact,)
    ).fetchone() == (
        f"{card}:{programme}:{series}",
        "link",
        {"rule_series": series, "zones": None, "except": []},
        "published",
    )
    assert conn.execute(
        "SELECT rule_series, zones, except_lounges FROM card_programmes"
    ).fetchall() == [(series, None, [])]
    assert conn.execute("SELECT DISTINCT lifecycle, aliases FROM lounge_programmes").fetchall() == [
        ("listed", [])
    ]


def test_blocked_seed_leaves_a_source_production_has_fetched(seeded_old_db):
    """0311 comes from a developer's machine: a source that answered here stays on."""
    conn = seeded_old_db
    seed = SEEDS_DIR / "0311_blocked_sources_inactive.sql"
    named = [
        (sid, url)
        for sid, url in conn.execute("SELECT id, url FROM sources ORDER BY id").fetchall()
        if f"'{url}'" in seed.read_text(encoding="utf-8")
    ]
    assert len(named) >= 2
    fetched = named[0][0]
    content = b"%PDF-1.7 made up"
    sha = hashlib.sha256(content).hexdigest()
    conn.execute(
        "INSERT INTO raw_documents (sha256, content, content_type, byte_size)"
        " VALUES (%s, %s, 'application/pdf', %s)",
        (sha, content, len(content)),
    )
    conn.execute(
        "UPDATE sources SET last_sha256 = %s, last_fetched_at = now() WHERE id = %s", (sha, fetched)
    )
    for name in NEW_MIGRATIONS:
        _apply(conn, MIGRATIONS_DIR / f"{name}.sql")
    for path in sorted(SEEDS_DIR.glob("*.sql")):
        if path.stem >= FIRST_NEW_SEED:
            _apply(conn, path)
    states = dict(
        conn.execute(
            "SELECT id, fetch_state || ' ' || active FROM sources WHERE id = ANY(%s)",
            ([sid for sid, _ in named],),
        ).fetchall()
    )
    assert states.pop(fetched) == "ok true"
    assert set(states.values()) == {"blocked false"}


def test_migrations_keep_old_writers_working(seeded_old_db):
    """What the previous release writes still fits (a rollback keeps the new schema)."""
    conn = seeded_old_db
    for name in NEW_MIGRATIONS:
        _apply(conn, MIGRATIONS_DIR / f"{name}.sql")
    issuer = _one(conn, "SELECT id FROM issuers ORDER BY id LIMIT 1")
    conn.execute(
        "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network)"
        " VALUES ('northwind-old-style-credit', %s, 'Northwind Old Style', 'Old Style',"
        " 'credit', 'visa')",
        (issuer,),
    )
    conn.execute(
        "INSERT INTO sources (url, tier, source_type, format, issuer_id)"
        " VALUES ('https://northwind.example/old.pdf', 1, 'issuer_document', 'pdf', %s)",
        (issuer,),
    )
    conn.execute(
        "INSERT INTO senders (id, issuer_id, display_name) VALUES ('NWBANK', %s, 'Northwind')",
        (issuer,),
    )
    assert _one(conn, "SELECT lifecycle FROM card_products WHERE id LIKE 'northwind-%'") == "listed"


def test_seeds_load_again_after_the_migrations(seeded_old_db):
    """The old seed files are idempotent on the new schema (db/seeds/load.sh runs them all)."""
    conn = seeded_old_db
    for name in NEW_MIGRATIONS:
        _apply(conn, MIGRATIONS_DIR / f"{name}.sql")
    tables = ("issuers", "card_products", "sources", "senders", "sms_templates", "lounges")
    before = {t: _one(conn, f"SELECT count(*) FROM {t}") for t in tables}
    for path in sorted(SEEDS_DIR.glob("*.sql")):
        if path.stem < FIRST_NEW_SEED:
            _apply(conn, path)
    assert {t: _one(conn, f"SELECT count(*) FROM {t}") for t in tables} == before


def test_first_pack_in_production(seeded_old_db, test_signing_key):
    """Production when the data pack arrives: 0010 applied and 0009 not, every seed, and
    snapshots signed one by one. 0009 and `scraper pack` make a pack that verifies."""
    conn = seeded_old_db
    late = "0009_pack"
    conn.execute("CREATE TABLE schema_migrations (name text PRIMARY KEY)")
    for path in sorted(MIGRATIONS_DIR.glob("*.sql")):
        if path.stem >= NEW_MIGRATIONS[0] and path.stem != late:
            _apply(conn, path)
        if path.stem != late:
            conn.execute("INSERT INTO schema_migrations VALUES (%s)", (path.stem,))
    for path in sorted(SEEDS_DIR.glob("*.sql")):
        if path.stem >= FIRST_NEW_SEED:
            _apply(conn, path)
    catalog = json.loads((REPO_ROOT / "data" / "pack" / "catalog.json").read_bytes())
    content = json.dumps(catalog, indent=1).encode()  # stored before there was a canonical form
    old = (
        "INSERT INTO catalog_snapshots (version, schema_version, content, size_bytes, sha256,"
        " signature, key_id) VALUES (%s, 1, %s, %s, %s, %s, 'prod-2027-01')"
    )
    sha = hashlib.sha256(content).hexdigest()
    version = catalog["snapshot_version"]
    conn.execute(old, (version, content, len(content), sha, "A" * 86 + "=="))

    env = {
        "DATABASE_URL": conn.info.dsn + f" password={conn.info.password}",
        "SNAPSHOT_SIGNING_KEY": test_signing_key["private_seed_base64"],
        "SNAPSHOT_KEY_ID": test_signing_key["key_id"],
    }
    assert cli.main(["pack"], env=env, out=io.StringIO()) == 1  # refused, nothing half done
    _apply(conn, MIGRATIONS_DIR / f"{late}.sql")
    conn.execute("INSERT INTO schema_migrations VALUES (%s)", (late,))
    out = io.StringIO()
    assert cli.main(["pack"], env=env, out=out) == 0

    signed, made = conn.execute("SELECT signed, version FROM packs").fetchone()
    assert json.loads(out.getvalue()) == {"new_version": made}
    keys = {test_signing_key["key_id"]: test_signing_key["public_key_base64"]}
    parts = {n: bytes(c) for n, c in conn.execute("SELECT name, content FROM pack_parts")}
    check_parts(verify(bytes(signed), keys), parts)
    assert json.loads(parts["catalog"]) == catalog
    active = _one(conn, "SELECT count(*) FROM sms_templates WHERE status = 'active'")
    assert len(json.loads(parts["templates"])["active"]) == active > 0
    # A rolled-back release still writes its signed snapshots.
    conn.execute(old, (version + 1, content, len(content), sha, "A" * 86 + "=="))


# ---------------------------------------------------------------------------
# New constraints (migrated test database, no seeds)
# ---------------------------------------------------------------------------


@pytest.fixture
def issuer(pg_conn) -> str:
    pg_conn.execute(
        "INSERT INTO issuers (id, name, short_name) VALUES ('northwind', 'Northwind Bank', 'Northwind')"
    )
    pg_conn.commit()
    return "northwind"


def _rejected(conn, query: str, params=None, *, constraint: str | None = None) -> None:
    with pytest.raises(psycopg.errors.IntegrityError) as err:
        conn.execute(query, params)
    conn.rollback()
    if constraint is not None:
        assert err.value.diag.constraint_name == constraint


CARD = (
    "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, lifecycle)"
    " VALUES (%s, 'northwind', %s, %s, 'credit', %s, %s)"
)


def test_lounge_lists_and_card_links(pg_conn, issuer):
    c = pg_conn
    c.execute(CARD, ("northwind-aurora-credit", "Northwind Aurora", "Aurora", "visa", "listed"))
    c.execute(
        "INSERT INTO lounge_programmes (id, name, operator, issuer_id, label, aliases, lifecycle)"
        " VALUES ('northwind-set-a', 'Northwind lounges', 'issuer', 'northwind', 'Set A',"
        " '{Northwind Lounge Access}', 'candidate')"
    )
    c.execute(
        "INSERT INTO lounges (id, kind, location_code, location_name, city, zone, name, normalised_name)"
        " VALUES ('del-t3-x', 'airport', 'DEL', 'Delhi', 'Delhi', 'both', 'X', 'x')"
    )
    c.execute(
        "INSERT INTO programme_lounges (programme_id, lounge_id, missing_since)"
        " VALUES ('northwind-set-a', 'del-t3-x', '2026-12-25')"
    )
    link = (
        "INSERT INTO card_programmes (card_product_id, programme_id, rule_series, zones)"
        " VALUES ('northwind-aurora-credit', 'northwind-set-a', %s, %s)"
    )
    c.execute(link, ("aurora.dom", ["domestic"]))
    c.execute(link, ("aurora.intl", ["abroad", "international"]))  # same card, same list
    c.commit()
    [programme] = select_rows(c, LoungeProgrammeRow, "lounge_programmes")
    assert (programme.label, programme.lifecycle) == ("Set A", "candidate")
    assert programme.aliases == ["Northwind Lounge Access"]
    assert select_rows(c, LoungeRow, "lounges")[0].zone == "both"
    assert select_rows(c, ProgrammeLoungeRow, "programme_lounges")[0].missing_since == date(
        2026, 12, 25
    )
    links = select_rows(c, CardProgrammeRow, "card_programmes", order_by="id")
    assert [(x.zones, x.except_lounges) for x in links] == [
        (["domestic"], []),
        (["abroad", "international"], []),
    ]
    c.rollback()
    _rejected(c, link, ("aurora.dom", None), constraint="card_programmes_no_overlap")
    for zones in ([], ["international", "abroad"], ["both"], ["domestic", "domestic"], [None]):
        _rejected(c, link, ("aurora.guest", zones), constraint="card_programmes_zones_check")
    _rejected(
        c,
        "UPDATE lounge_programmes SET lifecycle = 'draft'",
        constraint="lounge_programmes_lifecycle_check",
    )
    _rejected(c, "UPDATE lounges SET zone = 'abroad'", constraint="lounges_zone_check")


def test_required_migrations_are_there_up_to_the_newest(pg_conn):
    files = sorted(p.stem for p in MIGRATIONS_DIR.glob("*.sql"))
    assert set(REQUIRED_MIGRATIONS) <= set(files) and files[-1] in REQUIRED_MIGRATIONS
    assert {"0009_pack", "0010_stepped_fetch", "0011_reset_confirmed_cards", "0012_header_list", "0013_lounge_lists",
            "0014_same_lounge"} <= set(
        REQUIRED_MIGRATIONS
    )  # fmt: skip
    require_schema(pg_conn, *REQUIRED_MIGRATIONS)


def test_listed_card_needs_a_network(pg_conn, issuer):
    _rejected(
        pg_conn,
        CARD,
        ("northwind-aurora-credit", "Northwind Aurora", "Aurora", None, "listed"),
        constraint="card_products_listed_has_network",
    )
    # The default lifecycle is 'listed', so a row written the old way needs one too.
    _rejected(
        pg_conn,
        "INSERT INTO card_products (id, issuer_id, name, short_name, card_kind)"
        " VALUES ('northwind-aurora-credit', 'northwind', 'Northwind Aurora', 'Aurora', 'credit')",
        constraint="card_products_listed_has_network",
    )
    for lifecycle in ("candidate", "rejected"):
        pg_conn.execute(
            CARD,
            (f"northwind-aurora-{lifecycle}", f"Northwind Aurora {lifecycle}", "Aurora", None, lifecycle),
        )  # fmt: skip
    pg_conn.commit()
    # A candidate cannot be listed until its network is known.
    _rejected(
        pg_conn,
        "UPDATE card_products SET lifecycle = 'listed' WHERE id = 'northwind-aurora-candidate'",
        constraint="card_products_listed_has_network",
    )
    pg_conn.execute(
        "UPDATE card_products SET lifecycle = 'listed', network = 'rupay'"
        " WHERE id = 'northwind-aurora-candidate'"
    )
    pg_conn.commit()
    _rejected(
        pg_conn,
        "UPDATE card_products SET network = NULL WHERE id = 'northwind-aurora-candidate'",
        constraint="card_products_listed_has_network",
    )
    # The network enum still holds for a candidate that names one.
    _rejected(
        pg_conn, CARD, ("northwind-x-credit", "Northwind X", "X", "discover", "candidate")
    )  # fmt: skip


def test_card_lifecycle_and_product_url_values(pg_conn, issuer):
    _rejected(
        pg_conn,
        CARD,
        ("northwind-x-credit", "Northwind X", "X", "visa", "draft"),
        constraint="card_products_lifecycle_check",
    )
    pg_conn.execute(CARD, ("northwind-x-credit", "Northwind X", "X", "visa", "candidate"))
    pg_conn.commit()
    _rejected(
        pg_conn,
        "UPDATE card_products SET product_url = 'northwind.example/x'",
        constraint="card_products_product_url_check",
    )
    pg_conn.execute("UPDATE card_products SET product_url = 'https://northwind.example/cards/x'")
    pg_conn.commit()
    row = select_rows(pg_conn, CardProductRow, "card_products")[0]
    assert (row.lifecycle, row.network, row.product_url) == (
        "candidate",
        "visa",
        "https://northwind.example/cards/x",
    )
    pg_conn.rollback()


def test_two_candidates_of_one_name_with_no_network_are_possible(pg_conn, issuer):
    """UNIQUE (issuer_id, name, network) does not compare NULL networks; discover's
    own matching (4.4 step 5) is what keeps a name from being minted twice."""
    for n in (1, 2):
        pg_conn.execute(CARD, (f"northwind-aurora-credit-{n}", "Northwind Aurora", "Aurora", None, "candidate"))  # fmt: skip
    pg_conn.commit()


def test_issuer_registry_columns(pg_conn, issuer):
    row = select_rows(pg_conn, IssuerRow, "issuers")[0]
    assert (row.issuer_type, row.domains, row.size_rank) == (None, [], 0)
    pg_conn.rollback()
    for issuer_type in (
        "public", "private", "foreign", "small_finance", "payments", "nbfc", "cooperative", "rrb"
    ):  # fmt: skip
        pg_conn.execute("UPDATE issuers SET issuer_type = %s", (issuer_type,))
    pg_conn.execute(
        "UPDATE issuers SET domains = %s, size_rank = 9",
        (["northwind.example", "cards.northwind-bank.example", "xn--nrthwind-1za.example"],),
    )
    pg_conn.commit()
    _rejected(
        pg_conn,
        "UPDATE issuers SET issuer_type = 'bank'",
        constraint="issuers_issuer_type_check",
    )
    for size_rank in (-1, 10):
        _rejected(
            pg_conn,
            "UPDATE issuers SET size_rank = %s",
            (size_rank,),
            constraint="issuers_size_rank_check",
        )
    for bad in (
        ["Northwind.example"],  # not lower case
        ["https://northwind.example"],  # a URL, not a host
        ["northwind.example/cards"],
        ["northwind.example", ""],
        ["northwind.example", None],
        [".northwind.example"],
        ["northwind.example."],
    ):
        _rejected(
            pg_conn,
            "UPDATE issuers SET domains = %s",
            (bad,),
            constraint="issuers_domains_check",
        )


SOURCE = (
    "INSERT INTO sources (url, tier, source_type, format, issuer_id, role, origin, discovered_from)"
    " VALUES (%s, %s, %s, %s, %s, %s, %s, %s) RETURNING id"
)


def test_source_roles_and_origin(pg_conn, issuer):
    index = pg_conn.execute(
        SOURCE,
        ("https://northwind.example/cards", 2, "issuer_page", "html", issuer, "index", "seed", None),
    ).fetchone()["id"]  # fmt: skip
    product = pg_conn.execute(
        SOURCE,
        ("https://northwind.example/cards/aurora", 2, "issuer_page", "html", issuer, "product", "discovered", None),
    ).fetchone()["id"]  # fmt: skip
    pg_conn.execute(
        SOURCE,
        ("https://northwind.example/aurora-mitc.pdf", 1, "issuer_document", "pdf", issuer, "document", "discovered", product),
    )  # fmt: skip
    pg_conn.commit()
    rows = {r.url.rsplit("/", 1)[1]: r for r in select_rows(pg_conn, SourceRow, "sources")}
    pg_conn.rollback()
    assert rows["cards"].id == index and rows["cards"].role == "index"
    assert rows["aurora-mitc.pdf"].discovered_from == product
    assert (rows["aurora"].priority, rows["aurora"].consecutive_errors) == (0, 0)
    assert (rows["aurora"].fetch_state, rows["aurora"].next_fetch_after) == ("ok", None)
    assert rows["cards"].discovered_text_sha256 is None

    url = "https://northwind.example/other"
    # A listing or product page is an issuer web page, never a tier 1 document.
    for role in ("index", "product"):
        _rejected(
            pg_conn,
            SOURCE,
            (url, 1, "issuer_document", "pdf", issuer, role, "seed", None),
            constraint="sources_role_matches_type",
        )
    _rejected(
        pg_conn,
        SOURCE,
        (url, 2, "issuer_page", "html", None, "index", "seed", None),
        constraint="sources_index_has_issuer",
    )
    _rejected(
        pg_conn,
        SOURCE,
        (url, 2, "issuer_page", "html", issuer, "document", "seed", index),
        constraint="sources_discovered_from_origin",
    )
    _rejected(
        pg_conn,
        "UPDATE sources SET discovered_from = id WHERE id = %s",
        (product,),
        constraint="sources_not_discovered_from_self",
    )
    _rejected(pg_conn, SOURCE, (url, 2, "issuer_page", "html", issuer, "listing", "seed", None))
    _rejected(pg_conn, SOURCE, (url, 2, "issuer_page", "html", issuer, "document", "model", None))
    _rejected(pg_conn, SOURCE, (url, 2, "issuer_page", "html", issuer, "document", "discovered", 999999))  # fmt: skip


SITEMAP_PAGE = (
    "INSERT INTO sources (url, tier, source_type, format, issuer_id, role, origin, sitemap_url)"
    " VALUES (%s, 2, 'issuer_page', 'html', %s, 'sitemap', %s, %s)"
)


def test_a_sitemap_page_names_its_sitemap_and_no_card(pg_conn, issuer):
    page, sitemap = (
        "https://northwind.example/cards/aurora",
        "https://northwind.example/sitemap.xml",
    )
    pg_conn.execute(SITEMAP_PAGE, (page, issuer, "discovered", sitemap))
    pg_conn.commit()
    for params in (
        (f"{page}-2", None, "discovered", sitemap),  # no issuer
        (f"{page}-2", issuer, "seed", sitemap),  # seeds never name one
        (f"{page}-2", issuer, "discovered", None),  # not from a sitemap
    ):
        _rejected(pg_conn, SITEMAP_PAGE, params, constraint="sources_sitemap_page")
    _rejected(
        pg_conn,
        SITEMAP_PAGE,
        (f"{page}-2", issuer, "discovered", "javascript:alert(1)"),
        constraint="sources_sitemap_url_check",
    )
    _rejected(
        pg_conn,
        "INSERT INTO issuer_sitemaps (issuer_id, rules) VALUES (%s, '[]')",
        (issuer,),
        constraint="issuer_sitemaps_rules_check",
    )


def test_source_fetch_state_columns(pg_conn, issuer):
    pg_conn.execute(
        SOURCE,
        ("https://northwind.example/cards", 2, "issuer_page", "html", issuer, "index", "seed", None),
    )  # fmt: skip
    pg_conn.commit()
    for state in ("ok", "disallowed", "blocked", "needs_render"):
        pg_conn.execute("UPDATE sources SET fetch_state = %s", (state,))
    pg_conn.execute(
        "UPDATE sources SET consecutive_errors = 6, priority = 1029, active = false,"
        " next_fetch_after = now() + interval '7 days', discovered_text_sha256 = %s",
        ("a" * 64,),
    )
    pg_conn.commit()
    _rejected(
        pg_conn, "UPDATE sources SET fetch_state = 'paused'", constraint="sources_fetch_state_check"
    )
    _rejected(
        pg_conn,
        "UPDATE sources SET consecutive_errors = -1",
        constraint="sources_consecutive_errors_check",
    )
    _rejected(
        pg_conn,
        "UPDATE sources SET discovered_text_sha256 = 'abc'",
        constraint="sources_discovered_text_sha256_check",
    )


def test_owner_review_ledger_row_may_name_a_card(pg_conn, issuer):
    """0006: an owner_review row with entity_type 'card_product' (rename, network,
    discontinued) needs no fact, source or citation, like the lounge rows of 0003."""
    pg_conn.execute(CARD, ("northwind-aurora-credit", "Northwind Aurora", "Aurora", "visa", "listed"))  # fmt: skip
    for kind in ("owner_confirmed", "owner_rejected", "owner_cleared"):
        pg_conn.execute(
            "INSERT INTO change_ledger (night, change_kind, reason, entity_type, entity_id, field,"
            " old_value, new_value) VALUES (%s, %s, 'owner_review', 'card_product',"
            " 'northwind-aurora-credit', 'name', %s, %s)",
            (date(2026, 12, 25), kind, Jsonb("Northwind Aurora"), Jsonb("Northwind Aurora Plus")),
        )
    pg_conn.commit()
    # Still no fact, source or citation on such a row.
    _rejected(
        pg_conn,
        "INSERT INTO change_ledger (night, change_kind, reason, entity_type, entity_id, field,"
        " new_value, tier) VALUES (%s, 'owner_confirmed', 'owner_review', 'card_product',"
        " 'northwind-aurora-credit', 'name', %s, 2)",
        (date(2026, 12, 25), Jsonb("x")),
        constraint="ledger_fact_change_complete",
    )


SENDER = "INSERT INTO senders (id, issuer_id, display_name, status) VALUES (%s, %s, %s, %s)"


def test_sender_needs_an_issuer_unless_unverified(pg_conn, issuer):
    _rejected(
        pg_conn,
        SENDER,
        ("ZZTEST", None, "ZZTEST", "active"),
        constraint="senders_issuer_unless_unverified",
    )
    # The default status is 'active'.
    _rejected(
        pg_conn,
        "INSERT INTO senders (id, display_name) VALUES ('ZZTEST', 'ZZTEST')",
        constraint="senders_issuer_unless_unverified",
    )
    _rejected(
        pg_conn, SENDER, ("ZZTEST", issuer, "ZZTEST", "pending"), constraint="senders_status_check"
    )
    pg_conn.execute(SENDER, ("ZZTEST", None, "ZZTEST", "unverified"))
    pg_conn.execute(SENDER, ("NWBANK", issuer, "Northwind", "unverified"))
    pg_conn.commit()
    row = select_rows(pg_conn, SenderRow, "senders", "id = 'ZZTEST'")[0]
    pg_conn.rollback()
    assert (row.issuer_id, row.status, row.kind) == (None, "unverified", "transactional")

    # Activating it needs an issuer first; retiring a header that is no bank's does not.
    _rejected(
        pg_conn,
        "UPDATE senders SET status = 'active' WHERE id = 'ZZTEST'",
        constraint="senders_issuer_unless_unverified",
    )
    pg_conn.execute("UPDATE senders SET status = 'retired' WHERE id = 'ZZTEST'")
    pg_conn.commit()
    pg_conn.execute("UPDATE senders SET status = 'active', issuer_id = %s WHERE id = 'ZZTEST'", (issuer,))  # fmt: skip
    pg_conn.commit()
    _rejected(pg_conn, "UPDATE senders SET issuer_id = NULL WHERE id = 'ZZTEST'")
    _rejected(pg_conn, "UPDATE senders SET issuer_id = 'no-such-bank' WHERE id = 'NWBANK'")


TEMPLATE = (
    "INSERT INTO sms_templates (id, senders, event_type, rail, funding_source, pattern, fields,"
    " origin, scrubbed_sample) VALUES (%s, %s, 'spend', 'card', 'credit_card', %s, %s,"
    " 'generated', 'Spent Rs.<AMOUNT> at ACME STORE')"
)


def test_unverified_sender_satisfies_the_template_senders_trigger(pg_conn):
    fields_map = Jsonb({"amount": {"group": "amt"}})
    with pytest.raises(psycopg.errors.ForeignKeyViolation, match="ZZTEST is not in the sender"):
        pg_conn.execute(TEMPLATE, ("zztest-spend-v1", ["ZZTEST"], "^Spent Rs\\.(?<amt>[0-9]+)", fields_map))  # fmt: skip
    pg_conn.rollback()
    pg_conn.execute(SENDER, ("ZZTEST", None, "ZZTEST", "unverified"))
    pg_conn.execute(TEMPLATE, ("zztest-spend-v1", ["ZZTEST"], "^Spent Rs\\.(?<amt>[0-9]+)", fields_map))  # fmt: skip
    # Sharing it (activation) is allowed while the sender is unverified (3.5).
    pg_conn.execute("UPDATE sms_templates SET status = 'active' WHERE id = 'zztest-spend-v1'")
    pg_conn.commit()
    row = pg_conn.execute("SELECT senders, status FROM sms_templates").fetchone()
    pg_conn.rollback()
    assert row == {"senders": ["ZZTEST"], "status": "active"}


# ---------------------------------------------------------------------------
# Stage result types (server-interfaces.md 4.2)
# ---------------------------------------------------------------------------


def test_discover_result_fields_and_stats():
    assert [f.name for f in fields(DiscoverResult)] == [
        "pages", "candidates", "matched_existing", "possible_duplicates", "not_listed",
        "issuer_identities", "sources_added", "calls", "partial_reason", "model_usage",
    ]  # fmt: skip
    usage = LLMUsage(calls=2, prompt_tokens=10, completion_tokens=5, cost_usd=0.01)
    result = DiscoverResult(pages=3, candidates=4, calls=2, partial_reason="call cap", model_usage=usage)  # fmt: skip
    stats = summarise_result(result)
    assert stats["candidates"] == 4 and stats["partial_reason"] == "call cap"
    assert stats["model_usage"] == {
        "calls": 2, "prompt_tokens": 10, "completion_tokens": 5, "reasoning_tokens": 0,
        "cost_usd": 0.01, "estimated_cost_usd": 0.0,
    }  # fmt: skip
    # Each result has its own usage object.
    assert DiscoverResult().model_usage is not DiscoverResult().model_usage


def test_fetch_stage_result_adds_the_politeness_counts():
    result = FetchStageResult(
        changed=[], unchanged=1, errors=0, skipped=2, signals=0,
        disallowed=1, backed_off=2, blocked=1, needs_render=3, requests=40,
        budget_reached="FETCH_MAX_PER_HOST",
    )  # fmt: skip
    assert isinstance(result, FetchResult)
    assert [f.name for f in fields(FetchStageResult)][5:] == [
        "disallowed", "backed_off", "blocked", "needs_render", "requests", "budget_reached",
        "stored_bytes", "robots_unreadable", "partial_reason", "robots_ignored",
        "sitemaps_walked", "sitemaps_failed", "sitemaps_left", "sitemap_pages_added",
        "sitemap_pages_left", "scrapingbee", "waiting_pages_left",
        "paid_pages_left",
    ]  # fmt: skip
    assert summarise_result(result) == {
        "changed": 0, "unchanged": 1, "errors": 0, "skipped": 2, "signals": 0,
        "disallowed": 1, "backed_off": 2, "blocked": 1, "needs_render": 3, "requests": 40,
        "budget_reached": "FETCH_MAX_PER_HOST", "stored_bytes": 0, "robots_unreadable": None,
        "partial_reason": None, "robots_ignored": 0,
        "sitemaps_walked": 0, "sitemaps_failed": 0, "sitemaps_left": 0, "sitemap_pages_added": 0,
        "sitemap_pages_left": 0, "scrapingbee": None, "waiting_pages_left": 0,
        "paid_pages_left": 0,
    }  # fmt: skip
    plain = FetchStageResult(changed=[], unchanged=0, errors=0, skipped=0, signals=0)
    assert plain.budget_reached is None and plain.requests == 0
