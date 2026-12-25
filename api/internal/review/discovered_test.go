package review

import (
	"fmt"
	"net/http/httptest"
	"net/url"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"testing"
	"time"
)

// seedDiscovered adds what a discover run leaves behind, with invented names:
//
//	northwind  issuer identity waiting (conflict "identity")
//	  nw-classic      listed, visa, no identity fact, a published fees fact with an open not_listed flag
//	  nw-gold         candidate, visa, identity waiting (conflict "identity")
//	  nw-plain        candidate, no network, identity still staging (no conflict yet)
//	  nw-classic-plus candidate, visa, flag possible_duplicate_product: nw-classic
//	tidewater  issuer identity published, td-blue listed with a published identity fact
func (e *env) seedDiscovered() {
	e.seedBase()
	e.exec(`INSERT INTO issuers (id, name, short_name) VALUES
	  ('northwind', 'Northwind Bank', 'Northwind'), ('tidewater', 'Tidewater Bank', 'Tidewater')`)
	e.exec(`INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, lifecycle, product_url) VALUES
	  ('nw-classic', 'northwind', 'Northwind Classic', 'Classic', 'credit', 'visa', 'listed', NULL),
	  ('nw-gold', 'northwind', 'Northwind Gold', 'Gold', 'credit', 'visa', 'candidate', 'https://northwind.example/cards/gold'),
	  ('nw-plain', 'northwind', 'Northwind Plain', 'Plain', 'debit', NULL, 'candidate', NULL),
	  ('nw-classic-plus', 'northwind', 'Northwind Classic Plus', 'Classic Plus', 'credit', 'visa', 'candidate', NULL),
	  ('td-blue', 'tidewater', 'Tidewater Blue', 'Blue', 'credit', 'rupay', 'listed', NULL)`)
	e.addFlag(e.addFact(2, "issuer", "northwind", "identity", `{"name":"Northwind Bank"}`, "conflict", "Welcome to Northwind Bank"), "identity")
	e.addFlag(e.addFact(2, "card_product", "nw-gold", "identity",
		`{"issuer_id":"northwind","name":"Northwind Gold","kind":"credit","network":"visa","product_url":null}`, "conflict",
		"Northwind Gold <i>Visa</i> credit card"), "identity")
	e.addFact(2, "card_product", "nw-plain", "identity",
		`{"issuer_id":"northwind","name":"Northwind Plain","kind":"debit","network":null,"product_url":null}`, "staging", "Northwind Plain debit card")
	e.addFlag(e.addFact(2, "card_product", "nw-classic-plus", "identity",
		`{"issuer_id":"northwind","name":"Northwind Classic Plus","kind":"credit","network":"visa","product_url":null}`, "conflict",
		"Northwind Classic Plus"), "possible_duplicate_product: nw-classic")
	e.addFlag(e.addFact(1, "card_product", "nw-classic", "fees", `{"joining_paise":0,"annual_paise":50000}`, "published", "Annual fee is 500"), "not_listed")
	e.addFact(2, "issuer", "tidewater", "identity", `{"name":"Tidewater Bank"}`, "published", "Tidewater Bank cards")
	e.addFact(2, "card_product", "td-blue", "identity",
		`{"issuer_id":"tidewater","name":"Tidewater Blue","kind":"credit","network":"rupay","product_url":null}`, "published", "Tidewater Blue")
}

func (e *env) addFlag(factID int64, detail string) int64 {
	var id int64
	e.queryOne(&id, `INSERT INTO conflicts (run_id, fact_id, kind, detail)
VALUES ((SELECT id FROM pipeline_runs WHERE run_date = '2027-01-09'), $1, 'needs_review', $2) RETURNING id`, factID, detail)
	return id
}

func (e *env) str(sql string, args ...any) string {
	e.t.Helper()
	var s *string
	e.queryOne(&s, sql, args...)
	if s == nil {
		return "<null>"
	}
	return *s
}

func (e *env) identity(product string) string {
	return e.str(`SELECT coalesce(review_decision, 'none') FROM extracted_facts
WHERE entity_id = $1 AND field = 'identity' ORDER BY id DESC LIMIT 1`, product)
}

func (e *env) lifecycle(product string) string {
	return e.str(`SELECT lifecycle FROM card_products WHERE id = $1`, product)
}

func (e *env) openFlags(entity string) string {
	return e.str(`SELECT count(*)::text FROM conflicts c JOIN extracted_facts f ON f.id = c.fact_id
WHERE c.status = 'open' AND f.entity_id = $1`, entity)
}

func TestDiscoveredPageListsIssuersCardsAndFlags(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	r := e.get("/discovered?open=northwind")
	if r.Code != 200 {
		t.Fatalf("code %d\n%s", r.Code, r.Body)
	}
	contains(t, r, "Found on banks' sites", "<b>5</b> cards and banks wait", "Northwind Bank",
		`<details id="i-northwind" open`, "Welcome to Northwind Bank", "https://example.test/product",
		"Northwind Gold", "https://northwind.example/cards/gold", "not stated", "Needs a network (1)",
		"possible duplicate", "Resembles Northwind Classic <code>nw-classic</code>",
		"gone from the page", "The listing page no longer shows this card",
		"Cannot confirm yet: network unknown", "<code>nw-classic</code>. Say whether it is the same card first.",
		"Confirm the bank and 1 card<", "4 waiting, 0 confirmed, 0 rejected",
		"Nothing waiting: Tidewater Bank (1 confirmed, 0 rejected)")
	if strings.Contains(r.Body, "<i>Visa</i>") {
		t.Error("quote was not HTML-escaped")
	}
	if strings.Contains(r.Body, `<details id="i-tidewater"`) {
		t.Error("an issuer with nothing waiting was not folded into one line")
	}

	// Identity facts and the flags of discovered cards stay off /conflicts and its count.
	idx := e.get("/")
	contains(t, idx, `href="/conflicts"><b>0</b>`, `href="/discovered"><b>5</b>`, "Cards and banks waiting")
	contains(t, e.get("/conflicts"), "No open conflicts.")
	e.addConflict(e.addFact(2, "card_product", "example-gold", "fees", `{"joining_paise":0,"annual_paise":1}`, "conflict", "Fee"), nil, "needs_review")
	e.exec(`UPDATE conflicts SET detail = NULL WHERE detail = 'values differ'`)
	contains(t, e.get("/"), `href="/conflicts"><b>1</b>`)
	list := e.get("/conflicts")
	if strings.Contains(list.Body, "Northwind") || !strings.Contains(list.Body, "example-gold") {
		t.Errorf("/conflicts lists the wrong rows\n%s", list.Body)
	}
}

