package review

import (
	"fmt"
	"net/url"
	"regexp"
	"strings"
	"testing"
)

// What the owner answers must cover what the page showed, stick to the line it was said of, and
// be taken back whole or not at all (P86).

func seenOn(t *testing.T, page resp, action string) string {
	t.Helper()
	m := regexp.MustCompile(`action="[^"]*/` + action + `">(?:<input[^>]*name="with"[^>]*>)?<input type="hidden" name="seen" value="([^"]+)"`).FindStringSubmatch(page.Body)
	if m == nil {
		t.Fatalf("the form %s does not say what the page showed", action)
	}
	return m[1]
}

func TestALoungeAddedSinceThePageIsAskedAbout(t *testing.T) {
	e := newEnv(t)
	e.seedFound()
	at := "/lounges/lists/" + candidate
	form := url.Values{"with": {"rooms"}, "seen": {seenOn(t, e.get(at), "confirm-list")}}
	late := e.listing(1, candidate, "HYD", "Hyderabad", "domestic", "Late Lounge")
	ask := e.post(at+"/confirm-list", form)
	if ask.Code != 200 || strings.Contains(e.review(late), "approved") {
		t.Fatalf("a lounge the page did not show: %d %s", ask.Code, e.review(late))
	}
	contains(t, ask, "The list changed since you saw it", "and its 3 lounges?", "Hyderabad HYD T1: Late Lounge")
	form.Set("sure", sure(t, ask))
	e.must(at+"/confirm-list", form, "list_all_confirmed")

	cards := url.Values{"seen": {seenOn(t, e.get(at), "confirm-cards")}}
	e.addFact(1, "card_programme", "nw-card-0:"+candidate+":nw-card-0.other", "link", `{"rule_series":"nw-card-0.other","zones":null,"except":[]}`, "staging", "Card 0: also Set B")
	if r := e.post(at+"/confirm-cards", cards); r.Code != 200 {
		t.Fatalf("a card link the page did not show: %d", r.Code)
	}
	seeded := url.Values{"seen": {seenOn(t, e.get("/lounges/lists/seed-pass"), "confirm")}}
	e.must("/lounges/lists/seed-pass/confirm", seeded, "bulk_confirm")
}

func (e *env) aliasOf(name string) string {
	return e.str(`SELECT coalesce((SELECT programme_id || ' ' || lounge_id || ' ' || match_method FROM lounge_aliases WHERE normalised_name = $1), '-')`, name)
}

func TestSameRoomAnswerFollowsSameList(t *testing.T) {
	e := newEnv(t)
	rooms, _ := e.seedFound()
	found := fmt.Sprintf("/lounges/found/%d/", rooms[0]) // Alpha Lounge, BOM T1 domestic
	e.must(found+"same-room", url.Values{"room": {"bom-t2-alpha"}}, "found_confirmed")
	e.exec(`DELETE FROM lounge_aliases WHERE programme_id = 'seed-pass' AND lounge_id = 'bom-t2-alpha'`)
	at := "/lounges/lists/" + candidate
	e.must(at+"/same-list", url.Values{"as": {"seed-pass"}}, "list_same")
	if got := e.aliasOf("alpha lounge"); got != "seed-pass bom-t2-alpha manual" {
		t.Fatalf("the name given to the line stayed behind: %s", got)
	}
	e.must(at+"/undo-list", nil, "list_undone")
	if got := e.aliasOf("alpha lounge"); got != candidate+" bom-t2-alpha manual" {
		t.Fatalf("after the undo: %s", got)
	}
	e.must(at+"/same-list", url.Values{"as": {"seed-pass"}}, "list_same")
	e.must(found+"undo", nil, "found_undone")
	if got := e.aliasOf("alpha lounge"); got != "-" {
		t.Fatalf("undone, but the name stays: %s", got)
	}
}

func TestSameRoomNeedsALineOfTheDocument(t *testing.T) {
	e := newEnv(t)
	rooms, _ := e.seedFound()
	at := fmt.Sprintf("/lounges/found/%d/same-room", rooms[0])
	form := url.Values{"room": {"bom-t2-alpha"}}
	e.exec(`UPDATE extracted_facts SET citation_verified = false WHERE id = $1`, rooms[0])
	e.refuse(at, form, 409, "was not found in the document")
	e.exec(`UPDATE extracted_facts SET citation_verified = true, status = 'conflict' WHERE id = $1`, rooms[0])
	e.addFlag(rooms[0], "ends_before_night")
	e.refuse(at, form, 409, "had ended before the run")
}

