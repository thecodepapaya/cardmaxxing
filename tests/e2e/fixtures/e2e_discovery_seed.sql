-- A bank nobody typed a card for, for the discovery path (P37): an issuer row as
-- the issuer registry would give it, its listing page as an index source, and
-- one page robots.txt forbids (read all the same unless FETCH_OBEY_ROBOTS=true,
-- decisions.md D100). Applied after e2e_seed.sql (which first turns
-- every other source off) by tests/e2e/e2e.py, deploy/scripts/smoke.sh and
-- dev/compose.yaml. {{DOCS_BASE_URL}} is replaced with the document server.
-- Every name here is invented. No card and no sender is seeded: discover
-- proposes the cards from the listing page, and the senders arrive through
-- POST /v1/templates/generate.

-- `domains` holds the two host names the synthetic documents are served on:
-- 127.0.0.1 (tests/e2e) and docs (the Compose service in smoke and dev).
INSERT INTO issuers (id, name, short_name, website, issuer_type, domains, size_rank)
VALUES ('northwind-bank', 'Northwind Bank', 'Northwind', NULL, 'private',
        '{127.0.0.1,docs}', 1)
ON CONFLICT (id) DO NOTHING;

INSERT INTO sources (url, tier, source_type, format, cadence, issuer_id, card_product_id,
                     description, role)
VALUES
  ('{{DOCS_BASE_URL}}/northwind-cards.html', 2, 'issuer_page', 'html', 'weekly',
   'northwind-bank', NULL, 'Northwind Bank cards listing (synthetic e2e page)', 'index'),
  ('{{DOCS_BASE_URL}}/private/northwind-offers.html', 2, 'issuer_page', 'html', 'daily',
   'northwind-bank', NULL, 'Northwind Bank offers, disallowed by robots.txt (synthetic e2e page)',
   'document')
ON CONFLICT (url) DO NOTHING;
