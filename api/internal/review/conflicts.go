package review

import (
	"context"
	"errors"
	"net/http"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
)

type querier interface {
	Query(ctx context.Context, sql string, args ...any) (pgx.Rows, error)
	QueryRow(ctx context.Context, sql string, args ...any) pgx.Row
}

type fact struct {
	ID             int64
	EntityType     string
	EntityID       string
	Field          string
	Value          string
	SourceID       int64
	SourceURL      string
	Tier           int
	EffectiveFrom  *time.Time
	EffectiveTo    *time.Time
	DocSHA         string
	Page           *int
	Quote          string
	Verified       bool
	Status         string
	StatusReason   *string
	ReviewDecision *string
	ReviewNote     *string
	PageText       string
	PageTruncated  bool
}

const factSelect = `
SELECT f.id, f.entity_type, f.entity_id, f.field, f.value::text, f.source_id, s.url, f.tier,
       f.effective_from, f.effective_to, f.citation_document_sha256, f.citation_page,
       f.citation_quote, f.citation_verified, f.status, f.status_reason,
       f.review_decision, f.review_note
FROM extracted_facts f JOIN sources s ON s.id = f.source_id`

func scanFact(row pgx.Row) (*fact, error) {
	var f fact
	var val string
	err := row.Scan(&f.ID, &f.EntityType, &f.EntityID, &f.Field, &val, &f.SourceID, &f.SourceURL, &f.Tier,
		&f.EffectiveFrom, &f.EffectiveTo, &f.DocSHA, &f.Page, &f.Quote, &f.Verified, &f.Status,
		&f.StatusReason, &f.ReviewDecision, &f.ReviewNote)
	if err != nil {
		return nil, err
	}
	f.Value = compactJSON([]byte(val))
	return &f, nil
}

func loadFact(ctx context.Context, q querier, id int64) (*fact, error) {
	f, err := scanFact(q.QueryRow(ctx, factSelect+` WHERE f.id = $1`, id))
	if err != nil {
		return nil, err
	}
	pageNo := 1
	if f.Page != nil {
		pageNo = *f.Page
	}
	var text string
	err = q.QueryRow(ctx, `SELECT text FROM raw_document_pages WHERE document_sha256 = $1 AND page_no = $2`,
		f.DocSHA, pageNo).Scan(&text)
	switch {
	case err == nil:
		const max = 20000
		if len([]rune(text)) > max {
			f.PageTruncated = true
		}
		f.PageText = clip(text, max)
	case errors.Is(err, pgx.ErrNoRows):
	default:
		return nil, err
	}
	return f, nil
}

type conflictRow struct {
	ID        int64
	Kind      string
	Detail    *string
	Status    string
	CreatedAt time.Time
	Fact      *fact
	Existing  *fact
	// Resolution fields, set when Status is "resolved".
	Resolution *string
	ResolvedAt *time.Time
	Note       *string
	RunID      int64
}

func (s *server) conflicts(r *http.Request) (string, any, error) {
	rows, err := s.db.Query(r.Context(), `
SELECT c.id, c.kind, c.detail, c.created_at, c.fact_id, c.existing_fact_id
FROM conflicts c JOIN extracted_facts f ON f.id = c.fact_id
WHERE c.status = 'open' AND NOT `+discoveryConflictSQL+` AND NOT `+loungeConflictSQL+`
ORDER BY c.created_at DESC, c.id DESC LIMIT 200`)
	if err != nil {
		return "", nil, err
	}
	type head struct {
		row    conflictRow
		eid    *int64
		factID int64
	}
	var heads []head
	for rows.Next() {
		var h head
		if err := rows.Scan(&h.row.ID, &h.row.Kind, &h.row.Detail, &h.row.CreatedAt, &h.factID, &h.eid); err != nil {
			rows.Close()
			return "", nil, err
		}
		heads = append(heads, h)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return "", nil, err
	}
	ids := make([]int64, 0, 2*len(heads))
	for _, h := range heads {
		ids = append(ids, h.factID)
		if h.eid != nil {
			ids = append(ids, *h.eid)
		}
	}
	facts := map[int64]*fact{}
	frows, err := s.db.Query(r.Context(), factSelect+` WHERE f.id = ANY($1)`, ids)
	if err != nil {
		return "", nil, err
	}
	for frows.Next() {
		f, err := scanFact(frows)
		if err != nil {
			frows.Close()
			return "", nil, err
		}
		facts[f.ID] = f
	}
	frows.Close()
	if err := frows.Err(); err != nil {
		return "", nil, err
	}
	out := make([]conflictRow, 0, len(heads))
	for _, h := range heads {
		row := h.row
		if row.Fact = facts[h.factID]; row.Fact == nil {
			return "", nil, pgx.ErrNoRows
		}
		if h.eid != nil {
			if row.Existing = facts[*h.eid]; row.Existing == nil {
				return "", nil, pgx.ErrNoRows
			}
		}
		out = append(out, row)
	}
	return "conflicts", map[string]any{"Nav": "conflicts", "Rows": out, "Msg": r.URL.Query().Get("msg")}, nil
}

