package review

// What a document says of a lounge list and no nightly run has published
// (server-interfaces.md 3.5, Lounges; P86): the lists it found, their rooms, and the
// cards linked to them. They are facts, so a decision here is recorded on the fact and
// carried out by the next run, as on /discovered. A room or link that the list has
// already is left out: the decision on that row stands.

import (
	"context"
	"encoding/json"
	"net/http"
	"net/url"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
)

// knownSQL is true for a lounge fact f that says what its list has already: the room
// (scraper/publish/facts.py, _ON_LIST, whatever was decided on it), or a link of the same
// rule to it (to any list, when the document's list is not known).
const knownSQL = `(EXISTS (SELECT 1 FROM extracted_facts p WHERE p.entity_type = f.entity_type AND p.entity_id = f.entity_id
      AND p.field = f.field AND p.status = 'published')
  OR f.entity_type = 'lounge_listing' AND EXISTS (
    SELECT 1 FROM programme_lounges pl JOIN lounges l ON pl.lounge_id IN (l.id, l.same_as)
    WHERE pl.programme_id = split_part(f.entity_id, ':', 1)
      AND split_part(f.entity_id, ':', 2) = l.location_code || '/' || coalesce(l.terminal, 'x') || '/' || coalesce(l.zone, 'x')
      AND (l.normalised_name = split_part(f.entity_id, ':', 3) OR EXISTS (SELECT 1 FROM lounge_aliases a
        WHERE a.lounge_id = pl.lounge_id AND a.programme_id = pl.programme_id AND a.normalised_name = split_part(f.entity_id, ':', 3))))
  OR f.entity_type = 'card_programme' AND EXISTS (
    SELECT 1 FROM card_programmes k WHERE k.card_product_id = split_part(f.entity_id, ':', 1)
      AND split_part(f.entity_id, ':', 2) IN (k.programme_id, 'x') AND k.rule_series = split_part(f.entity_id, ':', 3)))`

// foundListSQL is the list a lounge fact f is about; 'x' when the document's name for it is not known.
const foundListSQL = `split_part(f.entity_id, ':', CASE f.entity_type WHEN 'card_programme' THEN 2 ELSE 1 END)`

// loungeConflictSQL is true for a conflict c of fact f that only asks for a yes to a room
// or a link: it is decided on /lounges and left out of /conflicts and its count.
const loungeConflictSQL = `(f.entity_type IN ('lounge_listing', 'card_programme') AND f.status IN ('staging', 'conflict')
  AND c.kind = 'needs_review' AND c.existing_fact_id IS NULL AND NOT EXISTS (SELECT 1 FROM extracted_facts p
    WHERE p.entity_type = f.entity_type AND p.entity_id = f.entity_id AND p.field = f.field AND p.status = 'published'))`

// waitingFoundSQL are the rooms and links that wait for a first decision, one row each.
const waitingFoundSQL = `SELECT DISTINCT f.entity_type, f.entity_id FROM extracted_facts f
  LEFT JOIN lounge_programmes g ON g.id = ` + foundListSQL + `
  WHERE f.entity_type IN ('lounge_listing', 'card_programme') AND f.status IN ('staging', 'conflict')
    AND f.review_decision IS NULL AND g.lifecycle IS DISTINCT FROM 'rejected' AND NOT ` + knownSQL + `
    AND NOT EXISTS (SELECT 1 FROM extracted_facts y WHERE y.entity_type = f.entity_type AND y.entity_id = f.entity_id
      AND y.status IN ('staging', 'conflict') AND y.review_decision = 'approved')`

// finding is one room or one card link that documents state: every reading of it together.
type finding struct {
	ID                 int64 // the reading shown
	Type, Entity, List string
	State              string // waiting, approved or rejected
	DecidedAt          *time.Time
	Note               *string
	Quote, URL         string
	Page               *int
	Blocked            string // why it cannot be confirmed
	Unknown            bool   // because a name is not recognised
	NoZone             bool   // only because the zone is not said: naming the lounge settles it
	Alone              string // why it is confirmed only on its own row
	Conflict           int64  // where it is decided instead
	V                  foundValue
	// Of a link:
	Product, Card, Issuer, Bank string
	Series, Type2, Words        string
	Only                        bool // the list has one document, named above it
	pending                     []int64
}

