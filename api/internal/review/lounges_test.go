package review

import (
	"fmt"
	"net/url"
	"strings"
	"testing"
)

// seedLounges adds a seeded programme with three lounges (fact_id NULL rows),
// their seed aliases and the seed document they cite.
func (e *env) seedLounges() {
	e.exec(`INSERT INTO lounge_programmes (id, name, operator) VALUES ('seed-pass', 'Seed Pass', 'visa')`)
	e.exec(`INSERT INTO sources (url, tier, source_type, format, programme_id)
	  VALUES ('https://example.test/seed-list.pdf', 3, 'network_page', 'pdf', 'seed-pass')`)
	e.exec(`INSERT INTO seed_documents (source_id, document_sha256, retrieved_at)
	  SELECT id, repeat('a', 64), '2026-12-23 00:00:00+05:30' FROM sources WHERE url = 'https://example.test/seed-list.pdf'`)
	for _, l := range []struct{ id, code, city, name string }{
		{"bom-t2-alpha", "BOM", "Mumbai", "Alpha Lounge"}, {"blr-t1-beta", "BLR", "Bengaluru", "Beta Lounge"},
		{"maa-t1-gamma", "MAA", "Chennai", "Gamma Lounge"},
	} {
		e.exec(`INSERT INTO lounges (id, kind, location_code, location_name, city, terminal, zone, name, normalised_name)
		  VALUES ($1, 'airport', $2, $4, $4, 'T1', 'domestic', $3, lower($3))`, l.id, l.code, l.name, l.city)
		e.exec(`INSERT INTO lounge_aliases (lounge_id, programme_id, source_id, raw_name, location_code, raw_terminal, normalised_name, match_method)
		  SELECT $1, 'seed-pass', id, upper($3), $2, 'T1', lower($3), 'exact' FROM sources WHERE url = 'https://example.test/seed-list.pdf'`,
			l.id, l.code, l.name)
		e.exec(`INSERT INTO programme_lounges (programme_id, lounge_id) VALUES ('seed-pass', $1)`, l.id)
	}
}

func (e *env) plID(lounge string) int64 {
	var id int64
	e.queryOne(&id, `SELECT id FROM programme_lounges WHERE lounge_id = $1`, lounge)
	return id
}

func (e *env) decision(lounge string) string {
	var d *string
	e.queryOne(&d, `SELECT owner_decision FROM programme_lounges WHERE lounge_id = $1`, lounge)
	if d == nil {
		return ""
	}
	return *d
}

func (e *env) ledgerKinds() string {
	rows, err := e.db.Query(e.t.Context(), `SELECT change_kind || ' ' || entity_id FROM change_ledger WHERE reason = 'owner_review' ORDER BY id`)
	if err != nil {
		e.t.Fatal(err)
	}
	defer rows.Close()
	var out []string
	for rows.Next() {
		var s string
		if err := rows.Scan(&s); err != nil {
			e.t.Fatal(err)
		}
		out = append(out, s)
	}
	return strings.Join(out, "; ")
}

func TestLoungePageListsProgrammesWithCounts(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	r := e.get("/lounges")
	if r.Code != 200 {
		t.Fatalf("code %d\n%s", r.Code, r.Body)
	}
	contains(t, r, `href="/lounges/lists/seed-pass"><b>Seed Pass</b>`, "https://example.test/seed-list.pdf", "read 23 Dec 2026",
		"3 waiting", "<b>3</b>Waiting for you")
	if strings.Contains(r.Body, "ALPHA LOUNGE") {
		t.Fatal("the overview carries the lounges of every list")
	}
	list := e.get("/lounges/lists/seed-pass")
	contains(t, list, "Confirm all 3 waiting", "ALPHA LOUNGE", "Domestic <span", "No card uses this list yet")
	contains(t, e.get("/lounges?show=cards"), "No card has a published lounge benefit yet")
	if r := e.get("/lounges/lists/nope"); r.Code != 404 {
		t.Fatalf("unknown list: %d", r.Code)
	}
	if r := e.get("/lounges?show=nope"); r.Code != 400 {
		t.Fatalf("unknown view: %d", r.Code)
	}
	idx := e.get("/")
	contains(t, idx, `href="/lounges"><b>3</b>`)
}

