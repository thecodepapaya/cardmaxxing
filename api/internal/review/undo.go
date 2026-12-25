package review

// Taking back a decision on /discovered (server-interfaces.md 3.5, Undo; P48).
//
// Publish is the only stage that turns a decision into a listed card, so until
// it has, or when the decision was a rejection, clearing it is enough: the
// card's row, id and name stay, and discover finds it by them.

import (
	"context"
	"slices"
	"time"

	"github.com/jackc/pgx/v5"
)

// reopenFacts clears the owner's decision on the identity facts of an entity
// that publish has not published, and opens again the conflicts that decision
// closed. every takes all of them, otherwise only the latest decision; of
// approvals always all, because one that is left would still publish the card.
// It returns the latest decision cleared, the zero value when there is none.
func reopenFacts(ctx context.Context, tx pgx.Tx, entityType, entityID string, every bool) (taken takenBack, err error) {
	rows, err := tx.Query(ctx, `SELECT id, review_decision, reviewed_at, review_note FROM extracted_facts
WHERE entity_type = $1 AND entity_id = $2 AND field = 'identity' AND review_decision IS NOT NULL
  AND status IN ('staging', 'conflict', 'rejected') ORDER BY reviewed_at DESC, id DESC FOR UPDATE`, entityType, entityID)
	if err != nil {
		return taken, err
	}
	var ids []int64
	for rows.Next() {
		var id int64
		var x takenBack
		if err := rows.Scan(&id, &x.Decision, &x.At, &x.Note); err != nil {
			rows.Close()
			return taken, err
		}
		if ids == nil {
			taken = x
		}
		if every || (x.Decision == taken.Decision && (x.Decision == "approved" || x.At.Equal(*taken.At))) {
			ids = append(ids, id)
		}
	}
	rows.Close()
	if err := rows.Err(); err != nil || ids == nil {
		return taken, err
	}
	return taken, reopenIDs(ctx, tx, ids)
}

// reopenIDs clears the decision on these facts and opens again the conflicts it closed.
func reopenIDs(ctx context.Context, tx pgx.Tx, ids []int64) error {
	// The decision and the conflicts it closed carry the same time (decideFacts).
	if _, err := tx.Exec(ctx, `UPDATE conflicts SET status = 'open', resolution = NULL, resolved_at = NULL, resolution_note = NULL
WHERE id IN (
  SELECT DISTINCT ON (c.fact_id) c.id FROM conflicts c JOIN extracted_facts f ON f.id = c.fact_id
  WHERE f.id = ANY($1) AND c.status = 'resolved' AND c.resolved_at = f.reviewed_at
    AND c.resolution = CASE f.review_decision WHEN 'approved' THEN 'accept_new' ELSE 'keep_existing' END
    AND NOT EXISTS (SELECT 1 FROM conflicts o WHERE o.fact_id = f.id AND o.status = 'open')
  ORDER BY c.fact_id, c.id DESC)`, ids); err != nil {
		return err
	}
	// Reconcile sends a staging identity fact to review; one with an open conflict is there.
	_, err := tx.Exec(ctx, `UPDATE extracted_facts f SET review_decision = NULL, reviewed_at = NULL, review_note = NULL,
  status = CASE WHEN o.open THEN 'conflict' ELSE 'staging' END,
  status_reason = CASE
    WHEN EXISTS (SELECT 1 FROM card_products p WHERE f.entity_type = 'card_product' AND p.id = f.entity_id AND p.network IS NULL) THEN $2
    WHEN o.open THEN 'needs_review' END
FROM (SELECT i.id, EXISTS (SELECT 1 FROM conflicts c WHERE c.fact_id = i.id AND c.status = 'open') AS open
      FROM unnest($1::bigint[]) i(id)) o
WHERE f.id = o.id`, ids, flagNetworkUnknown)
	return err
}

// takenBack is the decision an undo cleared.
type takenBack struct {
	Decision string // approved, rejected, or "" for none
	At       *time.Time
	Note     *string
}

// record puts the decision into the ledger row's old value and returns the row's
// note. The decision itself wrote no row (publish records a confirmation), so the
// undo's row says what it was, when and why.
func (s *server) record(taken takenBack, old, neu map[string]any) *string {
	old["review_decision"], neu["review_decision"] = taken.Decision, nil
	text := "taken back on the review page: " + map[string]string{"approved": "confirmed", "rejected": "rejected"}[taken.Decision]
	if taken.At != nil {
		old["reviewed_at"] = taken.At.UTC().Format(time.RFC3339)
		text += " " + taken.At.In(s.ist).Format("2006-01-02 15:04 IST")
	}
	if taken.Note != nil {
		old["review_note"] = *taken.Note
		text += " (" + *taken.Note + ")"
	}
	return &text
}

