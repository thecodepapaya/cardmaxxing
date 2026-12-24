-- 0006_discovery.sql
-- Card discovery from issuers' own listing pages (decisions.md P37).
--
-- Until now every card and every source was typed by hand into a seed. The
-- scraper's discover stage now reads each issuer's listing pages and proposes
-- the cards it finds; the owner confirms them on the review page; only then do
-- they reach a snapshot. This migration adds the columns that carries:
--
--   * issuers: what kind of institution it is, the host names it publishes on
--     (a discovered URL must be on one of them) and a size rank from the
--     regulator's card statistics, used only to order work.
--   * card_products.lifecycle: 'candidate' (found on a page, not reviewed),
--     'listed' (in the catalog) or 'rejected'. Every existing row is 'listed',
--     so it behaves as before. A candidate may not know its network yet; a
--     listed card always does.
--   * sources: what a source is for (role), where the row came from (origin,
--     discovered_from), the order work is taken in (priority) and the fetch
--     stage's politeness state (consecutive_errors, next_fetch_after,
--     fetch_state). discovered_text_sha256 is the text hash of an index page
--     as discover last read it, so an unchanged page costs no model call;
--     discover_failures and discover_after keep a page that cannot be read from
--     taking the place of the pages after it.
--   * change_ledger: an 'owner_review' row may name a card (entity_type
--     'card_product': rename, network, discontinued). The constraints of 0003
--     and 0005 already allow it, because they do not restrict entity_type; no
--     constraint changes here.
--
-- No conflict kind is added: not_listed, network_unknown and
-- possible_duplicate_product are details of 'needs_review'.
--
-- No data is changed. The registry seed (db/seeds/0310_issuer_registry.sql)
-- fills the issuer columns and adds the index sources.
--
-- Contract: docs/specs/server-interfaces.md 4.4 (fetch, discover), 5 and 6.
--
-- destructive-ok: the only DROP is NOT NULL on card_products.network. Every
-- row the previous release writes still has a network and the default
-- lifecycle 'listed', and the new CHECK keeps a listed card's network present.
-- Only the new discover stage writes a row without one (a 'candidate'). The
-- previous release's snapshot leaves out a card with no published fact, and
-- its build fails closed (schema check, nothing stored) if one with no network
-- ever got that far. Every other statement adds a column with a default, a
-- constraint that existing rows meet, or an index.

-- ---------------------------------------------------------------------------
-- Issuers: registry columns
-- ---------------------------------------------------------------------------

ALTER TABLE issuers
    -- NULL for a row the registry has not reached.
    ADD COLUMN issuer_type text
        CONSTRAINT issuers_issuer_type_check CHECK (issuer_type IN
            ('public', 'private', 'foreign', 'small_finance', 'payments', 'nbfc',
             'cooperative', 'rrb')),
    -- Lower-case host names, e.g. '{bank.example,cards.bank.example}'.
    ADD COLUMN domains text[] NOT NULL DEFAULT '{}'
        CONSTRAINT issuers_domains_check CHECK (
            array_position(domains, NULL) IS NULL
            AND '' <> ALL (domains)
            AND array_to_string(domains, ' ') ~ '^([a-z0-9]([a-z0-9.-]*[a-z0-9])?( |$))*$'),
    -- 0 (smallest or unknown) to 9 (largest), from the regulator's monthly card statistics.
    ADD COLUMN size_rank smallint NOT NULL DEFAULT 0
        CONSTRAINT issuers_size_rank_check CHECK (size_rank BETWEEN 0 AND 9);

COMMENT ON COLUMN issuers.issuer_type IS
    'Kind of institution, from the issuer registry seed; NULL until the registry has the row';
COMMENT ON COLUMN issuers.domains IS
    'Lower-case host names the issuer publishes on; discover keeps only links on these';
COMMENT ON COLUMN issuers.size_rank IS
    '0 to 9 by cards outstanding in the regulator''s statistics; orders work, never shown';

-- ---------------------------------------------------------------------------
-- Card products: lifecycle, product page, network unknown while candidate
-- ---------------------------------------------------------------------------

ALTER TABLE card_products
    ADD COLUMN lifecycle text NOT NULL DEFAULT 'listed'
        CONSTRAINT card_products_lifecycle_check
            CHECK (lifecycle IN ('candidate', 'listed', 'rejected')),
    ADD COLUMN product_url text
        CONSTRAINT card_products_product_url_check
            CHECK (product_url IS NULL OR product_url ~ '^https?://'),
    ALTER COLUMN network DROP NOT NULL,
    ADD CONSTRAINT card_products_listed_has_network
        CHECK (network IS NOT NULL OR lifecycle <> 'listed');

-- The review page lists what waits; listed cards are the bulk and need no index.
CREATE INDEX card_products_not_listed_idx ON card_products (lifecycle, issuer_id)
    WHERE lifecycle <> 'listed';

