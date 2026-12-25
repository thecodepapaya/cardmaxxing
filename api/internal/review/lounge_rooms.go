package review

// Correcting one lounge (server-interfaces.md 3.5, P86): it is the same room as another, or
// its name is wrong. "Not right" is the reject of lounge_decisions.go.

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
)

// activeRoom locks a lounge that is in use.
func activeRoom(ctx context.Context, tx pgx.Tx, id string) (*room, error) {
	x := &room{LoungeID: id}
	err := tx.QueryRow(ctx, `SELECT name, kind, location_code, city, terminal, zone FROM lounges WHERE id = $1 AND status = 'active' FOR UPDATE`, id).
		Scan(&x.Name, &x.Kind, &x.Code, &x.City, &x.Terminal, &x.Zone)
	if noRows(err) {
		return nil, badRequest("choose the lounge it is")
	}
	return x, err
}

// placeDiff says how the places of two lounges differ; "" when they do not.
func placeDiff(x, k *room) string {
	var out []string
	add := func(what, a, b string) {
		if a != b {
			out = append(out, what+": "+a+" and "+b)
		}
	}
	or := func(p *string, none string) string {
		if p == nil {
			return none
		}
		return *p
	}
	if x.Code != k.Code {
		out = append(out, "place: "+x.City+" "+x.Code+" and "+k.City+" "+k.Code)
	}
	add("terminal", or(x.Terminal, "not stated"), or(k.Terminal, "not stated"))
	add("zone", or(x.Zone, "not stated"), or(k.Zone, "not stated"))
	return strings.Join(out, "; ")
}

// differentPlace asks for the second yes that two lounges at different places need.
func differentPlace(x, k *room, diff, sure, action, back string) *askFirst {
	return &askFirst{Nav: "lounges", Sure: sure, Danger: true, Title: "These two are not at the same place. Still the same lounge?",
		Text:   "They differ in " + diff + ". A passenger is sent to the one that stays: " + k.Label() + ".",
		Yes:    "Yes, they are one lounge",
		Action: action, Back: back, Names: []string{x.Label() + " (goes)", k.Label() + " (stays)"}}
}

// member is one programme_lounges row as a merge changes it.
type member struct {
	ID        int64      `json:"id"`
	List      string     `json:"list,omitempty"`
	Decision  *string    `json:"decision"`
	DecidedAt *time.Time `json:"decided_at"`
	Fact      *int64     `json:"fact"`
	From      *time.Time `json:"from"`
	To        *time.Time `json:"to"`
}

func (m *member) overlaps(o *member) bool {
	before := func(end, start *time.Time) bool { return end != nil && start != nil && !end.After(*start) }
	return !before(m.To, o.From) && !before(o.To, m.From)
}

func (m *member) same(o *member) bool {
	date := func(a, b *time.Time) bool { return a == nil && b == nil || a != nil && b != nil && a.Equal(*b) }
	return sameDecision(m.Decision, o.Decision) && date(m.From, o.From) && date(m.To, o.To) &&
		(m.Fact == nil && o.Fact == nil || m.Fact != nil && o.Fact != nil && *m.Fact == *o.Fact)
}

type changedMember struct {
	Before member `json:"before"`
	After  member `json:"after"`
}

type changedLink struct {
	ID     int64    `json:"id"`
	Before []string `json:"before"`
	After  []string `json:"after"`
}

// merged is all that a "same room as" changed, as its ledger row keeps it for an undo.
type merged struct {
	SameAs  string          `json:"same_as"`
	Aliases []int64         `json:"aliases"`
	Rows    []int64         `json:"rows"`   // went to the lounge that stays
	Joined  []changedMember `json:"joined"` // rows of the lounge that stays, on a list that had both
	Left    []member        `json:"left"`   // and those of the closed one there, as they are
	Links   []changedLink   `json:"links"`  // exceptions that named the closed one
	Doubles []string        `json:"doubles"`
}

func members(ctx context.Context, tx pgx.Tx, lounge string) ([]member, error) {
	rows, err := tx.Query(ctx, `SELECT id, programme_id, owner_decision, owner_decided_at, fact_id, effective_from, effective_to
FROM programme_lounges WHERE lounge_id = $1 ORDER BY id FOR UPDATE`, lounge)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(row pgx.CollectableRow) (m member, err error) {
		return m, row.Scan(&m.ID, &m.List, &m.Decision, &m.DecidedAt, &m.Fact, &m.From, &m.To)
	})
}

