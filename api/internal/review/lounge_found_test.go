package review

import (
	"fmt"
	"net/url"
	"strings"
	"testing"
)

const candidate = "northwind-lounges-set-b"

// listing adds a room that a document states, as extract writes it. zone "" is one it does not say.
func (e *env) listing(tier int, list, code, city, zone, name string) int64 {
	z, zid := "null", "x"
	if zone != "" {
		z, zid = `"`+zone+`"`, zone
	}
	place, c, town := code, `"`+code+`"`, `"`+city+`"`
	if code == "" {
		place, c, town = "x", "null", "null"
	}
	id := e.addFact(tier, "lounge_listing", list+":"+place+"/T1/"+zid+":"+strings.ToLower(name), "listing",
		fmt.Sprintf(`{"name":%q,"place_text":%q,"location_code":%s,"city":%s,"terminal":"T1","zone":%s,"kind":"airport"}`, name, city, c, town, z),
		"staging", "1 "+city+" "+name)
	if tier > 1 || code == "" {
		e.exec(`UPDATE extracted_facts SET status = 'conflict', status_reason = 'needs_review' WHERE id = $1`, id)
		detail := "tier 2"
		if code == "" {
			detail = `place_unknown: "` + city + `"`
		}
		e.addFlag(id, detail)
	}
	return id
}

// seedFound adds a list that a run found, with three rooms and a card.
func (e *env) seedFound() (rooms []int64, link int64) {
	e.seedBase()
	e.seedLounges()
	e.addLoungeCards(1)
	e.exec(`INSERT INTO lounge_programmes (id, name, operator, issuer_id, label, lifecycle)
	  VALUES ($1, 'Lounges for our cards, Set B', 'issuer', 'northwind', 'Set B', 'candidate')`, candidate)
	id := e.addFact(1, "lounge_programme", candidate, "identity",
		`{"issuer_id":"northwind","operator":"issuer","name":"Lounges for our <i>cards</i>","label":"Set B"}`, "conflict", "Set <b>B</b> lounges")
	e.addFlag(id, "identity")
	rooms = []int64{e.listing(1, candidate, "BOM", "Mumbai", "domestic", "Alpha Lounge"),
		e.listing(1, candidate, "DEL", "Delhi", "domestic", "Delta Lounge"), e.listing(2, candidate, "GOI", "Goa", "", "Echo Lounge")}
	link = e.addFact(1, "card_programme", "nw-card-0:"+candidate+":nw-card-0.dom", "link",
		`{"rule_series":"nw-card-0.dom","zones":["domestic"],"except":[]}`, "staging", "Card 0: Set B")
	return rooms, link
}

func (e *env) review(fact int64) string {
	return e.str(`SELECT status || ' ' || coalesce(review_decision, '-') || ' ' || entity_id FROM extracted_facts WHERE id = $1`, fact)
}

func (e *env) list(id string) string {
	return e.str(`SELECT lifecycle || ' ' || coalesce(same_as, '-') || ' ' || name || ' ' || aliases::text FROM lounge_programmes WHERE id = $1`, id)
}

func (e *env) must(path string, form url.Values, msg string) resp {
	e.t.Helper()
	r := e.post(path, form)
	if r.Code != 303 || !strings.Contains(r.Loc, "msg="+msg) {
		e.t.Fatalf("POST %s: %d %s, want %s\n%s", path, r.Code, r.Loc, msg, textOf(r.Body))
	}
	return r
}

func (e *env) refuse(path string, form url.Values, code int, says string) {
	e.t.Helper()
	r := e.post(path, form)
	if r.Code != code || !strings.Contains(r.Body, says) {
		e.t.Fatalf("POST %s: %d, want %d with %q\n%s", path, r.Code, code, says, textOf(r.Body))
	}
}

func textOf(body string) string {
	if i := strings.Index(body, "<main"); i > 0 {
		return body[i:min(len(body), i+600)]
	}
	return body
}

