package review

// Owner review of seeded lounge data (decisions.md D70, server-interfaces.md 3.5).
//
// The actions of /lounges; its pages are in lounges.go. Seeded programme_lounges
// rows have no fact behind them, so the data pack leaves them out until the owner
// confirms them. The owner can also set and confirm which list the visits of a
// card's lounge rule are spent at (card_programmes). Every decision is recorded on the row (owner_decision,
// owner_decided_at, owner_decided_by = 'owner-review') and written to the change
// ledger with reason 'owner_review'; the next data pack carries it (its lounges
// part, data-pack.md section 14). A row that a document gave is governed by its
// citation: the owner can only refuse it ("Not right"), and take that back. What
// no nightly run has published yet is in lounge_found.go, whole lists in
// lounge_lists.go, two rooms that are one in lounge_rooms.go.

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

// listPath is the page of one list; row, when not 0, is where on it to go back to.
func listPath(programme, msg string, row int64) string {
	to := "/lounges/lists/" + url.PathEscape(programme)
	if msg != "" {
		to += "?" + url.Values{"msg": {msg}}.Encode()
	}
	if row != 0 {
		to += "#r-" + strconv.FormatInt(row, 10)
	}
	return to
}

// linksPath is the block of cards and their lists, open at one bank.
func linksPath(issuer, msg string) string {
	return "/lounges?" + url.Values{"show": {"cards"}, "open": {issuer}, "msg": {msg}}.Encode() + "#b-" + url.PathEscape(issuer)
}

func decisionSQL(decision *string) (any, any) {
	if decision == nil {
		return nil, nil
	}
	return *decision, ownerBy
}

// decidedMsg is what the page says after an action on one row.
var decidedMsg = map[string]string{"confirm": "confirmed", "reject": "rejected", "undo": "undone"}

// ownFact refuses what the owner cannot decide on a row that a document gave.
func ownFact(factID *int64, old, decision *string) error {
	if factID == nil || decision != nil && *decision == "rejected" || decision == nil && (old == nil || *old == "rejected") {
		return nil
	}
	return conflictErr("a document vouches for this (fact %d), so it needs no yes; it can only be marked as not right", *factID)
}