type lounge struct {
	ID    string
	Label string
}

func (s *server) conflict(r *http.Request) (string, any, error) {
	id, err := pathID(r)
	if err != nil {
		return "", nil, err
	}
	var c conflictRow
	var factID int64
	var eid *int64
	err = s.db.QueryRow(r.Context(), `
SELECT id, run_id, kind, detail, status, created_at, resolution, resolved_at, resolution_note, fact_id, existing_fact_id
FROM conflicts WHERE id = $1`, id).Scan(&c.ID, &c.RunID, &c.Kind, &c.Detail, &c.Status, &c.CreatedAt,
		&c.Resolution, &c.ResolvedAt, &c.Note, &factID, &eid)
	if errors.Is(err, pgx.ErrNoRows) {
		return "", nil, notFound("conflict")
	}
	if err != nil {
		return "", nil, err
	}
	if c.Fact, err = loadFact(r.Context(), s.db, factID); err != nil {
		return "", nil, err
	}
	if eid != nil {
		if c.Existing, err = loadFact(r.Context(), s.db, *eid); err != nil {
			return "", nil, err
		}
	}
	// Identity facts and the flags of discovered cards are decided on /discovered.
	discovery := c.Fact.Field == "identity" || (c.Detail != nil && strings.HasPrefix(*c.Detail, flagNotListed))
	data := map[string]any{"Nav": "conflicts", "C": c, "Discovery": discovery}
	if c.Status == "open" {
		f := &finding{ID: factID}
		err := s.db.QueryRow(r.Context(), `SELECT f.entity_type, f.entity_id, `+foundListSQL+` FROM conflicts c JOIN extracted_facts f ON f.id = c.fact_id
WHERE c.id = $1 AND `+loungeConflictSQL, id).Scan(&f.Type, &f.Entity, &f.List)
		switch {
		case err == nil:
			// Its line on the list's page is that of all readings of it together.
			all, err := findings(r.Context(), s.db, "", f.Type, f.Entity)
			if err != nil {
				return "", nil, err
			}
			if len(all) > 0 {
				f = all[0]
			}
			data["Lounge"] = f.path("")
		case !noRows(err):
			return "", nil, err
		}
	}
	if c.Kind == "lounge_match_ambiguous" && c.Status == "open" {
		rows, err := s.db.Query(r.Context(), `
SELECT id, name || ' (' || location_code || coalesce(' ' || terminal, '') || ', ' || kind || ')'
FROM lounges WHERE status = 'active' ORDER BY location_code, name LIMIT 1000`)
		if err != nil {
			return "", nil, err
		}
		defer rows.Close()
		var ls []lounge
		for rows.Next() {
			var l lounge
			if err := rows.Scan(&l.ID, &l.Label); err != nil {
				return "", nil, err
			}
			ls = append(ls, l)
		}
		if err := rows.Err(); err != nil {
			return "", nil, err
		}
		data["Lounges"] = ls
	}
	return "conflict", data, nil
}