type foundValue struct {
	Name         string   `json:"name"`
	PlaceText    string   `json:"place_text"`
	LocationCode *string  `json:"location_code"`
	City         *string  `json:"city"`
	Terminal     *string  `json:"terminal"`
	Zone         *string  `json:"zone"`
	Kind         string   `json:"kind"`
	Zones        []string `json:"zones"`
	Except       []string `json:"except"`
	Card         string   `json:"card"`
	Programme    string   `json:"programme"`
}

// Ready reports whether a bulk confirm takes it.
func (f *finding) Ready() bool { return f.State == "waiting" && f.Blocked == "" && f.Alone == "" }

// Room reports whether it is a lounge; otherwise it is a card's link.
func (f *finding) Room() bool { return f.Type == "lounge_listing" }

// Where says in words what the zones of a link allow.
func (f *finding) Where() string { return (&cardLink{Zones: f.V.Zones}).Where() }

// Form is the form that sets the link by hand.
func (f *finding) Form() string {
	if f.Product == "" || f.Series == "" {
		return ""
	}
	list := f.List
	if list == "x" {
		list = ""
	}
	return linkFormPath(ruleRef{f.Product, f.Series}, list)
}

// Label names it outside a table.
func (f *finding) Label() string {
	if f.Room() {
		place := f.V.PlaceText
		if f.V.LocationCode != nil && f.V.City != nil {
			place = *f.V.City + " " + *f.V.LocationCode
		}
		if t := f.terminal(); t != nil {
			place += " " + *t
		}
		return place + ": " + f.V.Name
	}
	if f.Card == "" {
		return f.V.Card
	}
	return f.Card
}

// place are the parts <code>/<terminal>/<zone> of a listing's id.
func (f *finding) place() []string {
	parts := strings.SplitN(f.Entity, ":", 3)
	if len(parts) < 2 {
		return []string{"x", "x", "x"}
	}
	return append(strings.Split(parts[1], "/"), "x", "x")[:3]
}

func (f *finding) terminal() *string {
	if t := f.place()[1]; t != "x" {
		return &t
	}
	return nil
}

// path is the page the finding stands on.
func (f *finding) path(msg string) string {
	if f.List == "x" {
		return "/lounges?" + url.Values{"show": {"gaps"}, "msg": {msg}}.Encode() + "#g-names"
	}
	to := listPath(f.List, msg, 0)
	if f.Room() { // a long list opens at its zone only
		sep := "?"
		if msg != "" {
			sep = "&"
		}
		to += sep + "open=" + sectionID(f.asRoom().section())
	}
	return to + "#f-" + strconv.FormatInt(f.ID, 10)
}

var heldLounge = regexp.MustCompile(`(?:^|; )lounge_unknown: "([^"]*)"`)

// judge says why the finding cannot be confirmed as it is. held is the conflict's detail, or
// the fact's reason: "place_unknown: "…"; …" (server-interfaces.md 4.4, extract).
func (f *finding) judge(kind *string, against, verified bool, held string, ruleKnown bool) {
	held = strings.TrimSpace(held)
	has := func(word string) bool {
		return strings.HasPrefix(held, word+":") || strings.Contains(held, "; "+word+":")
	}
	unknown := func(text string) { f.Blocked, f.Unknown = text, true }
	parts := strings.SplitN(f.Entity, ":", 3)
	switch {
	case kind != nil && *kind != "needs_review" || against:
		f.Blocked = "it disagrees with another document, or could not be checked"
	case !verified:
		f.Blocked = "its line was not found in the document"
	case strings.HasPrefix(held, "ends_before_night"):
		f.Blocked = "it had ended before the run"
	case f.List == "x" && f.V.Programme != "":
		unknown("the terms say “" + f.V.Programme + "”, and which list that is, is not known")
	case f.List == "x":
		unknown("which list it belongs to is not known")
	case f.Room() && f.place()[0] == "x":
		unknown("the place “" + f.V.PlaceText + "” is not in the table of places")
	case f.Room():
		if f.V.Kind == "airport" && f.V.Zone == nil {
			f.Blocked, f.NoZone = "the document does not say domestic or international", true
		}
	case parts[0] == "x":
		unknown("“" + f.V.Card + "” is no card of the catalog, or could be several")
	case f.Series == "":
		unknown("the visits it is about are not known: the card has no such benefit, or several")
	case has("lounge_unknown"):
		name := ""
		if m := heldLounge.FindStringSubmatch(held); m != nil {
			name = " “" + m[1] + "”"
		}
		unknown("a lounge it leaves out" + name + " is not on the list")
	case ruleKnown:
		f.Blocked = zonesProblem(f.Type2, f.V.Zones)
	case has("zones_unknown"):
		f.Blocked = "the document does not say in which zones"
	}
	if has("not_expressible") {
		f.Alone = "its line says more than can be recorded: read it first"
	}
}

