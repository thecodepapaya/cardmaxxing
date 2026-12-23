-- 0001_init.sql
-- Initial schema for the card catalog, the nightly scraping pipeline,
-- the change ledger, the lounge database, the sender registry, SMS templates
-- and signed catalog snapshots.
--
-- Contract: docs/specs/server-interfaces.md (who reads and writes each table).
-- Shapes owned by other specs:
--   * extracted_facts.value, catalog_snapshots.content/changelog -> docs/specs/catalog-schema.md
--     (jsonb/bytea, not constrained here)
--   * sms_templates: one column per property of the template object in
--     docs/specs/template-format.md; fields is jsonb validated by the API
--
-- The Go API's migration runner applies this file inside one transaction, so
-- nothing here may need to run outside a transaction.
--
-- No table holds personal data. template_generation_requests holds only text
-- the phone has already scrubbed, and a database CHECK rejects any run of four
-- or more digits as a backstop.

CREATE EXTENSION IF NOT EXISTS btree_gist;  -- exclusion constraints over (text, daterange)

-- ---------------------------------------------------------------------------
-- Shared trigger functions
-- ---------------------------------------------------------------------------

CREATE FUNCTION set_updated_at() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    NEW.updated_at := now();
    RETURN NEW;
END;
$$;

CREATE FUNCTION forbid_delete() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% rows are never deleted', TG_TABLE_NAME
        USING ERRCODE = 'restrict_violation';
END;
$$;

-- ---------------------------------------------------------------------------
-- Issuers and card products
-- ---------------------------------------------------------------------------

-- Catalog entity ids are stable lowercase slugs (e.g. 'example-bank'), because
-- they appear in published snapshots and must not change between nights. The
-- id pattern and the enums below match docs/specs/catalog.schema.json.
CREATE TABLE issuers (
    id          text PRIMARY KEY CHECK (id ~ '^[a-z0-9][a-z0-9._-]{0,79}$'),
    name        text NOT NULL UNIQUE CHECK (length(btrim(name)) > 0),
    -- Required: the snapshot's issuer.short_name is required (catalog.schema.json).
    short_name  text NOT NULL CHECK (length(short_name) BETWEEN 1 AND 24),
    country     char(2) NOT NULL DEFAULT 'IN' CHECK (country ~ '^[A-Z]{2}$'),
    website     text CHECK (website IS NULL OR website ~ '^https?://'),
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now()
);
CREATE TRIGGER issuers_updated_at BEFORE UPDATE ON issuers
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- One row per product and network. A card sold on two networks is two rows.
-- Benefits, fees and other rules are NOT columns: they are dated, cited
-- facts in extracted_facts (entity_type = 'card_product').
CREATE TABLE card_products (
    id            text PRIMARY KEY CHECK (id ~ '^[a-z0-9][a-z0-9._-]{0,79}$'),
    issuer_id     text NOT NULL REFERENCES issuers(id),
    name          text NOT NULL CHECK (length(btrim(name)) > 0),
    -- Required, printed in benefit explanations (catalog.schema.json product.short_name).
    short_name    text NOT NULL CHECK (length(short_name) BETWEEN 1 AND 40),
    card_kind     text NOT NULL CHECK (card_kind IN ('credit', 'debit')),
    network       text NOT NULL CHECK (network IN ('visa', 'mastercard', 'rupay', 'amex', 'diners')),
    digital_only  boolean NOT NULL DEFAULT false,
    upi_capable   boolean NOT NULL DEFAULT false,   -- RuPay credit on UPI
    co_brand      text,
    -- Other names for the mapping picker (snapshot product.aliases).
    aliases       text[] NOT NULL DEFAULT '{}' CHECK (array_position(aliases, NULL) IS NULL),
    status        text NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'discontinued')),
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (issuer_id, name, network)
);
CREATE INDEX card_products_issuer_idx ON card_products (issuer_id);
CREATE TRIGGER card_products_updated_at BEFORE UPDATE ON card_products
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- ---------------------------------------------------------------------------
-- Lounge programmes and lounges (created before sources, which may point at a programme)
-- ---------------------------------------------------------------------------

