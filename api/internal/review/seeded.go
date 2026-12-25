package review

// Owner review of seeded lounge data (decisions.md D70, server-interfaces.md 3.5).
//
// Seeded programme_lounges rows have no fact behind them, so the data pack leaves
// them out until the owner confirms them here. The owner can also set and
// confirm which lounge programme a card's lounge rule series is spent at
// (card_programmes). Every decision is recorded on the row (owner_decision,
// owner_decided_at, owner_decided_by = 'owner-review') and written to the change
// ledger with reason 'owner_review'; the next data pack carries it (its lounges
// part, data-pack.md section 14). Only rows with no fact take
// an owner decision: a fact-backed row is governed by its citation.

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/url"
	"slices"
	"strconv"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
)

const ownerBy = "owner-review"

// loungeRuleTypes are the benefit types whose quota is spent at lounges
// (catalog-schema.md section 3).
var loungeRuleTypes = []string{"domestic_airport_lounge", "international_airport_lounge", "airport_lounge", "railway_lounge", "lounge_guest_visit"}

// linkZones are the answers to "where do these visits work": what card_programmes.zones may
// hold, by the form's value. The empty value is every room of the rule's kind.
var linkZones = map[string][]string{
	"":                     nil,
	"domestic":             {"domestic"},
	"international":        {"international"},
	"abroad":               {"abroad"},
	"abroad,international": {"abroad", "international"},
}

// zonesProblem is link_problem of scraper/publish/validate.py (catalog-schema.md rule 9): a
// link it names would be left out of every snapshot.
func zonesProblem(benefitType string, zones []string) string {
	switch {
	case benefitType == "railway_lounge" && zones != nil:
		return "a railway rule has no zones"
	case benefitType == "international_airport_lounge" && zones == nil:
		return "say where these international visits work: banks differ, and it is not guessed"
	}
	return ""
}

type seededProgramme struct {
	ID, Name                               string
	Unreviewed, Confirmed, Rejected, Cited int
	Uncitable                              int
	Open                                   bool
	Rows                                   []seededRow
}

type seededRow struct {
	ID                         int64
	LoungeID, Name, Kind, Code string
	City                       string
	Terminal, Zone             *string
	From, To                   *time.Time
	FactID                     *int64
	Decision                   *string
	DecidedAt                  *time.Time
	Quote, SourceURL           *string
	Citable                    bool
}

type ownerCardProgramme struct {
	ID                 int64
	Product, Programme string
	Series             *string
	Zones              []string
	Decision           *string
	DecidedAt          *time.Time
	From, To           *time.Time
}

type loungeRuleOption struct {
	Value, Label string
}

type option struct{ ID, Label string }