func TestFoundListIsShownWithItsDocument(t *testing.T) {
	e := newEnv(t)
	e.seedFound()
	contains(t, e.get("/lounges"), "New lists, found by the nightly run", "Look and decide", "Lists in use", "https://example.test/terms.pdf")
	page := e.get("/lounges/lists/" + candidate)
	contains(t, page, "Is this a list of lounges you want?", "Northwind Bank", "Set &lt;b&gt;B&lt;/b&gt; lounges", "Lounges for our &lt;i&gt;cards&lt;/i&gt;",
		"page 2", "Confirm the list and 2 of its 3 lounges", "Confirm the list only", "It is a list you have already",
		"Mumbai", "1 Delhi Delta Lounge", "Place or zone not known", "does not say domestic or international",
		"Cards the document links to it", "Northwind nw-card-0", "2 domestic visits a quarter", "domestic lounges only")
	if strings.Contains(page.Body, "<i>cards</i>") || strings.Contains(page.Body, "Confirm all") {
		t.Fatal("document text is not escaped, or a list that waits offers to confirm its lounges alone")
	}
	contains(t, e.get("/"), `href="/lounges"><b>6</b>`, "1 card link and 1 new list wait too")
	if got := e.get("/conflicts").Body; !strings.Contains(got, "No open conflicts") {
		t.Fatal("a lounge that only needs a yes is among the conflicts")
	}
}

func TestConfirmListIsNoYesToItsRooms(t *testing.T) {
	e := newEnv(t)
	rooms, link := e.seedFound()
	at := "/lounges/lists/" + candidate
	e.refuse(at+"/confirm", nil, 409, "confirm the list first")
	e.refuse(at+"/confirm-cards", nil, 409, "confirm the list first")
	e.must(at+"/confirm-list", nil, "list_confirmed")
	if got := e.review(rooms[0]) + "|" + e.review(link); strings.Contains(got, "approved") {
		t.Fatalf("a yes to the list confirmed %s", got)
	}
	if e.identityOf() != "approved" || !strings.HasPrefix(e.list(candidate), "candidate") {
		t.Fatal("the yes is not on the identity fact, or the page listed the list itself")
	}
	contains(t, e.get(at), "You confirmed this list", "Confirm all 2 waiting", "Confirm the card")
	contains(t, e.get("/"), "1 card link waits too")
	e.must(at+"/confirm", nil, "bulk_confirm")
	e.must(at+"/confirm-cards", nil, "cards_confirmed")
	if !strings.Contains(e.review(rooms[0]), "approved") || !strings.Contains(e.review(link), "approved") || strings.Contains(e.review(rooms[2]), "approved") {
		t.Fatal("not exactly what can be confirmed was")
	}
	e.must(at+"/confirm-list", nil, "unchanged")
	// The undo of the list leaves what was confirmed by itself.
	e.must(at+"/undo-list", nil, "list_undone")
	if e.identityOf() != "-" || !strings.Contains(e.review(rooms[0]), "approved") {
		t.Fatalf("after the undo: %s, %s", e.identityOf(), e.review(rooms[0]))
	}
	want := "owner_confirmed " + candidate
	if got := e.ledgerKinds(); !strings.HasPrefix(got, want+"; ") || !strings.HasSuffix(got, "; owner_cleared "+candidate) || strings.Count(got, ";") != 4 {
		t.Fatalf("ledger %q", got)
	}
}

func (e *env) identityOf() string {
	return e.str(`SELECT coalesce(review_decision, '-') FROM extracted_facts WHERE entity_type = 'lounge_programme'`)
}