CREATE TABLE lounge_programmes (
    id              text PRIMARY KEY CHECK (id ~ '^[a-z0-9][a-z0-9._-]{0,79}$'),
    name            text NOT NULL UNIQUE CHECK (length(btrim(name)) > 0),
    operator        text NOT NULL CHECK (operator IN
                        ('visa', 'mastercard', 'rupay', 'amex', 'diners', 'aggregator', 'issuer')),
    website         text CHECK (website IS NULL OR website ~ '^https?://'),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now()
);
CREATE TRIGGER lounge_programmes_updated_at BEFORE UPDATE ON lounge_programmes
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The merged lounge database. Identity is (kind, location code,
-- terminal, normalised name); see lounge_aliases for how provider lists map in.
CREATE TABLE lounges (
    id               text PRIMARY KEY CHECK (id ~ '^[a-z0-9][a-z0-9._-]{0,79}$'),
    kind             text NOT NULL CHECK (kind IN ('airport', 'railway')),
    -- IATA code for airports, Indian Railways station code for stations.
    location_code    text NOT NULL CHECK (location_code ~ '^[A-Z]{2,5}$'),
    location_name    text NOT NULL CHECK (length(btrim(location_name)) > 0),
    -- Required by the snapshot (catalog.schema.json lounge.city).
    city             text NOT NULL CHECK (length(btrim(city)) > 0),
    country          char(2) NOT NULL DEFAULT 'IN' CHECK (country ~ '^[A-Z]{2}$'),
    -- Normalised terminal label such as 'T1'; NULL when there is one terminal or it is unknown.
    terminal         text CHECK (terminal IS NULL OR terminal ~ '^[A-Z0-9]{1,8}$'),
    -- Set for every airport lounge, NULL for every railway lounge (catalog-schema.md
    -- cross-reference rule 8).
    zone             text CHECK (zone IN ('domestic', 'international')),
    name             text NOT NULL CHECK (length(btrim(name)) > 0),
    normalised_name  text NOT NULL CHECK (normalised_name ~ '^[a-z0-9]+( [a-z0-9]+)*$'),
    status           text NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'closed')),
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT lounges_zone_iff_airport CHECK ((kind = 'airport') = (zone IS NOT NULL))
);
CREATE UNIQUE INDEX lounges_identity_uq
    ON lounges (kind, location_code, coalesce(terminal, ''), normalised_name);
CREATE INDEX lounges_location_idx ON lounges (location_code);
CREATE TRIGGER lounges_updated_at BEFORE UPDATE ON lounges
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- ---------------------------------------------------------------------------
-- Sources and raw documents
-- ---------------------------------------------------------------------------

-- Authority tier is fixed by source type:
--   1 issuer_document          issuer PDFs: terms, key-terms documents, lounge lists
--   2 issuer_page              issuer product web pages
--   3 network_page             card network pages
--   3 lounge_programme_page    lounge programme pages
--   4 community                "something changed" signal only, never data
CREATE TABLE sources (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    url              text NOT NULL UNIQUE CHECK (url ~ '^https?://'),
    tier             smallint NOT NULL CHECK (tier BETWEEN 1 AND 4),
    source_type      text NOT NULL CHECK (source_type IN
                         ('issuer_document', 'issuer_page', 'network_page',
                          'lounge_programme_page', 'community')),
    format           text NOT NULL CHECK (format IN ('pdf', 'html')),
    cadence          text NOT NULL DEFAULT 'daily' CHECK (cadence IN ('daily', 'weekly', 'monthly')),
    issuer_id        text REFERENCES issuers(id),
    card_product_id  text REFERENCES card_products(id),
    programme_id     text REFERENCES lounge_programmes(id),
    description      text,
    active           boolean NOT NULL DEFAULT true,
    last_fetched_at  timestamptz,
    last_changed_at  timestamptz,
    last_sha256      text CHECK (last_sha256 IS NULL OR last_sha256 ~ '^[0-9a-f]{64}$'),
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT sources_tier_matches_type CHECK (
           (source_type = 'issuer_document'                          AND tier = 1)
        OR (source_type = 'issuer_page'                              AND tier = 2)
        OR (source_type IN ('network_page', 'lounge_programme_page') AND tier = 3)
        OR (source_type = 'community'                                AND tier = 4))
);
CREATE INDEX sources_active_idx ON sources (cadence) WHERE active;
CREATE INDEX sources_issuer_idx ON sources (issuer_id);
CREATE INDEX sources_card_product_idx ON sources (card_product_id);
CREATE TRIGGER sources_updated_at BEFORE UPDATE ON sources
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Raw documents, keyed by the sha256 of their bytes. The same bytes fetched
-- from two URLs, or on two nights, are one row.
CREATE TABLE raw_documents (
    sha256         text PRIMARY KEY CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    content        bytea NOT NULL,
    content_type   text NOT NULL,
    byte_size      integer NOT NULL CHECK (byte_size >= 0),
    first_seen_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT raw_documents_size_matches CHECK (byte_size = octet_length(content)),
    CONSTRAINT raw_documents_hash_matches CHECK (sha256 = encode(sha256(content), 'hex'))
);
CREATE TRIGGER raw_documents_no_delete BEFORE DELETE ON raw_documents
    FOR EACH ROW EXECUTE FUNCTION forbid_delete();

