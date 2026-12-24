-- 0005_duplicate_benefits_lounge_zone.sql
-- Ledger rows for withdrawn duplicate benefits, and zone in a lounge's identity.
--
-- The scraper's publish stage takes back a published benefit rule that repeats
-- another published series of the same product (docs/specs/server-interfaces.md
-- 4.4, publish). The fact goes to review and the ledger records it: change_kind
-- 'withdrawn', reason 'duplicate_benefit', new_value JSON null.
--
-- An airport can have a domestic and an international lounge of one name in one
-- terminal, so the zone is part of what makes a lounge unique.
--
-- No data is changed here; the next scraper run does that.
--
-- destructive-ok: the constraints are only replaced by wider ones and the unique
-- index by a finer one, so every row the previous release writes stays valid. Its
-- readers print change_kind and reason as text and tell lounges apart by id.

ALTER TABLE change_ledger DROP CONSTRAINT change_ledger_change_kind_check;
ALTER TABLE change_ledger ADD CONSTRAINT change_ledger_change_kind_check CHECK (change_kind IN
    ('added', 'changed', 'corrected', 'withdrawn', 'snapshot_rollback',
     'owner_confirmed', 'owner_rejected', 'owner_cleared'));

ALTER TABLE change_ledger DROP CONSTRAINT change_ledger_reason_check;
ALTER TABLE change_ledger ADD CONSTRAINT change_ledger_reason_check CHECK (reason IN
    ('auto_publish_tier1', 'review_approved', 'duplicate_benefit', 'snapshot_rollback',
     'owner_review'));

ALTER TABLE change_ledger ADD CONSTRAINT ledger_withdrawn_reason CHECK (
    (change_kind = 'withdrawn') = (reason = 'duplicate_benefit'));

DROP INDEX lounges_identity_uq;
CREATE UNIQUE INDEX lounges_identity_uq
    ON lounges (kind, location_code, coalesce(terminal, ''), coalesce(zone, ''), normalised_name);