// findings reads what documents state of lists, one entry a room or link: of one list, or of
// all when list is empty; of one entity when entity is set, then also one the list has already.
func findings(ctx context.Context, q querier, list, entityType, entity string) ([]*finding, error) {
	rows, err := q.Query(ctx, `
SELECT f.id, f.entity_type, f.entity_id, `+foundListSQL+`, f.value, f.citation_quote, f.citation_page, f.citation_verified, s.url,
       f.status <> 'rejected', f.review_decision, f.reviewed_at, f.review_note, c.id, c.kind, c.existing_fact_id IS NOT NULL,
       coalesce(c.detail, f.status_reason, ''), p.id, p.name, i.id, i.name, r.entity_id, r.type, r.value
FROM extracted_facts f JOIN sources s ON s.id = f.source_id
LEFT JOIN conflicts c ON c.fact_id = f.id AND c.status = 'open'
LEFT JOIN card_products p ON f.entity_type = 'card_programme' AND p.id = split_part(f.entity_id, ':', 1)
LEFT JOIN issuers i ON i.id = p.issuer_id
LEFT JOIN LATERAL (SELECT r.entity_id, r.value->>'benefit_type' AS type, r.value FROM extracted_facts r
    WHERE f.entity_type = 'card_programme' AND r.entity_type = 'benefit_rule' AND r.field = 'rule'
      AND r.entity_id = split_part(f.entity_id, ':', 3) AND r.status IN ('published', 'staging', 'conflict')
    ORDER BY (r.status = 'published') DESC, r.id DESC LIMIT 1) r ON true
WHERE f.entity_type IN ('lounge_listing', 'card_programme')
  AND (f.status IN ('staging', 'conflict') OR (f.status = 'rejected' AND f.review_decision = 'rejected'))
  AND ($1 = '' OR `+foundListSQL+` = $1) AND ($3 = '' OR (f.entity_type = $2 AND f.entity_id = $3))
  AND ($3 <> '' OR f.status <> 'rejected' AND f.review_decision = 'approved' OR NOT `+knownSQL+`)
ORDER BY f.id DESC`, list, entityType, entity)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	rank := map[string]int{"approved": 2, "waiting": 1, "rejected": 0}
	at := map[string]int{}
	var out []*finding
	for rows.Next() {
		f := &finding{State: "waiting"}
		var value, rule []byte
		var verified, pending, against bool
		var decision, kind, product, card, issuer, bank, series, benefit *string
		var conflict *int64
		var held string
		if err := rows.Scan(&f.ID, &f.Type, &f.Entity, &f.List, &value, &f.Quote, &f.Page, &verified, &f.URL, &pending, &decision,
			&f.DecidedAt, &f.Note, &conflict, &kind, &against, &held, &product, &card, &issuer, &bank, &series, &benefit, &rule); err != nil {
			return nil, err
		}
		if json.Unmarshal(value, &f.V) != nil {
			continue
		}
		if decision != nil {
			f.State = *decision
		}
		if product != nil {
			f.Product, f.Card, f.Issuer, f.Bank = *product, *card, *issuer, *bank
		}
		if parts := strings.SplitN(f.Entity, ":", 3); !f.Room() && len(parts) == 3 && parts[2] != "x" {
			f.Series = parts[2]
		}
		if benefit != nil {
			f.Type2, f.Words = *benefit, ruleWords(*benefit, rule)
		}
		if f.State == "waiting" {
			f.judge(kind, against, verified, held, benefit != nil)
			if conflict != nil && (*kind != "needs_review" || against) {
				f.Conflict = *conflict
			}
		}
		if pending {
			f.pending = []int64{f.ID}
		}
		key := f.Type + "\t" + f.Entity
		i, seen := at[key]
		if !seen {
			at[key] = len(out)
			out = append(out, f)
			continue
		}
		all := append(out[i].pending, f.pending...)
		if rank[f.State] > rank[out[i].State] {
			out[i] = f
		}
		out[i].pending = all
	}
	return out, rows.Err()
}