func TestConfirmListWithRoomsAsksAboveFiveAndIsUndoneAtOnce(t *testing.T) {
	e := newEnv(t)
	rooms, _ := e.seedFound()
	at := "/lounges/lists/" + candidate
	for i := range 4 {
		e.listing(1, candidate, "BLR", "Bengaluru", "domestic", fmt.Sprintf("Room %d", i))
	}
	form := url.Values{"with": {"rooms"}}
	ask := e.post(at+"/confirm-list", form)
	if ask.Code != 200 || e.identityOf() != "-" {
		t.Fatalf("not asked first: %d", ask.Code)
	}
	contains(t, ask, "and its 6 lounges?", "Bengaluru BLR T1: Room 3", "Goa GOI T1: Echo Lounge", "does not say domestic or international", `name="with" value="rooms"`)
	form.Set("sure", sure(t, ask))
	e.listing(1, candidate, "BLR", "Bengaluru", "domestic", "Room 9")
	if r := e.post(at+"/confirm-list", form); r.Code != 200 || !strings.Contains(r.Body, "The list changed since") {
		t.Fatalf("a yes to other rooms: %d", r.Code)
	} else {
		form.Set("sure", sure(t, r))
	}
	e.must(at+"/confirm-list", form, "list_all_confirmed")
	approved := `SELECT count(*)::text FROM extracted_facts WHERE review_decision = 'approved'`
	if n := e.str(approved); n != "8" {
		t.Fatalf("%s facts approved, want the list and 7 rooms", n)
	}
	e.must(at+"/undo-list", nil, "list_undone")
	if n := e.str(approved); n != "0" || !strings.HasPrefix(e.review(rooms[0]), "staging -") {
		t.Fatalf("%s facts still approved; %s", n, e.review(rooms[0]))
	}
	// Published: only its lounges can be refused.
	e.exec(`UPDATE lounge_programmes SET lifecycle = 'listed' WHERE id = $1`, candidate)
	for _, a := range []string{"undo-list", "reject-list"} {
		e.refuse(at+"/"+a, nil, 409, "reject its lounges")
	}
}

func TestRejectListAndUndo(t *testing.T) {
	e := newEnv(t)
	rooms, _ := e.seedFound()
	at := "/lounges/lists/" + candidate
	e.must(at+"/reject-list", url.Values{"note": {"an offer that ended"}}, "list_rejected")
	if !strings.HasPrefix(e.list(candidate), "rejected -") || e.identityOf() != "rejected" {
		t.Fatal(e.list(candidate))
	}
	contains(t, e.get("/lounges"), "Rejected lists")
	contains(t, e.get(at), "You rejected this list", "an offer that ended")
	contains(t, e.get("/"), `href="/lounges"><b>3</b>`)
	for _, a := range []string{"confirm-list", "confirm", "confirm-cards", "rename"} {
		e.refuse(at+"/"+a, url.Values{"name": {"x"}}, 409, "undo that first")
	}
	e.refuse(fmt.Sprintf("/lounges/found/%d/confirm", rooms[0]), nil, 409, "the list is rejected")
	// The night refuses what was read of it; the undo brings that back.
	e.exec(`UPDATE extracted_facts SET status = 'rejected', status_reason = 'list_rejected' WHERE id = ANY($1)`, rooms)
	e.exec(`UPDATE extracted_facts SET status = 'rejected', status_reason = 'review_rejected' WHERE entity_type = 'lounge_programme'`)
	e.must(at+"/undo-list", nil, "list_undone")
	if !strings.HasPrefix(e.list(candidate), "candidate -") || !strings.HasPrefix(e.review(rooms[0]), "staging -") || !strings.HasPrefix(e.review(rooms[2]), "conflict -") {
		t.Fatal(e.list(candidate), e.review(rooms[0]), e.review(rooms[2]))
	}
	contains(t, e.get(at), "Is this a list of lounges you want?", "Delta Lounge")
}