func TestIdentityConflictIsNotResolvedOnConflicts(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	var id int64
	e.queryOne(&id, `SELECT c.id FROM conflicts c JOIN extracted_facts f ON f.id = c.fact_id WHERE f.entity_id = 'nw-classic-plus'`)
	if r := e.post(fmt.Sprintf("/conflicts/%d/resolve", id), url.Values{"resolution": {"accept_new"}}); r.Code != 409 {
		t.Fatalf("resolve an identity conflict on /conflicts: %d", r.Code)
	}
	if e.identity("nw-classic-plus") != "none" || e.openFlags("nw-classic-plus") != "1" {
		t.Error("the refused request changed state")
	}
	d := e.get(fmt.Sprintf("/conflicts/%d", id))
	contains(t, d, `decided on <a href="/discovered">Cards</a>`)
	if strings.Contains(d.Body, "Approve new fact") {
		t.Error("the detail page offers to approve an identity fact")
	}
}

func TestDiscoveredConfirmAndRejectCard(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	r := e.post("/discovered/products/nw-gold/confirm", url.Values{"note": {"on the site"}})
	if r.Code != 303 || !strings.Contains(r.Loc, "msg=disc_confirmed") || !strings.Contains(r.Loc, "open=northwind") {
		t.Fatalf("confirm: %d %s %s", r.Code, r.Loc, r.Body)
	}
	// The decision is recorded; publish is what lists the card.
	if e.identity("nw-gold") != "approved" || e.lifecycle("nw-gold") != "candidate" || e.openFlags("nw-gold") != "0" {
		t.Errorf("after confirm: %s %s open=%s", e.identity("nw-gold"), e.lifecycle("nw-gold"), e.openFlags("nw-gold"))
	}
	if got := e.str(`SELECT resolution || ' ' || resolution_note FROM conflicts c JOIN extracted_facts f ON f.id = c.fact_id WHERE f.entity_id = 'nw-gold'`); got != "accept_new on the site" {
		t.Errorf("conflict: %s", got)
	}
	if r := e.post("/discovered/products/nw-gold/confirm", nil); r.Code != 303 || !strings.Contains(r.Loc, "msg=unchanged") {
		t.Errorf("confirm twice: %d %s", r.Code, r.Loc)
	}
	contains(t, e.get("/discovered?open=northwind"), "published by the next nightly run")

	for product, why := range map[string]string{"nw-plain": "no network", "nw-classic-plus": "open duplicate flag", "nw-classic": "no staged fact"} {
		if r := e.post("/discovered/products/"+product+"/confirm", nil); r.Code != 409 {
			t.Errorf("confirm with %s: %d", why, r.Code)
		}
	}
	if e.identity("nw-plain") != "none" || e.identity("nw-classic-plus") != "none" {
		t.Error("a refused confirm changed a fact")
	}
	if r := e.post("/discovered/products/nope/confirm", nil); r.Code != 404 {
		t.Errorf("missing card: %d", r.Code)
	}
	if r := e.post("/discovered/products/nw-gold/publish", nil); r.Code != 404 {
		t.Errorf("unknown action: %d", r.Code)
	}

	if r := e.post("/discovered/products/nw-plain/reject", nil); r.Code != 303 || !strings.Contains(r.Loc, "msg=disc_rejected") {
		t.Fatalf("reject: %d %s", r.Code, r.Body)
	}
	if e.identity("nw-plain") != "rejected" || e.lifecycle("nw-plain") != "rejected" {
		t.Errorf("after reject: %s %s", e.identity("nw-plain"), e.lifecycle("nw-plain"))
	}
	if r := e.post("/discovered/products/nw-plain/confirm", nil); r.Code != 409 {
		t.Errorf("confirm a rejected card: %d", r.Code)
	}
	// A confirmed card can still be rejected before publish runs.
	e.post("/discovered/products/nw-gold/reject", nil)
	if e.identity("nw-gold") != "rejected" || e.lifecycle("nw-gold") != "rejected" {
		t.Errorf("reject after confirm: %s %s", e.identity("nw-gold"), e.lifecycle("nw-gold"))
	}
	if r := e.post("/discovered/products/nw-classic/reject", nil); r.Code != 409 || e.lifecycle("nw-classic") != "listed" {
		t.Errorf("reject a listed card with nothing staged: %d %s", r.Code, e.lifecycle("nw-classic"))
	}
	if got := e.ledgerKinds(); got != "" {
		t.Errorf("confirm and reject wrote ledger rows: %s", got)
	}
}