func TestLoungeRowConfirmRejectUndoWriteTheLedger(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	id := e.plID("bom-t2-alpha")
	r := e.post(fmt.Sprintf("/lounges/rows/%d/confirm", id), url.Values{})
	if r.Code != 303 || r.Loc != fmt.Sprintf("/lounges/lists/seed-pass?msg=confirmed#r-%d", id) {
		t.Fatalf("confirm: %d %s %s", r.Code, r.Loc, r.Body)
	}
	if d := e.decision("bom-t2-alpha"); d != "confirmed" {
		t.Fatalf("decision %q", d)
	}
	var by string
	e.queryOne(&by, `SELECT owner_decided_by FROM programme_lounges WHERE id = $1`, id)
	if by != "owner-review" {
		t.Fatalf("decided_by %q", by)
	}
	// Confirming again changes nothing and writes no ledger row.
	if r := e.post(fmt.Sprintf("/lounges/rows/%d/confirm", id), url.Values{}); !strings.Contains(r.Loc, "msg=unchanged") {
		t.Fatalf("second confirm: %s", r.Loc)
	}
	e.post(fmt.Sprintf("/lounges/rows/%d/reject", id), url.Values{"note": {"closed for renovation"}})
	e.post(fmt.Sprintf("/lounges/rows/%d/undo", id), url.Values{})
	if d := e.decision("bom-t2-alpha"); d != "" {
		t.Fatalf("after undo: %q", d)
	}
	want := "owner_confirmed seed-pass:bom-t2-alpha; owner_rejected seed-pass:bom-t2-alpha; owner_cleared seed-pass:bom-t2-alpha"
	if got := e.ledgerKinds(); got != want {
		t.Fatalf("ledger %q", got)
	}
	var note, newVal string
	var snap *int64
	e.queryOne(&note, `SELECT note FROM change_ledger WHERE change_kind = 'owner_rejected'`)
	e.queryOne(&newVal, `SELECT new_value->>'owner_decision' FROM change_ledger WHERE change_kind = 'owner_rejected'`)
	e.queryOne(&snap, `SELECT snapshot_version FROM change_ledger WHERE change_kind = 'owner_rejected'`)
	if note != "closed for renovation" || newVal != "rejected" || snap != nil {
		t.Fatalf("ledger row: note %q new %q snapshot %v", note, newVal, snap)
	}
	if page := e.get("/ledger?night=2027-01-10"); !strings.Contains(page.Body, "owner review") {
		t.Fatalf("ledger page does not show owner review rows\n%s", page.Body)
	}
}

func TestLoungeBulkConfirmAndUndo(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	e.post(fmt.Sprintf("/lounges/rows/%d/reject", e.plID("maa-t1-gamma")), url.Values{})
	r := e.post("/lounges/lists/seed-pass/confirm", url.Values{})
	if r.Code != 303 || !strings.Contains(r.Loc, "msg=bulk_confirm") {
		t.Fatalf("bulk confirm: %d %s %s", r.Code, r.Loc, r.Body)
	}
	if e.decision("bom-t2-alpha") != "confirmed" || e.decision("blr-t1-beta") != "confirmed" || e.decision("maa-t1-gamma") != "rejected" {
		t.Fatal("bulk confirm must touch only unreviewed rows")
	}
	var n int
	e.queryOne(&n, `SELECT count(*) FROM change_ledger WHERE change_kind = 'owner_confirmed'`)
	if n != 2 {
		t.Fatalf("one ledger row per confirmed row, got %d", n)
	}
	// Undoing everything asks first, whatever the number, and shows what goes.
	ask := e.post("/lounges/lists/seed-pass/undo", url.Values{})
	if ask.Code != 200 {
		t.Fatalf("undo all: %d", ask.Code)
	}
	contains(t, ask, "Undo 3 decisions on Seed Pass?", "Mumbai BOM T1: Alpha Lounge (confirmed now)", "Chennai MAA T1: Gamma Lounge (rejected now)")
	e.post("/lounges/lists/seed-pass/undo", url.Values{"sure": {"3-0123456789abcdef"}}) // a yes to other rows is no yes
	e.queryOne(&n, `SELECT count(*) FROM programme_lounges WHERE owner_decision IS NOT NULL`)
	if n != 3 {
		t.Fatalf("undo without a yes left %d decisions of 3", n)
	}
	e.post("/lounges/lists/seed-pass/undo", url.Values{"sure": {sure(t, ask)}})
	e.queryOne(&n, `SELECT count(*) FROM programme_lounges WHERE owner_decision IS NOT NULL`)
	if n != 0 {
		t.Fatalf("undo left %d decisions", n)
	}
	e.queryOne(&n, `SELECT count(*) FROM change_ledger WHERE change_kind = 'owner_cleared'`)
	if n != 3 {
		t.Fatalf("owner_cleared rows %d", n)
	}
	if r := e.post("/lounges/lists/nope/confirm", url.Values{}); r.Code != 404 {
		t.Fatalf("unknown programme: %d", r.Code)
	}
	if r := e.post("/lounges/lists/seed-pass/explode", url.Values{}); r.Code != 404 {
		t.Fatalf("unknown action: %d", r.Code)
	}
}