// asRoom puts a found lounge between the rooms of its list.
func (f *finding) asRoom() *room {
	x := &room{ID: f.ID, Found: f, list: f.List, Name: f.V.Name, Kind: f.V.Kind, City: f.V.PlaceText, Terminal: f.terminal(),
		Zone: f.V.Zone, State: f.State, Quote: &f.Quote, SourceURL: &f.URL, DecidedAt: f.DecidedAt}
	if f.V.LocationCode != nil {
		x.Code = *f.V.LocationCode
	}
	if f.V.City != nil {
		x.City = *f.V.City
	}
	return x
}

// foundList is what the document that a nightly run found a list in says of it.
type foundList struct {
	Heading, Quote, URL string
	Page                *int
	State               string // waiting, approved or rejected; "" when no document states it
	DecidedAt           *time.Time
	Note                *string
}

// loadFoundLists adds to each list that a run found its own words, the latest reading.
func (s *server) loadFoundLists(ctx context.Context, byID map[string]*loungeListRow) error {
	rows, err := s.db.Query(ctx, `
SELECT DISTINCT ON (f.entity_id) f.entity_id, coalesce(f.value->>'name', ''), f.citation_quote, f.citation_page, s.url,
       coalesce(f.review_decision, 'waiting'), f.reviewed_at, f.review_note
FROM extracted_facts f JOIN sources s ON s.id = f.source_id
WHERE f.entity_type = 'lounge_programme' AND f.field = 'identity'
ORDER BY f.entity_id, (f.status IN ('staging', 'conflict', 'published')) DESC, (f.review_decision = 'approved') DESC NULLS LAST, f.id DESC`)
	if err != nil {
		return err
	}
	defer rows.Close()
	for rows.Next() {
		var id string
		f := &foundList{}
		if err := rows.Scan(&id, &f.Heading, &f.Quote, &f.Page, &f.URL, &f.State, &f.DecidedAt, &f.Note); err != nil {
			return err
		}
		if l := byID[id]; l != nil {
			l.Found = f
		}
	}
	return rows.Err()
}

// ---------------------------------------------------------------------------
// Decisions on one room or link
// ---------------------------------------------------------------------------

