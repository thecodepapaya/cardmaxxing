-- 0009_pack.sql
-- The data pack: one signed manifest and its parts (decisions.md D105).
--
--   * pack_parts: the bytes of each part, by their SHA-256.
--   * packs: the signed file of each pack, exactly as the API serves it.
--   * pack_contents: which parts a pack names.
--
-- Written only by the scraper's pack stage. A catalog snapshot is no longer
-- signed by itself, so its signature and key_id may be null from now on.
--
-- Contract: docs/specs/data-pack.md section 5.
--
-- destructive-ok: only two NOT NULL constraints go. The previous release still
-- writes both columns and reads every row that has them. It answers 500 for a
-- snapshot stored without a signature, until its own next one; phones keep
-- what they have meanwhile.

CREATE TABLE pack_parts (
    sha256     text PRIMARY KEY,
    name       text NOT NULL,
    content    bytea NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK (sha256 = encode(sha256(content), 'hex'))
);

CREATE TABLE packs (
    version    bigint PRIMARY KEY CHECK (version >= 1),
    signed     bytea NOT NULL,          -- the signed file, exactly as served
    key_id     text NOT NULL,
    run_id     bigint REFERENCES pipeline_runs(id),
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE pack_contents (
    version bigint  NOT NULL REFERENCES packs(version) ON DELETE CASCADE,
    name    text    NOT NULL,
    format  integer NOT NULL,
    sha256  text    NOT NULL REFERENCES pack_parts(sha256),
    PRIMARY KEY (version, name, format)
);

ALTER TABLE catalog_snapshots
    ALTER COLUMN signature DROP NOT NULL,
    ALTER COLUMN key_id DROP NOT NULL;
