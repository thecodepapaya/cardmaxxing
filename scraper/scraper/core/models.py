"""Typed models shared by the stages.

Two groups:

1. The pipeline types of docs/specs/server-interfaces.md section 4.2 (Run,
   ChangedDocument, Citation, ExtractedFact and the stage result types).
2. One frozen dataclass per table the scraper reads or writes in
   db/migrations/0001_init.sql (``*Row``). Field names and order equal the
   column names and order, so ``psycopg.rows.class_row(SourceRow)`` works and a
   test checks every model against the live schema.

jsonb columns arrive as Python objects (dict, list, str, number, bool, None);
bytea arrives as bytes; date/timestamptz as date/datetime.
"""

from __future__ import annotations

from dataclasses import asdict, dataclass, fields, is_dataclass
from datetime import date, datetime
from typing import Any, Literal

# ---------------------------------------------------------------------------
# Pipeline types (server-interfaces.md 4.2)
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class Run:
    id: int
    run_date: date  # the night, Asia/Kolkata


@dataclass(frozen=True)
class ChangedDocument:
    source_id: int
    sha256: str
    tier: int


@dataclass(frozen=True)
class Citation:
    document_sha256: str
    page: int | None
    quote: str


@dataclass(frozen=True)
class ExtractedFact:
    entity_type: str
    entity_id: str
    field: str
    value: Any  # JSON-serialisable; shape per catalog-schema.md
    effective_from: date | None
    effective_to: date | None
    citation: Citation
    # Spend-category terms the document names for a benefit_rule that match no
    # spend_categories key: (list, term) with list "eligible" or "excluded".
    # Such a fact goes to review (server-interfaces.md 4.4, extract).
    unmapped_categories: tuple[tuple[str, str], ...] = ()


@dataclass(frozen=True)
class FetchResult:
    changed: list[ChangedDocument]
    unchanged: int
    errors: int
    skipped: int
    signals: int


@dataclass(frozen=True)
class ExtractResult:
    fact_ids: list[int]
    dropped_uncited: int
    unverified: int


@dataclass(frozen=True)
class ReconcileResult:
    auto_publishable: int
    conflicts: int
    unchanged: int  # rejected as nothing new, wording-only differences included
    duplicate_benefits: int = 0  # conflicts that are a second series of a known benefit
    released_conflicts: int = 0  # old conflicts closed, their facts decided again
    rekeyed_lounges: int = 0  # facts moved to the lounge id with terminal and zone


@dataclass(frozen=True)
class PublishResult:
    published: int
    superseded: int
    rejected: int
    ledger_ids: list[int]
    withdrawn: int = 0  # published duplicates of a benefit taken back for review


@dataclass(frozen=True)
class LoungeMergeResult:
    lounges_added: int
    aliases_added: int
    ambiguous: int
    unlinked_card_programmes: int = 0  # links left out: their rule series is not published


@dataclass(frozen=True)
class SnapshotResult:
    version: int
    sha256: str
    key_id: str


def summarise_result(result: Any) -> Any:
    """Turn a stage result into a small JSON-able dict for pipeline_runs.stats.

    Lists become their length, so the stats column stays small; anything that
    is not a dataclass is returned as is (None stays None).
    """
    if result is None or not is_dataclass(result) or isinstance(result, type):
        return result
    out: dict[str, Any] = {}
    for f in fields(result):
        value = getattr(result, f.name)
        if isinstance(value, list | tuple):
            out[f.name] = len(value)
        elif is_dataclass(value) and not isinstance(value, type):
            out[f.name] = asdict(value)
        else:
            out[f.name] = value
    return out


# ---------------------------------------------------------------------------
# Row models (db/migrations/0001_init.sql)
# ---------------------------------------------------------------------------