func TestSameListMovesWhatWasReadAndBack(t *testing.T) {
	e := newEnv(t)
	rooms, link := e.seedFound()
	at := "/lounges/lists/" + candidate
	e.must(fmt.Sprintf("/lounges/found/%d/reject", rooms[1]), nil, "found_rejected")
	e.must(fmt.Sprintf("/lounges/rows/%d/reject", e.plID("bom-t2-alpha")), nil, "rejected")
	for _, as := range []string{"", "nope", candidate} {
		e.refuse(at+"/same-list", url.Values{"as": {as}}, 400, "choose the list it is")
	}
	r := e.must(at+"/same-list", url.Values{"as": {"seed-pass"}}, "list_same")
	if !strings.HasPrefix(r.Loc, "/lounges/lists/seed-pass?") {
		t.Fatal(r.Loc)
	}
	if got := e.list(candidate); got != "rejected seed-pass Lounges for our cards, Set B {}" {
		t.Fatalf("the found list: %s", got)
	}
	if got := e.review(rooms[1]); got != "staging rejected seed-pass:DEL/T1/domestic:delta lounge" {
		t.Fatalf("an earlier decision was not kept: %s", got)
	}
	if got := e.review(link); got != "staging - nw-card-0:seed-pass:nw-card-0.dom" {
		t.Fatalf("the link: %s", got)
	}
	page := e.get("/lounges/lists/seed-pass")
	contains(t, page, "Cards the document links to it", "Delta Lounge", "Echo Lounge")
	// Alpha Lounge is on that list already, refused: it is not there a second time and does not wait.
	if n := strings.Count(page.Body, "<td>Alpha Lounge"); n != 1 {
		t.Fatalf("the room both lists have is shown %d times", n)
	}
	contains(t, e.get("/lounges"), `the same list as <a href="/lounges/lists/seed-pass">Seed Pass</a>`)
	e.must(at+"/undo-list", nil, "list_undone")
	if got := e.review(rooms[1]); got != "staging rejected "+candidate+":DEL/T1/domestic:delta lounge" || e.list(candidate) != "candidate - Lounges for our cards, Set B {}" {
		t.Fatalf("after the undo: %s; %s", got, e.list(candidate))
	}
	// Once a run has published one of them it stays.
	e.must(at+"/same-list", url.Values{"as": {"seed-pass"}}, "list_same")
	e.exec(`UPDATE extracted_facts SET status = 'published', published_at = now() WHERE id = $1`, link)
	e.refuse(at+"/undo-list", nil, 409, "a nightly run has used it since")
	if !strings.HasPrefix(e.list(candidate), "rejected seed-pass") {
		t.Fatal("a refused undo changed the list")
	}
}

func TestFoundRoomAndLinkDecisions(t *testing.T) {
	e := newEnv(t)
	rooms, link := e.seedFound()
	alpha := fmt.Sprintf("/lounges/found/%d/", rooms[0])
	if r := e.must(alpha+"confirm", nil, "found_confirmed"); !strings.HasSuffix(r.Loc, fmt.Sprintf("#f-%d", rooms[0])) {
		t.Fatal(r.Loc)
	}
	e.must(alpha+"confirm", nil, "unchanged")
	contains(t, e.get("/lounges/lists/"+candidate), "published by the next nightly run")
	e.must(alpha+"undo", nil, "found_undone")
	e.must(alpha+"undo", nil, "unchanged")
	e.must(alpha+"reject", url.Values{"note": {"no such lounge"}}, "found_rejected")
	if got := e.str(`SELECT review_note FROM extracted_facts WHERE id = $1`, rooms[0]); got != "no such lounge" {
		t.Fatal(got)
	}
	// Refused, read again in the same words and refused by the run for it: one undo brings it back.
	again := e.listing(1, candidate, "BOM", "Mumbai", "domestic", "Alpha Lounge")
	e.exec(`UPDATE extracted_facts SET status = 'rejected', status_reason = CASE id WHEN $1 THEN 'refused_before' ELSE 'review_rejected' END WHERE id IN ($1, $2)`, again, rooms[0])
	e.must(alpha+"undo", nil, "found_undone")
	if !strings.HasPrefix(e.review(again), "staging -") {
		t.Fatal(e.review(again))
	}
	e.refuse(fmt.Sprintf("/lounges/found/%d/confirm", rooms[2]), nil, 409, "does not say domestic or international")
	e.must(fmt.Sprintf("/lounges/found/%d/confirm", link), nil, "found_confirmed")
	e.must(fmt.Sprintf("/lounges/found/%d/undo", link), nil, "found_undone")
	e.exec(`UPDATE extracted_facts SET status = 'published', published_at = now() WHERE id = $1`, link)
	e.refuse(fmt.Sprintf("/lounges/found/%d/reject", link), nil, 409, "nothing of this waits any more")
	e.refuse("/lounges/found/999999/confirm", nil, 404, "not found")
	e.refuse(alpha+"explode", nil, 404, "not found")
}

