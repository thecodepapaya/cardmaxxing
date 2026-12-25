-- 0014_same_lounge.sql
-- What the owner says of a found lounge list or room (decisions.md D108, P86;
-- docs/specs/lounges-and-benefits.md section 6).
--
--   * lounge_programmes.same_as: a found list that is really this other list. The row stays
--     'rejected' and keeps the name and label its document prints, so the next reading of the
--     document finds it by them, files what it reads under the other list, and mints nothing.
--   * lounges.same_as: a room that proved to be this other room. The row stays 'closed', so
--     its id is never used again, and a list that prints its name leads to the other room.

ALTER TABLE lounge_programmes
    ADD COLUMN same_as text REFERENCES lounge_programmes(id),
    ADD CONSTRAINT lounge_programmes_same_as_check
        CHECK (same_as IS NULL OR (same_as <> id AND lifecycle = 'rejected'));

ALTER TABLE lounges
    ADD COLUMN same_as text REFERENCES lounges(id),
    ADD CONSTRAINT lounges_same_as_check
        CHECK (same_as IS NULL OR (same_as <> id AND status = 'closed'));

COMMENT ON COLUMN lounge_programmes.same_as IS
    'The list this found one is, as the owner said; NULL otherwise';
COMMENT ON COLUMN lounges.same_as IS
    'The room this one proved to be, as the owner said; NULL otherwise';