// lockOpenConflict loads the conflict row FOR UPDATE and requires it to be open
// and not one of /discovered's: an identity fact is confirmed there, where the
// checks on the card (network known, no open duplicate flag) are made.
func lockOpenConflict(ctx context.Context, tx pgx.Tx, id int64) (factID int64, kind string, err error) {
	var status string
	var discovery, lounge bool
	err = tx.QueryRow(ctx, `SELECT c.fact_id, c.kind, c.status, `+discoveryConflictSQL+`, `+loungeConflictSQL+`
FROM conflicts c JOIN extracted_facts f ON f.id = c.fact_id WHERE c.id = $1 FOR UPDATE OF c`, id).
		Scan(&factID, &kind, &status, &discovery, &lounge)
	if errors.Is(err, pgx.ErrNoRows) {
		return 0, "", notFound("conflict")
	}
	if err != nil {
		return 0, "", err
	}
	if status != "open" {
		return 0, "", conflictErr("conflict %d is already resolved", id)
	}
	if discovery {
		return 0, "", conflictErr("conflict %d is about a card or bank found on a listing page; decide it on /discovered", id)
	}
	if lounge {
		return 0, "", conflictErr("conflict %d is about a lounge or a card's link to a list; decide it on /lounges", id)
	}
	return factID, kind, nil
}

func (s *server) resolveConflict(r *http.Request) (string, error) {
	id, err := pathID(r)
	if err != nil {
		return "", err
	}
	resolution := r.PostFormValue("resolution")
	var decision string
	switch resolution {
	case "accept_new":
		decision = "approved"
	case "keep_existing":
		decision = "rejected"
	default:
		return "", badRequest("resolution must be accept_new or keep_existing")
	}
	note := trimNote(r.PostFormValue("note"))
	ctx := r.Context()
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	factID, kind, err := lockOpenConflict(ctx, tx, id)
	if err != nil {
		return "", err
	}
	if kind == "lounge_match_ambiguous" {
		return "", badRequest("ambiguous lounge matches are resolved by mapping the lounge")
	}
	if kind == "owner_review_disagrees" {
		// The fact is already published; only the link row and the owner's
		// decision are in question, so the decision takes effect now.
		if err := s.resolveOwnerConflict(ctx, tx, id, factID, resolution, note); err != nil {
			return "", err
		}
		if err := tx.Commit(ctx); err != nil {
			return "", err
		}
		if resolution == "accept_new" {
			return "/conflicts?msg=owner_replaced", nil
		}
		return "/conflicts?msg=owner_kept", nil
	}
	if resolution == "accept_new" {
		if err := s.refuseSecondQuota(ctx, tx, factID); err != nil {
			return "", err
		}
	}
	now := s.now()
	if _, err := tx.Exec(ctx, `UPDATE conflicts SET status = 'resolved', resolution = $2, resolved_at = $3, resolution_note = $4
WHERE id = $1`, id, resolution, now, note); err != nil {
		return "", err
	}
	// Only the review columns of the new fact change; publish applies the decision.
	if _, err := tx.Exec(ctx, `UPDATE extracted_facts SET review_decision = $2, reviewed_at = $3, review_note = $4
WHERE id = $1`, factID, decision, now, note); err != nil {
		return "", err
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return "/conflicts?msg=resolved", nil
}

// refuseSecondQuota refuses to approve a counted benefit rule (one with a quota)
// while another series of the same product and benefit type is published, or
// approved and waiting for publish, on an overlapping period. The catalog allows
// one such series (catalog-schema.md 3, rule 4), so accepting it would fail every
// later snapshot build.
func (s *server) refuseSecondQuota(ctx context.Context, tx pgx.Tx, factID int64) error {
	var otherID int64
	var series string
	err := tx.QueryRow(ctx, `
SELECT o.id, o.entity_id
FROM extracted_facts f JOIN extracted_facts o
  ON o.entity_type = f.entity_type AND o.field = f.field AND o.entity_id <> f.entity_id
 AND o.value->>'product_id' = f.value->>'product_id'
 AND o.value->>'benefit_type' = f.value->>'benefit_type'
WHERE f.id = $1 AND f.entity_type = 'benefit_rule'
  AND f.value->>'quota' IS NOT NULL AND o.value->>'quota' IS NOT NULL
  AND (o.status = 'published' OR (o.status IN ('staging', 'conflict') AND o.review_decision = 'approved'))
  AND (o.effective_to IS NULL OR o.effective_to > $2::date)
  AND daterange(o.effective_from, o.effective_to, '[)') && daterange(f.effective_from, f.effective_to, '[)')
ORDER BY o.id LIMIT 1`, factID, s.night()).Scan(&otherID, &series)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil
	}
	if err != nil {
		return err
	}
	return conflictErr("cannot accept: this card already has a counted benefit of the same type, %s (fact %d), "+
		"and the catalog can hold only one. Nothing was changed; keep the existing one instead", series, otherID)
}