func TestFoundRoomIsAKnownOne(t *testing.T) {
	e := newEnv(t)
	rooms, _ := e.seedFound()
	at := fmt.Sprintf("/lounges/found/%d/", rooms[2]) // Echo Lounge, Goa, no zone
	contains(t, e.get(fmt.Sprintf("/lounges/correct?found=%d", rooms[2])), "It is the same lounge as another", "Mumbai BOM T1: Alpha Lounge (domestic)")
	form := url.Values{"room": {"blr-t1-beta"}}
	ask := e.post(at+"same-room", form)
	if ask.Code != 200 {
		t.Fatalf("another airport without a second yes: %d", ask.Code)
	}
	contains(t, ask, "not at the same place", "Goa GOI and Bengaluru BLR", "Beta Lounge (stays)")
	form.Set("sure", sure(t, ask))
	other := url.Values{"room": {"maa-t1-gamma"}, "sure": form["sure"]}
	if r := e.post(at+"same-room", other); r.Code != 200 {
		t.Fatalf("a yes to another lounge: %d", r.Code)
	}
	e.must(at+"same-room", form, "found_confirmed")
	if got := e.str(`SELECT lounge_id || ' ' || normalised_name FROM lounge_aliases WHERE match_method = 'manual'`); got != "blr-t1-beta echo lounge" {
		t.Fatal(got)
	}
	e.must(at+"undo", nil, "found_undone")
	if n := e.str(`SELECT count(*)::text FROM lounge_aliases WHERE match_method = 'manual'`); n != "0" || !strings.HasPrefix(e.review(rooms[2]), "conflict -") {
		t.Fatalf("%s names left, %s", n, e.review(rooms[2]))
	}
}

func TestRenameListAndRoom(t *testing.T) {
	e := newEnv(t)
	e.seedFound()
	at := "/lounges/lists/" + candidate
	for _, bad := range []string{"", "  ", "---", strings.Repeat("a", 121)} {
		e.refuse(at+"/rename", url.Values{"name": {bad}}, 400, "1 to 120 characters")
	}
	e.refuse(at+"/rename", url.Values{"name": {"Seed Pass"}}, 409, "another list has the name")
	e.must(at+"/rename", url.Values{"name": {"  Northwind   <Set B> "}}, "renamed")
	if got := e.str(`SELECT name || '|' || label || '|' || aliases::text FROM lounge_programmes WHERE id = $1`, candidate); got != `Northwind <Set B>|Set B|{"Lounges for our cards, Set B"}` {
		t.Fatal(got)
	}
	contains(t, e.get(at), "Northwind &lt;Set B&gt;", "Was “Lounges for our cards, Set B”", "Undo the rename")
	e.must(at+"/undo-rename", nil, "rename_undone")
	e.must(at+"/undo-rename", nil, "unchanged")
	if got := e.list(candidate); got != "candidate - Lounges for our cards, Set B {}" {
		t.Fatal(got)
	}

	row := fmt.Sprintf("/lounges/rows/%d/", e.plID("bom-t2-alpha"))
	e.must(row+"rename", url.Values{"name": {"Alpha Club"}}, "renamed")
	if got := e.str(`SELECT name || '|' || normalised_name FROM lounges WHERE id = 'bom-t2-alpha'`); got != "Alpha Club|alpha lounge" {
		t.Fatal(got)
	}
	contains(t, e.get(fmt.Sprintf("/lounges/correct?row=%d", e.plID("bom-t2-alpha"))), "Was “Alpha Lounge”")
	e.must(row+"undo-rename", nil, "rename_undone")
	if got := e.ledgerKinds(); strings.Count(got, "bom-t2-alpha") != 2 {
		t.Fatal(got)
	}
}

func TestNotRightOnWhatADocumentGave(t *testing.T) {
	e := newEnv(t)
	e.seedFound()
	fact := e.addFact(1, "lounge_listing", "seed-pass:BOM/T1/domestic:alpha lounge", "listing", `{"name":"Alpha Lounge"}`, "published", "Alpha Lounge")
	id := e.plID("bom-t2-alpha")
	e.exec(`UPDATE programme_lounges SET fact_id = $1 WHERE id = $2`, fact, id)
	contains(t, e.get("/lounges/lists/seed-pass"), "from a document", "Not right")
	at := fmt.Sprintf("/lounges/rows/%d/", id)
	e.must(at+"reject", nil, "doc_row_rejected")
	if e.decision("bom-t2-alpha") != "rejected" {
		t.Fatal("not rejected")
	}
	e.refuse(at+"confirm", nil, 409, "a document vouches for this")
	e.must(at+"undo", nil, "doc_row_undone")
	e.must(at+"undo", nil, "unchanged")

	said := e.addFact(1, "card_programme", "nw-card-0:seed-pass:nw-card-0.dom", "link", `{"rule_series":"nw-card-0.dom","zones":null,"except":[]}`, "published", "Seed Pass")
	e.exec(`INSERT INTO card_programmes (card_product_id, programme_id, rule_series, fact_id) VALUES ('nw-card-0', 'seed-pass', 'nw-card-0.dom', $1)`, said)
	link := "/lounges/links/" + e.str(`SELECT id::text FROM card_programmes`) + "/"
	e.refuse(link+"confirm", nil, 409, "a document vouches for this")
	e.must(link+"reject", nil, "link_rejected")
	contains(t, e.get("/lounges?show=cards"), "none yet")
	e.must(link+"undo", nil, "link_undone")
}