// loungeRowAction confirms, rejects or clears the decision on one row, or corrects its lounge.
func (s *server) loungeRowAction(r *http.Request) (string, error) {
	id, err := pathID(r)
	if err != nil {
		return "", err
	}
	switch r.PathValue("action") {
	case "same-room":
		return s.sameRoom(r, id)
	case "rename", "undo-rename":
		return s.renameRoom(r, id, r.PathValue("action") == "undo-rename")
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
	var closed bool
	err = tx.QueryRow(ctx, `SELECT pl.programme_id, pl.lounge_id, pl.fact_id, pl.owner_decision, pl.effective_from, pl.effective_to, l.status = 'closed'
FROM programme_lounges pl JOIN lounges l ON l.id = pl.lounge_id WHERE pl.id = $1 FOR UPDATE OF pl`, id).Scan(&programme, &lounge, &factID, &old, &from, &to, &closed)
	if noRows(err) {
		return "", notFound("programme lounge row")
	}
	if err != nil {
		return "", err
	}
	if closed {
		return "", conflictErr("this lounge is closed, or is another one now; look at the list again")
	}
	if err := ownFact(factID, old, decision); err != nil {
		return "", err
	}
	if sameDecision(old, decision) {
		return listPath(programme, "unchanged", id), nil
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
	msg := decidedMsg[r.PathValue("action")]
	if factID != nil {
		msg = map[string]string{"rejected": "doc_row_rejected", "undone": "doc_row_undone"}[msg]
	}
	return listPath(programme, msg, id), nil
}

func sameDecision(a, b *string) bool {
	if a == nil || b == nil {
		return a == nil && b == nil
	}
	return *a == *b
}

// programmeBulk confirms every unreviewed seeded row of a programme and every lounge found
// for it that can be confirmed as it is, or clears every owner decision on its seeded rows
// (undo). One ledger row per changed row.
func (s *server) programmeBulk(r *http.Request) (string, error) {
	programme := r.PathValue("list")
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
	tx, err := s.begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	list, err := lockList(ctx, tx, programme)
	if err != nil {
		return "", err
	}
	var found []*finding
	var skips []skipLine
	if action == "confirm" {
		if err := list.open(ctx, tx); err != nil {
			return "", err
		}
		all, err := findings(ctx, tx, programme, "", "")
		if err != nil {
			return "", err
		}
		found, skips = readyOf(onlyType(all, "lounge_listing"), "lounges")
	}
	foundNames, foundKeys := labels(found)
	type changed struct {
		id       int64
		lounge   string
		name     string
		old      *string
		from, to *time.Time
	}
	// A closed lounge is on no list any more, so it is in no count and not confirmed with the rest.
	rows, err := tx.Query(ctx, `SELECT pl.id, pl.lounge_id, l.city, l.location_code, l.terminal, l.name,
  pl.owner_decision, pl.effective_from, pl.effective_to
FROM programme_lounges pl JOIN lounges l ON l.id = pl.lounge_id
WHERE pl.programme_id = $1 AND pl.fact_id IS NULL AND l.status = 'active' AND `+where+` ORDER BY pl.id FOR UPDATE OF pl`, programme)
	if err != nil {
		return "", err
	}
	var todo []changed
	for rows.Next() {
		var c changed
		var city, code, name string
		var terminal *string
		if err := rows.Scan(&c.id, &c.lounge, &city, &code, &terminal, &name, &c.old, &c.from, &c.to); err != nil {
			rows.Close()
			return "", err
		}
		c.name = roomLabel(city, code, terminal, name)
		todo = append(todo, c)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return "", err
	}
	total := len(todo) + len(found)
	if total == 0 {
		return listPath(programme, "unchanged", 0), nil
	}
	listed, ids := make([]string, len(todo)), make([]int64, len(todo))
	for i, c := range todo {
		ids[i] = c.id
		if listed[i] = c.lounge; c.old != nil {
			listed[i] += "\t" + *c.old
		}
	}
	late := action == "confirm" && changedSince(r, append(slices.Clone(listed), foundKeys...))
	if sure := sureOf(append(listed, foundKeys...), action); (action == "undo" || late || total > askAbove) && !agreed(r, sure) {
		n := counted(total, "lounge")
		a := &askFirst{Nav: "lounges", Sure: sure, Again: late, Title: "Confirm " + n + " on " + list.Name + "?", Skips: skips,
			Text: "Phones get them with the next data pack. Each can be undone on its own.", Yes: "Yes, confirm " + n,
			Action: listPath(programme, "", 0) + "/" + action, Back: listPath(programme, "", 0)}
		if action == "undo" {
			a.Title, a.Yes, a.Danger = "Undo "+counted(total, "decision")+" on "+list.Name+"?", "Yes, undo "+strconv.Itoa(total), true
			a.Text = "These lounges wait again, and the confirmed ones leave phones with the next data pack. " +
				"This cannot be taken back: each lounge would have to be decided again."
		}
		for _, c := range todo {
			line := c.name
			if c.old != nil {
				line += " (" + *c.old + " now)"
			}
			a.Names = append(a.Names, line)
		}
		a.Names = append(a.Names, foundNames...)
		slices.Sort(a.Names)
		return "", a.repeat(r, "note")
	}
	d, by := decisionSQL(decision)
	if _, err := tx.Exec(ctx, `UPDATE programme_lounges SET owner_decision = $2::text,
  owner_decided_at = CASE WHEN $2::text IS NULL THEN NULL ELSE $3::timestamptz END, owner_decided_by = $4::text
WHERE id = ANY($1)`, ids, d, s.now(), by); err != nil {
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
	if err := s.approveAll(ctx, tx, found, note); err != nil {
		return "", err
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return listPath(programme, "bulk_"+action, 0), nil
}

func cardState(series *string, zones, except []string, decision *string, from, to *time.Time) map[string]any {
	m := membershipState(decision, from, to)
	if series != nil {
		m["rule_series"] = *series
	} else {
		m["rule_series"] = nil
	}
	if zones != nil {
		m["zones"] = zones
	}
	if len(except) > 0 {
		m["except"] = except
	}
	return m
}

// linkRow is one card_programmes row that a set may take over.
type linkRow struct {
	id            int64
	factID        *int64
	series        *string
	zones, except []string
	decision      *string
	from, to      *time.Time
}

// ruleRef is a card and one of its lounge rules, as the form names them.
type ruleRef struct{ product, series string }

// setCardProgramme sets and confirms at which list the visits of a lounge rule are spent,
// for one card or for several of one bank at once: all of them or none.
func (s *server) setCardProgramme(r *http.Request) (string, error) {
	programme := strings.TrimSpace(r.PostFormValue("programme"))
	var refs []ruleRef
	for _, v := range r.PostForm["rule"] {
		product, series, ok := strings.Cut(v, "|")
		if !ok || product == "" || series == "" {
			return "", badRequest("choose a card's lounge rule and a list")
		}
		if ref := (ruleRef{product, series}); !slices.Contains(refs, ref) {
			refs = append(refs, ref)
		}
	}
	if len(refs) == 0 || programme == "" {
		return "", badRequest("choose a card's lounge rule and a list")
	}
	zones, ok := linkZones[r.PostFormValue("zones")]
	if !ok {
		return "", badRequest("unknown zones")
	}
	except := slices.Clone(r.PostForm["except"])
	slices.Sort(except)
	except = slices.Compact(except)

	ctx := r.Context()
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var listName string
	var known int
	err = tx.QueryRow(ctx, `SELECT g.name, (SELECT count(*) FROM programme_lounges pl WHERE pl.programme_id = g.id AND pl.lounge_id = ANY($2))
FROM lounge_programmes g WHERE g.id = $1 AND g.lifecycle = 'listed'`, programme, except).Scan(&listName, &known)
	if noRows(err) {
		return "", badRequest("unknown lounge list")
	}
	if err != nil {
		return "", err
	}
	if known != len(except) {
		return "", badRequest("an exception is not a lounge of this list")
	}

	issuer := ""
	var changed []ruleRef
	var names, listed []string
	for _, ref := range refs {
		var bank, card, benefitType string
		err := tx.QueryRow(ctx, `
SELECT p.issuer_id, p.name, f.value->>'benefit_type' FROM extracted_facts f JOIN card_products p ON p.id = f.value->>'product_id'
WHERE f.status = 'published' AND f.entity_type = 'benefit_rule' AND f.field = 'rule'
  AND f.entity_id = $2 AND p.id = $1 AND f.value->>'benefit_type' = ANY($3)
ORDER BY f.id DESC LIMIT 1`, ref.product, ref.series, loungeRuleTypes).Scan(&bank, &card, &benefitType)
		if noRows(err) {
			return "", badRequest("%s is not a published lounge rule of %s", ref.series, ref.product)
		}
		if err != nil {
			return "", err
		}
		if issuer != "" && bank != issuer {
			return "", badRequest("set the cards of one bank at a time")
		}
		issuer = bank
		if problem := zonesProblem(benefitType, zones); problem != "" {
			return "", badRequest("%s", problem)
		}
		did, err := s.setLink(ctx, tx, ref, programme, zones, except, ownerNote(r, "card linked to a lounge list on the review page"))
		if err != nil {
			return "", err
		}
		if did {
			changed = append(changed, ref)
			names = append(names, card)
			listed = append(listed, ref.product+"\t"+ref.series)
		}
	}
	if len(changed) == 0 {
		return linksPath(issuer, "unchanged"), nil
	}
	// Asked after trying, so that a set that would fail is refused at once; nothing is kept.
	what := append([]string{"link", programme, r.PostFormValue("zones")}, except...)
	if sure := sureOf(listed, what...); len(changed) > askAbove && !agreed(r, sure) {
		n := strconv.Itoa(len(changed))
		a := &askFirst{Nav: "lounges", Sure: sure, Title: "Link " + n + " cards to " + listName + "?",
			Text: "Phones show these cards with the lounges of the list after the next nightly snapshot. Each link can be undone on its own.",
			Yes:  "Yes, link " + n + " cards", Action: "/lounges/link", Back: linkFormPath(refs[0], programme), Names: names}
		return "", a.repeat(r, "rule", "programme", "zones", "except", "note")
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	if len(changed) > 1 {
		return linksPath(issuer, "cards_set"), nil
	}
	return linksPath(issuer, "card_set"), nil
}

// linkFormPath is the form that links a rule to a list; without a list it asks for one first.
func linkFormPath(ref ruleRef, programme string) string {
	v := url.Values{"rule": {ref.product + "|" + ref.series}}
	if programme != "" {
		v.Set("list", programme)
	}
	return "/lounges/link?" + v.Encode()
}

// setLink writes one link and its ledger row; false when the row already says all of it.
func (s *server) setLink(ctx context.Context, tx pgx.Tx, ref ruleRef, programme string, zones, except []string, note *string) (bool, error) {
	// A card has one link to a list for each rule: its domestic and its international visits
	// can both be spent there.
	rows, err := tx.Query(ctx, `SELECT id, fact_id, rule_series, zones, except_lounges, owner_decision, effective_from, effective_to
FROM card_programmes WHERE card_product_id = $1 AND programme_id = $2 AND coalesce(rule_series, $3) = $3
ORDER BY id FOR UPDATE`, ref.product, programme, ref.series)
	if err != nil {
		return false, err
	}
	defer rows.Close()
	var ex []linkRow
	for rows.Next() {
		var e linkRow
		if err := rows.Scan(&e.id, &e.factID, &e.series, &e.zones, &e.except, &e.decision, &e.from, &e.to); err != nil {
			return false, err
		}
		ex = append(ex, e)
	}
	if err := rows.Err(); err != nil {
		return false, err
	}
	confirmed := "confirmed"
	entry := ledgerEntry{Kind: "owner_confirmed", EntityType: "card_programme", EntityID: ref.product + ":" + programme,
		Field: "rule_series", New: cardState(&ref.series, zones, except, &confirmed, nil, nil), Note: note}
	switch {
	case len(ex) == 0:
		if _, err := tx.Exec(ctx, `INSERT INTO card_programmes (card_product_id, programme_id, rule_series, zones, except_lounges,
  owner_decision, owner_decided_at, owner_decided_by) VALUES ($1, $2, $3, $4, coalesce($5::text[], '{}'), 'confirmed', $6, $7)`,
			ref.product, programme, ref.series, zones, except, s.now(), ownerBy); err != nil {
			return false, err
		}
	case len(ex) == 1 && ex[0].factID == nil:
		e := ex[0]
		if e.series != nil && *e.series == ref.series && slices.Equal(e.zones, zones) && slices.Equal(e.except, except) &&
			sameDecision(e.decision, &confirmed) {
			return false, nil
		}
		if _, err := tx.Exec(ctx, `UPDATE card_programmes SET rule_series = $2, zones = $3, except_lounges = coalesce($4::text[], '{}'),
  owner_decision = 'confirmed', owner_decided_at = $5, owner_decided_by = $6 WHERE id = $1`,
			e.id, ref.series, zones, except, s.now(), ownerBy); err != nil {
			return false, err
		}
		entry.Old = cardState(e.series, e.zones, e.except, e.decision, e.from, e.to)
		entry.New = cardState(&ref.series, zones, except, &confirmed, e.from, e.to)
		entry.From, entry.To = e.from, e.to
	default:
		return false, conflictErr("%s already has a link of this rule to %s that a document states or that has dated periods; resolve it in conflicts",
			ref.product, programme)
	}
	return true, s.writeLedger(ctx, tx, entry)
}

// linkMsg is what the page says after an action on one link.
var linkMsg = map[string]string{"confirm": "link_confirmed", "reject": "link_rejected", "undo": "link_undone"}

// cardRowAction confirms, rejects or clears the owner decision on a card programme row.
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
	var product, programme, issuer string
	var series, old *string
	var zones, except []string
	var factID *int64
	var from, to *time.Time
	err = tx.QueryRow(ctx, `SELECT c.card_product_id, p.issuer_id, c.programme_id, c.rule_series, c.zones, c.except_lounges, c.fact_id,
  c.owner_decision, c.effective_from, c.effective_to
FROM card_programmes c JOIN card_products p ON p.id = c.card_product_id WHERE c.id = $1 FOR UPDATE OF c`, id).
		Scan(&product, &issuer, &programme, &series, &zones, &except, &factID, &old, &from, &to)
	if noRows(err) {
		return "", notFound("card programme row")
	}
	if err != nil {
		return "", err
	}
	if err := ownFact(factID, old, decision); err != nil {
		return "", err
	}
	if sameDecision(old, decision) {
		return linksPath(issuer, "unchanged"), nil
	}
	d, by := decisionSQL(decision)
	if _, err := tx.Exec(ctx, `UPDATE card_programmes SET owner_decision = $2::text,
  owner_decided_at = CASE WHEN $2::text IS NULL THEN NULL ELSE $3::timestamptz END, owner_decided_by = $4::text
WHERE id = $1`, id, d, s.now(), by); err != nil {
		return "", err
	}
	if err := s.writeLedger(ctx, tx, ledgerEntry{
		Kind: kind, EntityType: "card_programme", EntityID: product + ":" + programme, Field: "rule_series",
		Old: cardState(series, zones, except, old, from, to), New: cardState(series, zones, except, decision, from, to), From: from, To: to,
		Note: ownerNote(r, "owner review on the review page"),
	}); err != nil {
		return "", err
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return linksPath(issuer, linkMsg[r.PathValue("action")]), nil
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
		var oldZones, oldExcept []string
		var oFrom, oTo *time.Time
		err := tx.QueryRow(ctx, `SELECT card_product_id, programme_id, rule_series, zones, except_lounges, owner_decision, effective_from, effective_to
FROM card_programmes WHERE id = $1 FOR UPDATE`, rowID).Scan(&product, &programme, &oldSeries, &oldZones, &oldExcept, &old, &oFrom, &oTo)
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
			Field: "rule_series", Old: cardState(oldSeries, oldZones, oldExcept, old, oFrom, oTo), New: cardState(&link.RuleSeries, link.Zones, link.Except, nil, from, to)}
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

// countLoungesWaiting is the overview count: lounges on lists, as /lounges counts them.
func countLoungesWaiting(ctx context.Context, q querier) (int, error) {
	var n int
	err := q.QueryRow(ctx, `SELECT (SELECT count(*) FROM programme_lounges pl JOIN lounges l ON l.id = pl.lounge_id
  WHERE pl.fact_id IS NULL AND pl.owner_decision IS NULL AND l.status = 'active')
 + (SELECT count(*) FROM (`+waitingFoundSQL+`) w WHERE w.entity_type = 'lounge_listing' AND w.entity_id NOT LIKE 'x:%')`).Scan(&n)
	return n, err
}

// counted is a number with its noun: "1 lounge", "3 lounges".
func counted(n int, what string) string {
	if n != 1 {
		what += "s"
	}
	return strconv.Itoa(n) + " " + what
}

// loungeExtras says which card links and lists wait beside the lounges: "1 card link and 2 new lists wait too".
func (s *server) loungeExtras(ctx context.Context) (string, error) {
	var links, lists int
	err := s.db.QueryRow(ctx, `SELECT (SELECT count(*) FROM card_programmes WHERE fact_id IS NULL AND owner_decision IS NULL)
  + (SELECT count(*) FROM (`+waitingFoundSQL+`) w WHERE w.entity_type = 'card_programme'),
  (SELECT count(*) FROM lounge_programmes g WHERE g.lifecycle = 'candidate' AND NOT EXISTS (SELECT 1 FROM extracted_facts f
    WHERE f.entity_type = 'lounge_programme' AND f.entity_id = g.id AND f.review_decision = 'approved'))`).Scan(&links, &lists)
	var parts []string
	if links > 0 {
		parts = append(parts, counted(links, "card link"))
	}
	if lists > 0 {
		parts = append(parts, counted(lists, "new list"))
	}
	switch links + lists {
	case 0:
		return "", err
	case 1:
		return parts[0] + " waits too", err
	}
	return strings.Join(parts, " and ") + " wait too", err
}