-- Plain text per page, produced by the extract stage. HTML documents have one
-- page, page_no = 1. The citation check searches this text.
CREATE TABLE raw_document_pages (
    document_sha256  text NOT NULL REFERENCES raw_documents(sha256),
    page_no          integer NOT NULL CHECK (page_no >= 1),
    text             text NOT NULL,
    PRIMARY KEY (document_sha256, page_no)
);

-- ---------------------------------------------------------------------------
-- Pipeline runs
-- ---------------------------------------------------------------------------

-- One row per night. A re-run on the same night reuses the row.
CREATE TABLE pipeline_runs (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_date     date NOT NULL UNIQUE,
    status       text NOT NULL DEFAULT 'running' CHECK (status IN ('running', 'succeeded', 'failed')),
    started_at   timestamptz NOT NULL DEFAULT now(),
    finished_at  timestamptz,
    stats        jsonb NOT NULL DEFAULT '{}' CHECK (jsonb_typeof(stats) = 'object'),
    error        text,
    CONSTRAINT pipeline_runs_finished CHECK ((status = 'running') = (finished_at IS NULL))
);

-- What the fetch stage saw for each source on each night.
--   new        content hash differs from sources.last_sha256
--   unchanged  same hash; nothing downstream runs for this source
--   error      fetch failed (HTTP error, timeout); see error
--   skipped    not due under the source's cadence
CREATE TABLE source_fetches (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id           bigint NOT NULL REFERENCES pipeline_runs(id),
    source_id        bigint NOT NULL REFERENCES sources(id),
    fetched_at       timestamptz NOT NULL DEFAULT now(),
    outcome          text NOT NULL CHECK (outcome IN ('new', 'unchanged', 'error', 'skipped')),
    http_status      smallint,
    document_sha256  text REFERENCES raw_documents(sha256),
    error            text,
    UNIQUE (run_id, source_id),
    CONSTRAINT source_fetches_doc_present
        CHECK ((outcome IN ('new', 'unchanged')) = (document_sha256 IS NOT NULL)),
    CONSTRAINT source_fetches_error_present
        CHECK ((outcome = 'error') = (error IS NOT NULL))
);
CREATE INDEX source_fetches_source_idx ON source_fetches (source_id, fetched_at DESC);
CREATE INDEX source_fetches_doc_idx ON source_fetches (document_sha256);

-- ---------------------------------------------------------------------------
-- Extracted facts, conflicts
-- ---------------------------------------------------------------------------

-- Every catalog value is a fact: one field of one entity, from one source,
-- with a citation and effective dates.
--
-- status:
--   staging     extracted; after reconcile, staging means "auto-publishable"
--   published   live in the catalog for [effective_from, effective_to)
--
-- Date ranges in this database are half-open: effective_to is the first day
-- the fact no longer applies, and NULL effective_from means "no known start".
-- The snapshot uses inclusive ranges, so the snapshot builder renders
-- effective_to - 1 day, and a NULL effective_from as 2000-01-01
-- (server-interfaces.md 4.4, snapshot). The same holds for programme_lounges
-- and card_programmes.
--   conflict    waiting on the internal review page (see conflicts)
--   rejected    dropped (duplicate of a published fact, or rejected in review)
--   superseded  replaced by superseded_by for the same period (a correction)
--
-- A published fact needs a verified citation (quoted text found literally in
-- the document) unless a human approved it in review.
-- Tier 4 (community) sources can never produce facts: tier is limited to 1..3
-- and a trigger checks it equals the source's tier.
CREATE TABLE extracted_facts (
    id                        bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id                    bigint NOT NULL REFERENCES pipeline_runs(id),
    entity_type               text NOT NULL CHECK (entity_type ~ '^[a-z][a-z0-9_]{0,63}$'),
    entity_id                 text NOT NULL CHECK (length(entity_id) BETWEEN 1 AND 255),
    field                     text NOT NULL CHECK (field ~ '^[a-z][a-z0-9_]*(\.[a-z0-9_]+)*$'),
    value                     jsonb NOT NULL,
    source_id                 bigint NOT NULL REFERENCES sources(id),
    tier                      smallint NOT NULL CHECK (tier BETWEEN 1 AND 3),
    effective_from            date,
    effective_to              date,
    citation_document_sha256  text NOT NULL REFERENCES raw_documents(sha256),
    citation_page             integer CHECK (citation_page >= 1),
    citation_quote            text NOT NULL CHECK (length(btrim(citation_quote)) > 0),
    citation_verified         boolean NOT NULL DEFAULT false,
    status                    text NOT NULL DEFAULT 'staging' CHECK (status IN
                                  ('staging', 'published', 'conflict', 'rejected', 'superseded')),
    status_reason             text,
    review_decision           text CHECK (review_decision IN ('approved', 'rejected')),
    reviewed_at               timestamptz,
    review_note               text,
    published_at              timestamptz,
    superseded_by             bigint REFERENCES extracted_facts(id),
    created_at                timestamptz NOT NULL DEFAULT now(),
    updated_at                timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT facts_dates_ordered
        CHECK (effective_from IS NULL OR effective_to IS NULL OR effective_to > effective_from),
    CONSTRAINT facts_review_pair
        CHECK ((review_decision IS NULL) = (reviewed_at IS NULL)),
    CONSTRAINT facts_published_needs_citation
        CHECK (status <> 'published' OR citation_verified
               OR coalesce(review_decision = 'approved', false)),
    CONSTRAINT facts_published_at_set
        CHECK (status NOT IN ('published', 'superseded') OR published_at IS NOT NULL),
    CONSTRAINT facts_superseded_by_set
        CHECK ((status = 'superseded') = (superseded_by IS NOT NULL)),
    CONSTRAINT facts_not_self_superseded
        CHECK (superseded_by IS NULL OR superseded_by <> id),
    -- At most one published value per entity field for any given day.
    CONSTRAINT facts_one_published_per_period EXCLUDE USING gist (
        entity_type WITH =,
        entity_id   WITH =,
        field       WITH =,
        daterange(effective_from, effective_to, '[)') WITH &&
    ) WHERE (status = 'published')
);
CREATE INDEX facts_entity_published_idx
    ON extracted_facts (entity_type, entity_id, field) WHERE status = 'published';