// addDouble puts Alpha Lounge in the database a second time, on both lists, with an exception that names it.
func (e *env) addDouble(terminal string) int64 {
	e.exec(`INSERT INTO lounges (id, kind, location_code, location_name, city, terminal, zone, name, normalised_name)
	  VALUES ('bom-alfa', 'airport', 'BOM', 'Mumbai', 'Mumbai', $1, 'domestic', 'Alfa Lounge', 'alfa lounge')`, terminal)
	e.exec(`INSERT INTO lounge_aliases (lounge_id, programme_id, raw_name, location_code, raw_terminal, normalised_name, match_method)
	  VALUES ('bom-alfa', 'seed-pass', 'ALFA', 'BOM', 'T1', 'alfa lounge', 'exact')`)
	e.exec(`INSERT INTO programme_lounges (programme_id, lounge_id, owner_decision, owner_decided_at, owner_decided_by)
	  VALUES ('seed-pass', 'bom-alfa', 'confirmed', now(), 'owner-review'), ('fake-lounge-pass', 'bom-alfa', 'rejected', now(), 'owner-review')`)
	e.exec(`INSERT INTO card_programmes (card_product_id, programme_id, rule_series, except_lounges, owner_decision, owner_decided_at, owner_decided_by)
	  VALUES ('nw-card-0', 'seed-pass', 'nw-card-0.dom', '{bom-alfa,maa-t1-gamma}', 'confirmed', now(), 'owner-review')`)
	var id int64
	e.queryOne(&id, `SELECT id FROM programme_lounges WHERE lounge_id = 'bom-alfa' AND programme_id = 'seed-pass'`)
	return id
}

// state is everything a merge touches, as one text.
func (e *env) state() string {
	return e.str(`SELECT (SELECT string_agg(concat_ws(' ', id, status, same_as), '; ' ORDER BY id) FROM lounges) || ' | ' ||
	  (SELECT string_agg(concat_ws(' ', programme_id, lounge_id, owner_decision, fact_id), '; ' ORDER BY id) FROM programme_lounges) || ' | ' ||
	  (SELECT string_agg(lounge_id || ' ' || raw_name, '; ' ORDER BY id) FROM lounge_aliases) || ' | ' ||
	  (SELECT string_agg(except_lounges::text, '; ' ORDER BY id) FROM card_programmes)`)
}