// The lounges stage follows a name it matched itself only within the zone; the owner's always.
func TestSameRoomMakesAKnownNameTheOwners(t *testing.T) {
	e := newEnv(t)
	rooms, _ := e.seedFound()
	e.exec(`INSERT INTO lounge_aliases (lounge_id, programme_id, raw_name, location_code, raw_terminal, normalised_name, match_method)
	  VALUES ('bom-t2-alpha', $1, 'Alpha', 'BOM', 'T1', 'alpha lounge', 'exact')`, candidate)
	e.exec(`DELETE FROM lounge_aliases WHERE programme_id = 'seed-pass'`)
	at := fmt.Sprintf("/lounges/found/%d/", rooms[0])
	e.must(at+"same-room", url.Values{"room": {"bom-t2-alpha"}}, "found_confirmed")
	if got := e.aliasOf("alpha lounge"); !strings.HasSuffix(got, "manual") {
		t.Fatal(got)
	}
	e.must(at+"reject", nil, "found_rejected") // a no takes the name back as an undo does
	if got := e.aliasOf("alpha lounge"); !strings.HasSuffix(got, "exact") {
		t.Fatal(got)
	}
}

func TestSameListIsKeptOnceARunComparedIt(t *testing.T) {
	e := newEnv(t)
	rooms, _ := e.seedFound()
	at := "/lounges/lists/" + candidate
	e.must(at+"/same-list", url.Values{"as": {"seed-pass"}}, "list_same")
	e.exec(`UPDATE extracted_facts SET status = 'rejected', status_reason = 'unchanged' WHERE id = $1`, rooms[0])
	e.refuse(at+"/undo-list", nil, 409, "a nightly run has used it since")
}

func TestSameRoomUndoSeesWhatARunDid(t *testing.T) {
	e := newEnv(t)
	e.seedFound()
	id := e.addDouble("T1")
	kept := e.str2id("bom-t2-alpha", "seed-pass")
	e.must(fmt.Sprintf("/lounges/rows/%d/confirm", kept), nil, "confirmed")
	e.must(fmt.Sprintf("/lounges/rows/%d/same-room", id), url.Values{"room": {"bom-t2-alpha"}}, "room_same")
	for _, a := range []string{"confirm", "reject", "undo"} { // a page opened before
		e.refuse(fmt.Sprintf("/lounges/rows/%d/%s", id, a), nil, 409, "is another one now")
	}
	e.exec(`DELETE FROM programme_lounges WHERE id = $1`, id) // the lounges stage: its fact was superseded
	e.refuse("/lounges/rooms/bom-alfa/undo", url.Values{"list": {"seed-pass"}}, 409, "decided again since")
}

// Two periods of the closed lounge both fall on one row of the other.
func TestSameRoomWithTwoPeriodsIsUndone(t *testing.T) {
	e := newEnv(t)
	e.seedFound()
	id := e.addDouble("T1")
	e.exec(`UPDATE programme_lounges SET effective_to = '2027-02-01', owner_decision = NULL, owner_decided_at = NULL, owner_decided_by = NULL WHERE id = $1`, id)
	fact := e.addFact(1, "lounge_listing", "seed-pass:BOM/T1/domestic:alfa lounge", "listing", `{"name":"Alfa Lounge"}`, "published", "Alfa")
	e.exec(`UPDATE programme_lounges SET fact_id = $1 WHERE id = $2`, fact, id)
	e.exec(`INSERT INTO programme_lounges (programme_id, lounge_id, effective_from, owner_decision, owner_decided_at, owner_decided_by)
	  VALUES ('seed-pass', 'bom-alfa', '2027-02-01', 'confirmed', now(), 'owner-review')`)
	e.exec(`UPDATE programme_lounges SET owner_decision = 'rejected', owner_decided_at = now(), owner_decided_by = 'owner-review' WHERE id = $1`, e.str2id("bom-t2-alpha", "seed-pass"))
	before := e.state()
	e.must(fmt.Sprintf("/lounges/rows/%d/same-room", id), url.Values{"room": {"bom-t2-alpha"}}, "room_same")
	e.must("/lounges/rooms/bom-alfa/undo", url.Values{"list": {"seed-pass"}}, "room_split")
	if got := e.state(); got != before {
		t.Fatalf("the undo left\n%s\nwant\n%s", got, before)
	}
}

func TestALongFoundListIsFoldedByZone(t *testing.T) {
	e := newEnv(t)
	rooms, _ := e.seedFound()
	at := "/lounges/lists/" + candidate
	if strings.Contains(e.get(at).Body, `<details class="fold"`) {
		t.Fatal("a short list is folded")
	}
	for i := range 20 {
		e.listing(1, candidate, "BLR", "Bengaluru", "domestic", fmt.Sprintf("Room %d", i))
	}
	contains(t, e.get(at), `<details class="fold" id="z0"><summary>`, "22 lounges", "22 waiting")
	// After an answer the page opens where it was given.
	r := e.must(fmt.Sprintf("/lounges/found/%d/confirm", rooms[0]), nil, "found_confirmed")
	if !strings.HasSuffix(r.Loc, fmt.Sprintf("&open=z0#f-%d", rooms[0])) {
		t.Fatal(r.Loc)
	}
	page, _, _ := strings.Cut(r.Loc, "#")
	contains(t, e.get(page), `<details class="fold" id="z0" open>`)
}