CREATE INDEX facts_entity_idx ON extracted_facts (entity_type, entity_id, field);
CREATE INDEX facts_run_status_idx ON extracted_facts (run_id, status);
CREATE INDEX facts_pending_idx ON extracted_facts (status, created_at)
    WHERE status IN ('staging', 'conflict');
CREATE INDEX facts_document_idx ON extracted_facts (citation_document_sha256);
CREATE TRIGGER extracted_facts_updated_at BEFORE UPDATE ON extracted_facts
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
CREATE TRIGGER extracted_facts_no_delete BEFORE DELETE ON extracted_facts
    FOR EACH ROW EXECUTE FUNCTION forbid_delete();

CREATE FUNCTION extracted_facts_check_tier() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    src_tier smallint;
BEGIN
    SELECT tier INTO src_tier FROM sources WHERE id = NEW.source_id;
    IF src_tier IS DISTINCT FROM NEW.tier THEN
        RAISE EXCEPTION 'fact tier % does not match source % tier %', NEW.tier, NEW.source_id, src_tier
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER extracted_facts_tier BEFORE INSERT OR UPDATE OF tier, source_id ON extracted_facts
    FOR EACH ROW EXECUTE FUNCTION extracted_facts_check_tier();

-- A fact that cannot auto-publish. Reviewed on the internal page.
--   lower_tier_disagrees   new fact is a lower tier than the published one and differs
--   same_tier_disagrees    two facts of the same tier disagree for the same period
--   higher_tier_disagrees  a tier 2/3 fact differs from a published lower-tier fact
--   citation_not_found     quoted text not found literally in the document
--   needs_review           tier 2/3 fact with nothing to compare against
--   lounge_match_ambiguous a lounge listing matched more than one lounge
CREATE TABLE conflicts (
    id                bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id            bigint NOT NULL REFERENCES pipeline_runs(id),
    fact_id           bigint NOT NULL REFERENCES extracted_facts(id),
    existing_fact_id  bigint REFERENCES extracted_facts(id),
    kind              text NOT NULL CHECK (kind IN
                          ('lower_tier_disagrees', 'same_tier_disagrees', 'higher_tier_disagrees',
                           'citation_not_found', 'needs_review', 'lounge_match_ambiguous')),
    detail            text,
    status            text NOT NULL DEFAULT 'open' CHECK (status IN ('open', 'resolved')),
    resolution        text CHECK (resolution IN ('accept_new', 'keep_existing')),
    resolved_at       timestamptz,
    resolution_note   text,
    created_at        timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT conflicts_resolution_set
        CHECK ((status = 'resolved') = (resolution IS NOT NULL AND resolved_at IS NOT NULL)),
    CONSTRAINT conflicts_distinct_facts
        CHECK (existing_fact_id IS NULL OR existing_fact_id <> fact_id)
);
CREATE UNIQUE INDEX conflicts_one_open_per_fact ON conflicts (fact_id) WHERE status = 'open';
CREATE INDEX conflicts_status_idx ON conflicts (status, created_at);
CREATE INDEX conflicts_run_idx ON conflicts (run_id);

-- ---------------------------------------------------------------------------
-- Lounge aliases and links
-- ---------------------------------------------------------------------------

