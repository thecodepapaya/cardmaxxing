package review

// What the owner says of a whole lounge list (server-interfaces.md 3.5, P86): a list that a
// nightly run found is confirmed, refused, or said to be one that exists; any list can be
// renamed. Each can be taken back until a run has used it.

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"slices"
	"strings"
	"unicode"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
)

type listRow struct {
	ID, Name, Lifecycle string
	SameAs              *string
	Aliases             []string
}

func lockList(ctx context.Context, tx pgx.Tx, id string) (*listRow, error) {
	g := &listRow{}
	err := tx.QueryRow(ctx, `SELECT id, name, lifecycle, same_as, aliases FROM lounge_programmes WHERE id = $1 FOR UPDATE`, id).
		Scan(&g.ID, &g.Name, &g.Lifecycle, &g.SameAs, &g.Aliases)
	if noRows(err) {
		return nil, notFound("lounge list")
	}
	return g, err
}

// open refuses a list whose lounges and cards cannot be confirmed together yet.
func (g *listRow) open(ctx context.Context, tx pgx.Tx) error {
	if g.Lifecycle == "rejected" {
		return conflictErr("the list is rejected; undo that first")
	}
	if g.Lifecycle != "candidate" {
		return nil
	}
	_, decisions, err := pendingIdentityFacts(ctx, tx, "lounge_programme", g.ID)
	if err == nil && !hasDecision(decisions, "approved") {
		err = conflictErr("confirm the list first")
	}
	return err
}

func (s *server) loungeListAction(r *http.Request) (string, error) {
	switch r.PathValue("action") {
	case "confirm", "undo":
		return s.programmeBulk(r)
	case "confirm-cards":
		return s.confirmListCards(r)
	case "confirm-list":
		return s.inList(r, s.confirmList)
	case "reject-list":
		return s.inList(r, s.rejectList)
	case "undo-list":
		return s.inList(r, s.undoList)
	case "same-list":
		return s.inList(r, s.sameList)
	case "rename", "undo-rename":
		return s.inList(r, s.renameList)
	}
	return "", notFound("action")
}

// inList runs do on the locked list and keeps what it did, unless it fails or asks.
func (s *server) inList(r *http.Request, do func(*http.Request, pgx.Tx, *listRow) (string, error)) (string, error) {
	ctx := r.Context()
	tx, err := s.begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	g, err := lockList(ctx, tx, r.PathValue("list"))
	if err != nil {
		return "", err
	}
	to, err := do(r, tx, g)
	if err != nil {
		return "", err
	}
	return to, tx.Commit(ctx)
}

func (s *server) listLedger(ctx context.Context, tx pgx.Tx, id, kind, field string, old, neu map[string]any, note *string) error {
	old["decided_by"], neu["decided_by"] = ownerBy, ownerBy
	return s.writeLedger(ctx, tx, ledgerEntry{Kind: kind, EntityType: "lounge_programme", EntityID: id, Field: field, Old: old, New: neu, Note: note})
}

// confirmList says yes to a found list and, only when asked to, to its lounges.
func (s *server) confirmList(r *http.Request, tx pgx.Tx, g *listRow) (string, error) {
	ctx := r.Context()
	switch g.Lifecycle {
	case "rejected":
		return "", conflictErr("the list is rejected; undo that first")
	case "listed":
		return listPath(g.ID, "unchanged", 0), nil
	}
	ids, decisions, err := pendingIdentityFacts(ctx, tx, "lounge_programme", g.ID)
	if err != nil {
		return "", err
	}
	if len(ids) == 0 {
		return "", conflictErr("no document states this list any more, so there is nothing to confirm; reject it")
	}
	todo := without(ids, decisions, "approved", false)
	msg, rooms := "list_confirmed", []*finding(nil)
	if r.PostFormValue("with") == "rooms" {
		all, err := findings(ctx, tx, g.ID, "", "")
		if err != nil {
			return "", err
		}
		var skips []skipLine
		rooms, skips = readyOf(onlyType(all, "lounge_listing"), "lounges")
		names, keys := labels(rooms)
		late := changedSince(r, keys)
		if sure := sureOf(keys, "confirm-list", g.ID); (late && len(rooms) > 0 || len(rooms) > askAbove) && !agreed(r, sure) {
			n := counted(len(rooms), "lounge")
			a := &askFirst{Nav: "lounges", Sure: sure, Again: late, Title: "Confirm " + g.Name + " and its " + n + "?", Names: names, Skips: skips,
				Text: "The next nightly run adds the list and these lounges, and phones get them. Until then you can undo it all at once.",
				Yes:  "Yes, confirm the list and " + n, Action: listPath(g.ID, "", 0) + "/confirm-list", Back: listPath(g.ID, "", 0)}
			return "", a.repeat(r, "with", "note")
		}
		msg = "list_all_confirmed"
	}
	if len(todo) == 0 && len(rooms) == 0 {
		return listPath(g.ID, "unchanged", 0), nil
	}
	note := ownerNote(r, "list confirmed on the review page")
	if err := s.decideFacts(ctx, tx, todo, "approved", note); err != nil {
		return "", err
	}
	if err := s.approveAll(ctx, tx, rooms, note); err != nil {
		return "", err
	}
	with := []string{} // what an undo of the list takes back with it
	for _, f := range rooms {
		with = append(with, f.Entity)
	}
	return listPath(g.ID, msg, 0), s.listLedger(ctx, tx, g.ID, "owner_confirmed", "identity",
		map[string]any{"review_decision": nil}, map[string]any{"review_decision": "approved", "rooms": with}, note)
}

