"""Identity facts (a bank or a card exists, staged by discover) in reconcile:
they wait for the owner whatever their tier, and nothing else is treated that way
(server-interfaces.md 4.4, the ``identity`` paragraph)."""

from __future__ import annotations

from datetime import UTC, date, datetime, timedelta

import pytest

from scraper.core.models import ExtractedFactRow
from scraper.reconcile import reconcile
from scraper.reconcile.stage import IDENTITY_DETAIL, decide, is_identity

NIGHT = date(2026, 12, 23)
TS = datetime(2026, 12, 22, tzinfo=UTC)
CARD = "nwb-zenith-credit"
VALUE = {
    "issuer_id": "nwb",
    "name": "Northwind Zenith Credit Card",
    "kind": "credit",
    "network": None,
    "product_url": None,
}
KEY = ("card_product", CARD, "identity")


def identity(
    id_: int,
    value: object = VALUE,
    *,
    tier: int = 2,
    status: str = "staging",
    verified: bool = True,
    entity_type: str = "card_product",
    entity_id: str = CARD,
    field: str = "identity",
) -> ExtractedFactRow:
    return ExtractedFactRow(
        id=id_, run_id=1, entity_type=entity_type, entity_id=entity_id, field=field, value=value,
        source_id=tier, tier=tier, effective_from=None, effective_to=None,
        citation_document_sha256="0" * 64, citation_page=1, citation_quote="q",
        citation_verified=verified, status=status, status_reason=None, review_decision=None,
        reviewed_at=None, review_note=None, published_at=TS if status == "published" else None,
        superseded_by=None, created_at=TS, updated_at=TS,
    )  # fmt: skip


def test_only_issuer_and_card_identity_count_as_identity() -> None:
    assert is_identity("issuer", "identity") and is_identity("card_product", "identity")
    assert not is_identity("card_product", "fees")
    assert not is_identity("benefit_rule", "identity")


@pytest.mark.parametrize("tier", [1, 2, 3])
def test_identity_goes_to_review_whatever_its_tier(tier: int) -> None:
    v = decide([identity(1, tier=tier)], {}, NIGHT)[1]
    assert (v.status, v.kind, v.existing_fact_id) == ("conflict", "needs_review", None)
    assert v.reason is not None and v.reason.startswith(IDENTITY_DETAIL)


def test_issuer_identity_goes_to_review_too() -> None:
    f = identity(1, {"name": "Tidewater Bank"}, entity_type="issuer", entity_id="tdw", tier=1)
    v = decide([f], {}, NIGHT)[1]
    assert (v.status, v.kind) == ("conflict", "needs_review")
    assert v.reason is not None and v.reason.startswith(IDENTITY_DETAIL)


def test_identity_that_repeats_the_published_one_is_unchanged() -> None:
    p = identity(10, status="published")
    v = decide([identity(1)], {KEY: [p]}, NIGHT)[1]
    assert (v.status, v.reason) == ("rejected", "unchanged")


def test_another_name_for_a_published_card_goes_to_review_as_a_rename() -> None:
    p = identity(10, status="published")
    renamed = dict(VALUE, name="Northwind Zenith Plus Credit Card")
    v = decide([identity(1, renamed)], {KEY: [p]}, NIGHT)[1]
    assert (v.status, v.kind, v.existing_fact_id) == ("conflict", "needs_review", 10)
    assert v.reason is not None and v.reason.startswith(IDENTITY_DETAIL) and "rename" in v.reason


def test_identity_with_an_unverified_quote_is_never_approvable_by_default() -> None:
    v = decide([identity(1, verified=False)], {}, NIGHT)[1]
    assert (v.status, v.kind) == ("conflict", "citation_not_found")
    assert v.reason is not None and v.reason.startswith(IDENTITY_DETAIL)


def test_the_same_identity_twice_in_one_night_asks_the_owner_once() -> None:
    v = decide([identity(1), identity(2), identity(3, dict(VALUE, network="visa"))], {}, NIGHT)
    assert (v[1].status, v[1].kind) == ("conflict", "needs_review")
    assert (v[2].status, v[2].reason) == ("rejected", "unchanged")
    assert (v[3].status, v[3].kind) == ("conflict", "needs_review")  # says something else


def test_identity_does_not_disturb_other_facts_of_the_entity() -> None:
    fees = identity(2, {"joining_paise": 0, "annual_paise": 0}, field="fees", tier=1)
    v = decide([identity(1, tier=1), fees], {}, NIGHT)
    assert v[1].status == "conflict" and v[2].status == "staging"


@pytest.mark.db
def test_reconcile_opens_one_identity_conflict_and_is_idempotent(world) -> None:
    run = world.run()
    fid = world.fact(
        run, {"name": "Zephyr Bank Ltd"}, field="identity", tier=2, quote="Zephyr Bank"
    )
    result = reconcile(world.conn, run)
    assert (result.auto_publishable, result.conflicts) == (0, 1)
    assert reconcile(world.conn, run).conflicts == 0
    [c] = world.rows("SELECT kind, detail, status FROM conflicts WHERE fact_id = %s", (fid,))
    assert (c["kind"], c["status"]) == ("needs_review", "open")
    assert c["detail"].startswith("identity")
    fact = world.row("extracted_facts", fid)
    assert (fact["status"], fact["status_reason"]) == ("conflict", "needs_review")


@pytest.mark.db
def test_identity_survives_a_changed_listing_page(world) -> None:
    """Discover stages an identity once, when it mints the card. If the page changes
    before reconcile runs, the fact must still reach the owner; other facts give way."""
    earlier = world.run(NIGHT - timedelta(days=1))
    kept = world.fact(earlier, {"name": "Zephyr Bank Ltd"}, field="identity", tier=2)
    dropped = world.fact(earlier, 20, tier=2)
    world.conn.execute(
        "UPDATE sources SET last_sha256 = %s WHERE id = %s",
        (world.add_document("the listing page, changed"), world.sources[2]),
    )
    world.conn.commit()
    reconcile(world.conn, world.run())
    assert world.row("extracted_facts", kept)["status"] == "conflict"
    gone = world.row("extracted_facts", dropped)
    assert (gone["status"], gone["status_reason"]) == ("rejected", "document_superseded")