func TestSameRoomKeepsDecisionsAndIsUndone(t *testing.T) {
	e := newEnv(t)
	e.seedFound()
	id := e.addDouble("T1")
	before := e.state()
	at := fmt.Sprintf("/lounges/rows/%d/same-room", id)
	e.refuse(at, url.Values{"room": {"bom-alfa"}}, 400, "choose another lounge")
	e.refuse(at, url.Values{"room": {"nope"}}, 400, "choose the lounge")
	r := e.must(at, url.Values{"room": {"bom-t2-alpha"}}, "room_same")
	if !strings.HasSuffix(r.Loc, fmt.Sprintf("#r-%d", e.plID("bom-t2-alpha"))) {
		t.Fatalf("goes back to %s", r.Loc)
	}
	after := e.state()
	for _, want := range []string{"bom-alfa closed bom-t2-alpha", "seed-pass bom-t2-alpha confirmed;", "fake-lounge-pass bom-t2-alpha rejected",
		"bom-t2-alpha ALFA", "{bom-t2-alpha,maa-t1-gamma}"} {
		if !strings.Contains(after, want) {
			t.Errorf("no %q in %s", want, after)
		}
	}
	if got := e.ledgerKinds(); got != "owner_confirmed nw-card-0:seed-pass; owner_confirmed bom-alfa" {
		t.Fatalf("ledger %q", got)
	}
	page := e.get("/lounges/lists/seed-pass")
	contains(t, page, "also “Alfa Lounge”", "Make them two again", "/lounges/rooms/bom-alfa/undo")
	e.must("/lounges/rooms/bom-alfa/undo", url.Values{"list": {"seed-pass"}}, "room_split")
	if got := e.state(); got != before {
		t.Fatalf("the undo left\n%s\nwant\n%s", got, before)
	}
	// Decided again since: the merge is not guessed apart.
	e.must(at, url.Values{"room": {"bom-t2-alpha"}}, "room_same")
	e.must(fmt.Sprintf("/lounges/rows/%d/reject", e.str2id("bom-t2-alpha", "seed-pass")), nil, "rejected")
	merged := e.state()
	e.refuse("/lounges/rooms/bom-alfa/undo", url.Values{"list": {"seed-pass"}}, 409, "decided again since")
	if e.state() != merged {
		t.Fatal("a refused undo changed something")
	}
}

func (e *env) str2id(lounge, list string) (id int64) {
	e.queryOne(&id, `SELECT id FROM programme_lounges WHERE lounge_id = $1 AND programme_id = $2`, lounge, list)
	return id
}

func TestSameRoomElsewhereNeedsASecondYes(t *testing.T) {
	e := newEnv(t)
	e.seedFound()
	at := fmt.Sprintf("/lounges/rows/%d/same-room", e.addDouble("T2"))
	before := e.state()
	for room, says := range map[string]string{"bom-t2-alpha": "terminal: T2 and T1", "blr-t1-beta": "place: Mumbai BOM and Bengaluru BLR"} {
		ask := e.post(at, url.Values{"room": {room}})
		if ask.Code != 200 || e.state() != before {
			t.Fatalf("%s: %d, or something changed", room, ask.Code)
		}
		contains(t, ask, "not at the same place", says, "Alfa Lounge (goes)")
		if room == "bom-t2-alpha" {
			e.must(at, url.Values{"room": {room}, "sure": {sure(t, ask)}}, "room_same")
			e.must("/lounges/rooms/bom-alfa/undo", url.Values{"list": {"seed-pass"}}, "room_split")
		}
	}
	e.exec(`INSERT INTO lounges (id, kind, location_code, location_name, city, name, normalised_name) VALUES ('ndls-x', 'railway', 'NDLS', 'Delhi', 'Delhi', 'Rail', 'rail')`)
	e.refuse(at, url.Values{"room": {"ndls-x"}}, 409, "railway station")
}

func TestReadingGaps(t *testing.T) {
	e := newEnv(t)
	e.seedFound()
	bad := e.listing(1, candidate, "", "Atlantis <b>", "domestic", "Sunken Lounge")
	other := e.addFact(1, "card_programme", "nw-card-0:x:nw-card-0.dom", "link",
		`{"rule_series":"nw-card-0.dom","zones":null,"except":[],"programme":"Visa lounge programme"}`, "conflict", "the Visa lounge programme")
	e.addFlag(other, `programme_ambiguous: "Visa lounge programme"`)
	for _, n := range []int{1, 2, 3, 5, 9} {
		id := e.listing(1, "seed-pass", "BLR", "Bengaluru", "domestic", fmt.Sprintf("Numbered %d", n))
		e.exec(`UPDATE extracted_facts SET citation_quote = $2 WHERE id = $1`, id, fmt.Sprintf("%d. Bengaluru lounge", n))
	}
	// The network's page: read long ago, and refused at the last try.
	e.exec(`UPDATE seed_documents SET retrieved_at = '2026-11-01T00:00:00Z'`)
	e.exec(`INSERT INTO source_fetches (run_id, source_id, outcome, error, fetched_at)
	  SELECT (SELECT max(id) FROM pipeline_runs), id, 'error', 'HTTP 403', '2027-01-09T00:00:00Z' FROM sources WHERE url LIKE '%seed-list.pdf'`)
	page := e.get("/lounges?show=gaps")
	contains(t, page, "Names not recognised", "the place “Atlantis &lt;b&gt;” is not in the table of places", "the terms say “Visa lounge programme”", "Set its list",
		"Lists read only in part", "not read: lines 4, 6 to 8", "Documents that cannot be read any more", "last read 1 Nov 2026", "HTTP 403")
	r := e.must(fmt.Sprintf("/lounges/found/%d/reject", other), nil, "found_rejected")
	if !strings.HasSuffix(r.Loc, "#g-names") {
		t.Fatal(r.Loc)
	}
	e.refuse(fmt.Sprintf("/lounges/found/%d/confirm", bad), nil, 409, "not in the table of places")
	e.exec(`UPDATE source_fetches SET outcome = 'unchanged', error = NULL, document_sha256 = encode(sha256('doc one'::bytea), 'hex')`)
	if strings.Contains(e.get("/lounges?show=gaps").Body, "cannot be read any more") {
		t.Fatal("a document that was read is still a gap")
	}
}