func TestLoungeFactBackedRowRefused(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	fid := e.addFact(1, "lounge_listing", "seed-pass:BOM:alpha lounge", "listing", `{"name":"Alpha Lounge"}`, "published", "Alpha Lounge")
	e.exec(`UPDATE programme_lounges SET fact_id = $1 WHERE lounge_id = 'bom-t2-alpha'`, fid)
	r := e.post(fmt.Sprintf("/lounges/rows/%d/confirm", e.plID("bom-t2-alpha")), url.Values{})
	if r.Code != 409 {
		t.Fatalf("fact-backed row: %d", r.Code)
	}
	if r := e.post("/lounges/lists/seed-pass/confirm", url.Values{}); r.Code != 303 {
		t.Fatalf("bulk: %d", r.Code)
	}
	if e.decision("bom-t2-alpha") != "" {
		t.Fatal("bulk confirm touched a fact-backed row")
	}
}

func TestLoungePostsNeedSameOrigin(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	for _, path := range []string{"/lounges/lists/seed-pass/confirm", fmt.Sprintf("/lounges/rows/%d/confirm", e.plID("bom-t2-alpha")), "/lounges/link"} {
		r := e.do("POST", path, url.Values{}, map[string]string{"Origin": "https://evil.example"})
		if r.Code != 403 {
			t.Errorf("%s cross-origin: %d", path, r.Code)
		}
	}
	if e.decision("bom-t2-alpha") != "" {
		t.Fatal("cross-origin POST changed a row")
	}
}

func (e *env) addLoungeRule() {
	e.addFact(1, "benefit_rule", "example-gold.dom-lounge", "rule",
		`{"product_id":"example-gold","benefit_type":"domestic_airport_lounge","title":"Lounge","quota":2}`, "published", "2 lounge visits")
}

func TestCardProgrammeSetConfirmRejectUndo(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	if r := e.post("/lounges/link", url.Values{"rule": {"example-gold|example-gold.dom-lounge"}, "programme": {"seed-pass"}}); r.Code != 400 {
		t.Fatalf("no published lounge rule yet: %d", r.Code)
	}
	e.addLoungeRule()
	page := e.get("/lounges/link?" + url.Values{"rule": {"example-gold|example-gold.dom-lounge"}}.Encode())
	contains(t, page, `value="example-gold|example-gold.dom-lounge"`, `<option value="seed-pass">Visa: Seed Pass (3 lounges)`)
	r := e.post("/lounges/link", url.Values{"rule": {"example-gold|example-gold.dom-lounge"}, "programme": {"seed-pass"}})
	if r.Code != 303 || !strings.Contains(r.Loc, "msg=card_set") {
		t.Fatalf("set: %d %s %s", r.Code, r.Loc, r.Body)
	}
	var id int64
	var series, decision string
	if err := e.db.QueryRow(e.t.Context(), `SELECT id, rule_series, owner_decision FROM card_programmes`).Scan(&id, &series, &decision); err != nil {
		t.Fatal(err)
	}
	if series != "example-gold.dom-lounge" || decision != "confirmed" {
		t.Fatalf("row %s %s", series, decision)
	}
	e.post(fmt.Sprintf("/lounges/links/%d/reject", id), url.Values{})
	e.post(fmt.Sprintf("/lounges/links/%d/undo", id), url.Values{})
	want := "owner_confirmed example-gold:seed-pass; owner_rejected example-gold:seed-pass; owner_cleared example-gold:seed-pass"
	if got := e.ledgerKinds(); got != want {
		t.Fatalf("ledger %q", got)
	}
	// Setting it again re-confirms the same row.
	e.post("/lounges/link", url.Values{"rule": {"example-gold|example-gold.dom-lounge"}, "programme": {"seed-pass"}})
	var n int
	e.queryOne(&n, `SELECT count(*) FROM card_programmes WHERE owner_decision = 'confirmed'`)
	if n != 1 {
		t.Fatalf("confirmed rows %d", n)
	}
	if r := e.post("/lounges/link", url.Values{"rule": {"example-gold|other.series"}, "programme": {"seed-pass"}}); r.Code != 400 {
		t.Fatalf("unknown series: %d", r.Code)
	}
}