func TestDiscoveredEditRenameNetworkAndSameAs(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	edit := func(product string, form url.Values) resp {
		return e.post("/discovered/products/"+product+"/edit", form)
	}

	if r := edit("nw-plain", url.Values{"network": {"discover"}}); r.Code != 400 {
		t.Errorf("unknown network: %d", r.Code)
	}
	if r := edit("nw-plain", url.Values{"same_as": {"no-such-card"}}); r.Code != 400 {
		t.Errorf("unknown same_as: %d", r.Code)
	}
	if r := edit("nw-plain", url.Values{"same_as": {"example-gold"}}); r.Code != 400 {
		t.Errorf("same_as of another issuer: %d", r.Code)
	}
	if r := edit("nw-plain", url.Values{"name": {"Northwind Plain"}, "short_name": {"Plain"}}); r.Code != 303 || !strings.Contains(r.Loc, "msg=unchanged") {
		t.Errorf("no change: %d %s", r.Code, r.Loc)
	}
	if r := edit("nw-gold", url.Values{"name": {"Northwind Classic"}}); r.Code != 409 {
		t.Errorf("name and network of another card: %d", r.Code)
	}
	if got := e.ledgerKinds(); got != "" {
		t.Fatalf("refused edits wrote ledger rows: %s", got)
	}

	// Rename and set the network: the old name becomes an alias, and the card can be confirmed.
	e.exec(`UPDATE extracted_facts SET status_reason = 'network_unknown' WHERE entity_id = 'nw-plain'`)
	r := edit("nw-plain", url.Values{"name": {"  Northwind  Plain Debit "}, "network": {"RuPay"}, "note": {"per the site"}})
	if r.Code != 303 || !strings.Contains(r.Loc, "msg=disc_edited") {
		t.Fatalf("edit: %d %s", r.Code, r.Body)
	}
	if got := e.str(`SELECT name || '|' || network || '|' || array_to_string(aliases, ',') || '|' || lifecycle FROM card_products WHERE id = 'nw-plain'`); got != "Northwind Plain Debit|rupay|Northwind Plain|candidate" {
		t.Errorf("card after edit: %s", got)
	}
	if got := e.str(`SELECT status_reason FROM extracted_facts WHERE entity_id = 'nw-plain'`); got != "<null>" {
		t.Errorf("status_reason after the network is set: %s", got)
	}
	if got := e.str(`SELECT entity_type || ' ' || field || ' ' || (old_value->>'name') || ' > ' || (new_value->>'name') || ' ' ||
	  coalesce(old_value->>'network', 'null') || ' > ' || (new_value->>'network') || ' ' || (new_value->'aliases')::text || ' ' || note || ' ' || night::text
	  FROM change_ledger WHERE reason = 'owner_review'`); got != `card_product identity Northwind Plain > Northwind Plain Debit null > rupay ["Northwind Plain"] per the site 2027-01-10` {
		t.Errorf("ledger row: %s", got)
	}
	if r := e.post("/discovered/products/nw-plain/confirm", nil); r.Code != 303 || e.identity("nw-plain") != "approved" {
		t.Errorf("confirm after the network is set: %d %s", r.Code, e.identity("nw-plain"))
	}
	// Renaming back takes the name out of the aliases again.
	edit("nw-plain", url.Values{"name": {"Northwind Plain"}})
	if got := e.str(`SELECT array_to_string(aliases, ',') FROM card_products WHERE id = 'nw-plain'`); got != "Northwind Plain Debit" {
		t.Errorf("aliases after renaming back: %s", got)
	}

	// same_as: the candidate is rejected, its row kept, and its name is an alias of the existing card.
	r = edit("nw-classic-plus", url.Values{"same_as": {"nw-classic"}})
	if r.Code != 303 || !strings.Contains(r.Loc, "msg=disc_same") {
		t.Fatalf("same_as: %d %s", r.Code, r.Body)
	}
	if e.lifecycle("nw-classic-plus") != "rejected" || e.identity("nw-classic-plus") != "rejected" || e.openFlags("nw-classic-plus") != "0" {
		t.Errorf("candidate after same_as: %s %s open=%s", e.lifecycle("nw-classic-plus"), e.identity("nw-classic-plus"), e.openFlags("nw-classic-plus"))
	}
	if got := e.str(`SELECT array_to_string(aliases, ',') FROM card_products WHERE id = 'nw-classic'`); got != "Northwind Classic Plus" {
		t.Errorf("aliases of the existing card: %s", got)
	}
	if got := e.ledgerKinds(); got != "owner_confirmed nw-plain; owner_confirmed nw-plain; owner_rejected nw-classic-plus; owner_confirmed nw-classic" {
		t.Errorf("ledger: %s", got)
	}
	if got := e.str(`SELECT new_value->>'same_as' FROM change_ledger WHERE change_kind = 'owner_rejected'`); got != "nw-classic" {
		t.Errorf("same_as in the ledger: %s", got)
	}
	if r := edit("nw-classic-plus", url.Values{"name": {"Other"}}); r.Code != 409 {
		t.Errorf("edit a rejected card: %d", r.Code)
	}
	if r := edit("nw-classic", url.Values{"same_as": {"nw-gold"}}); r.Code != 409 {
		t.Errorf("same_as on a listed card: %d", r.Code)
	}
}

func TestDiscoveredNotDuplicateOpensTheWayToConfirm(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	r := e.post("/discovered/products/nw-classic-plus/edit", url.Values{"not_duplicate": {"1"}})
	if r.Code != 303 || !strings.Contains(r.Loc, "msg=disc_distinct") {
		t.Fatalf("not_duplicate: %d %s", r.Code, r.Body)
	}
	if e.openFlags("nw-classic-plus") != "0" || e.identity("nw-classic-plus") != "none" || e.lifecycle("nw-classic-plus") != "candidate" {
		t.Errorf("after not_duplicate: open=%s %s %s", e.openFlags("nw-classic-plus"), e.identity("nw-classic-plus"), e.lifecycle("nw-classic-plus"))
	}
	// It still waits, and can be confirmed now.
	contains(t, e.get("/discovered?open=northwind"), "Northwind Classic Plus", "Confirm the bank and 2 cards")
	if r := e.post("/discovered/products/nw-classic-plus/confirm", nil); r.Code != 303 || e.identity("nw-classic-plus") != "approved" {
		t.Errorf("confirm: %d %s", r.Code, e.identity("nw-classic-plus"))
	}
	if got := e.ledgerKinds(); got != "" {
		t.Errorf("ledger: %s", got)
	}
}

func TestDiscoveredConfirmAllSkipsAndSaysWhy(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	// A card the page did not show yet: staged between loading it and clicking.
	form := e.confirmAllForm("northwind")
	form.Set("note", "bulk")
	e.exec(`INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, lifecycle)
	  VALUES ('nw-late', 'northwind', 'Northwind Late', 'Late', 'credit', 'visa', 'candidate')`)
	e.addFact(2, "card_product", "nw-late", "identity", `{"issuer_id":"northwind","name":"Northwind Late"}`, "staging", "Northwind Late")
	if r := e.post("/discovered/issuers/northwind/confirm-all", url.Values{"note": {"bulk"}}); r.Code != 400 {
		t.Errorf("confirm-all naming nothing: %d", r.Code)
	}
	if r := e.post("/discovered/issuers/northwind/confirm-all", url.Values{"fact": {"x"}}); r.Code != 400 {
		t.Errorf("confirm-all with a bad id: %d", r.Code)
	}

	r := e.post("/discovered/issuers/northwind/confirm-all", form)
	if r.Code != 303 || !strings.Contains(r.Loc, "msg=bulk_discovered") || !strings.Contains(r.Loc, "confirmed=1") || !strings.Contains(r.Loc, "skipped=3") {
		t.Fatalf("confirm-all: %d %s %s", r.Code, r.Loc, r.Body)
	}
	if e.identity("northwind") != "approved" || e.identity("nw-gold") != "approved" || e.openFlags("northwind") != "0" {
		t.Errorf("bank %s, gold %s", e.identity("northwind"), e.identity("nw-gold"))
	}
	if e.identity("nw-plain") != "none" || e.identity("nw-classic-plus") != "none" || e.openFlags("nw-classic-plus") != "1" || e.openFlags("nw-classic") != "1" {
		t.Error("a skipped card was changed")
	}
	if e.identity("nw-late") != "none" {
		t.Errorf("a card found after the page was loaded was confirmed unseen: %s", e.identity("nw-late"))
	}
	page := e.get(strings.SplitN(r.Loc, "#", 2)[0])
	contains(t, page, "1 confirmed, 3 skipped", "Cannot confirm yet: network unknown: set it first",
		"<code>nw-classic</code>. Say whether it is the same card first.", "Northwind Plain", "Northwind Classic Plus")
	// The same form again: everything it names is decided, the rest is skipped.
	if r := e.post("/discovered/issuers/northwind/confirm-all", form); r.Code != 303 || !strings.Contains(r.Loc, "confirmed=0") || !strings.Contains(r.Loc, "skipped=3") {
		t.Errorf("second confirm-all: %d %s", r.Code, r.Loc)
	}
	// Ids of another bank's facts confirm nothing here, nor there.
	if r := e.post("/discovered/issuers/tidewater/confirm-all", e.confirmAllForm("northwind")); r.Code != 303 || !strings.Contains(r.Loc, "msg=unchanged") {
		t.Errorf("confirm-all with nothing waiting: %d %s", r.Code, r.Loc)
	}
	if e.identity("nw-late") != "none" {
		t.Error("another bank's bulk confirm reached this card")
	}
	if r := e.post("/discovered/issuers/nope/confirm-all", form); r.Code != 404 {
		t.Errorf("missing issuer: %d", r.Code)
	}
}

