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
	for _, l := range []struct{ id, code, name string }{
		{"bom-t2-alpha", "BOM", "Alpha Lounge"}, {"blr-t1-beta", "BLR", "Beta Lounge"}, {"maa-t1-gamma", "MAA", "Gamma Lounge"},
	} {
		e.exec(`INSERT INTO lounges (id, kind, location_code, location_name, city, terminal, zone, name, normalised_name)
		  VALUES ($1, 'airport', $2, $2, $2, 'T1', 'domestic', $3, lower($3))`, l.id, l.code, l.name)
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

func TestSeededPageListsProgrammesWithCounts(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	r := e.get("/seeded")
	if r.Code != 200 {
		t.Fatalf("code %d\n%s", r.Code, r.Body)
	}
	contains(t, r, "Lounges to confirm", "Seed Pass", "Confirm all 3", "ALPHA LOUNGE", "https://example.test/seed-list.pdf",
		"<b>3</b> lounges wait", "No published lounge rule yet")
	idx := e.get("/")
	contains(t, idx, `href="/seeded"><b>3</b>`)
}

func TestSeededRowConfirmRejectUndoWriteTheLedger(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	id := e.plID("bom-t2-alpha")
	r := e.post(fmt.Sprintf("/seeded/lounges/%d/confirm", id), url.Values{})
	if r.Code != 303 || !strings.Contains(r.Loc, "msg=confirmed") || !strings.Contains(r.Loc, "open=seed-pass") {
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
	if r := e.post(fmt.Sprintf("/seeded/lounges/%d/confirm", id), url.Values{}); !strings.Contains(r.Loc, "msg=unchanged") {
		t.Fatalf("second confirm: %s", r.Loc)
	}
	e.post(fmt.Sprintf("/seeded/lounges/%d/reject", id), url.Values{"note": {"closed for renovation"}})
	e.post(fmt.Sprintf("/seeded/lounges/%d/undo", id), url.Values{})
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

func TestSeededBulkConfirmAndUndo(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	e.post(fmt.Sprintf("/seeded/lounges/%d/reject", e.plID("maa-t1-gamma")), url.Values{})
	r := e.post("/seeded/programmes/seed-pass/confirm", url.Values{})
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
	ask := e.post("/seeded/programmes/seed-pass/undo", url.Values{})
	if ask.Code != 200 {
		t.Fatalf("undo all: %d", ask.Code)
	}
	contains(t, ask, "Undo 3 decisions?", "Alpha Lounge, BOM: confirmed now", "Gamma Lounge, MAA: rejected now")
	e.post("/seeded/programmes/seed-pass/undo", url.Values{"sure": {"3-0123456789abcdef"}}) // a yes to other rows is no yes
	e.queryOne(&n, `SELECT count(*) FROM programme_lounges WHERE owner_decision IS NOT NULL`)
	if n != 3 {
		t.Fatalf("undo without a yes left %d decisions of 3", n)
	}
	e.post("/seeded/programmes/seed-pass/undo", url.Values{"sure": {sure(t, ask)}})
	e.queryOne(&n, `SELECT count(*) FROM programme_lounges WHERE owner_decision IS NOT NULL`)
	if n != 0 {
		t.Fatalf("undo left %d decisions", n)
	}
	e.queryOne(&n, `SELECT count(*) FROM change_ledger WHERE change_kind = 'owner_cleared'`)
	if n != 3 {
		t.Fatalf("owner_cleared rows %d", n)
	}
	if r := e.post("/seeded/programmes/nope/confirm", url.Values{}); r.Code != 404 {
		t.Fatalf("unknown programme: %d", r.Code)
	}
	if r := e.post("/seeded/programmes/seed-pass/explode", url.Values{}); r.Code != 404 {
		t.Fatalf("unknown action: %d", r.Code)
	}
}

func TestSeededFactBackedRowRefused(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	fid := e.addFact(1, "lounge_listing", "seed-pass:BOM:alpha lounge", "listing", `{"name":"Alpha Lounge"}`, "published", "Alpha Lounge")
	e.exec(`UPDATE programme_lounges SET fact_id = $1 WHERE lounge_id = 'bom-t2-alpha'`, fid)
	r := e.post(fmt.Sprintf("/seeded/lounges/%d/confirm", e.plID("bom-t2-alpha")), url.Values{})
	if r.Code != 409 {
		t.Fatalf("fact-backed row: %d", r.Code)
	}
	if r := e.post("/seeded/programmes/seed-pass/confirm", url.Values{}); r.Code != 303 {
		t.Fatalf("bulk: %d", r.Code)
	}
	if e.decision("bom-t2-alpha") != "" {
		t.Fatal("bulk confirm touched a fact-backed row")
	}
}

func TestSeededPostsNeedSameOrigin(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	for _, path := range []string{"/seeded/programmes/seed-pass/confirm", fmt.Sprintf("/seeded/lounges/%d/confirm", e.plID("bom-t2-alpha")), "/seeded/card-programmes"} {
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
	if r := e.post("/seeded/card-programmes", url.Values{"rule": {"example-gold|example-gold.dom-lounge"}, "programme": {"seed-pass"}}); r.Code != 400 {
		t.Fatalf("no published lounge rule yet: %d", r.Code)
	}
	e.addLoungeRule()
	page := e.get("/seeded")
	contains(t, page, `value="example-gold|example-gold.dom-lounge"`)
	r := e.post("/seeded/card-programmes", url.Values{"rule": {"example-gold|example-gold.dom-lounge"}, "programme": {"seed-pass"}})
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
	e.post(fmt.Sprintf("/seeded/card-programmes/%d/reject", id), url.Values{})
	e.post(fmt.Sprintf("/seeded/card-programmes/%d/undo", id), url.Values{})
	want := "owner_confirmed example-gold:seed-pass; owner_rejected example-gold:seed-pass; owner_cleared example-gold:seed-pass"
	if got := e.ledgerKinds(); got != want {
		t.Fatalf("ledger %q", got)
	}
	// Setting it again re-confirms the same row.
	e.post("/seeded/card-programmes", url.Values{"rule": {"example-gold|example-gold.dom-lounge"}, "programme": {"seed-pass"}})
	var n int
	e.queryOne(&n, `SELECT count(*) FROM card_programmes WHERE owner_decision = 'confirmed'`)
	if n != 1 {
		t.Fatalf("confirmed rows %d", n)
	}
	if r := e.post("/seeded/card-programmes", url.Values{"rule": {"example-gold|other.series"}, "programme": {"seed-pass"}}); r.Code != 400 {
		t.Fatalf("unknown series: %d", r.Code)
	}
}

func TestOwnerConflictAcceptAppliesFactAndKeepLeavesRow(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedLounges()
	alpha, beta := e.plID("bom-t2-alpha"), e.plID("blr-t1-beta")
	e.post(fmt.Sprintf("/seeded/lounges/%d/confirm", alpha), url.Values{})
	e.post(fmt.Sprintf("/seeded/lounges/%d/confirm", beta), url.Values{})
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
		return e.post("/seeded/card-programmes", url.Values{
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
	contains(t, e.get("/seeded"), `<span class="tag">abroad</span>`)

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