func (s *server) rejectList(r *http.Request, tx pgx.Tx, g *listRow) (string, error) {
	switch g.Lifecycle {
	case "rejected":
		return listPath(g.ID, "unchanged", 0), nil
	case "listed":
		return "", conflictErr("this list is in use already; reject its lounges and its card links instead")
	}
	note := ownerNote(r, "list rejected on the review page")
	return listPath(g.ID, "list_rejected", 0), s.refuseList(r.Context(), tx, g, nil, map[string]any{}, note)
}

// refuseList makes a found list rejected, for good or as the same as another.
func (s *server) refuseList(ctx context.Context, tx pgx.Tx, g *listRow, sameAs *string, neu map[string]any, note *string) error {
	ids, decisions, err := pendingIdentityFacts(ctx, tx, "lounge_programme", g.ID)
	if err != nil {
		return err
	}
	old := map[string]any{"review_decision": nil, "lifecycle": g.Lifecycle}
	if hasDecision(decisions, "approved") {
		old["review_decision"] = "approved"
	}
	if err := s.decideFacts(ctx, tx, ids, "rejected", note); err != nil {
		return err
	}
	if _, err := tx.Exec(ctx, `UPDATE lounge_programmes SET lifecycle = 'rejected', same_as = $2 WHERE id = $1`, g.ID, sameAs); err != nil {
		return err
	}
	neu["review_decision"], neu["lifecycle"] = "rejected", "rejected"
	return s.listLedger(ctx, tx, g.ID, "owner_rejected", "identity", old, neu, note)
}

// movedFact is one fact a "same list as" gave to the other list.
type movedFact struct {
	Fact int64  `json:"fact"`
	From string `json:"from"`
	To   string `json:"to"`
}

