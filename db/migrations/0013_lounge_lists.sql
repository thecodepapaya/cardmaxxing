-- 0013_lounge_lists.sql
-- Lounge lists, and which of their lounges a card opens (decisions.md D108;
-- docs/specs/lounges-and-benefits.md 5.6).
--
--   * lounges.zone may be 'both': one room for domestic and international passengers.
--   * lounge_programmes are lists of lounges. A document with two lists for two groups of
--     cards is two rows, told apart by issuer (or operator) and label. lifecycle works as
--     on card_products: a list found by code is a 'candidate' until the owner confirms it.
--     Every existing row, and every seeded one, is 'listed'.
--   * programme_lounges.missing_since: the night a list stopped naming a room the owner
--     had confirmed from a seed. Such a row is never ended by itself (D70).
--   * card_programmes.zones and except_lounges: which rooms of the list the visits open.
--     A card can now have several links to one list, one per rule series, so its domestic
--     and its international visits can both be spent there.
--   * extracted_facts: a card_programme fact is a 'link' now, its id carries the series and
--     its value has the zones and exceptions. The existing ones are rewritten; the ledger
--     is append-only and keeps the old id and field.
--   * change_ledger: a fact is 'withdrawn' also when its room left the list ('left_list').
--
-- destructive-ok: every constraint is replaced by a wider one, so all rows the previous
-- release writes stay valid. Its lounges stage no longer finds the rewritten facts by the
-- field 'rule_series', but the rows it made of them stay.

ALTER TABLE lounges DROP CONSTRAINT lounges_zone_check;
ALTER TABLE lounges ADD CONSTRAINT lounges_zone_check
    CHECK (zone IN ('domestic', 'international', 'both'));

ALTER TABLE lounge_programmes
    ADD COLUMN issuer_id text REFERENCES issuers(id),
    ADD COLUMN label text
        CONSTRAINT lounge_programmes_label_check CHECK (length(btrim(label)) > 0),
    ADD COLUMN aliases text[] NOT NULL DEFAULT '{}'
        CONSTRAINT lounge_programmes_aliases_check CHECK (array_position(aliases, NULL) IS NULL),
    ADD COLUMN lifecycle text NOT NULL DEFAULT 'listed'
        CONSTRAINT lounge_programmes_lifecycle_check
            CHECK (lifecycle IN ('candidate', 'listed', 'rejected'));

COMMENT ON COLUMN lounge_programmes.issuer_id IS
    'The bank whose document prints the list; NULL for a network''s or an aggregator''s';
COMMENT ON COLUMN lounge_programmes.label IS
    'What the document calls the list when it holds several ("Set A"); NULL otherwise';
COMMENT ON COLUMN lounge_programmes.aliases IS
    'Other names a card''s terms may use for exactly this list ("Priority Pass")';
COMMENT ON COLUMN lounge_programmes.lifecycle IS
    'candidate: found in a document, not reviewed; listed: in use; rejected: refused in review. Only listed lists open lounges';
COMMENT ON COLUMN lounge_programmes.website IS
    'The operator''s own page for the list, given to phones as its finder when https';

ALTER TABLE programme_lounges ADD COLUMN missing_since date;
COMMENT ON COLUMN programme_lounges.missing_since IS
    'The night the list stopped naming a room the owner had confirmed from a seed; cleared when it names it again';

ALTER TABLE card_programmes
    ADD COLUMN zones text[]
        CONSTRAINT card_programmes_zones_check CHECK (zones IN (
            '{abroad}', '{domestic}', '{international}', '{abroad,domestic}',
            '{abroad,international}', '{domestic,international}',
            '{abroad,domestic,international}')),
    ADD COLUMN except_lounges text[] NOT NULL DEFAULT '{}'
        CONSTRAINT card_programmes_except_check CHECK (array_position(except_lounges, NULL) IS NULL),
    DROP CONSTRAINT card_programmes_no_overlap,
    -- A row whose series is not known yet counts as one more key, as before.
    ADD CONSTRAINT card_programmes_no_overlap EXCLUDE USING gist (
        card_product_id WITH =, programme_id WITH =, coalesce(rule_series, '') WITH =,
        daterange(effective_from, effective_to, '[)') WITH &&);

COMMENT ON COLUMN card_programmes.zones IS
    'Rooms these visits open, ascending: abroad (outside India), domestic, international; NULL: every room of the rule''s kind';
COMMENT ON COLUMN card_programmes.except_lounges IS
    'Lounge ids on the list this card does not open, ascending';

UPDATE extracted_facts
   SET entity_id = entity_id || ':' || (value #>> '{}'),
       field = 'link',
       value = jsonb_build_object('rule_series', value, 'zones', NULL, 'except', '[]'::jsonb)
 WHERE entity_type = 'card_programme' AND field = 'rule_series'
   AND jsonb_typeof(value) = 'string';

ALTER TABLE change_ledger DROP CONSTRAINT change_ledger_reason_check;
ALTER TABLE change_ledger ADD CONSTRAINT change_ledger_reason_check CHECK (reason IN
    ('auto_publish_tier1', 'review_approved', 'duplicate_benefit', 'left_list',
     'snapshot_rollback', 'owner_review'));

ALTER TABLE change_ledger DROP CONSTRAINT ledger_withdrawn_reason;
ALTER TABLE change_ledger ADD CONSTRAINT ledger_withdrawn_reason CHECK (
    (change_kind = 'withdrawn') = (reason IN ('duplicate_benefit', 'left_list')));