COMMENT ON COLUMN card_products.lifecycle IS
    'candidate: found by discover, not reviewed; listed: in the catalog; rejected: refused in review. Only listed cards reach a snapshot';
COMMENT ON COLUMN card_products.product_url IS
    'The card''s own page on the issuer''s site, an anchor discover found; never model output';
COMMENT ON COLUMN card_products.network IS
    'NULL only while a candidate''s network is not known (card_products_listed_has_network)';

-- ---------------------------------------------------------------------------
-- Sources: role, origin, work order, fetch state
-- ---------------------------------------------------------------------------

ALTER TABLE sources
    -- document: read by extract. index: an issuer's listing page, read by
    -- discover only. product: a card's own page, read by both.
    ADD COLUMN role text NOT NULL DEFAULT 'document'
        CONSTRAINT sources_role_check CHECK (role IN ('document', 'index', 'product')),
    ADD COLUMN origin text NOT NULL DEFAULT 'seed'
        CONSTRAINT sources_origin_check CHECK (origin IN ('seed', 'discovered')),
    -- The page whose anchor this URL was found on.
    ADD COLUMN discovered_from bigint REFERENCES sources(id),
    -- Recomputed in code before extract; fetch and extract take the highest first.
    ADD COLUMN priority integer NOT NULL DEFAULT 0,
    -- Nights in a row on which the fetch failed, whatever the reason.
    ADD COLUMN consecutive_errors smallint NOT NULL DEFAULT 0
        CONSTRAINT sources_consecutive_errors_check CHECK (consecutive_errors >= 0),
    -- Back-off: not fetched before this time.
    ADD COLUMN next_fetch_after timestamptz,
    ADD COLUMN fetch_state text NOT NULL DEFAULT 'ok'
        CONSTRAINT sources_fetch_state_check
            CHECK (fetch_state IN ('ok', 'disallowed', 'blocked', 'needs_render')),
    ADD COLUMN discovered_text_sha256 text
        CONSTRAINT sources_discovered_text_sha256_check
            CHECK (discovered_text_sha256 IS NULL OR discovered_text_sha256 ~ '^[0-9a-f]{64}$'),
    -- Index pages: readings in a row that failed, and when discover may try again.
    ADD COLUMN discover_failures smallint NOT NULL DEFAULT 0
        CONSTRAINT sources_discover_failures_check CHECK (discover_failures >= 0),
    ADD COLUMN discover_after timestamptz,
    -- Index and product pages are issuer web pages (tier 2), and a listing page
    -- belongs to the issuer whose domains bound what it may link to.
    ADD CONSTRAINT sources_role_matches_type CHECK (
        role = 'document' OR source_type = 'issuer_page'),
    ADD CONSTRAINT sources_index_has_issuer CHECK (
        role <> 'index' OR issuer_id IS NOT NULL),
    ADD CONSTRAINT sources_discovered_from_origin CHECK (
        discovered_from IS NULL OR origin = 'discovered'),
    ADD CONSTRAINT sources_not_discovered_from_self CHECK (
        discovered_from IS NULL OR discovered_from <> id);

CREATE INDEX sources_role_idx ON sources (role, issuer_id) WHERE role <> 'document';
CREATE INDEX sources_discovered_from_idx ON sources (discovered_from)
    WHERE discovered_from IS NOT NULL;

COMMENT ON COLUMN sources.role IS
    'document: extract reads it; index: an issuer listing page, discover only; product: a card''s own page';
COMMENT ON COLUMN sources.origin IS
    'seed: typed into a seed file; discovered: an anchor on an issuer-domain page, inserted by discover';
COMMENT ON COLUMN sources.discovered_from IS
    'The source whose page carried the link; NULL for seeds and for a product page taken from card_products.product_url';
COMMENT ON COLUMN sources.priority IS
    'Work order, highest first; recomputed in code (server-interfaces.md 4.4, extract)';
COMMENT ON COLUMN sources.consecutive_errors IS
    'Nights in a row on which the fetch failed; any success resets it. 3 holds the source for 7 days, 6 blocks it';
COMMENT ON COLUMN sources.next_fetch_after IS
    'Back-off: fetch skips the source until this time';
COMMENT ON COLUMN sources.fetch_state IS
    'ok, disallowed (robots.txt), blocked (6 failed nights in a row) or needs_render (script shell)';
COMMENT ON COLUMN sources.discovered_text_sha256 IS
    'Index sources: the text hash of the page as discover last read it';
COMMENT ON COLUMN sources.discover_failures IS
    'Index sources: readings in a row that failed on this page; such pages are read last, and from 3 on wait a week';
COMMENT ON COLUMN sources.discover_after IS
    'Index sources: discover skips the page until this time';