func saveMember(ctx context.Context, tx pgx.Tx, m member) error {
	_, err := tx.Exec(ctx, `UPDATE programme_lounges SET owner_decision = $2::text, owner_decided_at = $3,
  owner_decided_by = CASE WHEN $2::text IS NULL THEN NULL ELSE '`+ownerBy+`' END, fact_id = $4, effective_from = $5, effective_to = $6
WHERE id = $1`, m.ID, m.Decision, m.DecidedAt, m.Fact, m.From, m.To)
	return asOverlap(err)
}

func collectIDs[T any](ctx context.Context, tx pgx.Tx, sql string, args ...any) ([]T, error) {
	rows, err := tx.Query(ctx, sql, args...)
	if err != nil {
		return nil, err
	}
	out, err := pgx.CollectRows(rows, pgx.RowTo[T])
	if out == nil {
		out = []T{}
	}
	return out, err
}

// sameRoom says that the lounge of a row is another one: the other stays, with the aliases,
// lists and decisions of both, and this one is closed.
func (s *server) sameRoom(r *http.Request, id int64) (string, error) {
	ctx := r.Context()
	tx, err := s.begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var list, closing string
	if err := tx.QueryRow(ctx, `SELECT programme_id, lounge_id FROM programme_lounges WHERE id = $1`, id).Scan(&list, &closing); noRows(err) {
		return "", notFound("programme lounge row")
	} else if err != nil {
		return "", err
	}
	kept := strings.TrimSpace(r.PostFormValue("room"))
	if kept == closing {
		return "", badRequest("choose another lounge: this is the same row")
	}
	x, err := activeRoom(ctx, tx, closing)
	var closed *httpError
	if errors.As(err, &closed) {
		return "", conflictErr("this lounge is closed already")
	}
	if err != nil {
		return "", err
	}
	k, err := activeRoom(ctx, tx, kept)
	if err != nil {
		return "", err
	}
	if x.Kind != k.Kind {
		return "", conflictErr("one is at an airport and the other at a railway station")
	}
	theirs, err := members(ctx, tx, closing)
	if err != nil {
		return "", err
	}
	ours, err := members(ctx, tx, kept)
	if err != nil {
		return "", err
	}
	action, back := "/lounges/rows/"+strconv.FormatInt(id, 10)+"/same-room", listPath(list, "", id)
	sure := sureOf([]string{closing, kept, strconv.Itoa(len(theirs))}, "same-room")
	if diff := placeDiff(x, k); !agreed(r, sure) {
		if diff != "" {
			return "", differentPlace(x, k, diff, sure, action, back).repeat(r, "room", "note")
		}
		if len(theirs) > askAbove {
			a := &askFirst{Nav: "lounges", Sure: sure, Title: "Are these two one lounge?", Yes: "Yes, they are one lounge", Action: action, Back: back,
				Text:  x.Name + " is on " + strconv.Itoa(len(theirs)) + " lists. On all of them it becomes the one that stays.",
				Names: []string{x.Label() + " (goes)", k.Label() + " (stays)"}}
			return "", a.repeat(r, "room", "note")
		}
	}
	did := merged{SameAs: kept, Rows: []int64{}, Joined: []changedMember{}, Left: []member{}, Links: []changedLink{}}
	row := id
	for _, m := range theirs {
		i := slices.IndexFunc(ours, func(o member) bool { return o.List == m.List && o.overlaps(&m) })
		if i < 0 {
			did.Rows = append(did.Rows, m.ID)
			continue
		}
		// Both were on the list: one row is enough, and a yes to either is a yes.
		before, after := ours[i], ours[i]
		if m.ID == id {
			row = after.ID
		}
		yes := m.Decision != nil && *m.Decision == "confirmed"
		switch {
		case m.Fact != nil && m.Decision == nil && after.Fact == nil && after.Decision == nil:
			after.Fact, after.From, after.To = m.Fact, m.From, m.To
		case yes && (after.Decision == nil && after.Fact == nil || after.Decision != nil && *after.Decision == "rejected"):
			after.Decision, after.DecidedAt = m.Decision, m.DecidedAt
		}
		if !before.same(&after) {
			if err := saveMember(ctx, tx, after); err != nil {
				return "", err
			}
			ours[i] = after
		}
		did.Joined, did.Left = append(did.Joined, changedMember{before, after}), append(did.Left, m)
	}
	if _, err := tx.Exec(ctx, `UPDATE programme_lounges SET lounge_id = $2 WHERE id = ANY($1)`, did.Rows, kept); err != nil {
		return "", asOverlap(err)
	}
	if did.Aliases, err = collectIDs[int64](ctx, tx, `UPDATE lounge_aliases SET lounge_id = $2 WHERE lounge_id = $1 RETURNING id`, closing, kept); err != nil {
		return "", err
	}
	if did.Doubles, err = collectIDs[string](ctx, tx, `UPDATE lounges SET same_as = $2 WHERE same_as = $1 RETURNING id`, closing, kept); err != nil {
		return "", err
	}
	if _, err := tx.Exec(ctx, `UPDATE lounges SET status = 'closed', same_as = $2 WHERE id = $1`, closing, kept); err != nil {
		return "", err
	}
	note := ownerNote(r, closing+" is the same lounge as "+kept+", said on the review page")
	if did.Links, err = s.exceptInstead(ctx, tx, closing, kept, note); err != nil {
		return "", err
	}
	if err := s.roomLedger(ctx, tx, closing, "owner_confirmed", "same_as", map[string]any{"same_as": nil}, did, note); err != nil {
		return "", err
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return listPath(list, "room_same", row), nil
}

func (s *server) roomLedger(ctx context.Context, tx pgx.Tx, lounge, kind, field string, old, neu any, note *string) error {
	state := func(v any) (map[string]any, error) {
		b, err := json.Marshal(v)
		if err != nil {
			return nil, err
		}
		m := map[string]any{}
		err = json.Unmarshal(b, &m)
		m["decided_by"] = ownerBy
		return m, err
	}
	o, err := state(old)
	if err != nil {
		return err
	}
	n, err := state(neu)
	if err != nil {
		return err
	}
	return s.writeLedger(ctx, tx, ledgerEntry{Kind: kind, EntityType: "lounge", EntityID: lounge, Field: field, Old: o, New: n, Note: note})
}

// exceptInstead makes the card links that leave out one lounge leave out the other. Links are
// in the catalog, so each has a ledger row of its own, which starts the next snapshot.
func (s *server) exceptInstead(ctx context.Context, tx pgx.Tx, from, to string, note *string) ([]changedLink, error) {
	ids, err := collectIDs[int64](ctx, tx, `SELECT id FROM card_programmes WHERE $1 = ANY(except_lounges) ORDER BY id FOR UPDATE`, from)
	if err != nil {
		return nil, err
	}
	out := []changedLink{}
	for _, id := range ids {
		var c linkRow
		if err := tx.QueryRow(ctx, `SELECT except_lounges FROM card_programmes WHERE id = $1`, id).Scan(&c.except); err != nil {
			return nil, err
		}
		after := []string{to}
		for _, e := range c.except {
			if e != from && e != to {
				after = append(after, e)
			}
		}
		slices.Sort(after)
		out = append(out, changedLink{id, c.except, after})
		if err := s.setExcept(ctx, tx, id, after, "owner_confirmed", note); err != nil {
			return nil, err
		}
	}
	return out, nil
}

func (s *server) setExcept(ctx context.Context, tx pgx.Tx, id int64, except []string, kind string, note *string) error {
	var product, list string
	var c linkRow
	if err := tx.QueryRow(ctx, `SELECT card_product_id, programme_id, rule_series, zones, except_lounges, owner_decision, effective_from, effective_to
FROM card_programmes WHERE id = $1 FOR UPDATE`, id).Scan(&product, &list, &c.series, &c.zones, &c.except, &c.decision, &c.from, &c.to); err != nil {
		return err
	}
	if _, err := tx.Exec(ctx, `UPDATE card_programmes SET except_lounges = $2 WHERE id = $1`, id, except); err != nil {
		return err
	}
	return s.writeLedger(ctx, tx, ledgerEntry{Kind: kind, EntityType: "card_programme", EntityID: product + ":" + list, Field: "rule_series",
		Old: cardState(c.series, c.zones, c.except, c.decision, c.from, c.to), New: cardState(c.series, c.zones, except, c.decision, c.from, c.to),
		From: c.from, To: c.to, Note: note})
}

// undoSameRoom makes one lounge two again: exactly the rows the merge changed go back.
func (s *server) undoSameRoom(r *http.Request) (string, error) {
	closed, ctx := r.PathValue("lounge"), r.Context()
	tx, err := s.begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	list := r.PostFormValue("list")
	if _, err := lockList(ctx, tx, list); err != nil {
		return "", err
	}
	var kept *string
	err = tx.QueryRow(ctx, `SELECT same_as FROM lounges WHERE id = $1 FOR UPDATE`, closed).Scan(&kept)
	if noRows(err) {
		return "", notFound("lounge")
	}
	if err != nil {
		return "", err
	}
	if kept == nil {
		return listPath(list, "unchanged", 0), nil
	}
	last, err := lastOwnerRow(ctx, tx, "lounge", closed, "same_as")
	if err != nil {
		return "", err
	}
	var did merged
	if last == nil || last.Kind != "owner_confirmed" {
		return "", conflictErr("there is no record of how the two became one")
	}
	if err := json.Unmarshal(last.New, &did); err != nil {
		return "", err
	}
	if did.SameAs != *kept {
		return "", conflictErr("the lounge that stayed was joined with another since; take that back first")
	}
	changed := conflictErr("this was decided again since; correct the rows one by one")
	moved := func(sql string, want int, args ...any) error {
		tag, err := tx.Exec(ctx, sql, args...)
		if err != nil {
			return asOverlap(err)
		}
		if int(tag.RowsAffected()) != want {
			return changed
		}
		return nil
	}
	if _, err := tx.Exec(ctx, `UPDATE lounges SET status = 'active', same_as = NULL WHERE id = $1`, closed); err != nil {
		return "", err
	}
	if err := moved(`UPDATE programme_lounges SET lounge_id = $3 WHERE id = ANY($1) AND lounge_id = $2`, len(did.Rows), did.Rows, *kept, closed); err != nil {
		return "", err
	}
	if err := moved(`UPDATE lounge_aliases SET lounge_id = $3 WHERE id = ANY($1) AND lounge_id = $2`, len(did.Aliases), did.Aliases, *kept, closed); err != nil {
		return "", err
	}
	if err := moved(`UPDATE lounges SET same_as = $3 WHERE id = ANY($1) AND same_as = $2`, len(did.Doubles), did.Doubles, *kept, closed); err != nil {
		return "", err
	}
	now, err := members(ctx, tx, *kept)
	if err != nil {
		return "", err
	}
	stayed, err := members(ctx, tx, closed)
	if err != nil {
		return "", err
	}
	for _, m := range did.Left { // a run has replaced or removed it
		if !slices.ContainsFunc(stayed, func(o member) bool { return o.ID == m.ID && o.same(&m) }) {
			return "", changed
		}
	}
	for _, j := range slices.Backward(did.Joined) { // the last change of a row first
		i := slices.IndexFunc(now, func(m member) bool { return m.ID == j.After.ID })
		if i < 0 || !now[i].same(&j.After) {
			return "", changed
		}
		if err := saveMember(ctx, tx, j.Before); err != nil {
			return "", err
		}
		now[i] = j.Before
	}
	note := ownerNote(r, closed+" and "+*kept+" are two lounges, said on the review page")
	for _, l := range did.Links {
		var except []string
		err := tx.QueryRow(ctx, `SELECT except_lounges FROM card_programmes WHERE id = $1`, l.ID).Scan(&except)
		if noRows(err) || err == nil && !slices.Equal(except, l.After) {
			return "", changed
		}
		if err != nil {
			return "", err
		}
		if err := s.setExcept(ctx, tx, l.ID, l.Before, "owner_cleared", note); err != nil {
			return "", err
		}
	}
	if err := s.roomLedger(ctx, tx, closed, "owner_cleared", "same_as", did, map[string]any{"same_as": nil}, note); err != nil {
		return "", err
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return listPath(list, "room_split", 0), nil
}

// renameRoom changes the name shown; the name it is matched by stays.
func (s *server) renameRoom(r *http.Request, id int64, undo bool) (string, error) {
	ctx := r.Context()
	tx, err := s.begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var list, lounge, name string
	err = tx.QueryRow(ctx, `SELECT pl.programme_id, l.id, l.name FROM programme_lounges pl JOIN lounges l ON l.id = pl.lounge_id
WHERE pl.id = $1 AND l.status = 'active' FOR UPDATE OF l`, id).Scan(&list, &lounge, &name)
	if noRows(err) {
		return "", notFound("programme lounge row")
	}
	if err != nil {
		return "", err
	}
	kind, msg, neu, def := "owner_confirmed", "renamed", "", "lounge renamed on the review page"
	if undo {
		was, err := formerName(ctx, tx, "lounge", lounge, name)
		if err != nil {
			return "", err
		}
		if was == nil {
			return listPath(list, "unchanged", id), nil
		}
		kind, msg, neu, def = "owner_cleared", "rename_undone", was.Name, "former name taken back on the review page"
	} else if neu, err = ownerName(r); err != nil {
		return "", err
	}
	if neu == name {
		return listPath(list, "unchanged", id), nil
	}
	if _, err := tx.Exec(ctx, `UPDATE lounges SET name = $2 WHERE id = $1`, lounge, neu); err != nil {
		return "", err
	}
	if err := s.roomLedger(ctx, tx, lounge, kind, "name", nameState{Name: name}, nameState{Name: neu}, ownerNote(r, def)); err != nil {
		return "", err
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return listPath(list, msg, id), nil
}

// loungeCorrect is the page with the corrections of one lounge on a list, or of one that a
// document names and no run has published.
func (s *server) loungeCorrect(r *http.Request) (string, any, error) {
	ctx, q := r.Context(), r.URL.Query()
	var x *room
	find := func(raw, table string) (string, int64, error) {
		id, err := strconv.ParseInt(raw, 10, 64)
		if err != nil || id < 1 {
			return "", 0, notFound("lounge")
		}
		var list string
		err = s.db.QueryRow(ctx, table, id).Scan(&list)
		if noRows(err) {
			return "", 0, notFound("lounge")
		}
		return list, id, err
	}
	var list string
	var id int64
	var err error
	found := q.Get("found") != ""
	if found {
		list, id, err = find(q.Get("found"), `SELECT split_part(entity_id, ':', 1) FROM extracted_facts WHERE id = $1 AND entity_type = 'lounge_listing'`)
	} else {
		list, id, err = find(q.Get("row"), `SELECT programme_id FROM programme_lounges WHERE id = $1`)
	}
	if err != nil {
		return "", nil, err
	}
	lists, err := s.loadLists(ctx, list)
	if err != nil {
		return "", nil, err
	}
	if len(lists) == 0 {
		return "", nil, notFound("lounge list")
	}
	for _, o := range lists[0].rooms {
		if o.ID == id && (o.Found != nil) == found {
			x = o
		}
	}
	if x == nil || x.State == "closed" {
		return "", nil, notFound("lounge")
	}
	rows, err := s.db.Query(ctx, `SELECT id, name, kind, location_code, city, terminal, zone FROM lounges
WHERE status = 'active' AND kind = $1 AND id <> $2 ORDER BY city, location_code, terminal NULLS LAST, name, id`, x.Kind, x.LoungeID)
	if err != nil {
		return "", nil, err
	}
	defer rows.Close()
	var here, elsewhere []option
	for rows.Next() {
		o := &room{}
		if err := rows.Scan(&o.LoungeID, &o.Name, &o.Kind, &o.Code, &o.City, &o.Terminal, &o.Zone); err != nil {
			return "", nil, err
		}
		if op := (option{o.LoungeID, o.Label() + " (" + strings.ToLower(o.section()) + ")"}); o.Code == x.Code {
			here = append(here, op)
		} else {
			elsewhere = append(elsewhere, op)
		}
	}
	if err := rows.Err(); err != nil {
		return "", nil, err
	}
	back := listPath(list, "", 0) + "?open=" + sectionID(x.section()) + "#" + x.Anchor()
	return "lounge-correct", map[string]any{"Nav": "lounges", "X": x, "L": lists[0], "Here": here, "Elsewhere": elsewhere, "Back": back}, nil
}

// Correct is the page above for one room.
func (x *room) Correct() string {
	key := "row"
	if x.Found != nil {
		key = "found"
	}
	return "/lounges/correct?" + url.Values{key: {strconv.FormatInt(x.ID, 10)}}.Encode()
}