-- How one provider's listing maps onto a merged lounge. Matching uses
-- location code, terminal and normalised name.
CREATE TABLE lounge_aliases (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    lounge_id        text NOT NULL REFERENCES lounges(id),
    programme_id     text REFERENCES lounge_programmes(id),
    source_id        bigint REFERENCES sources(id),
    raw_name         text NOT NULL CHECK (length(btrim(raw_name)) > 0),
    location_code    text NOT NULL CHECK (location_code ~ '^[A-Z]{2,5}$'),
    raw_terminal     text,
    normalised_name  text NOT NULL CHECK (normalised_name ~ '^[a-z0-9]+( [a-z0-9]+)*$'),
    match_method     text NOT NULL CHECK (match_method IN ('exact', 'normalised', 'manual')),
    created_at       timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX lounge_aliases_identity_uq ON lounge_aliases
    (coalesce(programme_id, ''), location_code, coalesce(raw_terminal, ''), normalised_name);
CREATE INDEX lounge_aliases_lounge_idx ON lounge_aliases (lounge_id);

-- Which programme admits which lounge, over which dates.
CREATE TABLE programme_lounges (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    programme_id    text NOT NULL REFERENCES lounge_programmes(id),
    lounge_id       text NOT NULL REFERENCES lounges(id),
    effective_from  date,
    effective_to    date,
    fact_id         bigint REFERENCES extracted_facts(id),
    created_at      timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT programme_lounges_dates
        CHECK (effective_from IS NULL OR effective_to IS NULL OR effective_to > effective_from),
    CONSTRAINT programme_lounges_no_overlap EXCLUDE USING gist (
        programme_id WITH =, lounge_id WITH =,
        daterange(effective_from, effective_to, '[)') WITH &&)
);
CREATE INDEX programme_lounges_lounge_idx ON programme_lounges (lounge_id);

-- Which card product gives access through which programme, over which dates.
-- Quotas and spend gates are card-rule facts, not columns here.
CREATE TABLE card_programmes (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    card_product_id  text NOT NULL REFERENCES card_products(id),
    programme_id     text NOT NULL REFERENCES lounge_programmes(id),
    -- The benefit_rule series (catalog-schema.md) that governs visits, if any.
    rule_series      text CHECK (rule_series IS NULL OR rule_series ~ '^[a-z0-9][a-z0-9._-]{0,79}$'),
    effective_from   date,
    effective_to     date,
    fact_id          bigint REFERENCES extracted_facts(id),
    created_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT card_programmes_dates
        CHECK (effective_from IS NULL OR effective_to IS NULL OR effective_to > effective_from),
    CONSTRAINT card_programmes_no_overlap EXCLUDE USING gist (
        card_product_id WITH =, programme_id WITH =,
        daterange(effective_from, effective_to, '[)') WITH &&)
);
CREATE INDEX card_programmes_programme_idx ON card_programmes (programme_id);

-- ---------------------------------------------------------------------------
-- Catalog snapshots
-- ---------------------------------------------------------------------------

-- Signed, immutable, versioned catalog documents (docs/specs/catalog-schema.md
-- section 6). content holds the exact bytes the scraper serialised once; they
-- are stored, hashed and served unchanged (bytea, not jsonb, because jsonb
-- would reorder keys and change the bytes).
--   sha256     lowercase hex SHA-256 of content
--   algorithm  'ed25519-sha256': Ed25519 (pure) over the 32-byte SHA-256 digest
--   signature  standard padded base64 of the 64-byte signature
--   key_id     label of the signing key, e.g. 'prod-2027-01'; the app ships the
--              public key under the same label
-- A rollback is a NEW, higher version whose content restores an older one
-- (rollback_of), so phones always move forward.
CREATE TABLE catalog_snapshots (
    version         bigint PRIMARY KEY CHECK (version >= 1),
    schema_version  integer NOT NULL CHECK (schema_version >= 1),
    content         bytea NOT NULL,
    size_bytes      integer NOT NULL CHECK (size_bytes >= 0),
    sha256          text NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    algorithm       text NOT NULL DEFAULT 'ed25519-sha256' CHECK (algorithm = 'ed25519-sha256'),
    signature       text NOT NULL CHECK (signature ~ '^[A-Za-z0-9+/]{86}==$'),
    key_id          text NOT NULL CHECK (key_id ~ '^[A-Za-z0-9._-]{1,64}$'),
    changelog       jsonb NOT NULL DEFAULT '[]' CHECK (jsonb_typeof(changelog) = 'array'),
    run_id          bigint REFERENCES pipeline_runs(id),
    rollback_of     bigint REFERENCES catalog_snapshots(version),
    created_at      timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT catalog_snapshots_size_matches CHECK (size_bytes = octet_length(content)),
    CONSTRAINT catalog_snapshots_hash_matches CHECK (sha256 = encode(sha256(content), 'hex')),
    CONSTRAINT catalog_snapshots_rollback_older CHECK (rollback_of IS NULL OR rollback_of < version)
);

CREATE FUNCTION catalog_snapshots_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    latest bigint;
BEGIN
    IF TG_OP = 'INSERT' THEN
        -- Serialise snapshot inserts so versions only ever go up.
        PERFORM pg_advisory_xact_lock(hashtext('catalog_snapshots_version'));
        SELECT max(version) INTO latest FROM catalog_snapshots;
        IF latest IS NOT NULL AND NEW.version <= latest THEN
            RAISE EXCEPTION 'snapshot version % is not above latest %', NEW.version, latest
                USING ERRCODE = 'check_violation';
        END IF;
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'catalog_snapshots rows are immutable'
        USING ERRCODE = 'restrict_violation';
END;
$$;
CREATE TRIGGER catalog_snapshots_guard BEFORE INSERT OR UPDATE OR DELETE ON catalog_snapshots
    FOR EACH ROW EXECUTE FUNCTION catalog_snapshots_guard();

-- ---------------------------------------------------------------------------
-- Change ledger
-- ---------------------------------------------------------------------------

-- Every published change: what changed, on which night, and why.
-- Append-only; the only permitted update is filling snapshot_version once,
-- when the snapshot that first includes the change is built.
CREATE TABLE change_ledger (
    id                        bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    night                     date NOT NULL,
    run_id                    bigint REFERENCES pipeline_runs(id),
    -- added: first published value; changed: new value or new dated period;
    -- corrected: replaced a published fact for the same period (superseded).
    change_kind               text NOT NULL CHECK (change_kind IN
                                  ('added', 'changed', 'corrected', 'snapshot_rollback')),
    reason                    text NOT NULL CHECK (reason IN
                                  ('auto_publish_tier1', 'review_approved', 'snapshot_rollback')),
    entity_type               text,
    entity_id                 text,
    field                     text,
    old_value                 jsonb,
    new_value                 jsonb,
    effective_from            date,
    effective_to              date,
    fact_id                   bigint REFERENCES extracted_facts(id),
    previous_fact_id          bigint REFERENCES extracted_facts(id),
    source_id                 bigint REFERENCES sources(id),
    tier                      smallint CHECK (tier BETWEEN 1 AND 3),
    citation_document_sha256  text REFERENCES raw_documents(sha256),
    citation_page             integer CHECK (citation_page >= 1),
    citation_quote            text,
    note                      text,
    snapshot_version          bigint REFERENCES catalog_snapshots(version),
    created_at                timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ledger_fact_change_complete CHECK (
        change_kind = 'snapshot_rollback'
        OR (entity_type IS NOT NULL AND entity_id IS NOT NULL AND field IS NOT NULL
            AND new_value IS NOT NULL AND fact_id IS NOT NULL AND source_id IS NOT NULL
            AND tier IS NOT NULL AND citation_document_sha256 IS NOT NULL
            AND citation_quote IS NOT NULL)),
    CONSTRAINT ledger_kind_reason CHECK (
        (change_kind = 'snapshot_rollback') = (reason = 'snapshot_rollback')),
    CONSTRAINT ledger_changed_has_previous CHECK (
        change_kind NOT IN ('changed', 'corrected') OR previous_fact_id IS NOT NULL)
);
CREATE INDEX change_ledger_night_idx ON change_ledger (night DESC, id);
CREATE INDEX change_ledger_entity_idx ON change_ledger (entity_type, entity_id, field);
CREATE INDEX change_ledger_unsnapshotted_idx ON change_ledger (id) WHERE snapshot_version IS NULL;

CREATE FUNCTION change_ledger_guard() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE'
       AND OLD.snapshot_version IS NULL
       AND NEW.snapshot_version IS NOT NULL
       AND (to_jsonb(NEW) - 'snapshot_version') = (to_jsonb(OLD) - 'snapshot_version') THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'change_ledger is append-only (only snapshot_version may be set, once)'
        USING ERRCODE = 'restrict_violation';
END;
$$;
CREATE TRIGGER change_ledger_guard BEFORE UPDATE OR DELETE ON change_ledger
    FOR EACH ROW EXECUTE FUNCTION change_ledger_guard();

-- ---------------------------------------------------------------------------
-- Sender registry
-- ---------------------------------------------------------------------------

-- Known bank sender headers. id is the normalised sender id of
-- template-format.md 5.1 (e.g. 'XY-ABCBNK-S' -> 'ABCBNK'), the same pattern as
-- catalog.schema.json sender.key and template.schema.json senders.
-- kind follows catalog.schema.json (sender.kind). Only 'active' rows go into
-- the snapshot.
CREATE TABLE senders (
    id            text PRIMARY KEY CHECK (id ~ '^[A-Z0-9]{2,20}$'),
    issuer_id     text NOT NULL REFERENCES issuers(id),
    display_name  text NOT NULL CHECK (length(btrim(display_name)) > 0),
    kind          text NOT NULL DEFAULT 'transactional'
                      CHECK (kind IN ('transactional', 'service', 'promotional')),
    status        text NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'retired')),
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX senders_issuer_idx ON senders (issuer_id);
CREATE TRIGGER senders_updated_at BEFORE UPDATE ON senders
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- ---------------------------------------------------------------------------
-- Spend categories
-- ---------------------------------------------------------------------------

