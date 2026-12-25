-- 0010_stepped_fetch.sql
-- The stepped fetch (decisions.md D110, P64): a page that refuses the direct request is
-- asked for through ScrapingBee without, then with, JavaScript.
--
--   * sources.fetch_step: the step that last worked. The direct request is always tried
--     first; a paid climb then starts at this step. cheaper_tried_at: when a climb last
--     tried every paid step.
--   * source_fetches.fetch_step: the last step that night's fetch got an answer from.
--   * pipeline_runs.scrapingbee_credits: credits the night has cost, written after every
--     paid request, so the figure is right for a run that is killed or repeated.
--
-- Step names are data of the scraper (scraper/scraper/fetch/scrapingbee.py), so the
-- columns hold any short name and a new step needs no migration.
--
-- Additive; no data is changed. The previous release neither reads nor writes these.
--
-- Contract: docs/specs/server-interfaces.md 4.4 ("Stepped fetch") and 6.

ALTER TABLE sources
    ADD COLUMN fetch_step text NOT NULL DEFAULT 'direct'
        CONSTRAINT sources_fetch_step_check CHECK (fetch_step ~ '^[a-z][a-z0-9_]{0,39}$'),
    ADD COLUMN cheaper_tried_at timestamptz;

ALTER TABLE source_fetches
    ADD COLUMN fetch_step text
        CONSTRAINT source_fetches_fetch_step_check
            CHECK (fetch_step IS NULL OR fetch_step ~ '^[a-z][a-z0-9_]{0,39}$');

ALTER TABLE pipeline_runs
    ADD COLUMN scrapingbee_credits integer NOT NULL DEFAULT 0
        CONSTRAINT pipeline_runs_scrapingbee_credits_check CHECK (scrapingbee_credits >= 0);

COMMENT ON COLUMN sources.fetch_step IS
    'How the page was last read: direct, scrapingbee or scrapingbee_js. A paid climb starts there';
COMMENT ON COLUMN sources.cheaper_tried_at IS
    'When a climb last tried every paid step; NULL: the next climb tries them all';
COMMENT ON COLUMN source_fetches.fetch_step IS
    'The last step that said something about the page; held: its host was left alone that night; NULL: not requested, or before 0010';
COMMENT ON COLUMN pipeline_runs.scrapingbee_credits IS
    'ScrapingBee credits spent in this night, all passes';
