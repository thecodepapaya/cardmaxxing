-- 0011_reset_confirmed_cards.sql
-- Every discovered card the owner had confirmed waits for confirmation again
-- (decisions.md P63).
--
-- A card is confirmed only after a page or document of its own was read and is
-- shown on its row. The cards confirmed before that rule existed were confirmed
-- on their name alone, so they go through it like any other card: one whose page
-- is already stored can be confirmed at once, one without is on hold.
--
-- What is reset: a card discover found, which is a card with an `identity` fact,
-- other than the nine typed into the seed 0120 (such a card can have the fact too,
-- from a rename, and stays as it is). Its confirmed identity facts go back to
-- staging without a decision or dates, as discover staged them; a listed card is a
-- candidate again; and each card gets an `owner_cleared` ledger row, as an Undo on
-- the review page writes. Rejected cards, banks, names, networks and the facts
-- about a card's fees and benefits are not touched: those facts are published
-- again with the card.
--
-- The next nightly snapshot leaves these cards out until they are confirmed again.
-- On an empty database this changes nothing. Data only, no schema change.
--
-- Contract: docs/specs/server-interfaces.md 3.5 and 6.

WITH confirmed AS (
    SELECT f.id AS fact_id, f.entity_id AS card_id, f.reviewed_at
      FROM extracted_facts f
      JOIN card_products p ON p.id = f.entity_id AND p.lifecycle IN ('listed', 'candidate')
     WHERE f.entity_type = 'card_product' AND f.field = 'identity'
       AND (f.status = 'published'
            OR (f.status IN ('staging', 'conflict') AND f.review_decision = 'approved'))
       AND f.entity_id NOT IN (
            'icici-amazon-pay-credit', 'icici-coral-rupay-credit', 'hdfc-millennia-credit',
            'hdfc-millennia-debit', 'axis-my-zone-credit', 'au-ixigo-credit',
            'hdfc-upi-rupay-credit', 'yes-uni-credit', 'hsbc-advance-debit')
), facts AS (
    UPDATE extracted_facts f
       SET status = CASE WHEN EXISTS (SELECT 1 FROM conflicts c
                                       WHERE c.fact_id = f.id AND c.status = 'open')
                         THEN 'conflict' ELSE 'staging' END,
           status_reason = NULL, review_decision = NULL, reviewed_at = NULL, review_note = NULL,
           published_at = NULL, effective_from = NULL, effective_to = NULL
      FROM confirmed r
     WHERE f.id = r.fact_id
), cards AS (
    UPDATE card_products p SET lifecycle = 'candidate'
     WHERE p.id IN (SELECT card_id FROM confirmed)
)
INSERT INTO change_ledger (night, change_kind, reason, entity_type, entity_id, field,
                           old_value, new_value, note)
SELECT (now() AT TIME ZONE 'Asia/Kolkata')::date, 'owner_cleared', 'owner_review',
       'card_product', p.id, 'identity',
       s.state || jsonb_build_object('lifecycle', p.lifecycle, 'review_decision', 'approved',
                                     'reviewed_at', r.reviewed_at),
       s.state || jsonb_build_object('lifecycle', 'candidate', 'review_decision', NULL),
       'reset: a card is confirmed only after its terms or benefits page was read (P63)'
  FROM (SELECT card_id, max(reviewed_at) AS reviewed_at FROM confirmed GROUP BY card_id) r
  JOIN card_products p ON p.id = r.card_id
 CROSS JOIN LATERAL (
       SELECT jsonb_build_object('name', p.name, 'short_name', p.short_name,
                                 'network', p.network, 'aliases', to_jsonb(p.aliases),
                                 'status', p.status, 'decided_by', 'owner-review') AS state) s
 ORDER BY p.id;