-- The closed list of category keys (snapshot spend_categories). Written by
-- seeds only; rule facts may only name keys listed here.
CREATE TABLE spend_categories (
    id          text PRIMARY KEY CHECK (id ~ '^[a-z][a-z0-9_]{0,63}$'),
    name        text NOT NULL CHECK (length(btrim(name)) > 0),
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now()
);
CREATE TRIGGER spend_categories_updated_at BEFORE UPDATE ON spend_categories
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- ---------------------------------------------------------------------------
-- SMS templates
-- ---------------------------------------------------------------------------

-- Global, strictly increasing version for delta sync (template-format.md
-- section 11). Each insert, and each change to a mutable property (senders,
-- priority, status, description), takes the next value. Assignment happens
-- under a transaction-scoped advisory lock, so versions become visible in
-- commit order and a reader's dataset version never skips a row that commits
-- later. Versions may have gaps.
CREATE SEQUENCE sms_template_version_seq AS bigint START WITH 1;

-- One row per template object of docs/specs/template-format.md; the columns
-- are that object's properties. Several live templates per sender are normal.
-- A newer template never replaces an older one, and rows are never deleted:
-- withdrawal is a status.
--   status  candidate (not in the shared feed), active, withdrawn
--   origin  curated (hand-written, db/seeds), generated (POST /v1/templates/generate)
-- Immutable after insert: id, format_version, event_type, rail,
-- funding_source, pattern, fields, origin, scrubbed_sample.
CREATE TABLE sms_templates (
    id               text PRIMARY KEY CHECK (id ~ '^[a-z0-9][a-z0-9-]{2,63}$'),
    version          bigint NOT NULL UNIQUE,
    format_version   integer NOT NULL DEFAULT 1 CHECK (format_version >= 1),
    -- Normalised sender ids (template-format.md 5.1); each must be in senders.
    senders          text[] NOT NULL CHECK (
                         cardinality(senders) BETWEEN 1 AND 50
                         AND array_position(senders, NULL) IS NULL),
    event_type       text NOT NULL CHECK (event_type IN
                         ('spend', 'refund', 'payment_received', 'statement_generated',
                          'due_reminder', 'balance_update', 'fee_charged', 'emi_conversion',
                          'reward_points_credited', 'lounge_voucher_issued', 'terms_change')),
    rail             text CHECK (rail IN ('card', 'upi', 'bank_transfer', 'atm', 'other')),
    funding_source   text NOT NULL CHECK (funding_source IN ('credit_card', 'bank_account')),
    pattern          text NOT NULL CHECK (char_length(pattern) BETWEEN 1 AND 1000),
    fields           jsonb NOT NULL CHECK (jsonb_typeof(fields) = 'object' AND fields <> '{}'),
    priority         integer NOT NULL DEFAULT 100 CHECK (priority BETWEEN 0 AND 1000),
    status           text NOT NULL DEFAULT 'candidate' CHECK (status IN ('candidate', 'active', 'withdrawn')),
    origin           text NOT NULL CHECK (origin IN ('curated', 'generated')),
    description      text CHECK (char_length(description) <= 500),
    scrubbed_sample  text CHECK (char_length(scrubbed_sample) BETWEEN 1 AND 2000
                                 AND scrubbed_sample !~ '[0-9]{4,}'),
    activated_at     timestamptz,
    withdrawn_at     timestamptz,
    review_note      text,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT sms_templates_rail_rule CHECK (
        (event_type IN ('spend', 'refund', 'payment_received')) = (rail IS NOT NULL)),
    CONSTRAINT sms_templates_generated_has_sample CHECK (
        origin <> 'generated' OR scrubbed_sample IS NOT NULL)
);
-- The same regex for the same event type is stored once; to cover another
-- sender, extend senders on the existing row.
CREATE UNIQUE INDEX sms_templates_pattern_uq ON sms_templates (event_type, md5(pattern));
-- Shared feed: active and withdrawn, never candidate.
CREATE INDEX sms_templates_feed_idx ON sms_templates (version) WHERE status <> 'candidate';
CREATE INDEX sms_templates_status_idx ON sms_templates (status, created_at);
CREATE INDEX sms_templates_senders_idx ON sms_templates USING gin (senders);