func (s *server) seeded(r *http.Request) (string, any, error) {
	ctx := r.Context()
	open := r.URL.Query().Get("open")
	rows, err := s.db.Query(ctx, `
SELECT pl.id, pl.programme_id, g.name, l.id, l.name, l.kind, l.location_code, l.city, l.terminal, l.zone,
       pl.effective_from, pl.effective_to, pl.fact_id, pl.owner_decision, pl.owner_decided_at,
       sc.raw_name, sc.url
FROM programme_lounges pl
JOIN lounge_programmes g ON g.id = pl.programme_id
JOIN lounges l ON l.id = pl.lounge_id
LEFT JOIN LATERAL (
    SELECT a.raw_name, s.url FROM lounge_aliases a
    JOIN sources s ON s.id = a.source_id
    JOIN seed_documents d ON d.source_id = a.source_id
    WHERE a.lounge_id = pl.lounge_id AND a.programme_id = pl.programme_id AND s.tier BETWEEN 1 AND 3
    ORDER BY a.id LIMIT 1) sc ON true
WHERE pl.programme_id IN (SELECT programme_id FROM programme_lounges WHERE fact_id IS NULL)
ORDER BY pl.programme_id, l.location_code, l.name, pl.id`)
	if err != nil {
		return "", nil, err
	}
	byID := map[string]*seededProgramme{}
	var order []string
	for rows.Next() {
		var x seededRow
		var pid, pname string
		if err := rows.Scan(&x.ID, &pid, &pname, &x.LoungeID, &x.Name, &x.Kind, &x.Code, &x.City, &x.Terminal, &x.Zone,
			&x.From, &x.To, &x.FactID, &x.Decision, &x.DecidedAt, &x.Quote, &x.SourceURL); err != nil {
			rows.Close()
			return "", nil, err
		}
		x.Citable = x.Quote != nil
		p := byID[pid]
		if p == nil {
			p = &seededProgramme{ID: pid, Name: pname, Open: pid == open}
			byID[pid] = p
			order = append(order, pid)
		}
		switch {
		case x.FactID != nil:
			p.Cited++
		case x.Decision == nil:
			p.Unreviewed++
		case *x.Decision == "confirmed":
			p.Confirmed++
		default:
			p.Rejected++
		}
		if x.FactID == nil && !x.Citable {
			p.Uncitable++
		}
		p.Rows = append(p.Rows, x)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return "", nil, err
	}
	progs := make([]*seededProgramme, 0, len(order))
	total := 0
	for _, id := range order {
		progs = append(progs, byID[id])
		total += byID[id].Unreviewed
	}

	cards, err := s.ownerCardProgrammes(ctx)
	if err != nil {
		return "", nil, err
	}
	rules, err := s.loungeRuleOptions(ctx)
	if err != nil {
		return "", nil, err
	}
	allProgs, err := s.programmeOptions(ctx)
	if err != nil {
		return "", nil, err
	}
	return "seeded", map[string]any{
		"Nav": "seeded", "Msg": r.URL.Query().Get("msg"), "Programmes": progs, "Unreviewed": total,
		"Cards": cards, "Rules": rules, "AllProgrammes": allProgs,
	}, nil
}