func TestOwnerConflictAcceptAppliesFactAndKeepLeavesRow(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	alpha, beta := e.plID("bom-t2-alpha"), e.plID("blr-t1-beta")
	e.post(fmt.Sprintf("/lounges/rows/%d/confirm", alpha), url.Values{})
	e.post(fmt.Sprintf("/lounges/rows/%d/confirm", beta), url.Values{})
	fa := e.addFact(1, "lounge_listing", "seed-pass:BOM:alpha lounge", "listing", `{"name":"Alpha Lounge"}`, "published", "Alpha Lounge")
	e.exec(`UPDATE extracted_facts SET effective_to = '2027-03-01' WHERE id = $1`, fa)
	fb := e.addFact(1, "lounge_listing", "seed-pass:BLR:beta lounge", "listing", `{"name":"Beta Lounge"}`, "published", "Beta Lounge")
	e.exec(`UPDATE extracted_facts SET effective_to = '2027-03-01' WHERE id = $1`, fb)
	var ca, cb int64
	e.queryOne(&ca, `INSERT INTO conflicts (run_id, fact_id, kind, detail) VALUES ((SELECT id FROM pipeline_runs LIMIT 1), $1,
	  'owner_review_disagrees', 'programme_lounges:' || $2::bigint || '; owner confirmed [open, open); fact says [open, 2027-03-01)') RETURNING id`, fa, alpha)
	e.queryOne(&cb, `INSERT INTO conflicts (run_id, fact_id, kind, detail) VALUES ((SELECT id FROM pipeline_runs LIMIT 1), $1,
	  'owner_review_disagrees', 'programme_lounges:' || $2::bigint || '; owner confirmed') RETURNING id`, fb, beta)

	contains(t, e.get(fmt.Sprintf("/conflicts/%d", ca)), "Apply the fact", "Keep the owner decision")
	r := e.post(fmt.Sprintf("/conflicts/%d/resolve", ca), url.Values{"resolution": {"accept_new"}})
	if r.Code != 303 || !strings.Contains(r.Loc, "owner_replaced") {
		t.Fatalf("accept: %d %s %s", r.Code, r.Loc, r.Body)
	}
	var factID *int64
	var to *string
	e.queryOne(&factID, `SELECT fact_id FROM programme_lounges WHERE id = $1`, alpha)
	e.queryOne(&to, `SELECT effective_to::text FROM programme_lounges WHERE id = $1`, alpha)
	if factID == nil || *factID != fa || to == nil || *to != "2027-03-01" || e.decision("bom-t2-alpha") != "" {
		t.Fatalf("accept_new did not apply the fact: fact %v to %v decision %q", factID, to, e.decision("bom-t2-alpha"))
	}
	var note string
	e.queryOne(&note, `SELECT note FROM change_ledger WHERE change_kind = 'owner_cleared'`)
	if !strings.Contains(note, fmt.Sprintf("fact %d", fa)) {
		t.Fatalf("ledger note %q", note)
	}

	r = e.post(fmt.Sprintf("/conflicts/%d/resolve", cb), url.Values{"resolution": {"keep_existing"}})
	if r.Code != 303 || !strings.Contains(r.Loc, "owner_kept") {
		t.Fatalf("keep: %d %s", r.Code, r.Loc)
	}
	var reviewDecision *string
	e.queryOne(&factID, `SELECT fact_id FROM programme_lounges WHERE id = $1`, beta)
	e.queryOne(&reviewDecision, `SELECT review_decision FROM extracted_facts WHERE id = $1`, fb)
	if factID != nil || e.decision("blr-t1-beta") != "confirmed" || reviewDecision != nil {
		t.Fatal("keep_existing must leave the row and the fact alone")
	}
	var status string
	e.queryOne(&status, `SELECT status FROM conflicts WHERE id = $1`, cb)
	if status != "resolved" {
		t.Fatalf("conflict %s", status)
	}
}

