-- Synthetic catalog entities and sources for the e2e harness. Applied by
-- tests/e2e/e2e.py after the API has applied db/migrations and db/seeds.
-- {{DOCS_BASE_URL}} is replaced with the harness's local document server.
-- Every name here is invented.

-- Seeded real-issuer sources must never be fetched by a test run.
UPDATE sources SET active = false WHERE active;
-- Nor may a real bank's sitemap (P47): no walk is ever due.
INSERT INTO issuer_sitemaps (issuer_id, next_walk_after)
SELECT id, '9999-01-01' FROM issuers
ON CONFLICT (issuer_id) DO UPDATE SET next_walk_after = excluded.next_walk_after;

INSERT INTO issuers (id, name, short_name, website)
VALUES ('e2e-test-bank', 'E2E Test Bank', 'E2E Bank', NULL)
ON CONFLICT (id) DO NOTHING;

INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network,
                           digital_only, upi_capable, co_brand, status)
VALUES ('e2e-test-bank-orbit-credit', 'e2e-test-bank', 'Orbit Credit Card', 'E2E Orbit Credit',
        'credit', 'rupay', false, true, NULL, 'active')
ON CONFLICT (id) DO NOTHING;

-- E2ERTD is a retired header: template generation refuses it (422 unknown_sender).
INSERT INTO senders (id, issuer_id, display_name, kind, status)
VALUES ('E2EBNK', 'e2e-test-bank', 'E2E Test Bank alerts', 'transactional', 'active'),
       ('E2ERTD', 'e2e-test-bank', 'E2E Test Bank retired header', 'transactional', 'retired')
ON CONFLICT (id) DO NOTHING;

INSERT INTO sources (url, tier, source_type, format, cadence, issuer_id, card_product_id, description)
VALUES
  ('{{DOCS_BASE_URL}}/orbit-terms.pdf', 1, 'issuer_document', 'pdf', 'daily',
   'e2e-test-bank', 'e2e-test-bank-orbit-credit', 'Orbit Credit Card terms (synthetic e2e document)'),
  ('{{DOCS_BASE_URL}}/orbit-fees.pdf', 1, 'issuer_document', 'pdf', 'daily',
   'e2e-test-bank', 'e2e-test-bank-orbit-credit', 'Orbit Credit Card charges (synthetic e2e document)'),
  ('{{DOCS_BASE_URL}}/orbit-product.html', 2, 'issuer_page', 'html', 'daily',
   'e2e-test-bank', 'e2e-test-bank-orbit-credit', 'Orbit Credit Card product page (synthetic e2e page)')
ON CONFLICT (url) DO NOTHING;