// sameList says that a found list is one that exists: what was read of it goes there, with
// the owner's decisions, and the scraper files what it reads next there too (same_as).
func (s *server) sameList(r *http.Request, tx pgx.Tx, g *listRow) (string, error) {
	ctx := r.Context()
	target := strings.TrimSpace(r.PostFormValue("as"))
	if g.Lifecycle != "candidate" {
		return "", conflictErr("only a list that waits can be said to be another")
	}
	var targetName string
	err := tx.QueryRow(ctx, `SELECT name FROM lounge_programmes WHERE id = $1 AND id <> $2 AND lifecycle = 'listed'`, target, g.ID).Scan(&targetName)
	if noRows(err) {
		return "", badRequest("choose the list it is")
	}
	if err != nil {
		return "", err
	}
	rows, err := tx.Query(ctx, `SELECT f.id, f.entity_type, f.entity_id FROM extracted_facts f
WHERE f.entity_type IN ('lounge_listing', 'card_programme') AND `+foundListSQL+` = $1
  AND (f.status IN ('staging', 'conflict') OR (f.status = 'rejected' AND f.review_decision = 'rejected'))
ORDER BY f.id FOR UPDATE OF f`, g.ID)
	if err != nil {
		return "", err
	}
	moved := []movedFact{}
	var keys []string
	for rows.Next() {
		var m movedFact
		var entityType string
		if err := rows.Scan(&m.Fact, &entityType, &m.From); err != nil {
			rows.Close()
			return "", err
		}
		parts, at := strings.SplitN(m.From, ":", 3), 0
		if entityType == "card_programme" {
			at = 1
		}
		parts[at] = target
		m.To = strings.Join(parts, ":")
		moved = append(moved, m)
		if !slices.Contains(keys, m.To) {
			keys = append(keys, m.To)
		}
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return "", err
	}
	if sure := sureOf(keys, "same-list", g.ID, target); len(keys) > askAbove && !agreed(r, sure) {
		all, err := findings(ctx, tx, g.ID, "", "")
		if err != nil {
			return "", err
		}
		names, _ := labels(all)
		a := &askFirst{Nav: "lounges", Sure: sure, Title: "Is " + g.Name + " the same list as " + targetName + "?", Names: names,
			Text: "These lounges and card links go to that list, with what you decided on them. One it has already is not added twice. " +
				"You can take it back until a nightly run has used it.",
			Yes: "Yes, it is the same list", Action: listPath(g.ID, "", 0) + "/same-list", Back: listPath(g.ID, "", 0)}
		return "", a.repeat(r, "as", "note")
	}
	for _, m := range moved {
		if _, err := tx.Exec(ctx, `UPDATE extracted_facts SET entity_id = $2 WHERE id = $1`, m.Fact, m.To); err != nil {
			return "", err
		}
	}
	// The names the owner gave its lines ("same lounge as") go along; one the other list has stands.
	aliases, err := collectIDs[int64](ctx, tx, `UPDATE lounge_aliases a SET programme_id = $2 WHERE a.programme_id = $1
  AND NOT EXISTS (SELECT 1 FROM lounge_aliases o WHERE o.programme_id = $2 AND o.location_code = a.location_code
    AND coalesce(o.raw_terminal, '') = coalesce(a.raw_terminal, '') AND o.normalised_name = a.normalised_name) RETURNING a.id`, g.ID, target)
	if err != nil {
		return "", err
	}
	return listPath(target, "list_same", 0), s.refuseList(ctx, tx, g, &target, map[string]any{"same_as": target, "moved": moved, "aliases": aliases},
		ownerNote(r, "the same list as "+target+", said on the review page"))
}

// undoList makes a decided list wait again.
func (s *server) undoList(r *http.Request, tx pgx.Tx, g *listRow) (string, error) {
	ctx := r.Context()
	if g.Lifecycle == "listed" {
		return "", conflictErr("a nightly run has published this list; reject its lounges and its card links instead")
	}
	last, err := lastOwnerRow(ctx, tx, "lounge_programme", g.ID, "identity")
	if err != nil {
		return "", err
	}
	var did struct {
		Rooms   []string    `json:"rooms"`
		Moved   []movedFact `json:"moved"`
		Aliases []int64     `json:"aliases"`
	}
	if last != nil {
		if err := json.Unmarshal(last.New, &did); err != nil {
			return "", err
		}
	}
	old := map[string]any{"lifecycle": g.Lifecycle}
	taken, err := reopenFacts(ctx, tx, "lounge_programme", g.ID, true)
	if err != nil {
		return "", err
	}
	switch {
	case g.Lifecycle == "rejected":
		taken.Decision = "rejected"
		if g.SameAs != nil {
			old["same_as"] = *g.SameAs
			if err := moveBack(ctx, tx, did.Moved); err != nil {
				return "", err
			}
			if _, err := tx.Exec(ctx, `UPDATE lounge_aliases SET programme_id = $2 WHERE id = ANY($1) AND programme_id = $3`,
				did.Aliases, g.ID, *g.SameAs); err != nil {
				return "", err
			}
		}
		if _, err := tx.Exec(ctx, `UPDATE lounge_programmes SET lifecycle = 'candidate', same_as = NULL WHERE id = $1`, g.ID); err != nil {
			return "", err
		}
		// What a run refused only because its list was.
		rows, err := tx.Query(ctx, `SELECT f.id FROM extracted_facts f WHERE f.entity_type IN ('lounge_listing', 'card_programme')
  AND `+foundListSQL+` = $1 AND f.status = 'rejected' AND f.status_reason = 'list_rejected' FOR UPDATE`, g.ID)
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
	case taken.Decision == "":
		return listPath(g.ID, "unchanged", 0), nil
	default:
		for _, entity := range did.Rooms {
			all, err := findings(ctx, tx, "", "lounge_listing", entity)
			if err != nil {
				return "", err
			}
			if len(all) == 1 && all[0].State == "approved" {
				if _, err := s.undoFound(ctx, tx, all[0]); err != nil {
					return "", err
				}
			}
		}
	}
	neu := map[string]any{"lifecycle": "candidate"}
	note := s.record(taken, old, neu)
	return listPath(g.ID, "list_undone", 0), s.listLedger(ctx, tx, g.ID, "owner_cleared", "identity", old, neu, note)
}