// A card's domestic and international visits may be spent on one list: two links, each its own row.
func TestCardProgrammeLinksPerRuleWithZones(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	e.addLoungeRule()
	e.addFact(1, "benefit_rule", "example-gold.intl-lounge", "rule",
		`{"product_id":"example-gold","benefit_type":"international_airport_lounge","title":"Lounge abroad","quota":4}`, "published", "4 lounge visits")
	set := func(series, zones string) resp {
		return e.post("/lounges/link", url.Values{
			"rule": {"example-gold|example-gold." + series}, "programme": {"seed-pass"}, "zones": {zones}})
	}
	rows := func() string {
		var out string
		e.queryOne(&out, `SELECT coalesce(string_agg(rule_series || ' ' || coalesce(zones::text, '-'), '; ' ORDER BY id), '') FROM card_programmes`)
		return out
	}
	// Without zones the snapshot would leave the link out, so it is refused here.
	for _, zones := range []string{"", "moon", "international,abroad"} {
		if r := set("intl-lounge", zones); r.Code != 400 {
			t.Fatalf("zones %q: %d", zones, r.Code)
		}
	}
	set("dom-lounge", "")
	set("intl-lounge", "abroad,international")
	if got := rows(); got != "example-gold.dom-lounge -; example-gold.intl-lounge {abroad,international}" {
		t.Fatalf("rows %q", got)
	}
	if r := set("intl-lounge", "abroad,international"); !strings.Contains(r.Loc, "msg=unchanged") {
		t.Fatalf("same again: %s", r.Loc)
	}
	set("intl-lounge", "abroad")
	if got := rows(); got != "example-gold.dom-lounge -; example-gold.intl-lounge {abroad}" {
		t.Fatalf("rows after a change %q", got)
	}
	contains(t, e.get("/lounges?show=cards"), "only outside India", "every lounge on the list")

	// Taking a fact over the owner's link takes all of it.
	var id, conflict int64
	e.queryOne(&id, `SELECT id FROM card_programmes WHERE rule_series = 'example-gold.intl-lounge'`)
	fact := e.addFact(1, "card_programme", "example-gold:seed-pass:example-gold.intl-lounge", "link",
		`{"rule_series":"example-gold.intl-lounge","zones":["international"],"except":["bom-t2-alpha"]}`, "published", "at the lounges listed")
	e.queryOne(&conflict, `INSERT INTO conflicts (run_id, fact_id, kind, detail) VALUES ((SELECT id FROM pipeline_runs LIMIT 1), $1,
	  'owner_review_disagrees', 'card_programmes:' || $2::bigint || '; owner confirmed') RETURNING id`, fact, id)
	if r := e.post(fmt.Sprintf("/conflicts/%d/resolve", conflict), url.Values{"resolution": {"accept_new"}}); r.Code != 303 {
		t.Fatalf("accept: %d %s", r.Code, r.Body)
	}
	var got string
	e.queryOne(&got, `SELECT zones::text || except_lounges::text || (owner_decision IS NULL)::text FROM card_programmes WHERE id = $1`, id)
	if got != "{international}{bom-t2-alpha}true" {
		t.Fatalf("applied %q", got)
	}
}

// addLoungeCards adds a second bank with n credit cards, each with 2 domestic visits a quarter.
func (e *env) addLoungeCards(n int) []string {
	e.exec(`INSERT INTO issuers (id, name, short_name) VALUES ('northwind', 'Northwind Bank', 'Northwind')`)
	var out []string
	for i := range n {
		id := fmt.Sprintf("nw-card-%d", i)
		e.exec(`INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network) VALUES ($1, 'northwind', 'Northwind ' || $1, $1, 'credit', 'visa')`, id)
		e.addFact(1, "benefit_rule", id+".dom", "rule", `{"product_id":"`+id+`","benefit_type":"domestic_airport_lounge","quota":2,"period":"calendar_quarter",
		  "spend_gate":{"threshold_paise":12500000,"measured_over":"previous_period"}}`, "published", "2 visits")
		out = append(out, id+"|"+id+".dom")
	}
	return out
}

// What a card opens is counted from confirmed lounges, less its exceptions; the rest is said to wait.
func TestLinkCountsLoungesAndExceptions(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	rule := e.addLoungeCards(1)[0]
	contains(t, e.get("/lounges?show=cards"), "2 domestic visits a quarter, after ₹1,25,000 in the previous quarter", "1 without a list", "Choose a list")
	contains(t, e.get("/lounges?show=gaps"), "Cards with visits and no list", "Lists no card uses", "Lists with no lounges", "Fake Lounge Pass")

	form := url.Values{"rule": {rule}, "programme": {"seed-pass"}, "except": {"maa-t1-gamma"}}
	if r := e.post("/lounges/link", form); r.Code != 303 || r.Loc != "/lounges?msg=card_set&open=northwind&show=cards#b-northwind" {
		t.Fatalf("set: %d %s %s", r.Code, r.Loc, r.Body)
	}
	if got := e.str(`SELECT except_lounges::text FROM card_programmes`); got != "{maa-t1-gamma}" {
		t.Fatalf("exceptions %q", got)
	}
	if got := e.str(`SELECT new_value->>'except' FROM change_ledger`); got != `["maa-t1-gamma"]` {
		t.Fatalf("ledger exceptions %q", got)
	}
	contains(t, e.get("/lounges?show=cards"), "<b>0</b> lounges", "2 more when confirmed", "except Chennai MAA T1: Gamma Lounge")
	contains(t, e.get("/lounges?show=gaps"), "Links that open no lounge yet")
	e.post(fmt.Sprintf("/lounges/rows/%d/confirm", e.plID("bom-t2-alpha")), nil)
	e.post(fmt.Sprintf("/lounges/rows/%d/confirm", e.plID("maa-t1-gamma")), nil)
	contains(t, e.get("/lounges?show=cards"), "<b>1</b> lounge", "1 more when confirmed")
	contains(t, e.get("/lounges/lists/seed-pass"), "Northwind nw-card-0", "2 domestic visits a quarter")
	if body := e.get("/lounges?show=gaps").Body; strings.Contains(body, "Links that open no lounge yet") || strings.Contains(body, "Cards with visits and no list") {
		t.Fatal("a gap that is closed is still shown")
	}
	// The form comes with what is set; the same again changes nothing, and without the exception it does.
	page := e.get("/lounges/link?" + url.Values{"rule": {rule}, "list": {"seed-pass"}}.Encode())
	contains(t, page, `value="maa-t1-gamma" checked`)
	if r := e.post("/lounges/link", form); !strings.Contains(r.Loc, "msg=unchanged") {
		t.Fatalf("same again: %s", r.Loc)
	}
	form.Del("except")
	e.post("/lounges/link", form)
	if got := e.str(`SELECT except_lounges::text FROM card_programmes`); got != "{}" {
		t.Fatalf("exceptions after a change %q", got)
	}
	form.Set("except", "del-t3-nowhere")
	if r := e.post("/lounges/link", form); r.Code != 400 {
		t.Fatalf("an exception that is not on the list: %d", r.Code)
	}
	form.Del("except")
	e.exec(`UPDATE lounge_programmes SET lifecycle = 'candidate' WHERE id = 'seed-pass'`)
	if r := e.post("/lounges/link", form); r.Code != 400 {
		t.Fatalf("a list that is not confirmed: %d", r.Code)
	}
}