// undoCard makes a decided card wait again.
func (s *server) undoCard(ctx context.Context, tx pgx.Tx, c *cardRow) (string, error) {
	old := c.state()
	rejected := c.Lifecycle == "rejected"
	taken, err := reopenFacts(ctx, tx, "card_product", c.ID, rejected)
	if err != nil {
		return "", err
	}
	switch {
	case rejected:
		taken.Decision = "rejected" // also a card that had no fact when it was rejected
		if err := s.undoSameCard(ctx, tx, c); err != nil {
			return "", err
		}
		c.Lifecycle = "candidate"
		if err := s.saveCard(ctx, tx, c); err != nil {
			return "", err
		}
		if err := reopenPage(ctx, tx, c); err != nil {
			return "", err
		}
	case taken.Decision != "":
	case c.Lifecycle == "listed":
		return "", skipped("published", conflictErr("card %s is published; mark it discontinued when the bank drops it", c.ID))
	default:
		return "unchanged", nil
	}
	neu := c.state()
	if err := s.cardLedger(ctx, tx, "owner_cleared", c.ID, old, neu, s.record(taken, old, neu)); err != nil {
		return "", err
	}
	return "disc_undone", nil
}

// reopenPage has the card's own page and documents read again: discover switches off
// what it found of a card when the card is rejected (P47, P63). For a network variant
// those are the sources of the card it hangs off. What fetch switched off stays off.
// A page found while the card was rejected was tied to it but not made its own; it
// becomes that now, as discover would have done.
func reopenPage(ctx context.Context, tx pgx.Tx, c *cardRow) error {
	if _, err := tx.Exec(ctx, `UPDATE card_products p SET product_url = s.url
FROM (SELECT url FROM sources WHERE card_product_id = $1 AND role = 'product' AND sitemap_url IS NOT NULL
      ORDER BY id LIMIT 1) s
WHERE p.id = $1 AND p.product_url IS NULL
  AND NOT EXISTS (SELECT 1 FROM card_products o WHERE o.product_url = s.url)`, c.ID); err != nil {
		return err
	}
	_, err := tx.Exec(ctx, `UPDATE sources s SET active = true FROM card_products p
WHERE p.id = s.card_product_id AND p.issuer_id = $2
  AND (s.role = 'document' OR (s.role = 'product' AND s.url = p.product_url))
  AND s.origin = 'discovered' AND NOT s.active AND s.fetch_state NOT IN ('disallowed', 'blocked')
  AND (p.id = $1 OR left($1, length(p.id) + 1) = p.id || '-')`, c.ID, c.IssuerID)
	return err
}

// undoSameCard takes a card's name out of the aliases of the card it was said to
// be, when that is why it was rejected and that decision put it there.
func (s *server) undoSameCard(ctx context.Context, tx pgx.Tx, c *cardRow) error {
	var target string
	err := tx.QueryRow(ctx, `
SELECT t.entity_id FROM (
  SELECT change_kind, new_value, created_at FROM change_ledger
  WHERE reason = 'owner_review' AND entity_type = 'card_product' AND entity_id = $1 AND field = 'identity'
  ORDER BY id DESC LIMIT 1) l
JOIN change_ledger t ON t.reason = 'owner_review' AND t.entity_type = 'card_product' AND t.field = 'identity'
  AND t.entity_id = l.new_value->>'same_as' AND t.created_at = l.created_at
WHERE l.change_kind = 'owner_rejected' AND t.new_value->'aliases' ? $2 AND NOT t.old_value->'aliases' ? $2
LIMIT 1`, c.ID, c.Name).Scan(&target)
	if noRows(err) {
		return nil
	}
	if err != nil {
		return err
	}
	other, err := lockCard(ctx, tx, target)
	if err != nil {
		return err
	}
	if !slices.Contains(other.Aliases, c.Name) {
		return nil
	}
	old := other.state()
	other.Aliases = slices.DeleteFunc(slices.Clone(other.Aliases), func(a string) bool { return a == c.Name })
	if err := s.saveCard(ctx, tx, other); err != nil {
		return err
	}
	note := "taken back on the review page: " + c.ID + " is not this card"
	return s.cardLedger(ctx, tx, "owner_cleared", other.ID, old, other.state(), &note)
}

// undoIssuer makes a decided bank wait again.
func (s *server) undoIssuer(ctx context.Context, tx pgx.Tx, id string) (string, error) {
	taken, err := reopenFacts(ctx, tx, "issuer", id, false)
	if err != nil {
		return "", err
	}
	if taken.Decision == "" {
		return "unchanged", nil
	}
	old, neu := map[string]any{"decided_by": ownerBy}, map[string]any{"decided_by": ownerBy}
	note := s.record(taken, old, neu)
	return "disc_issuer_undone", s.writeLedger(ctx, tx, ledgerEntry{Kind: "owner_cleared", EntityType: "issuer", EntityID: id,
		Field: "identity", Old: old, New: neu, Note: note})
}