// moveBack gives a found list again what "same list as" took from it, unless a run used it.
func moveBack(ctx context.Context, tx pgx.Tx, moved []movedFact) error {
	for _, m := range moved {
		tag, err := tx.Exec(ctx, `UPDATE extracted_facts f SET entity_id = $3 WHERE f.id = $1 AND f.entity_id = $2
  AND (f.status IN ('staging', 'conflict') OR (f.status = 'rejected' AND f.review_decision = 'rejected'))
  AND NOT EXISTS (SELECT 1 FROM conflicts c JOIN extracted_facts o ON o.id = c.existing_fact_id
    WHERE c.fact_id = f.id AND c.status = 'open' AND o.entity_id = f.entity_id AND o.status = 'published')`, m.Fact, m.To, m.From)
		if err != nil {
			return err
		}
		if tag.RowsAffected() == 0 {
			return conflictErr("a nightly run has used it since: what was read is part of the other list now; reject what does not belong there")
		}
	}
	return nil
}

// ---------------------------------------------------------------------------
// Names
// ---------------------------------------------------------------------------

// ownerName is the name typed into a form, with single spaces.
func ownerName(r *http.Request) (string, error) {
	name := strings.Join(strings.Fields(r.PostFormValue("name")), " ")
	if n := len([]rune(name)); n == 0 || n > 120 || !strings.ContainsFunc(name, func(c rune) bool { return unicode.IsLetter(c) || unicode.IsDigit(c) }) ||
		strings.ContainsFunc(name, unicode.IsControl) {
		return "", badRequest("a name has 1 to 120 characters, with a letter or a digit")
	}
	return name, nil
}

type nameState struct {
	Name    string   `json:"name"`
	Aliases []string `json:"aliases"`
}

// formerName is what a rename that can be taken back replaced; nil when there is none.
func formerName(ctx context.Context, tx pgx.Tx, entityType, entity, now string) (*nameState, error) {
	last, err := lastOwnerRow(ctx, tx, entityType, entity, "name")
	if err != nil || last == nil || last.Kind != "owner_confirmed" {
		return nil, err
	}
	var was, is nameState
	if err := errors.Join(json.Unmarshal(last.Old, &was), json.Unmarshal(last.New, &is)); err != nil {
		return nil, err
	}
	if is.Name != now {
		return nil, nil
	}
	return &was, nil
}

// renameList changes the name shown. The old one becomes an alias, so the heading that a
// document prints still finds the list; the printed label never changes.
func (s *server) renameList(r *http.Request, tx pgx.Tx, g *listRow) (string, error) {
	ctx := r.Context()
	if g.Lifecycle == "rejected" {
		return "", conflictErr("the list is rejected; undo that first")
	}
	kind, msg, note := "owner_confirmed", "renamed", ownerNote(r, "list renamed on the review page")
	neu := nameState{Aliases: slices.Clone(g.Aliases)}
	if r.PathValue("action") == "undo-rename" {
		was, err := formerName(ctx, tx, "lounge_programme", g.ID, g.Name)
		if err != nil {
			return "", err
		}
		if was == nil {
			return listPath(g.ID, "unchanged", 0), nil
		}
		neu, kind, msg = *was, "owner_cleared", "rename_undone"
	} else {
		name, err := ownerName(r)
		if err != nil {
			return "", err
		}
		if name == g.Name {
			return listPath(g.ID, "unchanged", 0), nil
		}
		neu.Name = name
		neu.Aliases = slices.DeleteFunc(neu.Aliases, func(a string) bool { return a == name || a == g.Name })
		neu.Aliases = append(neu.Aliases, g.Name)
	}
	if neu.Aliases == nil {
		neu.Aliases = []string{}
	}
	if _, err := tx.Exec(ctx, `UPDATE lounge_programmes SET name = $2, aliases = $3 WHERE id = $1`, g.ID, neu.Name, neu.Aliases); err != nil {
		var pe *pgconn.PgError
		if errors.As(err, &pe) && pe.Code == "23505" {
			return "", conflictErr("another list has the name %s already", neu.Name)
		}
		return "", err
	}
	return listPath(g.ID, msg, 0), s.listLedger(ctx, tx, g.ID, kind, "name", map[string]any{"name": g.Name, "aliases": g.Aliases},
		map[string]any{"name": neu.Name, "aliases": neu.Aliases}, note)
}