// Several cards of a bank get one list together: above five it asks first, and it is all or nothing.
func TestLinkSeveralCardsAsksFirst(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	e.addLoungeRule()
	rules := e.addLoungeCards(6)
	n := func() string {
		return e.str(`SELECT count(*)::text FROM card_programmes WHERE owner_decision = 'confirmed'`)
	}
	form := url.Values{"rule": rules, "programme": {"seed-pass"}}
	ask := e.post("/lounges/link", form)
	if ask.Code != 200 || n() != "0" || e.ledgerKinds() != "" {
		t.Fatalf("not asked first: %d, %s links", ask.Code, n())
	}
	contains(t, ask, "Link 6 cards to Seed Pass?", "Northwind nw-card-5")
	form.Set("sure", sure(t, ask))
	form.Set("zones", "domestic") // a yes to something else is no yes
	if r := e.post("/lounges/link", form); r.Code != 200 || n() != "0" {
		t.Fatalf("a yes for other zones: %d, %s links", r.Code, n())
	}
	form.Del("zones")
	if r := e.post("/lounges/link", form); r.Code != 303 || !strings.Contains(r.Loc, "msg=cards_set") || n() != "6" {
		t.Fatalf("agreed: %d %s, %s links", r.Code, r.Loc, n())
	}
	if got := strings.Count(e.ledgerKinds(), "owner_confirmed"); got != 6 {
		t.Fatalf("ledger rows %d", got)
	}
	mixed := url.Values{"rule": {rules[0], "example-gold|example-gold.dom-lounge"}, "programme": {"seed-pass"}, "zones": {"domestic"}}
	if r := e.post("/lounges/link", mixed); r.Code != 400 || e.str(`SELECT count(*)::text FROM card_programmes WHERE zones IS NOT NULL`) != "0" {
		t.Fatalf("cards of two banks: %d", r.Code)
	}
}

func TestLoungeGapsForLinksAndRows(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	e.exec(`INSERT INTO card_programmes (card_product_id, programme_id, rule_series) VALUES ('example-gold', 'seed-pass', 'example-gold.gone')`)
	e.exec(`UPDATE programme_lounges SET missing_since = '2027-01-05' WHERE lounge_id = 'bom-t2-alpha'`)
	e.exec(`DELETE FROM lounge_aliases WHERE lounge_id = 'blr-t1-beta'`)
	contains(t, e.get("/lounges?show=gaps"), "Links that do not reach phones", "its lounge rule is not published",
		"Lounges their list no longer names", "missing since 2027-01-05", "Lounges with nothing to cite")
	contains(t, e.get("/lounges?show=cards"), "Links whose benefit is not published")
}