// A conflict that only needs a yes is decided on /lounges; one between two documents stays where it is.
func TestLoungeConflictsAreDecidedInOnePlace(t *testing.T) {
	e := newEnv(t)
	rooms, _ := e.seedFound()
	var own int64
	e.queryOne(&own, `SELECT id FROM conflicts WHERE fact_id = $1`, rooms[2])
	contains(t, e.get(fmt.Sprintf("/conflicts/%d", own)), fmt.Sprintf(`href="/lounges/lists/%s?open=z4#f-%d"`, candidate, rooms[2]))
	e.refuse(fmt.Sprintf("/conflicts/%d/resolve", own), url.Values{"resolution": {"accept_new"}}, 409, "decide it on /lounges")
	between := e.addConflict(rooms[1], &rooms[0], "same_tier_disagrees")
	contains(t, e.get("/conflicts"), fmt.Sprintf(`href="/conflicts/%d"`, between))
	contains(t, e.get("/lounges/lists/"+candidate), "See the conflict")
	e.refuse(fmt.Sprintf("/lounges/found/%d/confirm", rooms[1]), nil, 409, "disagrees with another document")
}

// Every new action needs the login and the page's own origin on the public path.
func TestFoundActionsOnThePublicPath(t *testing.T) {
	e := newEnvWith(t, publicCfg())
	rooms, _ := e.seedFound()
	row := e.addDouble("T1")
	before := e.state()
	paths := []string{"/lounges/rooms/bom-alfa/undo"}
	for _, a := range []string{"confirm-list", "reject-list", "undo-list", "confirm-cards", "same-list", "rename", "undo-rename"} {
		paths = append(paths, "/lounges/lists/"+candidate+"/"+a)
	}
	for _, a := range []string{"confirm", "reject", "undo", "same-room"} {
		paths = append(paths, fmt.Sprintf("/lounges/found/%d/%s", rooms[0], a))
	}
	for _, a := range []string{"same-room", "rename", "undo-rename"} {
		paths = append(paths, fmt.Sprintf("/lounges/rows/%d/%s", row, a))
	}
	form := url.Values{"as": {"seed-pass"}, "room": {"bom-t2-alpha"}, "name": {"Other"}, "list": {"seed-pass"}}
	for _, p := range paths {
		if rec := e.public("POST", publicBase+p, form, nil); rec.Code != 401 {
			t.Errorf("POST %s without a login: %d", p, rec.Code)
		}
		if rec := e.public("POST", publicBase+p, form, signedIn(nil)); rec.Code != 403 {
			t.Errorf("POST %s with no origin: %d", p, rec.Code)
		}
		if r := e.do("POST", p, form, map[string]string{"Origin": "https://evil.example"}); r.Code != 403 {
			t.Errorf("POST %s from another site: %d", p, r.Code)
		}
	}
	if e.state() != before || e.identityOf() != "-" || e.ledgerKinds() != "" {
		t.Fatal("a refused request changed something")
	}
	page := e.public("GET", publicBase+"/lounges/lists/"+candidate, nil, signedIn(nil))
	if page.Code != 200 || !strings.Contains(page.Body.String(), `action="`+publicBase+`/lounges/lists/`+candidate+`/confirm-list"`) {
		t.Fatalf("the public page: %d", page.Code)
	}
}