// TestDiscoveredFromTheSitemap: a card only the bank's sitemap shows says so, with
// both addresses, and an unsettled name keeps it from being confirmed.
func TestDiscoveredFromTheSitemap(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.exec(`INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, lifecycle) VALUES
	  ('nw-aurora', 'northwind', 'Northwind Aurora', 'Aurora', 'credit', 'visa', 'candidate'),
	  ('nw-both', 'northwind', 'Northwind Both', 'Both', 'credit', 'visa', 'candidate'),
	  ('nw-travel', 'northwind', 'Travel Credit Card', 'Travel', 'credit', 'visa', 'candidate'),
	  ('nw-odd', 'northwind', 'Get yours', 'Get yours', 'credit', 'visa', 'candidate')`)
	fact := func(card, extra string) int64 {
		return e.addFact(2, "card_product", card, "identity",
			`{"issuer_id":"northwind","name":"x","kind":"credit","network":"visa","product_url":null,`+extra+`}`, "staging", "Quote of "+card)
	}
	const sm = `"sitemap_url":"https://northwind.example/cards.xml?a=1&b=<i>x</i>"`
	aurora := fact("nw-aurora", sm)
	fact("nw-both", sm+`,"listing_url":"https://northwind.example/cards"`)
	fact("nw-travel", `"sitemap_url":"javascript:alert(1)","name_check":"category"`)
	fact("nw-odd", sm+`,"name_check":"name"`)

	r := e.get("/discovered?open=northwind")
	contains(t, r, "found in the bank's sitemap", ">northwind.example/cards.xml?a=1&amp;b=&lt;i&gt;x&lt;/i&gt;<",
		"This may be a kind of card", "do not say the same name", "confirm it here if the bank still sells it",
		"Confirm the bank and 2 cards") // gold and both: never one only the sitemap shows
	if strings.Contains(r.Body, "/discovered/products/nw-odd/confirm") || !strings.Contains(r.Body, "/discovered/products/nw-aurora/confirm") {
		t.Error("Confirm must be offered on a sitemap card, and not while its name is unsettled")
	}
	r = e.get("/discovered?show=check")
	contains(t, r, `id="c-nw-aurora"`, `id="c-nw-odd"`, `id="c-nw-travel"`, "/discovered/products/nw-odd/edit?show=check")
	if strings.Contains(r.Body, "<b>Northwind Both</b>") {
		t.Error("a card a listing page shows too needs no closer look")
	}
	r = e.get("/discovered?open=northwind")
	if n := strings.Count(r.Body, "found in the bank's sitemap"); n != 3 {
		t.Errorf("%d cards marked as found in the sitemap, want 3 (not the one a listing page shows too)", n)
	}
	if strings.Contains(r.Body, "<i>x</i>") || strings.Contains(r.Body, `href="javascript:`) {
		t.Error("a sitemap address was not escaped")
	}

	if r := e.post("/discovered/products/nw-odd/confirm", nil); r.Code != 409 || e.identity("nw-odd") != "none" {
		t.Errorf("confirm with an unsettled name: %d %s", r.Code, e.identity("nw-odd"))
	}
	// Not even a form that names the sitemap card's fact confirms it in bulk.
	form := e.confirmAllForm("northwind")
	form.Add("fact", strconv.FormatInt(aurora, 10))
	if r := e.post("/discovered/issuers/northwind/confirm-all", form); !strings.Contains(r.Loc, "confirmed=2") {
		t.Errorf("confirm-all: %d %s", r.Code, r.Loc)
	}
	if e.identity("nw-odd") != "none" || e.identity("nw-travel") != "none" || e.identity("nw-aurora") != "none" || e.identity("nw-both") != "approved" {
		t.Error("confirm-all confirmed a card only the sitemap shows, or not one a listing page shows")
	}
	if r := e.post("/discovered/products/nw-aurora/confirm", nil); r.Code != 303 || e.identity("nw-aurora") != "approved" {
		t.Errorf("confirm nw-aurora: %d %s", r.Code, e.identity("nw-aurora"))
	}
	// Two ways out: correct the name, or say that it is right.
	if r := e.post("/discovered/products/nw-odd/edit", url.Values{"name": {"Northwind Odd"}}); r.Code != 303 {
		t.Errorf("rename: %d", r.Code)
	}
	for range 2 {
		if r := e.post("/discovered/products/nw-travel/edit", url.Values{"name_ok": {"1"}}); r.Code != 303 {
			t.Errorf("name_ok: %d", r.Code)
		}
	}
	for _, id := range []string{"nw-odd", "nw-travel"} {
		if r := e.post("/discovered/products/"+id+"/confirm", nil); r.Code != 303 || e.identity(id) != "approved" {
			t.Errorf("confirm %s: %d %s", id, r.Code, e.identity(id))
		}
	}
}

// confirmAllForm is the bulk form of one issuer as the page shows it now.
func (e *env) confirmAllForm(issuer string) url.Values {
	e.t.Helper()
	_, rest, ok := strings.Cut(e.get("/discovered").Body, `action="/discovered/issuers/`+issuer+`/confirm-all">`)
	if !ok {
		e.t.Fatalf("no bulk form for %s", issuer)
	}
	form, _, _ := strings.Cut(rest, "</form>")
	v := url.Values{}
	for _, m := range regexp.MustCompile(`name="fact" value="([0-9]+)"`).FindAllStringSubmatch(form, -1) {
		v.Add("fact", m[1])
	}
	return v
}