FactStatus = Literal["staging", "published", "conflict", "rejected", "superseded"]
FetchOutcome = Literal["new", "unchanged", "error", "skipped"]
RunStatus = Literal["running", "succeeded", "partial", "failed"]
ExtractionStatus = Literal["succeeded", "unreadable", "failed"]
ConflictKind = Literal[
    "lower_tier_disagrees",
    "same_tier_disagrees",
    "higher_tier_disagrees",
    "citation_not_found",
    "needs_review",
    "lounge_match_ambiguous",
]
ChangeKind = Literal[
    "added", "changed", "corrected", "withdrawn", "snapshot_rollback",
    "owner_confirmed", "owner_rejected", "owner_cleared",
]  # fmt: skip
LedgerReason = Literal[
    "auto_publish_tier1", "review_approved", "duplicate_benefit", "snapshot_rollback",
    "owner_review",
]  # fmt: skip
SourceType = Literal[
    "issuer_document", "issuer_page", "network_page", "lounge_programme_page", "community"
]

# Tier fixed by source type (sources_tier_matches_type).
SOURCE_TYPE_TIER: dict[str, int] = {
    "issuer_document": 1,
    "issuer_page": 2,
    "network_page": 3,
    "lounge_programme_page": 3,
    "community": 4,
}

# Cadence in days (server-interfaces.md 4.4, fetch).
CADENCE_DAYS: dict[str, int] = {"daily": 1, "weekly": 7, "monthly": 30}


@dataclass(frozen=True)
class IssuerRow:
    id: str
    name: str
    short_name: str
    country: str
    website: str | None
    created_at: datetime
    updated_at: datetime


@dataclass(frozen=True)
class CardProductRow:
    id: str
    issuer_id: str
    name: str
    short_name: str | None
    card_kind: Literal["credit", "debit"]
    network: Literal["visa", "mastercard", "rupay", "amex", "diners"]
    digital_only: bool
    upi_capable: bool
    co_brand: str | None
    aliases: list[str]
    status: Literal["active", "discontinued"]
    created_at: datetime
    updated_at: datetime


@dataclass(frozen=True)
class LoungeProgrammeRow:
    id: str
    name: str
    operator: Literal["visa", "mastercard", "rupay", "amex", "diners", "aggregator", "issuer"]
    website: str | None
    created_at: datetime
    updated_at: datetime


@dataclass(frozen=True)
class LoungeRow:
    id: str
    kind: Literal["airport", "railway"]
    location_code: str
    location_name: str
    city: str | None
    country: str
    terminal: str | None
    zone: Literal["domestic", "international"] | None
    name: str
    normalised_name: str
    status: Literal["active", "closed"]
    created_at: datetime
    updated_at: datetime


@dataclass(frozen=True)
class SourceRow:
    id: int
    url: str
    tier: int
    source_type: SourceType
    format: Literal["pdf", "html"]
    cadence: Literal["daily", "weekly", "monthly"]
    issuer_id: str | None
    card_product_id: str | None
    programme_id: str | None
    description: str | None
    active: bool
    last_fetched_at: datetime | None
    last_changed_at: datetime | None
    last_sha256: str | None
    created_at: datetime
    updated_at: datetime
    last_text_sha256: str | None  # 0002_sources_text_hash


@dataclass(frozen=True)
class RawDocumentRow:
    sha256: str
    content: bytes
    content_type: str
    byte_size: int
    first_seen_at: datetime


@dataclass(frozen=True)
class RawDocumentPageRow:
    document_sha256: str
    page_no: int
    text: str


@dataclass(frozen=True)
class PipelineRunRow:
    id: int
    run_date: date
    status: RunStatus
    started_at: datetime
    finished_at: datetime | None
    stats: dict[str, Any]
    error: str | None


@dataclass(frozen=True)
class SourceFetchRow:
    id: int
    run_id: int
    source_id: int
    fetched_at: datetime
    outcome: FetchOutcome
    http_status: int | None
    document_sha256: str | None
    error: str | None


@dataclass(frozen=True)
class DocumentExtractionRow:
    source_id: int
    document_sha256: str
    status: ExtractionStatus
    attempts: int
    last_run_id: int | None
    last_error: str | None
    created_at: datetime
    updated_at: datetime


@dataclass(frozen=True)
class ExtractedFactRow:
    id: int
    run_id: int
    entity_type: str
    entity_id: str
    field: str
    value: Any
    source_id: int
    tier: int
    effective_from: date | None
    effective_to: date | None
    citation_document_sha256: str
    citation_page: int | None
    citation_quote: str
    citation_verified: bool
    status: FactStatus
    status_reason: str | None
    review_decision: Literal["approved", "rejected"] | None
    reviewed_at: datetime | None
    review_note: str | None
    published_at: datetime | None
    superseded_by: int | None
    created_at: datetime
    updated_at: datetime

    @property
    def citation(self) -> Citation:
        return Citation(self.citation_document_sha256, self.citation_page, self.citation_quote)


