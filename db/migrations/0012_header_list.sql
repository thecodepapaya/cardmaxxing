-- 0012_header_list.sql
-- The nightly refresh of the operators' list of SMS headers (decisions.md D111).
--
--   * header_list: one row, the newest list the scraper's `headers` stage accepted: which
--     file it was, and the two data pack parts made from it. The list itself is never
--     stored. No row: the parts committed in data/pack/ are in force.
--
-- Only an accepted list is written here. A refused one changes nothing and is reported in
-- pipeline_runs.stats, so it is looked at again the next night.
--
-- Additive; no data is changed. The previous release neither reads nor writes this.
--
-- Contract: docs/specs/server-interfaces.md 4.4 ("headers") and 6.

CREATE TABLE header_list (
    id             boolean PRIMARY KEY DEFAULT true
                       CONSTRAINT header_list_one_row CHECK (id),
    file_name      text NOT NULL,
    file_size      bigint NOT NULL CHECK (file_size > 0),
    file_sha256    text NOT NULL CHECK (file_sha256 ~ '^[0-9a-f]{64}$'),
    as_on          date NOT NULL,
    row_count      integer NOT NULL CHECK (row_count > 0),
    inputs_sha256  text NOT NULL CHECK (inputs_sha256 ~ '^[0-9a-f]{64}$'),
    bank_senders   bytea NOT NULL CHECK (octet_length(bank_senders) > 0),
    sender_headers bytea NOT NULL CHECK (octet_length(sender_headers) > 0),
    checked_on     date NOT NULL,
    accepted_at    timestamptz NOT NULL DEFAULT now(),
    changed_at     timestamptz NOT NULL DEFAULT now()
);

COMMENT ON TABLE header_list IS
    'The newest accepted header list: one row; the list itself is not kept';
COMMENT ON COLUMN header_list.file_name IS
    'As the site named the download; empty when it gave no name';
COMMENT ON COLUMN header_list.as_on IS
    'The date of the list. A part whose content did not change keeps its own, older date';
COMMENT ON COLUMN header_list.checked_on IS
    'The night the file was last downloaded and hashed; a file of the same size is taken for the same for a week';
COMMENT ON COLUMN header_list.inputs_sha256 IS
    'The class rules, the issuer aliases and the derivation the parts were made with';
COMMENT ON COLUMN header_list.changed_at IS 'When a part last changed';