// TestDiscoveredRenameOfAListedCard: confirming a reading that prints another
// name says that it renames nothing, and the page offers the rename.
func TestDiscoveredRenameOfAListedCard(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.addFlag(e.addFact(2, "card_product", "td-blue", "identity",
		`{"issuer_id":"tidewater","name":"Tidewater Azure","kind":"credit"}`, "conflict", "Tidewater Azure"), "identity")
	contains(t, e.get("/discovered"), "The page prints this card as <b>Tidewater Azure</b>", "Confirm, keep the name",
		`name="name" value="Tidewater Azure"`)
	if r := e.post("/discovered/products/td-blue/confirm", nil); r.Code != 303 || !strings.Contains(r.Loc, "msg=disc_name_seen") {
		t.Fatalf("confirm: %d %s", r.Code, r.Loc)
	}
	if got := e.str(`SELECT name FROM card_products WHERE id = 'td-blue'`); got != "Tidewater Blue" {
		t.Errorf("name after confirm: %s", got)
	}
	if r := e.post("/discovered/products/td-blue/edit", url.Values{"name": {"Tidewater Azure"}}); r.Code != 303 {
		t.Fatalf("rename: %d", r.Code)
	}
	if got := e.str(`SELECT name || '|' || array_to_string(aliases, ',') FROM card_products WHERE id = 'td-blue'`); got != "Tidewater Azure|Tidewater Blue" {
		t.Errorf("after the rename: %s", got)
	}
}

// TestDiscoveredConfirmRefusedWhileNotListed: one card's Confirm follows the
// same rule as the bulk one and the page's own text.
func TestDiscoveredConfirmRefusedWhileNotListed(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.exec(`UPDATE conflicts SET detail = 'not_listed' WHERE fact_id = (SELECT id FROM extracted_facts WHERE entity_id = 'nw-gold')`)
	r := e.post("/discovered/products/nw-gold/confirm", nil)
	if r.Code != 409 || e.identity("nw-gold") != "none" {
		t.Fatalf("confirm with an open not_listed flag: %d %s", r.Code, e.identity("nw-gold"))
	}
	contains(t, r, "no longer on the listing page")
	if r := e.post("/discovered/products/nw-gold/keep", nil); r.Code != 303 {
		t.Fatalf("keep: %d", r.Code)
	}
	if r := e.post("/discovered/products/nw-gold/confirm", nil); r.Code != 303 || e.identity("nw-gold") != "approved" {
		t.Errorf("confirm after keep: %d %s", r.Code, e.identity("nw-gold"))
	}
}

func TestDiscoveredIssuerConfirmReject(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	if r := e.post("/discovered/issuers/northwind/reject", url.Values{"note": {"not a bank"}}); r.Code != 303 || !strings.Contains(r.Loc, "msg=disc_issuer_reject") {
		t.Fatalf("reject: %d %s", r.Code, r.Body)
	}
	if e.identity("northwind") != "rejected" || e.openFlags("northwind") != "0" {
		t.Errorf("after reject: %s", e.identity("northwind"))
	}
	if got := e.str(`SELECT resolution FROM conflicts c JOIN extracted_facts f ON f.id = c.fact_id WHERE f.entity_id = 'northwind'`); got != "keep_existing" {
		t.Errorf("conflict: %s", got)
	}
	// Until publish applies it the owner can still change the decision.
	if r := e.post("/discovered/issuers/northwind/confirm", nil); r.Code != 303 || e.identity("northwind") != "approved" {
		t.Errorf("confirm: %d %s", r.Code, e.identity("northwind"))
	}
	if r := e.post("/discovered/issuers/northwind/confirm", nil); r.Code != 303 || !strings.Contains(r.Loc, "msg=unchanged") {
		t.Errorf("confirm twice: %d %s", r.Code, r.Loc)
	}
	if r := e.post("/discovered/issuers/tidewater/confirm", nil); r.Code != 303 || !strings.Contains(r.Loc, "msg=unchanged") {
		t.Errorf("confirm a published bank: %d %s", r.Code, r.Loc)
	}
	if r := e.post("/discovered/issuers/example-bank/confirm", nil); r.Code != 409 {
		t.Errorf("no staged fact: %d", r.Code)
	}
	if r := e.post("/discovered/issuers/nope/confirm", nil); r.Code != 404 {
		t.Errorf("missing issuer: %d", r.Code)
	}
	if r := e.post("/discovered/issuers/northwind/delete", nil); r.Code != 404 {
		t.Errorf("unknown action: %d", r.Code)
	}
}

func TestDiscoveredDiscontinueAndKeep(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	if r := e.post("/discovered/products/nw-gold/discontinue", nil); r.Code != 409 {
		t.Errorf("discontinue with no flag: %d", r.Code)
	}
	if r := e.post("/discovered/products/nw-gold/keep", nil); r.Code != 409 {
		t.Errorf("keep with no flag: %d", r.Code)
	}
	if r := e.post("/discovered/products/nw-classic/keep", nil); r.Code != 303 || !strings.Contains(r.Loc, "msg=disc_kept") {
		t.Fatalf("keep: %d %s", r.Code, r.Body)
	}
	if e.openFlags("nw-classic") != "0" || e.str(`SELECT status FROM card_products WHERE id = 'nw-classic'`) != "active" || e.ledgerKinds() != "" {
		t.Error("keep changed more than the flag")
	}
	if got := e.str(`SELECT resolution FROM conflicts c JOIN extracted_facts f ON f.id = c.fact_id WHERE f.entity_id = 'nw-classic'`); got != "keep_existing" {
		t.Errorf("flag resolution: %s", got)
	}
	// The published fact the flag hung on is untouched.
	if got := e.str(`SELECT status || ' ' || coalesce(review_decision, 'none') FROM extracted_facts WHERE entity_id = 'nw-classic'`); got != "published none" {
		t.Errorf("fact: %s", got)
	}

	var f int64
	e.queryOne(&f, `SELECT id FROM extracted_facts WHERE entity_id = 'nw-classic'`)
	e.addFlag(f, "not_listed")
	// It cannot be undone, so it asks first.
	ask := e.post("/discovered/products/nw-classic/discontinue?show=check", url.Values{"note": {"gone"}})
	if ask.Code != 200 || e.openFlags("nw-classic") != "1" || e.ledgerKinds() != "" {
		t.Fatalf("discontinue did not ask first: %d", ask.Code)
	}
	contains(t, ask, "Mark Northwind Classic discontinued?", `action="/discovered/products/nw-classic/discontinue?show=check"`,
		`name="note" value="gone"`, `href="/discovered?open=northwind&amp;show=check#i-northwind"`)
	if r := e.post("/discovered/products/nw-classic/discontinue", url.Values{"sure": {sure(t, ask)}}); r.Code != 303 || !strings.Contains(r.Loc, "msg=disc_discontinued") {
		t.Fatalf("discontinue: %d %s", r.Code, r.Body)
	}
	if e.openFlags("nw-classic") != "0" || e.str(`SELECT status FROM card_products WHERE id = 'nw-classic'`) != "discontinued" {
		t.Error("discontinue did not take")
	}
	if got := e.str(`SELECT change_kind || ' ' || entity_type || ' ' || entity_id || ' ' || field || ' ' || (old_value->>'status') || ' > ' || (new_value->>'status')
	  FROM change_ledger WHERE reason = 'owner_review'`); got != "owner_confirmed card_product nw-classic identity active > discontinued" {
		t.Errorf("ledger: %s", got)
	}
}

