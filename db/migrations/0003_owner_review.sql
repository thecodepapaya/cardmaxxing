-- 0003_owner_review.sql
-- Owner review of seeded lounge data (decisions.md D68).
--
-- Seeded programme_lounges rows have no fact behind them (fact_id NULL), so the
-- snapshot used to leave them out. The owner can now confirm or reject such a
-- row on the internal review page, and can set and confirm which programme a
-- card's lounge rule series is spent at (card_programmes). A confirmed row is
-- published; nothing unconfirmed is. Nothing here fakes a scraped fact:
--
--   * owner_decision / owner_decided_at / owner_decided_by record the owner's
--     decision on the row itself. Only rows with fact_id NULL take a decision
--     (the review page enforces it). A confirmed row that later gets an agreeing
--     fact keeps its decision as history; the fact's citation then wins.
--   * seed_documents records which document a seed list was transcribed from:
--     the sha256 of the bytes read and when they were read. A confirmed seeded
--     lounge row is cited from that record (the alias's raw name is the quote;
--     server-interfaces.md 4.4, snapshot).
--   * change_ledger gains reason 'owner_review' with change kinds
--     owner_confirmed, owner_rejected and owner_cleared. Those rows have no
--     fact, source or citation; they are what makes the next nightly build
--     publish a new snapshot version.
--   * conflicts gain kind 'owner_review_disagrees': a published fact that
--     disagrees with an owner decision is held for review, never applied
--     silently and never silently dropped.
--
-- Contract: docs/specs/server-interfaces.md 3.5, 4.4 and 5.

-- ---------------------------------------------------------------------------
-- Seed documents
-- ---------------------------------------------------------------------------

-- One row per source document a seed list was transcribed from. Written by
-- seeds only (db/seeds/0210_lounge_seed_documents.sql). The scraper never
-- stored these bytes; document_sha256 is the hash recorded when the list was
-- read, so a citation built from it is labelled as such in the ledger.
CREATE TABLE seed_documents (
    source_id        bigint PRIMARY KEY REFERENCES sources(id),
    document_sha256  text NOT NULL CHECK (document_sha256 ~ '^[0-9a-f]{64}$'),
    retrieved_at     timestamptz NOT NULL,
    created_at       timestamptz NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------------------
-- Owner decisions on link rows
-- ---------------------------------------------------------------------------

ALTER TABLE programme_lounges
    ADD COLUMN owner_decision   text CHECK (owner_decision IN ('confirmed', 'rejected')),
    ADD COLUMN owner_decided_at timestamptz,
    ADD COLUMN owner_decided_by text CHECK (owner_decided_by = 'owner-review'),
    ADD CONSTRAINT programme_lounges_owner_complete CHECK (
        (owner_decision IS NULL) = (owner_decided_at IS NULL)
        AND (owner_decision IS NULL) = (owner_decided_by IS NULL));

ALTER TABLE card_programmes
    ADD COLUMN owner_decision   text CHECK (owner_decision IN ('confirmed', 'rejected')),
    ADD COLUMN owner_decided_at timestamptz,
    ADD COLUMN owner_decided_by text CHECK (owner_decided_by = 'owner-review'),
    ADD CONSTRAINT card_programmes_owner_complete CHECK (
        (owner_decision IS NULL) = (owner_decided_at IS NULL)
        AND (owner_decision IS NULL) = (owner_decided_by IS NULL));

COMMENT ON COLUMN programme_lounges.owner_decision IS
    'Owner review of a row with no fact: confirmed (published, cited from seed_documents) or rejected (never published)';
COMMENT ON COLUMN card_programmes.owner_decision IS
    'Owner review of a row with no fact: confirmed (published with its rule series'' citations) or rejected';

-- ---------------------------------------------------------------------------
-- Change ledger: owner review rows
-- ---------------------------------------------------------------------------

ALTER TABLE change_ledger DROP CONSTRAINT change_ledger_change_kind_check;
ALTER TABLE change_ledger ADD CONSTRAINT change_ledger_change_kind_check CHECK (change_kind IN
    ('added', 'changed', 'corrected', 'snapshot_rollback',
     'owner_confirmed', 'owner_rejected', 'owner_cleared'));

ALTER TABLE change_ledger DROP CONSTRAINT change_ledger_reason_check;
ALTER TABLE change_ledger ADD CONSTRAINT change_ledger_reason_check CHECK (reason IN
    ('auto_publish_tier1', 'review_approved', 'snapshot_rollback', 'owner_review'));

-- Owner review rows name the entity and the new state but cite no fact.
ALTER TABLE change_ledger DROP CONSTRAINT ledger_fact_change_complete;
ALTER TABLE change_ledger ADD CONSTRAINT ledger_fact_change_complete CHECK (
    change_kind = 'snapshot_rollback'
    OR (reason = 'owner_review'
        AND entity_type IS NOT NULL AND entity_id IS NOT NULL AND field IS NOT NULL
        AND new_value IS NOT NULL AND fact_id IS NULL AND previous_fact_id IS NULL
        AND source_id IS NULL AND tier IS NULL AND citation_document_sha256 IS NULL)
    OR (reason <> 'owner_review'
        AND entity_type IS NOT NULL AND entity_id IS NOT NULL AND field IS NOT NULL
        AND new_value IS NOT NULL AND fact_id IS NOT NULL AND source_id IS NOT NULL
        AND tier IS NOT NULL AND citation_document_sha256 IS NOT NULL
        AND citation_quote IS NOT NULL));

ALTER TABLE change_ledger DROP CONSTRAINT ledger_kind_reason;
ALTER TABLE change_ledger ADD CONSTRAINT ledger_kind_reason CHECK (
    (change_kind = 'snapshot_rollback') = (reason = 'snapshot_rollback')
    AND (change_kind IN ('owner_confirmed', 'owner_rejected', 'owner_cleared')) = (reason = 'owner_review'));

-- ---------------------------------------------------------------------------
-- Conflicts: a fact that disagrees with an owner decision
-- ---------------------------------------------------------------------------

-- detail starts with '<table>:<row id>;' (programme_lounges or card_programmes),
-- which the review page uses to apply the fact when the reviewer accepts it.
ALTER TABLE conflicts DROP CONSTRAINT conflicts_kind_check;
ALTER TABLE conflicts ADD CONSTRAINT conflicts_kind_check CHECK (kind IN
    ('lower_tier_disagrees', 'same_tier_disagrees', 'higher_tier_disagrees',
     'citation_not_found', 'needs_review', 'lounge_match_ambiguous',
     'owner_review_disagrees'));
