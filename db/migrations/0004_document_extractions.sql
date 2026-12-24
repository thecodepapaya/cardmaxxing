-- 0004_document_extractions.sql
-- Extraction state per document, and the 'partial' run status.
--
-- Fetch records a document as the source's current one (sources.last_sha256)
-- before extract runs, so "new in this run" cannot tell whether the document
-- was ever extracted: after a failed extract it would never be tried again.
-- This table records the outcome per source and document. A source's current
-- document with no row here, or with a 'failed' row below the attempt limit,
-- is still to be extracted (docs/specs/server-interfaces.md 4.4, extract).
--
-- destructive-ok: the DROP CONSTRAINT below only widens the allowed values of
-- pipeline_runs.status; the previous release never writes 'partial' and its
-- readers pass the status through as text.

CREATE TABLE document_extractions (
    source_id        bigint NOT NULL REFERENCES sources(id),
    document_sha256  text NOT NULL REFERENCES raw_documents(sha256),
    status           text NOT NULL CHECK (status IN ('succeeded', 'unreadable', 'failed')),
    -- Failures that count towards the limit. A provider outage does not count.
    attempts         integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    last_run_id      bigint REFERENCES pipeline_runs(id),
    last_error       text,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (source_id, document_sha256),
    CONSTRAINT document_extractions_error_present
        CHECK ((status = 'succeeded') = (last_error IS NULL))
);
CREATE TRIGGER document_extractions_updated_at BEFORE UPDATE ON document_extractions
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE document_extractions IS
    'Extract outcome per source and document; no row means never extracted';

-- Until now extract wrote all its facts in one transaction, so a document that
-- has facts was extracted completely.
INSERT INTO document_extractions (source_id, document_sha256, status, last_run_id)
SELECT source_id, citation_document_sha256, 'succeeded', max(run_id)
  FROM extracted_facts
 GROUP BY source_id, citation_document_sha256;

-- 'partial': every stage ran, but extract left documents for a later run.
ALTER TABLE pipeline_runs DROP CONSTRAINT pipeline_runs_status_check;
ALTER TABLE pipeline_runs ADD CONSTRAINT pipeline_runs_status_check
    CHECK (status IN ('running', 'succeeded', 'partial', 'failed'));