// A page of a list stays small and fast with hundreds of lounges, and the overview does not grow with them.
func TestLoungePagesWithHundredsOfRows(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	small := len(e.get("/lounges").Body)
	e.exec(`INSERT INTO lounges (id, kind, location_code, location_name, city, terminal, zone, name, normalised_name)
	  SELECT 'del-t3-n' || i, 'airport', 'DEL', 'DEL', 'Delhi', 'T3', CASE WHEN i % 2 = 0 THEN 'domestic' ELSE 'international' END, 'Lounge ' || i, 'lounge ' || i
	  FROM generate_series(1, 600) i`)
	e.exec(`INSERT INTO programme_lounges (programme_id, lounge_id) SELECT 'seed-pass', 'del-t3-n' || i FROM generate_series(1, 600) i`)
	r := e.get("/lounges")
	contains(t, r, "603 waiting")
	if len(r.Body) > small+500 {
		t.Fatalf("the overview grew from %d to %d bytes", small, len(r.Body))
	}
	contains(t, e.get("/lounges/lists/seed-pass"), "International (300)", "Domestic (303)")
}

func TestRuleWords(t *testing.T) {
	for value, want := range map[string]string{
		`{"quota":1,"period":"calendar_month"}`:                                                                           "1 domestic visit a month",
		`{"quota":8,"period":"calendar_year","quota_limit":{"quota":2,"period":"calendar_quarter"}}`:                      "8 domestic visits a year, at most 2 a quarter",
		`{"unlimited":true,"spend_gate":{"threshold_paise":10000000,"measured_over":"previous_months","months":3}}`:       "Unlimited domestic visits, after ₹1,00,000 in the previous 3 months",
		`{"quota":2,"period":"calendar_quarter","spend_gate":{"threshold_paise":50000,"measured_over":"current_period"}}`: "2 domestic visits a quarter, after ₹500 in the same quarter",
		`{}`: "Domestic visits",
	} {
		if got := ruleWords("domestic_airport_lounge", []byte(value)); got != want {
			t.Errorf("%s: %q, want %q", value, got, want)
		}
	}
}

// On the public path every lounge page and action needs the login, and an action also the page's own origin.
func TestLoungesOnThePublicPathNeedLoginAndOrigin(t *testing.T) {
	e := newEnvWith(t, publicCfg())
	e.seedBase()
	e.seedLounges()
	row := fmt.Sprintf("/lounges/rows/%d/confirm", e.plID("bom-t2-alpha"))
	for _, p := range []string{"/lounges", "/lounges/lists/seed-pass", "/lounges/link?rule=x"} {
		if rec := e.public("GET", publicBase+p, nil, nil); rec.Code != 401 {
			t.Errorf("GET %s without a login: %d", p, rec.Code)
		}
	}
	for _, p := range []string{row, "/lounges/lists/seed-pass/confirm", "/lounges/link", "/lounges/links/1/confirm"} {
		if rec := e.public("POST", publicBase+p, url.Values{}, nil); rec.Code != 401 {
			t.Errorf("POST %s without a login: %d", p, rec.Code)
		}
		if rec := e.public("POST", publicBase+p, url.Values{}, signedIn(nil)); rec.Code != 403 {
			t.Errorf("POST %s with no origin: %d", p, rec.Code)
		}
	}
	if e.decision("bom-t2-alpha") != "" {
		t.Fatal("a refused request changed a row")
	}
}

// A closed lounge is on no list any more: it is not counted as waiting anywhere, and "confirm all" leaves it.
func TestClosedLoungesWaitNowhere(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	e.exec(`UPDATE lounges SET status = 'closed' WHERE id = 'maa-t1-gamma'`)
	contains(t, e.get("/lounges"), "2 waiting", "<b>2</b>Waiting for you")
	contains(t, e.get("/"), `href="/lounges"><b>2</b>`)
	contains(t, e.get("/lounges/lists/seed-pass"), "Confirm all 2 waiting")
	if r := e.post("/lounges/lists/seed-pass/confirm", nil); r.Code != 303 {
		t.Fatalf("confirm all: %d", r.Code)
	}
	if d := e.decision("maa-t1-gamma"); d != "" {
		t.Fatalf("the closed lounge was decided: %q", d)
	}
}

// Confirming more than five asks first, with the list and each place by name.
func TestConfirmAllAsksAboveFive(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	e.exec(`INSERT INTO lounges (id, kind, location_code, location_name, city, terminal, zone, name, normalised_name)
	  SELECT 'del-t3-n' || i, 'airport', 'DEL', 'DEL', 'Delhi', 'T3', 'domestic', 'Lounge ' || i, 'lounge ' || i FROM generate_series(1, 3) i`)
	e.exec(`INSERT INTO programme_lounges (programme_id, lounge_id) SELECT 'seed-pass', 'del-t3-n' || i FROM generate_series(1, 3) i`)
	ask := e.post("/lounges/lists/seed-pass/confirm", nil)
	if ask.Code != 200 || e.str(`SELECT count(*)::text FROM programme_lounges WHERE owner_decision IS NOT NULL`) != "0" {
		t.Fatalf("not asked first: %d", ask.Code)
	}
	contains(t, ask, "Confirm 6 lounges on Seed Pass?", "Delhi DEL T3: Lounge 2")
	e.post("/lounges/lists/seed-pass/confirm", url.Values{"sure": {sure(t, ask)}})
	if n := e.str(`SELECT count(*)::text FROM programme_lounges WHERE owner_decision = 'confirmed'`); n != "6" {
		t.Fatalf("agreed: %s confirmed", n)
	}
}

