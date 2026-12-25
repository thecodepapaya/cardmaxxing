-- 0008_sitemaps.sql
-- A bank's sitemap as a second source of card pages (decisions.md P47).
--
-- The fetch stage reads each issuer's sitemap about once a week, without a
-- model, and registers the pages whose address looks like one card's own page
-- as sources with the new role 'sitemap'. They are fetched like any source, a
-- few a night. The discover stage reads each stored page once: a card's page
-- becomes that card's 'product' source (and a candidate card when nobody had
-- it), and the rest is set aside.
--
--   * issuer_sitemaps: one row per issuer: what its site files differently
--     (rules, written by the seed 0315 from db/seeds/issuers/sitemaps.json) and
--     how the last walk went (written by fetch).
--   * sources.role gains 'sitemap'; sources.sitemap_url is the sitemap file
--     that lists the page, kept after the page became a card's.
--
-- No data is changed.
--
-- Contract: docs/specs/server-interfaces.md 4.4 ("Sitemaps"), 5 and 6.
--
-- destructive-ok: the role CHECK is only replaced by a wider one, and every
-- other statement adds. The previous release never writes the new role. Its
-- fetch stage would fetch the pages already registered, and its extract stage
-- would send them to the model within its nightly caps; no fact of theirs could
-- publish a card, since none is known by then.

ALTER TABLE sources DROP CONSTRAINT sources_role_check;
ALTER TABLE sources
    ADD CONSTRAINT sources_role_check
        CHECK (role IN ('document', 'index', 'product', 'sitemap')),
    ADD COLUMN sitemap_url text
        CONSTRAINT sources_sitemap_url_check
            CHECK (sitemap_url IS NULL OR sitemap_url ~ '^https?://'),
    ADD CONSTRAINT sources_sitemap_page CHECK (
        role <> 'sitemap'
        OR (sitemap_url IS NOT NULL AND issuer_id IS NOT NULL AND card_product_id IS NULL
            AND origin = 'discovered'));

COMMENT ON COLUMN sources.role IS
    'document: extract reads it; index: an issuer listing page, discover only; product: a card''s own page; sitemap: a page from the bank''s sitemap not yet tied to a card, discover only';
COMMENT ON COLUMN sources.sitemap_url IS
    'The sitemap file that lists this page; NULL for a page found any other way';

CREATE TABLE issuer_sitemaps (
    issuer_id       text PRIMARY KEY REFERENCES issuers(id),
    -- {include: [{path, kind}], exclude: [path], sitemaps: [url], off: reason}
    rules           jsonb NOT NULL DEFAULT '{}'
        CONSTRAINT issuer_sitemaps_rules_check CHECK (jsonb_typeof(rules) = 'object'),
    walked_at       timestamptz,
    -- Not walked again before this time.
    next_walk_after timestamptz,
    result          text,
    files           integer NOT NULL DEFAULT 0 CHECK (files >= 0),
    urls            integer NOT NULL DEFAULT 0 CHECK (urls >= 0),
    card_pages      integer NOT NULL DEFAULT 0 CHECK (card_pages >= 0)
);

COMMENT ON TABLE issuer_sitemaps IS
    'Per issuer: what its sitemap files differently (seed) and how the last walk went (fetch)';
COMMENT ON COLUMN issuer_sitemaps.result IS
    'Last walk: ok, truncated (more files than one walk reads), none (no sitemap) or failed: <why>';
COMMENT ON COLUMN issuer_sitemaps.card_pages IS
    'Pages of the last walk whose address looks like a card''s own page';