CREATE FUNCTION sms_templates_versioning() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    unknown text;
BEGIN
    IF TG_OP = 'UPDATE' THEN
        IF (NEW.id, NEW.format_version, NEW.event_type, NEW.rail, NEW.funding_source,
            NEW.pattern, NEW.fields, NEW.origin, NEW.scrubbed_sample, NEW.created_at)
           IS DISTINCT FROM
           (OLD.id, OLD.format_version, OLD.event_type, OLD.rail, OLD.funding_source,
            OLD.pattern, OLD.fields, OLD.origin, OLD.scrubbed_sample, OLD.created_at) THEN
            RAISE EXCEPTION 'immutable sms_templates property changed for %; a changed pattern or field map is a new template', OLD.id
                USING ERRCODE = 'restrict_violation';
        END IF;
    END IF;

    IF TG_OP = 'INSERT' OR NEW.senders IS DISTINCT FROM OLD.senders THEN
        SELECT s INTO unknown
          FROM unnest(NEW.senders) AS s
         WHERE NOT EXISTS (SELECT 1 FROM senders WHERE senders.id = s)
         LIMIT 1;
        IF unknown IS NOT NULL THEN
            RAISE EXCEPTION 'sender % is not in the sender registry', unknown
                USING ERRCODE = 'foreign_key_violation';
        END IF;
        IF cardinality(NEW.senders) <> (SELECT count(DISTINCT s) FROM unnest(NEW.senders) AS s) THEN
            RAISE EXCEPTION 'senders must be unique' USING ERRCODE = 'check_violation';
        END IF;
    END IF;

    IF NEW.status = 'active' AND (TG_OP = 'INSERT' OR OLD.status <> 'active') THEN
        NEW.activated_at := coalesce(NEW.activated_at, now());
    END IF;
    IF NEW.status = 'withdrawn' AND (TG_OP = 'INSERT' OR OLD.status <> 'withdrawn') THEN
        NEW.withdrawn_at := coalesce(NEW.withdrawn_at, now());
    END IF;

    IF TG_OP = 'UPDATE'
       AND (NEW.senders, NEW.priority, NEW.status, NEW.description)
           IS NOT DISTINCT FROM (OLD.senders, OLD.priority, OLD.status, OLD.description) THEN
        NEW.version := OLD.version;   -- nothing in the template object changed
        NEW.updated_at := now();
        RETURN NEW;
    END IF;

    PERFORM pg_advisory_xact_lock(hashtext('sms_template_version'));
    NEW.version := nextval('sms_template_version_seq');
    NEW.updated_at := now();
    RETURN NEW;