func TestSendersPageAssignRetire(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedTemplates()
	e.exec(`INSERT INTO issuers (id, name, short_name) VALUES ('northwind', 'Northwind Bank', 'Northwind')`)
	e.exec(`INSERT INTO senders (id, issuer_id, display_name, status) VALUES ('NWBANK', NULL, 'NWBANK', 'unverified'), ('ZZTEST', NULL, 'ZZTEST', 'unverified')`)
	e.exec(`INSERT INTO sms_templates (id, senders, event_type, rail, funding_source, pattern, fields, priority, origin, description, scrubbed_sample)
	VALUES ('gen-0000000000000002', '{NWBANK}', 'spend', 'card', 'credit_card',
	  '^Paid Rs (?P<amount>[0-9.]+) to (?P<merchant>.+)$', '{"amount": {"group": "amount"}}', 90, 'generated',
	  'Card spend', 'Paid Rs <AMOUNT> to <MERCHANT>')`)
	e.exec(`INSERT INTO template_generation_requests (sender_id, scrubbed_text, scrubbed_sha256, status, template_id, completed_at)
	SELECT 'NWBANK', 'Paid Rs <AMOUNT> to <MERCHANT>', encode(sha256(convert_to('Paid Rs <AMOUNT> to <MERCHANT>', 'UTF8')), 'hex'), 'succeeded', 'gen-0000000000000002', now()
	FROM generate_series(1, 2)`)

	r := e.get("/senders")
	if r.Code != 200 {
		t.Fatalf("code %d\n%s", r.Code, r.Body)
	}
	contains(t, r, "Unverified (2)", "<code>NWBANK</code>", "<code>ZZTEST</code>", "<code>gen-0000000000000002</code>",
		"Active registry (2)", "<b>Example Bank</b>", "<code>FAKEBK</code>", `<option value="northwind">Northwind Bank</option>`)
	if strings.Index(r.Body, "<code>NWBANK</code>") > strings.Index(r.Body, "<code>ZZTEST</code>") {
		t.Error("the sender with template requests is not listed first")
	}
	contains(t, e.get("/"), `href="/senders"><b>2</b>`, "Unverified senders")

	assign := func(id string, form url.Values) resp { return e.post("/senders/"+id+"/assign", form) }
	if r := assign("NWBANK", url.Values{"issuer_id": {"no-such-bank"}}); r.Code != 400 {
		t.Errorf("unknown issuer: %d", r.Code)
	}
	if r := assign("NWBANK", url.Values{}); r.Code != 400 {
		t.Errorf("no issuer: %d", r.Code)
	}
	if r := assign("NWBANK", url.Values{"issuer_id": {"northwind"}, "kind": {"spam"}}); r.Code != 400 {
		t.Errorf("bad kind: %d", r.Code)
	}
	if r := assign("NOSUCH", url.Values{"issuer_id": {"northwind"}}); r.Code != 404 {
		t.Errorf("missing sender: %d", r.Code)
	}
	state := func(id string) string {
		return e.str(`SELECT status || '|' || coalesce(issuer_id, 'null') || '|' || kind || '|' || display_name FROM senders WHERE id = $1`, id)
	}
	if state("NWBANK") != "unverified|null|transactional|NWBANK" {
		t.Fatalf("a refused assign changed the sender: %s", state("NWBANK"))
	}
	if r := assign("NWBANK", url.Values{"issuer_id": {"northwind"}}); r.Code != 303 || !strings.Contains(r.Loc, "msg=sender_assigned") {
		t.Fatalf("assign: %d %s", r.Code, r.Body)
	}
	if state("NWBANK") != "active|northwind|transactional|Northwind Bank" {
		t.Errorf("after assign: %s", state("NWBANK"))
	}
	if r := assign("NWBANK", url.Values{"issuer_id": {"northwind"}}); r.Code != 303 || !strings.Contains(r.Loc, "msg=unchanged") {
		t.Errorf("assign twice: %d %s", r.Code, r.Loc)
	}
	assign("NWBANK", url.Values{"issuer_id": {"northwind"}, "kind": {"service"}, "display_name": {" Northwind  Alerts "}})
	if state("NWBANK") != "active|northwind|service|Northwind Alerts" {
		t.Errorf("after the second assign: %s", state("NWBANK"))
	}
	contains(t, e.get("/senders"), "Unverified (1)", "Active registry (3)", "<b>Northwind Bank</b>")

	// One click must not take a bank's messages off every phone.
	if r := e.post("/senders/NWBANK/retire", nil); r.Code != 400 || state("NWBANK") != "active|northwind|service|Northwind Alerts" {
		t.Fatalf("retire an active sender unconfirmed: %d %s", r.Code, state("NWBANK"))
	}
	if r := e.post("/senders/NWBANK/retire", url.Values{"confirm": {"1"}}); r.Code != 303 || !strings.Contains(r.Loc, "msg=sender_retired") {
		t.Fatalf("retire: %d %s", r.Code, r.Body)
	}
	if state("NWBANK") != "retired|northwind|service|Northwind Alerts" {
		t.Errorf("after retire: %s", state("NWBANK"))
	}
	if r := e.post("/senders/NWBANK/retire", nil); r.Code != 303 || !strings.Contains(r.Loc, "msg=unchanged") {
		t.Errorf("retire twice: %d %s", r.Code, r.Loc)
	}
	if r := e.post("/senders/NOSUCH/retire", nil); r.Code != 404 {
		t.Errorf("retire a missing sender: %d", r.Code)
	}
	contains(t, e.get("/senders"), "<b>Retired</b>", "Active registry (2)", `action="/senders/NWBANK/restore"`)
	if r := e.post("/senders/NWBANK/restore", nil); r.Code != 303 || !strings.Contains(r.Loc, "msg=sender_restored") {
		t.Fatalf("restore: %d %s", r.Code, r.Body)
	}
	if state("NWBANK") != "active|northwind|service|Northwind Alerts" {
		t.Errorf("after restore: %s", state("NWBANK"))
	}
	if r := e.post("/senders/NWBANK/restore", nil); r.Code != 303 || !strings.Contains(r.Loc, "msg=unchanged") {
		t.Errorf("restore an active sender: %d %s", r.Code, r.Loc)
	}
	if r := e.post("/senders/NOSUCH/restore", nil); r.Code != 404 {
		t.Errorf("restore a missing sender: %d", r.Code)
	}
	// Every change has its ledger row, which is what starts the next snapshot.
	if got := e.str(`SELECT string_agg(change_kind || ' ' || entity_type || ' ' || field || ' ' || (old_value->>'status') || '>' || (new_value->>'status'), '; ' ORDER BY id)
	  FROM change_ledger WHERE reason = 'owner_review' AND entity_id = 'NWBANK'`); got != "owner_confirmed sender status unverified>active; owner_confirmed sender status active>active; "+
		"owner_rejected sender status active>retired; owner_confirmed sender status retired>active" {
		t.Errorf("ledger: %s", got)
	}

	// A sender with no issuer can be retired, and restoring it makes it wait again.
	if r := e.post("/senders/ZZTEST/retire", nil); r.Code != 303 || state("ZZTEST") != "retired|null|transactional|ZZTEST" {
		t.Errorf("retire a sender with no issuer: %d %s", r.Code, state("ZZTEST"))
	}
	if r := e.post("/senders/ZZTEST/restore", nil); r.Code != 303 || !strings.Contains(r.Loc, "msg=sender_unretired") || state("ZZTEST") != "unverified|null|transactional|ZZTEST" {
		t.Errorf("restore a sender with no issuer: %d %s", r.Code, state("ZZTEST"))
	}
}

