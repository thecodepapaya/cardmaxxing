-- 0002_sources_text_hash.sql
-- Change detection for HTML sources.
--
-- raw_documents stays keyed by the sha256 of the exact bytes served (0001_init,
-- server-interfaces.md 4.4), so every citation points at exact bytes, and
-- sources.last_sha256 is the hash of the document the source's current facts
-- were extracted from.
--
-- HTML pages change bytes every night (timestamps, navigation, tokens) without
-- changing their content. For an HTML source the fetch stage also hashes the
-- page's normalised main text and records it here; a fetch counts as 'new'
-- only when this text hash changes. It is used for nothing else. NULL for PDF
-- sources (their bytes decide) and for sources not yet fetched.

ALTER TABLE sources
    ADD COLUMN last_text_sha256 text
        CHECK (last_text_sha256 IS NULL OR last_text_sha256 ~ '^[0-9a-f]{64}$');

COMMENT ON COLUMN sources.last_text_sha256 IS
    'HTML only: sha256 of the normalised main text of the last new document; decides new vs unchanged';