// A network's list read from a bank's site is that bank's copy, not the network's own document.
func TestListSourceSaysWhoseCopyItIs(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	contains(t, e.get("/lounges/lists/seed-pass"), "The network&#39;s own list")
	e.exec(`INSERT INTO issuers (id, name, short_name, domains) VALUES ('northwind', 'Northwind Bank', 'Northwind', '{northwind.example}')`)
	e.exec(`UPDATE sources SET url = 'https://www.northwind.example/list.pdf' WHERE programme_id = 'seed-pass'`)
	contains(t, e.get("/lounges/lists/seed-pass"), "Northwind Bank&#39;s copy of the list")
	contains(t, e.get("/lounges"), "Northwind Bank&#39;s copy of the list")
}

// A list with no lounges opens, and its text is escaped everywhere it shows.
func TestEmptyListAndEscaping(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	rule := e.addLoungeCards(1)[0]
	e.exec(`INSERT INTO lounge_programmes (id, name, operator, label) VALUES ('empty-pass', '<b>Empty</b>', 'visa', '<i>tag</i>')`)
	contains(t, e.get("/lounges/lists/empty-pass"), "No lounges are known for this list", "&lt;b&gt;Empty&lt;/b&gt;")
	if r := e.post("/lounges/link", url.Values{"rule": {rule}, "programme": {"empty-pass"}}); r.Code != 303 {
		t.Fatalf("link: %d %s", r.Code, r.Body)
	}
	for _, p := range []string{"/lounges", "/lounges?show=cards", "/lounges?show=gaps", "/lounges/lists/empty-pass",
		"/lounges/link?" + url.Values{"rule": {rule}}.Encode(), "/lounges/link?" + url.Values{"rule": {rule}, "list": {"empty-pass"}}.Encode()} {
		r := e.get(p)
		if r.Code != 200 || strings.Contains(r.Body, "<b>Empty</b>") || strings.Contains(r.Body, "<i>tag</i>") {
			t.Errorf("%s: %d, or a name is not escaped", p, r.Code)
		}
	}
	contains(t, e.get("/lounges?show=cards"), "the list has no lounges")
}

// Links that wait for a decision are counted beside the lounges, and a bank leads to its cards' lists.
func TestOverviewCountsLinksAndBanksLeadToLists(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	if body := e.get("/").Body; strings.Contains(body, "to a list waiting") {
		t.Fatal("a link waits where there is none")
	}
	rule := e.addLoungeCards(1)[0]
	e.post("/lounges/link", url.Values{"rule": {rule}, "programme": {"seed-pass"}})
	e.post("/lounges/links/"+e.str(`SELECT id::text FROM card_programmes`)+"/undo", nil)
	e.exec(`INSERT INTO lounge_programmes (id, name, operator, lifecycle) VALUES ('new-pass', 'New Pass', 'visa', 'candidate')`)
	contains(t, e.get("/"), "1 card link and 1 new list wait too")
	contains(t, e.get("/lounges/lists/new-pass"), "new list", "it cannot be confirmed here yet")
	contains(t, e.get("/banks"), `href="/lounges?show=cards&amp;open=northwind#b-northwind"`)
	if n := strings.Count(e.get("/banks").Body, "/lounges?show=cards"); n != 1 {
		t.Fatalf("%d banks lead to card lists, want the one with a lounge benefit", n)
	}
}

// Every action of the page refuses a form from another site, whatever its kind.
func TestEveryLoungeActionNeedsSameOrigin(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	e.post("/lounges/link", url.Values{"rule": {e.addLoungeCards(1)[0]}, "programme": {"seed-pass"}})
	link, row := e.str(`SELECT id::text FROM card_programmes`), e.plID("bom-t2-alpha")
	for _, a := range []string{"confirm", "reject", "undo"} {
		for _, p := range []string{"/lounges/links/" + link + "/" + a, fmt.Sprintf("/lounges/rows/%d/%s", row, a), "/lounges/lists/seed-pass/" + a} {
			if r := e.do("POST", p, url.Values{}, map[string]string{"Origin": "https://evil.example"}); r.Code != 403 {
				t.Errorf("%s: %d", p, r.Code)
			}
		}
	}
	if got := e.ledgerKinds(); got != "owner_confirmed nw-card-0:seed-pass" {
		t.Fatalf("ledger %q", got)
	}
}