@dataclass(frozen=True)
class ConflictRow:
    id: int
    run_id: int
    fact_id: int
    existing_fact_id: int | None
    kind: ConflictKind
    detail: str | None
    status: Literal["open", "resolved"]
    resolution: Literal["accept_new", "keep_existing"] | None
    resolved_at: datetime | None
    resolution_note: str | None
    created_at: datetime


@dataclass(frozen=True)
class LoungeAliasRow:
    id: int
    lounge_id: str
    programme_id: str | None
    source_id: int | None
    raw_name: str
    location_code: str
    raw_terminal: str | None
    normalised_name: str
    match_method: Literal["exact", "normalised", "manual"]
    created_at: datetime


@dataclass(frozen=True)
class ProgrammeLoungeRow:
    id: int
    programme_id: str
    lounge_id: str
    effective_from: date | None
    effective_to: date | None
    fact_id: int | None
    created_at: datetime
    owner_decision: str | None  # 'confirmed' | 'rejected' (0003, owner review)
    owner_decided_at: datetime | None
    owner_decided_by: str | None  # 'owner-review'


@dataclass(frozen=True)
class CardProgrammeRow:
    id: int
    card_product_id: str
    programme_id: str
    rule_series: str | None
    effective_from: date | None
    effective_to: date | None
    fact_id: int | None
    created_at: datetime
    owner_decision: str | None  # 'confirmed' | 'rejected' (0003, owner review)
    owner_decided_at: datetime | None
    owner_decided_by: str | None  # 'owner-review'


@dataclass(frozen=True)
class CatalogSnapshotRow:
    version: int
    schema_version: int
    content: bytes
    size_bytes: int
    sha256: str
    algorithm: str
    signature: str
    key_id: str
    changelog: list[Any]
    run_id: int | None
    rollback_of: int | None
    created_at: datetime


@dataclass(frozen=True)
class ChangeLedgerRow:
    id: int
    night: date
    run_id: int | None
    change_kind: ChangeKind
    reason: LedgerReason
    entity_type: str | None
    entity_id: str | None
    field: str | None
    old_value: Any
    new_value: Any
    effective_from: date | None
    effective_to: date | None
    fact_id: int | None
    previous_fact_id: int | None
    source_id: int | None
    tier: int | None
    citation_document_sha256: str | None
    citation_page: int | None
    citation_quote: str | None
    note: str | None
    snapshot_version: int | None
    created_at: datetime


@dataclass(frozen=True)
class SenderRow:
    id: str
    issuer_id: str
    display_name: str
    kind: Literal["transactional", "service", "promotional"]
    status: Literal["active", "retired"]
    created_at: datetime
    updated_at: datetime


@dataclass(frozen=True)
class SeedDocumentRow:
    """The document a seed lounge list was transcribed from (0003; written by seeds only)."""

    source_id: int
    document_sha256: str
    retrieved_at: datetime
    created_at: datetime


# Table name -> row model. Used by db.select_rows and by the schema test.
ROW_MODELS: dict[str, type] = {
    "issuers": IssuerRow,
    "card_products": CardProductRow,
    "lounge_programmes": LoungeProgrammeRow,
    "lounges": LoungeRow,
    "sources": SourceRow,
    "raw_documents": RawDocumentRow,
    "raw_document_pages": RawDocumentPageRow,
    "pipeline_runs": PipelineRunRow,
    "source_fetches": SourceFetchRow,
    "document_extractions": DocumentExtractionRow,
    "extracted_facts": ExtractedFactRow,
    "conflicts": ConflictRow,
    "lounge_aliases": LoungeAliasRow,
    "programme_lounges": ProgrammeLoungeRow,
    "card_programmes": CardProgrammeRow,
    "catalog_snapshots": CatalogSnapshotRow,
    "change_ledger": ChangeLedgerRow,
    "senders": SenderRow,
    "seed_documents": SeedDocumentRow,
}