func TestSendersBulkRetireTouchesOnlyUnverified(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedTemplates()
	e.exec(`INSERT INTO senders (id, display_name, status) VALUES ('QQA', 'QQA', 'unverified'), ('QQB', 'QQB', 'unverified'), ('QQC', 'QQC', 'unverified')`)
	contains(t, e.get("/senders"), `<input type="checkbox" name="id" value="QQA" form="retire-many"`)
	if r := e.post("/senders/retire", nil); r.Code != 400 {
		t.Errorf("nothing ticked: %d", r.Code)
	}
	r := e.post("/senders/retire", url.Values{"id": {"QQC", "QQA", "QQA", "FAKEBK", "NOSUCH"}})
	if r.Code != 303 || !strings.Contains(r.Loc, "msg=senders_retired") {
		t.Fatalf("bulk retire: %d %s", r.Code, r.Body)
	}
	if got := e.str(`SELECT string_agg(id || ' ' || status, ', ' ORDER BY id) FROM senders WHERE id IN ('QQA', 'QQB', 'QQC', 'FAKEBK')`); got != "FAKEBK active, QQA retired, QQB unverified, QQC retired" {
		t.Errorf("after: %s", got)
	}
	if got := e.ledgerKinds(); got != "owner_rejected QQA; owner_rejected QQC" {
		t.Errorf("ledger: %s", got)
	}
	if r := e.post("/senders/retire", url.Values{"id": {"QQA"}}); r.Code != 303 || !strings.Contains(r.Loc, "msg=unchanged") {
		t.Errorf("again: %d %s", r.Code, r.Loc)
	}
}

// TestSendersPageShowsActiveTemplatesItsMessagesMatch: such a template is not
// widened on its own, so the owner is told where to do it.
func TestSendersPageShowsActiveTemplatesItsMessagesMatch(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedTemplates()
	e.exec(`INSERT INTO sms_templates (id, senders, event_type, rail, funding_source, pattern, fields, priority, origin, status, scrubbed_sample)
	VALUES ('gen-0000000000000009', '{FAKEBK}', 'spend', 'card', 'credit_card', '^Paid (?P<amount>[0-9.]+)$', '{"amount": {"group": "amount"}}', 90, 'generated', 'active', 'Paid X')`)
	e.exec(`INSERT INTO senders (id, display_name, status) VALUES ('NWBANK', 'NWBANK', 'unverified')`)
	e.exec(`INSERT INTO template_generation_requests (sender_id, scrubbed_text, scrubbed_sha256, status, template_id, completed_at)
	VALUES ('NWBANK', 'Paid X', encode(sha256(convert_to('Paid X', 'UTF8')), 'hex'), 'succeeded', 'gen-0000000000000009', now())`)
	contains(t, e.get("/senders"), "also match active templates that do not name it", "<code>gen-0000000000000009</code>")
}

func TestTemplateSendersAcceptUnverifiedRefuseRetired(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedTemplates()
	e.exec(`INSERT INTO senders (id, issuer_id, display_name, status) VALUES
	  ('ZZTEST', NULL, 'ZZTEST', 'unverified'), ('LKSHOR', 'example-bank', 'Lakeshore', 'retired')`)
	id := "gen-0000000000000001"
	if r := e.post("/templates/"+id+"/senders", url.Values{"senders": {"FAKEBK, LKSHOR"}}); r.Code != 400 || !strings.Contains(r.Body, "retired") {
		t.Errorf("retired sender: %d", r.Code)
	}
	if r := e.post("/templates/"+id+"/senders", url.Values{"senders": {"FAKEBK, ZZTEST"}}); r.Code != 303 {
		t.Fatalf("unverified sender: %d %s", r.Code, r.Body)
	}
	if got := e.str(`SELECT array_to_string(senders, ',') FROM sms_templates WHERE id = $1`, id); got != "FAKEBK,ZZTEST" {
		t.Errorf("senders: %s", got)
	}
	// Activating a template that names an unverified sender is allowed.
	if r := e.post("/templates/"+id+"/activate", nil); r.Code != 303 {
		t.Fatalf("activate: %d %s", r.Code, r.Body)
	}
	if got := e.str(`SELECT status FROM sms_templates WHERE id = $1`, id); got != "active" {
		t.Errorf("status: %s", got)
	}
}