func (s *server) ownerCardProgrammes(ctx context.Context) ([]ownerCardProgramme, error) {
	rows, err := s.db.Query(ctx, `
SELECT id, card_product_id, programme_id, rule_series, zones, owner_decision, owner_decided_at, effective_from, effective_to
FROM card_programmes WHERE fact_id IS NULL ORDER BY card_product_id, programme_id, id`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []ownerCardProgramme
	for rows.Next() {
		var c ownerCardProgramme
		if err := rows.Scan(&c.ID, &c.Product, &c.Programme, &c.Series, &c.Zones, &c.Decision, &c.DecidedAt, &c.From, &c.To); err != nil {
			return nil, err
		}
		out = append(out, c)
	}
	return out, rows.Err()
}

// loungeRuleOptions lists (product, series) pairs of published lounge rules:
// the only series a card programme may name (catalog rule 9).
func (s *server) loungeRuleOptions(ctx context.Context) ([]loungeRuleOption, error) {
	rows, err := s.db.Query(ctx, `
SELECT DISTINCT f.value->>'product_id', f.entity_id, f.value->>'benefit_type'
FROM extracted_facts f JOIN card_products p ON p.id = f.value->>'product_id'
WHERE f.status = 'published' AND f.entity_type = 'benefit_rule' AND f.field = 'rule'
  AND f.value->>'benefit_type' = ANY($1)
ORDER BY 1, 2`, loungeRuleTypes)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []loungeRuleOption
	for rows.Next() {
		var product, series, typ string
		if err := rows.Scan(&product, &series, &typ); err != nil {
			return nil, err
		}
		out = append(out, loungeRuleOption{Value: product + "|" + series, Label: product + ": " + series + " (" + typ + ")"})
	}
	return out, rows.Err()
}

func (s *server) programmeOptions(ctx context.Context) ([]option, error) {
	rows, err := s.db.Query(ctx, `SELECT id, name FROM lounge_programmes ORDER BY id`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []option
	for rows.Next() {
		var o option
		if err := rows.Scan(&o.ID, &o.Label); err != nil {
			return nil, err
		}
		out = append(out, o)
	}
	return out, rows.Err()
}

// ---------------------------------------------------------------------------
// Actions
// ---------------------------------------------------------------------------

// ownerAction maps a form action to the decision it sets and its ledger kind.
func ownerAction(action string) (decision *string, kind string, err error) {
	switch action {
	case "confirm":
		d := "confirmed"
		return &d, "owner_confirmed", nil
	case "reject":
		d := "rejected"
		return &d, "owner_rejected", nil
	case "undo":
		return nil, "owner_cleared", nil
	}
	return nil, "", notFound("action")
}

type ledgerEntry struct {
	Kind, EntityType, EntityID, Field string
	Old, New                          map[string]any
	From, To                          *time.Time
	Note                              *string
}

func (s *server) night() string { return s.now().In(s.ist).Format("2006-01-02") }

func (s *server) writeLedger(ctx context.Context, tx pgx.Tx, e ledgerEntry) error {
	newJSON, err := json.Marshal(e.New)
	if err != nil {
		return err
	}
	var oldJSON []byte
	if e.Old != nil {
		if oldJSON, err = json.Marshal(e.Old); err != nil {
			return err
		}
	}
	_, err = tx.Exec(ctx, `
INSERT INTO change_ledger (night, change_kind, reason, entity_type, entity_id, field, old_value, new_value,
                           effective_from, effective_to, note)
VALUES ($1, $2, 'owner_review', $3, $4, $5, $6::jsonb, $7::jsonb, $8, $9, $10)`,
		s.night(), e.Kind, e.EntityType, e.EntityID, e.Field, nullJSON(oldJSON), string(newJSON), e.From, e.To, e.Note)
	return err
}

func nullJSON(b []byte) *string {
	if b == nil {
		return nil
	}
	v := string(b)
	return &v
}

func dateStr(t *time.Time) any {
	if t == nil {
		return nil
	}
	return t.Format("2006-01-02")
}

func decisionValue(d *string) any {
	if d == nil {
		return nil
	}
	return *d
}

func membershipState(decision *string, from, to *time.Time) map[string]any {
	return map[string]any{"owner_decision": decisionValue(decision), "decided_by": ownerBy,
		"effective_from": dateStr(from), "effective_to": dateStr(to)}
}

func ownerNote(r *http.Request, def string) *string {
	if n := trimNote(r.PostFormValue("note")); n != nil {
		return n
	}
	return &def
}

func seededRedirect(msg, programme string) string {
	v := url.Values{"msg": {msg}}
	frag := ""
	if programme != "" {
		v.Set("open", programme)
		frag = "#p-" + programme
	}
	return "/seeded?" + v.Encode() + frag
}

func seededBack(programme string) string {
	return "/seeded?" + url.Values{"open": {programme}}.Encode() + "#p-" + programme
}

func decisionSQL(decision *string) (any, any) {
	if decision == nil {
		return nil, nil
	}
	return *decision, ownerBy
}

// loungeRowAction confirms, rejects or clears the decision on one seeded row.
func (s *server) loungeRowAction(r *http.Request) (string, error) {
	id, err := pathID(r)
	if err != nil {
		return "", err
	}
	decision, kind, err := ownerAction(r.PathValue("action"))
	if err != nil {
		return "", err
	}
	ctx := r.Context()
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var programme, lounge string
	var factID *int64
	var old *string
	var from, to *time.Time
	err = tx.QueryRow(ctx, `SELECT programme_id, lounge_id, fact_id, owner_decision, effective_from, effective_to
FROM programme_lounges WHERE id = $1 FOR UPDATE`, id).Scan(&programme, &lounge, &factID, &old, &from, &to)
	if noRows(err) {
		return "", notFound("programme lounge row")
	}
	if err != nil {
		return "", err
	}
	if factID != nil {
		return "", conflictErr("row %d is backed by published fact %d; owner review applies only to rows with no fact", id, *factID)
	}
	if sameDecision(old, decision) {
		return seededRedirect("unchanged", programme), nil
	}
	d, by := decisionSQL(decision)
	if _, err := tx.Exec(ctx, `UPDATE programme_lounges SET owner_decision = $2::text,
  owner_decided_at = CASE WHEN $2::text IS NULL THEN NULL ELSE $3::timestamptz END, owner_decided_by = $4::text
WHERE id = $1`, id, d, s.now(), by); err != nil {
		return "", err
	}
	if err := s.writeLedger(ctx, tx, ledgerEntry{
		Kind: kind, EntityType: "programme_lounge", EntityID: programme + ":" + lounge, Field: "membership",
		Old: membershipState(old, from, to), New: membershipState(decision, from, to), From: from, To: to,
		Note: ownerNote(r, "owner review on the review page"),
	}); err != nil {
		return "", err
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return seededRedirect(r.PathValue("action")+"ed", programme), nil
}

func sameDecision(a, b *string) bool {
	if a == nil || b == nil {
		return a == nil && b == nil
	}
	return *a == *b
}

// programmeBulk confirms every unreviewed seeded row of a programme, or clears
// every owner decision on its rows (undo). One ledger row per changed row.
func (s *server) programmeBulk(r *http.Request) (string, error) {
	programme := r.PathValue("programme")
	action := r.PathValue("action")
	var where string
	var decision *string
	var kind string
	switch action {
	case "confirm":
		d := "confirmed"
		decision, kind, where = &d, "owner_confirmed", "owner_decision IS NULL"
	case "undo":
		kind, where = "owner_cleared", "owner_decision IS NOT NULL"
	default:
		return "", notFound("action")
	}
	ctx := r.Context()
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var exists bool
	if err := tx.QueryRow(ctx, `SELECT EXISTS (SELECT 1 FROM lounge_programmes WHERE id = $1)`, programme).Scan(&exists); err != nil {
		return "", err
	}
	if !exists {
		return "", notFound("lounge programme")
	}
	type changed struct {
		lounge   string
		name     string
		old      *string
		from, to *time.Time
	}
	rows, err := tx.Query(ctx, `SELECT lounge_id, (SELECT l.name || ', ' || l.location_code FROM lounges l WHERE l.id = lounge_id),
  owner_decision, effective_from, effective_to FROM programme_lounges
WHERE programme_id = $1 AND fact_id IS NULL AND `+where+` ORDER BY id FOR UPDATE`, programme)
	if err != nil {
		return "", err
	}
	var todo []changed
	for rows.Next() {
		var c changed
		if err := rows.Scan(&c.lounge, &c.name, &c.old, &c.from, &c.to); err != nil {
			rows.Close()
			return "", err
		}
		todo = append(todo, c)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return "", err
	}
	if len(todo) == 0 {
		return seededRedirect("unchanged", programme), nil
	}
	listed := make([]string, len(todo))
	for i, c := range todo {
		if listed[i] = c.lounge; c.old != nil {
			listed[i] += "\t" + *c.old
		}
	}
	if sure := sureOf(listed, action); (action == "undo" || len(todo) > askAbove) && !agreed(r, sure) {
		n := strconv.Itoa(len(todo))
		a := &askFirst{Nav: "seeded", Sure: sure, Title: "Confirm " + n + " lounges?",
			Text: "The next nightly snapshot gives them to phones. Each can be undone on its own.", Yes: "Yes, confirm " + n + " lounges",
			Action: "/seeded/programmes/" + programme + "/" + action, Back: seededBack(programme)}
		if action == "undo" {
			a.Title, a.Yes, a.Danger = "Undo "+n+" decisions?", "Yes, undo "+n, true
			a.Text = "These lounges wait again, and the confirmed ones leave phones with the next nightly snapshot. " +
				"This cannot be taken back: each lounge would have to be decided again."
		}
		for _, c := range todo {
			line := c.name
			if c.old != nil {
				line += ": " + *c.old + " now"
			}
			a.Names = append(a.Names, line)
		}
		return "", a.repeat(r, "note")
	}
	d, by := decisionSQL(decision)
	if _, err := tx.Exec(ctx, `UPDATE programme_lounges SET owner_decision = $2::text,
  owner_decided_at = CASE WHEN $2::text IS NULL THEN NULL ELSE $3::timestamptz END, owner_decided_by = $4::text
WHERE programme_id = $1 AND fact_id IS NULL AND `+where, programme, d, s.now(), by); err != nil {
		return "", err
	}
	note := ownerNote(r, "bulk owner review of programme "+programme)
	for _, c := range todo {
		if err := s.writeLedger(ctx, tx, ledgerEntry{
			Kind: kind, EntityType: "programme_lounge", EntityID: programme + ":" + c.lounge, Field: "membership",
			Old: membershipState(c.old, c.from, c.to), New: membershipState(decision, c.from, c.to),
			From: c.from, To: c.to, Note: note,
		}); err != nil {
			return "", err
		}
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return seededRedirect("bulk_"+action, programme), nil
}

func cardState(series *string, zones []string, decision *string, from, to *time.Time) map[string]any {
	m := membershipState(decision, from, to)
	if series != nil {
		m["rule_series"] = *series
	} else {
		m["rule_series"] = nil
	}
	if zones != nil {
		m["zones"] = zones
	}
	return m
}

// setCardProgramme sets and confirms which programme a card's lounge rule series is spent at.
func (s *server) setCardProgramme(r *http.Request) (string, error) {
	product, series, ok := strings.Cut(r.PostFormValue("rule"), "|")
	programme := strings.TrimSpace(r.PostFormValue("programme"))
	if !ok || product == "" || series == "" || programme == "" {
		return "", badRequest("choose a card lounge rule and a programme")
	}
	zones, ok := linkZones[r.PostFormValue("zones")]
	if !ok {
		return "", badRequest("unknown zones")
	}
	ctx := r.Context()
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var benefitType *string
	var progOK bool
	if err := tx.QueryRow(ctx, `
SELECT (SELECT f.value->>'benefit_type' FROM extracted_facts f
         WHERE f.status = 'published' AND f.entity_type = 'benefit_rule'
           AND f.field = 'rule' AND f.entity_id = $2 AND f.value->>'product_id' = $1
           AND f.value->>'benefit_type' = ANY($4)
           AND EXISTS (SELECT 1 FROM card_products p WHERE p.id = $1)
         ORDER BY f.id DESC LIMIT 1),
       EXISTS (SELECT 1 FROM lounge_programmes WHERE id = $3)`, product, series, programme, loungeRuleTypes).
		Scan(&benefitType, &progOK); err != nil {
		return "", err
	}
	if benefitType == nil {
		return "", badRequest("%s is not a published lounge rule series of %s", series, product)
	}
	if !progOK {
		return "", badRequest("unknown lounge programme")
	}
	if problem := zonesProblem(*benefitType, zones); problem != "" {
		return "", badRequest("%s", problem)
	}
	type existing struct {
		id       int64
		factID   *int64
		series   *string
		zones    []string
		decision *string
		from, to *time.Time
	}
	// A card has one link to a list for each rule: its domestic and its international visits
	// can both be spent there.
	rows, err := tx.Query(ctx, `SELECT id, fact_id, rule_series, zones, owner_decision, effective_from, effective_to
FROM card_programmes WHERE card_product_id = $1 AND programme_id = $2 AND coalesce(rule_series, $3) = $3
ORDER BY id FOR UPDATE`, product, programme, series)
	if err != nil {
		return "", err
	}
	var ex []existing
	for rows.Next() {
		var e existing
		if err := rows.Scan(&e.id, &e.factID, &e.series, &e.zones, &e.decision, &e.from, &e.to); err != nil {
			rows.Close()
			return "", err
		}
		ex = append(ex, e)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return "", err
	}
	confirmed := "confirmed"
	entry := ledgerEntry{Kind: "owner_confirmed", EntityType: "card_programme", EntityID: product + ":" + programme,
		Field: "rule_series", New: cardState(&series, zones, &confirmed, nil, nil),
		Note: ownerNote(r, "card lounge programme set on the review page")}
	switch {
	case len(ex) == 0:
		if _, err := tx.Exec(ctx, `INSERT INTO card_programmes (card_product_id, programme_id, rule_series, zones,
  owner_decision, owner_decided_at, owner_decided_by) VALUES ($1, $2, $3, $4, 'confirmed', $5, $6)`,
			product, programme, series, zones, s.now(), ownerBy); err != nil {
			return "", err
		}
	case len(ex) == 1 && ex[0].factID == nil:
		e := ex[0]
		if e.series != nil && *e.series == series && slices.Equal(e.zones, zones) && sameDecision(e.decision, &confirmed) {
			return seededRedirect("unchanged", ""), nil
		}
		if _, err := tx.Exec(ctx, `UPDATE card_programmes SET rule_series = $2, zones = $3, owner_decision = 'confirmed',
  owner_decided_at = $4, owner_decided_by = $5 WHERE id = $1`, e.id, series, zones, s.now(), ownerBy); err != nil {
			return "", err
		}
		entry.Old = cardState(e.series, e.zones, e.decision, e.from, e.to)
		entry.New = cardState(&series, zones, &confirmed, e.from, e.to)
		entry.From, entry.To = e.from, e.to
	default:
		return "", conflictErr("%s already has a link of this rule to %s backed by a fact or with dated periods; resolve it in conflicts", product, programme)
	}
	if err := s.writeLedger(ctx, tx, entry); err != nil {
		return "", err
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return seededRedirect("card_set", ""), nil
}

// cardRowAction confirms, rejects or clears the owner decision on a card programme row with no fact.
func (s *server) cardRowAction(r *http.Request) (string, error) {
	id, err := pathID(r)
	if err != nil {
		return "", err
	}
	decision, kind, err := ownerAction(r.PathValue("action"))
	if err != nil {
		return "", err
	}
	ctx := r.Context()
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var product, programme string
	var series, old *string
	var zones []string
	var factID *int64
	var from, to *time.Time
	err = tx.QueryRow(ctx, `SELECT card_product_id, programme_id, rule_series, zones, fact_id, owner_decision, effective_from, effective_to
FROM card_programmes WHERE id = $1 FOR UPDATE`, id).Scan(&product, &programme, &series, &zones, &factID, &old, &from, &to)
	if noRows(err) {
		return "", notFound("card programme row")
	}
	if err != nil {
		return "", err
	}
	if factID != nil {
		return "", conflictErr("row %d is backed by published fact %d; owner review applies only to rows with no fact", id, *factID)
	}
	if sameDecision(old, decision) {
		return seededRedirect("unchanged", ""), nil
	}
	d, by := decisionSQL(decision)
	if _, err := tx.Exec(ctx, `UPDATE card_programmes SET owner_decision = $2::text,
  owner_decided_at = CASE WHEN $2::text IS NULL THEN NULL ELSE $3::timestamptz END, owner_decided_by = $4::text
WHERE id = $1`, id, d, s.now(), by); err != nil {
		return "", err
	}
	if err := s.writeLedger(ctx, tx, ledgerEntry{
		Kind: kind, EntityType: "card_programme", EntityID: product + ":" + programme, Field: "rule_series",
		Old: cardState(series, zones, old, from, to), New: cardState(series, zones, decision, from, to), From: from, To: to,
		Note: ownerNote(r, "owner review on the review page"),
	}); err != nil {
		return "", err
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return seededRedirect(r.PathValue("action")+"ed", ""), nil
}

// ---------------------------------------------------------------------------
// owner_review_disagrees conflicts
// ---------------------------------------------------------------------------

// ownerConflictTarget parses the "<table>:<row id>;" prefix the lounges stage writes.
func ownerConflictTarget(detail *string) (table string, id int64, err error) {
	if detail == nil {
		return "", 0, conflictErr("conflict has no row reference")
	}
	head, _, _ := strings.Cut(*detail, ";")
	table, idText, ok := strings.Cut(head, ":")
	if !ok || (table != "programme_lounges" && table != "card_programmes") {
		return "", 0, conflictErr("conflict detail does not name a link row")
	}
	id, err = strconv.ParseInt(idText, 10, 64)
	if err != nil || id < 1 {
		return "", 0, conflictErr("conflict detail does not name a link row")
	}
	return table, id, nil
}

// resolveOwnerConflict settles a fact that disagrees with an owner decision.
// keep_existing keeps the owner's decision and leaves the fact as it is;
// accept_new applies the fact to the row now (dates, fact_id and, for a card
// programme, rule series, zones and exceptions) and clears the owner decision, with a ledger row.
func (s *server) resolveOwnerConflict(ctx context.Context, tx pgx.Tx, conflictID, factID int64, resolution string, note *string) error {
	if resolution == "accept_new" {
		var detail *string
		if err := tx.QueryRow(ctx, `SELECT detail FROM conflicts WHERE id = $1`, conflictID).Scan(&detail); err != nil {
			return err
		}
		table, rowID, err := ownerConflictTarget(detail)
		if err != nil {
			return err
		}
		if err := s.applyFactToOwnerRow(ctx, tx, table, rowID, factID, conflictID, note); err != nil {
			return err
		}
	}
	_, err := tx.Exec(ctx, `UPDATE conflicts SET status = 'resolved', resolution = $2, resolved_at = $3, resolution_note = $4
WHERE id = $1`, conflictID, resolution, s.now(), note)
	return err
}

func (s *server) applyFactToOwnerRow(ctx context.Context, tx pgx.Tx, table string, rowID, factID, conflictID int64, note *string) error {
	var status string
	var from, to *time.Time
	var value []byte
	if err := tx.QueryRow(ctx, `SELECT status, effective_from, effective_to, value FROM extracted_facts WHERE id = $1`, factID).
		Scan(&status, &from, &to, &value); err != nil {
		return err
	}
	if status != "published" {
		return conflictErr("fact %d is %s, not published; it cannot replace the owner's decision", factID, status)
	}
	text := "owner decision replaced by fact " + strconv.FormatInt(factID, 10) + " (conflict " + strconv.FormatInt(conflictID, 10) + ")"
	if note != nil {
		text += ": " + *note
	}
	var entry ledgerEntry
	switch table {
	case "programme_lounges":
		var programme, lounge string
		var old *string
		var oFrom, oTo *time.Time
		err := tx.QueryRow(ctx, `SELECT programme_id, lounge_id, owner_decision, effective_from, effective_to
FROM programme_lounges WHERE id = $1 FOR UPDATE`, rowID).Scan(&programme, &lounge, &old, &oFrom, &oTo)
		if noRows(err) {
			return conflictErr("the link row this conflict names no longer exists")
		}
		if err != nil {
			return err
		}
		if _, err := tx.Exec(ctx, `UPDATE programme_lounges SET effective_from = $2, effective_to = $3, fact_id = $4,
  owner_decision = NULL, owner_decided_at = NULL, owner_decided_by = NULL WHERE id = $1`, rowID, from, to, factID); err != nil {
			return asOverlap(err)
		}
		entry = ledgerEntry{Kind: "owner_cleared", EntityType: "programme_lounge", EntityID: programme + ":" + lounge,
			Field: "membership", Old: membershipState(old, oFrom, oTo), New: membershipState(nil, from, to)}
	case "card_programmes":
		var link struct {
			RuleSeries string   `json:"rule_series"`
			Zones      []string `json:"zones"`
			Except     []string `json:"except"`
		}
		if json.Unmarshal(value, &link) != nil || link.RuleSeries == "" {
			return conflictErr("fact %d has no rule series", factID)
		}
		var product, programme string
		var oldSeries, old *string
		var oldZones []string
		var oFrom, oTo *time.Time
		err := tx.QueryRow(ctx, `SELECT card_product_id, programme_id, rule_series, zones, owner_decision, effective_from, effective_to
FROM card_programmes WHERE id = $1 FOR UPDATE`, rowID).Scan(&product, &programme, &oldSeries, &oldZones, &old, &oFrom, &oTo)
		if noRows(err) {
			return conflictErr("the link row this conflict names no longer exists")
		}
		if err != nil {
			return err
		}
		if _, err := tx.Exec(ctx, `UPDATE card_programmes SET effective_from = $2, effective_to = $3, fact_id = $4, rule_series = $5,
  zones = $6, except_lounges = coalesce($7::text[], '{}'),
  owner_decision = NULL, owner_decided_at = NULL, owner_decided_by = NULL WHERE id = $1`, rowID, from, to, factID,
			link.RuleSeries, link.Zones, link.Except); err != nil {
			return asOverlap(err)
		}
		entry = ledgerEntry{Kind: "owner_cleared", EntityType: "card_programme", EntityID: product + ":" + programme,
			Field: "rule_series", Old: cardState(oldSeries, oldZones, old, oFrom, oTo), New: cardState(&link.RuleSeries, link.Zones, nil, from, to)}
	}
	entry.From, entry.To, entry.Note = from, to, &text
	return s.writeLedger(ctx, tx, entry)
}

func asOverlap(err error) error {
	var pe *pgconn.PgError
	if errors.As(err, &pe) && pe.Code == "23P01" {
		return conflictErr("the fact's period overlaps another row for the same link; fix that row first")
	}
	return err
}

// countUnreviewedSeeded is the overview count.
func countUnreviewedSeeded(ctx context.Context, q querier) (int, error) {
	var n int
	err := q.QueryRow(ctx, `SELECT count(*) FROM programme_lounges WHERE fact_id IS NULL AND owner_decision IS NULL`).Scan(&n)
	return n, err
}
