-- A bank whose cards are known from its sitemap alone (P47): an issuer row with a
-- website and no listing page. Applied only by tests/e2e/e2e.py, whose document
-- server also serves the sitemap (make_docs.meadowlark_sitemaps); smoke and dev do not
-- load it. {{DOCS_BASE_URL}} is replaced. Every name here is invented.
INSERT INTO issuers (id, name, short_name, website, issuer_type, domains, size_rank)
VALUES ('meadowlark-bank', 'Meadowlark Bank', 'Meadowlark', '{{DOCS_BASE_URL}}/', 'private',
        '{127.0.0.1}', 1)
ON CONFLICT (id) DO NOTHING;