func (s *server) mapLounge(r *http.Request) (string, error) {
	id, err := pathID(r)
	if err != nil {
		return "", err
	}
	loungeID := strings.TrimSpace(r.PostFormValue("lounge_id"))
	if loungeID == "" {
		return "", badRequest("lounge_id is required")
	}
	note := trimNote(r.PostFormValue("note"))
	ctx := r.Context()
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	factID, kind, err := lockOpenConflict(ctx, tx, id)
	if err != nil {
		return "", err
	}
	if kind != "lounge_match_ambiguous" {
		return "", badRequest("only lounge_match_ambiguous conflicts can be mapped to a lounge")
	}
	var exists bool
	if err := tx.QueryRow(ctx, `SELECT EXISTS (SELECT 1 FROM lounges WHERE id = $1 AND status = 'active')`, loungeID).Scan(&exists); err != nil {
		return "", err
	}
	if !exists {
		return "", badRequest("unknown or inactive lounge")
	}
	// lounge_listing entity id: <programme_id>:<place>:<normalised name>, where place
	// is <location_code>/<terminal>/<zone> (only the code in old facts); value: {name, location_code, terminal, ...}.
	var entityType, entityID string
	var name, locationCode, terminal *string
	var sourceID int64
	err = tx.QueryRow(ctx, `
SELECT entity_type, entity_id, source_id, value->>'name', value->>'location_code', value->>'terminal'
FROM extracted_facts WHERE id = $1`, factID).Scan(&entityType, &entityID, &sourceID, &name, &locationCode, &terminal)
	if err != nil {
		return "", err
	}
	parts := strings.SplitN(entityID, ":", 3)
	if entityType != "lounge_listing" || len(parts) != 3 || name == nil || locationCode == nil {
		return "", conflictErr("fact %d is not a lounge listing with a usable name and location", factID)
	}
	programme, normalised := parts[0], parts[2]
	if terminal != nil && *terminal == "" {
		terminal = nil
	}
	var dup bool
	if err := tx.QueryRow(ctx, `
SELECT EXISTS (SELECT 1 FROM lounge_aliases
  WHERE coalesce(programme_id, '') = $1 AND location_code = $2
    AND coalesce(raw_terminal, '') = coalesce($3::text, '') AND normalised_name = $4)`,
		programme, *locationCode, terminal, normalised).Scan(&dup); err != nil {
		return "", err
	}
	if dup {
		return "", conflictErr("an alias for this listing already exists")
	}
	if _, err := tx.Exec(ctx, `
INSERT INTO lounge_aliases (lounge_id, programme_id, source_id, raw_name, location_code, raw_terminal, normalised_name, match_method)
VALUES ($1, $2, $3, $4, $5, $6, $7, 'manual')`,
		loungeID, programme, sourceID, *name, *locationCode, terminal, normalised); err != nil {
		return "", err
	}
	if _, err := tx.Exec(ctx, `UPDATE conflicts SET status = 'resolved', resolution = 'accept_new', resolved_at = $2, resolution_note = $3
WHERE id = $1`, id, s.now(), note); err != nil {
		return "", err
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return "/conflicts?msg=mapped", nil
}