// Every new route sits behind the listener's password, the host check and, for
// a POST, the same-origin check; a refused request changes nothing.
func TestDiscoveredAndSendersRoutesAreProtected(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.exec(`INSERT INTO senders (id, issuer_id, display_name, status) VALUES ('ZZTEST', NULL, 'ZZTEST', 'unverified')`)
	posts := []string{
		"/discovered/issuers/northwind/confirm", "/discovered/issuers/northwind/reject", "/discovered/issuers/northwind/confirm-all",
		"/discovered/products/nw-gold/confirm", "/discovered/products/nw-gold/reject", "/discovered/products/nw-gold/edit",
		"/discovered/products/nw-classic/discontinue", "/discovered/products/nw-classic/keep",
		"/discovered/products/nw-gold/undo", "/discovered/issuers/northwind/undo", "/discovered/issuers/northwind/selected",
		"/senders/ZZTEST/assign", "/senders/ZZTEST/retire", "/senders/ZZTEST/restore",
	}
	gets := []string{"/discovered", "/senders"}
	form := url.Values{"issuer_id": {"northwind"}, "name": {"Renamed"}, "do": {"confirm"}, "card": {"nw-gold"}, "seen": {"999999"}, "sure": {"1"}}

	for _, path := range posts {
		for name, hdr := range map[string]map[string]string{
			"foreign origin": {"Origin": "http://evil.example"},
			"cross-site":     {"Sec-Fetch-Site": "cross-site"},
			"same-site":      {"Sec-Fetch-Site": "same-site"},
		} {
			if r := e.do("POST", path, form, hdr); r.Code != 403 {
				t.Errorf("%s %s: got %d", path, name, r.Code)
			}
		}
	}
	for _, path := range append(posts, gets...) {
		method := "POST"
		if slices.Contains(gets, path) {
			method = "GET"
		}
		req := httptest.NewRequest(method, path, strings.NewReader(form.Encode()))
		req.Host = "attacker.example:8081"
		req.Header.Set("Origin", "http://attacker.example:8081")
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		rec := httptest.NewRecorder()
		e.mux.m.Internal.ServeHTTP(rec, req)
		if rec.Code != 403 {
			t.Errorf("%s %s with a foreign host: %d", method, path, rec.Code)
		}
	}

	// Basic auth wraps the whole internal listener, the new routes included.
	h := Protect(authCfg(), func() time.Time { return fixedNow }, e.mux.m.Internal)
	for i, path := range append(posts, gets...) {
		method := "POST"
		if slices.Contains(gets, path) {
			method = "GET"
		}
		req := httptest.NewRequest(method, path, strings.NewReader(form.Encode()))
		req.Host = "localhost:8081"
		req.Header.Set("Sec-Fetch-Site", "same-origin")
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code != 401 {
			t.Errorf("%s %s without credentials: %d", method, path, rec.Code)
		}
		if i%4 != 0 {
			continue // a few wrong passwords are enough, and more would empty the failure bucket
		}
		req = httptest.NewRequest(method, path, strings.NewReader(form.Encode()))
		req.Host = "localhost:8081"
		req.Header.Set("Sec-Fetch-Site", "same-origin")
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		req.Header.Set("Authorization", basic("owner", "wrong-password"))
		rec = httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code != 401 {
			t.Errorf("%s %s with a wrong password: %d", method, path, rec.Code)
		}
	}

	if got := e.str(`SELECT count(*)::text FROM extracted_facts WHERE review_decision IS NOT NULL`); got != "0" {
		t.Errorf("refused requests decided %s facts", got)
	}
	if got := e.str(`SELECT count(*)::text FROM conflicts WHERE status <> 'open'`); got != "0" {
		t.Errorf("refused requests resolved %s conflicts", got)
	}
	if got := e.str(`SELECT string_agg(name || ':' || lifecycle || ':' || status, ',' ORDER BY id) FROM card_products WHERE issuer_id = 'northwind'`); got != "Northwind Classic:listed:active,Northwind Classic Plus:candidate:active,Northwind Gold:candidate:active,Northwind Plain:candidate:active" {
		t.Errorf("refused requests changed cards: %s", got)
	}
	if got := e.str(`SELECT status FROM senders WHERE id = 'ZZTEST'`); got != "unverified" || e.ledgerKinds() != "" {
		t.Errorf("refused requests changed the sender (%s) or the ledger", got)
	}

	// With the password, the same request goes through.
	req := httptest.NewRequest("GET", "/discovered", nil)
	req.Host = "localhost:8081"
	req.Header.Set("Authorization", basic("owner", testReviewPassword))
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != 200 {
		t.Errorf("GET /discovered with the password: %d", rec.Code)
	}
}

// The filters list only the cards they name, and a form sent from a filtered
// page returns to it, at the card it was about.
func TestDiscoveredFilterAndReturn(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	for show, want := range map[string]string{"ready": "nw-gold", "network": "nw-plain", "check": "nw-classic nw-classic-plus"} {
		var got []string
		for _, m := range regexp.MustCompile(`<tr id="c-([a-z-]+)"`).FindAllStringSubmatch(e.get("/discovered?show="+show).Body, -1) {
			got = append(got, m[1])
		}
		if strings.Join(got, " ") != want {
			t.Errorf("show=%s lists %v, want %s", show, got, want)
		}
	}
	contains(t, e.get("/discovered?show=network"), "<b>5</b> cards and banks wait",
		`action="/discovered/products/nw-plain/confirm?show=network"`)
	if r := e.get("/discovered?show=x"); r.Code != 400 {
		t.Errorf("unknown filter: %d", r.Code)
	}
	r := e.post("/discovered/products/nw-plain/confirm?show=network", url.Values{"network": {"rupay"}})
	if r.Loc != "/discovered?did=nw-plain&msg=disc_confirmed&open=northwind&show=network#c-nw-plain" {
		t.Errorf("returned to %s", r.Loc)
	}
	// A value that is no filter is not copied into the address.
	if r := e.post("/discovered/products/nw-gold/reject?show=//evil.example", nil); r.Loc != "/discovered?did=nw-gold&msg=disc_rejected&open=northwind#c-nw-gold" {
		t.Errorf("returned to %s", r.Loc)
	}
	// The rejected card is gone from the list; its anchor stays where it was.
	contains(t, e.get("/discovered?open=northwind"), `<span class="at" id="c-nw-gold"></span>`)
}

// A bank whose cards all left the filter keeps its place, and a bank that waits
// can be confirmed from every filter.
func TestDiscoveredFilterKeepsThePlaceAndTheBankButton(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.exec(`UPDATE card_products SET network = NULL WHERE id = 'nw-gold'`)
	contains(t, e.get("/discovered?show=network"), "Confirm bank only", "Reject bank")
	e.exec(`UPDATE card_products SET network = 'visa' WHERE id IN ('nw-gold', 'nw-plain')`)
	contains(t, e.get("/discovered?show=network"), "Nothing waiting here", `<span class="at" id="i-northwind"></span>`,
		`<span class="at" id="c-nw-plain"></span>`)
	// The duplicate is decided first, then Confirm is offered, with the network when it is missing.
	e.exec(`UPDATE card_products SET network = NULL WHERE id = 'nw-classic-plus'`)
	confirm := `action="/discovered/products/nw-classic-plus/confirm"`
	r := e.get("/discovered?open=northwind")
	contains(t, r, "<code>nw-classic</code>. Say whether it is the same card first.")
	if strings.Contains(r.Body, confirm) {
		t.Error("Confirm is offered on an undecided duplicate")
	}
	e.post("/discovered/products/nw-classic-plus/edit", url.Values{"not_duplicate": {"1"}})
	contains(t, e.get("/discovered?open=northwind"), confirm, `aria-label="Network of Northwind Classic Plus"`)
}