func (s *server) loungeFoundAction(r *http.Request) (string, error) {
	id, err := pathID(r)
	if err != nil {
		return "", err
	}
	action, ctx := r.PathValue("action"), r.Context()
	tx, err := s.begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var entityType, entity, list string
	var lifecycle *string
	err = tx.QueryRow(ctx, `SELECT f.entity_type, f.entity_id, `+foundListSQL+`,
  (SELECT lifecycle FROM lounge_programmes g WHERE g.id = `+foundListSQL+`)
FROM extracted_facts f WHERE f.id = $1 AND f.entity_type IN ('lounge_listing', 'card_programme') FOR UPDATE`, id).
		Scan(&entityType, &entity, &list, &lifecycle)
	if noRows(err) {
		return "", notFound("lounge or link")
	}
	if err != nil {
		return "", err
	}
	if lifecycle != nil && *lifecycle == "rejected" {
		return "", conflictErr("the list is rejected; undo that first")
	}
	all, err := findings(ctx, tx, "", entityType, entity)
	if err != nil {
		return "", err
	}
	if len(all) == 0 || (action != "undo" && len(all[0].pending) == 0) {
		return "", conflictErr("nothing of this waits any more: a nightly run has published or replaced it; look at the list again")
	}
	f := all[0]
	msg := ""
	switch action {
	case "confirm":
		msg, err = s.approveFound(ctx, tx, f, nil, ownerNote(r, "confirmed on the review page"))
	case "same-room":
		msg, err = s.foundIsRoom(r, tx, f)
	case "reject":
		if msg = "unchanged"; f.State != "rejected" {
			msg = "found_rejected"
			note := ownerNote(r, "not right")
			if err = s.decideFacts(ctx, tx, f.pending, "rejected", note); err == nil {
				err = dropOwnName(ctx, tx, f)
			}
			if err == nil {
				err = s.foundLedger(ctx, tx, f, "owner_rejected", "rejected", nil, note)
			}
		}
	case "undo":
		msg, err = s.undoFound(ctx, tx, f)
	default:
		return "", notFound("action")
	}
	if err != nil {
		return "", err
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return f.path(msg), nil
}

// approveFound records the owner's yes; more goes into the ledger row.
func (s *server) approveFound(ctx context.Context, tx pgx.Tx, f *finding, more map[string]any, note *string) (string, error) {
	if f.State == "approved" {
		return "unchanged", nil
	}
	if f.Blocked != "" && more == nil {
		return "", conflictErr("this cannot be confirmed: %s", f.Blocked)
	}
	if err := s.decideFacts(ctx, tx, f.pending, "approved", note); err != nil {
		return "", err
	}
	return "found_confirmed", s.foundLedger(ctx, tx, f, "owner_confirmed", "approved", more, note)
}

func (s *server) foundLedger(ctx context.Context, tx pgx.Tx, f *finding, kind, decision string, more map[string]any, note *string) error {
	state := func(d string) map[string]any {
		m := map[string]any{"decided_by": ownerBy, "review_decision": nil}
		if d == "approved" || d == "rejected" {
			m["review_decision"] = d
		}
		return m
	}
	neu := state(decision)
	for k, v := range more {
		neu[k] = v
	}
	field := "link"
	if f.Room() {
		field = "listing"
	}
	return s.writeLedger(ctx, tx, ledgerEntry{Kind: kind, EntityType: f.Type, EntityID: f.Entity, Field: field,
		Old: state(f.State), New: neu, Note: note})
}

// undoFound makes a decided room or link wait again, with every reading of it that the
// decision settled: also those reconcile refused because of it.
func (s *server) undoFound(ctx context.Context, tx pgx.Tx, f *finding) (string, error) {
	if f.State == "waiting" {
		return "unchanged", nil
	}
	if err := dropOwnName(ctx, tx, f); err != nil {
		return "", err
	}
	rows, err := tx.Query(ctx, `SELECT id FROM extracted_facts WHERE entity_type = $1 AND entity_id = $2
  AND status IN ('staging', 'conflict', 'rejected') AND (review_decision IS NOT NULL OR status_reason = 'refused_before')
ORDER BY id FOR UPDATE`, f.Type, f.Entity)
	if err != nil {
		return "", err
	}
	ids, err := pgx.CollectRows(rows, pgx.RowTo[int64])
	if err != nil {
		return "", err
	}
	if err := reopenIDs(ctx, tx, ids); err != nil {
		return "", err
	}
	note := "taken back on the review page"
	return "found_undone", s.foundLedger(ctx, tx, f, "owner_cleared", "", nil, &note)
}

// dropOwnName takes back what "same lounge as" did to the names of the list for this line. It
// is found by the name and not by the line's id, which "same list as" changes.
func dropOwnName(ctx context.Context, tx pgx.Tx, f *finding) error {
	if !f.Room() || f.State != "approved" {
		return nil
	}
	parts := strings.SplitN(f.Entity, ":", 3)
	if len(parts) != 3 {
		return nil
	}
	var id int64
	var was *string
	err := tx.QueryRow(ctx, `SELECT a.id, n.new_value->>'alias_was' FROM lounge_aliases a
JOIN change_ledger n ON n.reason = 'owner_review' AND n.entity_type = 'lounge_listing' AND n.new_value->>'alias' = a.id::text
WHERE a.programme_id = $1 AND a.location_code = $2 AND a.normalised_name = $3 AND coalesce(a.raw_terminal, '') = coalesce($4::text, '')
  AND a.match_method = 'manual' ORDER BY n.id DESC LIMIT 1`, f.List, f.place()[0], parts[2], f.V.Terminal).Scan(&id, &was)
	if noRows(err) {
		return nil
	}
	if err != nil {
		return err
	}
	if was != nil {
		_, err = tx.Exec(ctx, `UPDATE lounge_aliases SET match_method = $2 WHERE id = $1`, id, *was)
	} else {
		_, err = tx.Exec(ctx, `DELETE FROM lounge_aliases WHERE id = $1`, id)
	}
	return err
}

type ownerRow struct {
	Kind     string
	Old, New []byte
}

// lastOwnerRow is the latest thing the owner did to an entity (to one field of it, when set).
func lastOwnerRow(ctx context.Context, tx pgx.Tx, entityType, entity, field string) (*ownerRow, error) {
	var o ownerRow
	err := tx.QueryRow(ctx, `SELECT change_kind, old_value, new_value FROM change_ledger
WHERE reason = 'owner_review' AND entity_type = $1 AND entity_id = $2 AND ($3 = '' OR field = $3) ORDER BY id DESC LIMIT 1`,
		entityType, entity, field).Scan(&o.Kind, &o.Old, &o.New)
	if noRows(err) {
		return nil, nil
	}
	return &o, err
}

// foundIsRoom confirms a found lounge as one that is known: a name the owner gave ("manual")
// makes the lounges stage read the line as that lounge.
func (s *server) foundIsRoom(r *http.Request, tx pgx.Tx, f *finding) (string, error) {
	ctx := r.Context()
	if !f.Room() {
		return "", badRequest("only a lounge can be the same as a lounge")
	}
	if f.State == "approved" {
		return "", conflictErr("it is confirmed already; undo that first")
	}
	if f.Blocked != "" && !f.NoZone {
		return "", conflictErr("this cannot be confirmed: %s", f.Blocked)
	}
	k, err := activeRoom(ctx, tx, strings.TrimSpace(r.PostFormValue("room")))
	if err != nil {
		return "", err
	}
	if k.Kind != f.V.Kind {
		return "", conflictErr("one is at an airport and the other at a railway station")
	}
	x := f.asRoom()
	normalised := strings.SplitN(f.Entity, ":", 3)[2]
	if diff := placeDiff(x, k); diff != "" {
		sure := sureOf([]string{f.Entity}, "same-room", k.LoungeID)
		if !agreed(r, sure) {
			return "", differentPlace(x, k, diff, sure, "/lounges/found/"+strconv.FormatInt(f.ID, 10)+"/same-room", f.path("")).repeat(r, "room", "note")
		}
	}
	terminal := f.V.Terminal
	if terminal != nil && *terminal == "" {
		terminal = nil
	}
	said := map[string]any{"same_as": k.LoungeID}
	var other, otherName, method string
	var alias int64
	err = tx.QueryRow(ctx, `SELECT a.id, a.match_method, a.lounge_id, l.name FROM lounge_aliases a JOIN lounges l ON l.id = a.lounge_id
WHERE coalesce(a.programme_id, '') = $1 AND a.location_code = $2 AND coalesce(a.raw_terminal, '') = coalesce($3::text, '')
  AND a.normalised_name = $4`, f.List, x.Code, terminal, normalised).Scan(&alias, &method, &other, &otherName)
	switch {
	case noRows(err):
		err = tx.QueryRow(ctx, `INSERT INTO lounge_aliases (lounge_id, programme_id, source_id, raw_name, location_code, raw_terminal, normalised_name, match_method)
SELECT $2, $3, source_id, $4, $5, $6, $7, 'manual' FROM extracted_facts WHERE id = $1 RETURNING id`,
			f.ID, k.LoungeID, f.List, f.V.Name, x.Code, terminal, normalised).Scan(&alias)
		said["alias"] = alias
	case err == nil && other != k.LoungeID:
		return "", conflictErr("on this list that name already means %s", otherName)
	case err == nil && method != "manual":
		// The lounges stage follows such a name only within its zone; the owner's holds always.
		said["alias"], said["alias_was"] = alias, method
		_, err = tx.Exec(ctx, `UPDATE lounge_aliases SET match_method = 'manual' WHERE id = $1`, alias)
	}
	if err != nil {
		return "", err
	}
	return s.approveFound(ctx, tx, f, said,
		ownerNote(r, "the same lounge as "+k.LoungeID+", said on the review page"))
}

// readyOf splits what waits into what a bulk confirm takes and what it leaves, with the reasons.
func readyOf(all []*finding, what string) (ready []*finding, skips []skipLine) {
	for _, f := range all {
		if f.State != "waiting" {
			continue
		}
		if f.Ready() {
			ready = append(ready, f)
			continue
		}
		why := f.Blocked
		if why == "" {
			why = f.Alone
		}
		i := slices.IndexFunc(skips, func(k skipLine) bool { return k.Reason == why })
		if i < 0 {
			skips, i = append(skips, skipLine{Reason: why, What: what}), len(skips)
		}
		skips[i].Names = append(skips[i].Names, f.Label())
	}
	return ready, skips
}

func onlyType(all []*finding, entityType string) []*finding {
	return slices.DeleteFunc(all, func(f *finding) bool { return f.Type != entityType })
}

// approveAll records a yes to several findings with one time, and a ledger row for each.
func (s *server) approveAll(ctx context.Context, tx pgx.Tx, ready []*finding, note *string) error {
	for _, f := range ready {
		if _, err := s.approveFound(ctx, tx, f, nil, note); err != nil {
			return err
		}
	}
	return nil
}

// confirmListCards confirms every card a document links to the list.
func (s *server) confirmListCards(r *http.Request) (string, error) {
	list, ctx := r.PathValue("list"), r.Context()
	tx, err := s.begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	g, err := lockList(ctx, tx, list)
	if err != nil {
		return "", err
	}
	if err := g.open(ctx, tx); err != nil {
		return "", err
	}
	all, err := findings(ctx, tx, list, "", "")
	if err != nil {
		return "", err
	}
	ready, skips := readyOf(onlyType(all, "card_programme"), "cards")
	if len(ready) == 0 {
		return listPath(list, "unchanged", 0), nil
	}
	names, keys := labels(ready)
	late := changedSince(r, keys)
	if sure := sureOf(keys, "confirm-cards", list); (late || len(ready) > askAbove) && !agreed(r, sure) {
		n := counted(len(ready), "card link")
		a := &askFirst{Nav: "lounges", Sure: sure, Again: late, Title: "Confirm " + n + " to " + g.Name + "?", Names: names, Skips: skips,
			Text: "The next nightly run publishes them. Until then each can be undone on its own.",
			Yes:  "Yes, confirm " + n, Action: listPath(list, "", 0) + "/confirm-cards", Back: listPath(list, "", 0)}
		return "", a.repeat(r, "note")
	}
	if err := s.approveAll(ctx, tx, ready, ownerNote(r, "confirmed with the other cards of the list")); err != nil {
		return "", err
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return listPath(list, "cards_confirmed", 0) + "#cards", nil
}

func labels(all []*finding) (names, keys []string) {
	for _, f := range all {
		name := f.Label()
		switch {
		case !f.Room() && f.Words != "":
			name += ": " + f.Words
		case f.Room() && f.V.Zone != nil: // one name can stand in both zones of a terminal
			name += " (" + strings.ToLower(f.asRoom().section()) + ")"
		}
		names, keys = append(names, name), append(keys, f.Entity)
	}
	slices.Sort(names)
	slices.Sort(keys)
	return names, keys
}