END;
$$;
CREATE TRIGGER sms_templates_versioning BEFORE INSERT OR UPDATE ON sms_templates
    FOR EACH ROW EXECUTE FUNCTION sms_templates_versioning();
CREATE TRIGGER sms_templates_no_delete BEFORE DELETE ON sms_templates
    FOR EACH ROW EXECUTE FUNCTION forbid_delete();

-- One row per POST /v1/templates/generate that passed validation of the
-- request (answered by the model or from an earlier identical request).
-- Holds the scrubbed text only; no device id, IP address, token or other
-- personal data.
CREATE TABLE template_generation_requests (
    id                 bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sender_id          text NOT NULL REFERENCES senders(id),
    scrubbed_text      text NOT NULL CHECK (char_length(scrubbed_text) BETWEEN 1 AND 2000),
    scrubbed_sha256    text NOT NULL CHECK (scrubbed_sha256 ~ '^[0-9a-f]{64}$'),
    event_type_hint    text CHECK (event_type_hint IS NULL OR event_type_hint ~ '^[a-z][a-z0-9_]{0,63}$'),
    status             text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'succeeded', 'failed')),
    template_id        text REFERENCES sms_templates(id),
    served_from_cache  boolean NOT NULL DEFAULT false,
    model              text,
    error              text,
    prompt_tokens      integer CHECK (prompt_tokens >= 0),
    completion_tokens  integer CHECK (completion_tokens >= 0),
    latency_ms         integer CHECK (latency_ms >= 0),
    created_at         timestamptz NOT NULL DEFAULT now(),
    completed_at       timestamptz,
    -- Backstop for the scrubber: card numbers, account numbers, amounts and
    -- references are all digit runs; none may reach the database.
    CONSTRAINT tgr_no_digit_runs CHECK (scrubbed_text !~ '[0-9]{4,}'),
    CONSTRAINT tgr_hash_matches
        CHECK (scrubbed_sha256 = encode(sha256(convert_to(scrubbed_text, 'UTF8')), 'hex')),
    CONSTRAINT tgr_succeeded_has_template CHECK ((status = 'succeeded') = (template_id IS NOT NULL)),
    CONSTRAINT tgr_completed CHECK ((status = 'pending') = (completed_at IS NULL))
);
CREATE INDEX tgr_lookup_idx ON template_generation_requests (sender_id, scrubbed_sha256, created_at DESC);
CREATE INDEX tgr_created_idx ON template_generation_requests (created_at);
