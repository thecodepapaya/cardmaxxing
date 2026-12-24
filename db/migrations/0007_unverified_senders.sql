-- 0007_unverified_senders.sql
-- Senders nobody has verified yet (decisions.md P38).
--
-- The API now writes a template for a sender header it has never seen, under
-- the unchanged scrub rules, rate limit and daily cap. It records the header
-- as a senders row with status 'unverified' and no issuer, and nothing about
-- who asked. The owner later assigns it to an issuer (it becomes 'active') or
-- retires it on the review page. Only 'active' rows go into a snapshot, as
-- before.
--
-- The trigger that requires every entry of sms_templates.senders to exist in
-- senders (0001, sms_templates_versioning) is unchanged: it asks only that the
-- row exists, so an unverified row satisfies it.
--
-- No data is changed.
--
-- Contract: docs/specs/server-interfaces.md 3.4 (step 6), 3.5 and 6.
--
-- destructive-ok: the status CHECK is only replaced by a wider one, and NOT
-- NULL on issuer_id is replaced by a CHECK that still demands an issuer for
-- every 'active' row, the only rows a snapshot carries. Only the new API writes
-- a row without an issuer: with status 'unverified', or 'retired' when the
-- owner retires such a row before assigning it.

ALTER TABLE senders DROP CONSTRAINT senders_status_check;
ALTER TABLE senders ADD CONSTRAINT senders_status_check
    CHECK (status IN ('active', 'retired', 'unverified'));

ALTER TABLE senders
    ALTER COLUMN issuer_id DROP NOT NULL,
    ADD CONSTRAINT senders_issuer_unless_unverified
        CHECK (issuer_id IS NOT NULL OR status IN ('unverified', 'retired'));

-- The review page lists what waits.
CREATE INDEX senders_unverified_idx ON senders (created_at) WHERE status = 'unverified';

COMMENT ON COLUMN senders.status IS
    'active: in the snapshot; retired: refused; unverified: recorded by template generation, waits for the owner';
COMMENT ON COLUMN senders.issuer_id IS
    'NULL only for an unverified sender, or one retired before it was assigned (senders_issuer_unless_unverified)';
