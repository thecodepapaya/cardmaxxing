package review

import (
	"net/url"
	"os"
	"strings"
	"testing"
)

// The hold on a card with no page or document of its own (server-interfaces.md 3.5, P63).

const noTermsHold = "Cannot confirm yet: no page with its terms or benefits was read yet."

// row is the HTML of one card's row.
func (e *env) row(card, query string) string {
	e.t.Helper()
	_, rest, ok := strings.Cut(e.get("/discovered"+query).Body, `<tr id="c-`+card+`">`)
	if !ok {
		e.t.Fatalf("no row of %s in %q", card, query)
	}
	row, _, _ := strings.Cut(rest, "</tr>")
	return row
}

func TestCardWithoutTermsIsOnHold(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.addCards(1)
	e.dropPages("nw-gold", "nw-plain")
	e.exec(`UPDATE card_products SET product_url = NULL WHERE id = 'nw-gold'`)

	page := e.get("/discovered?open=northwind")
	contains(t, page, "On hold: no terms page (2)", "Ready to confirm (1)", "Needs a network (1)", "Confirm the bank and 1 card<")
	gold := e.row("nw-gold", "?open=northwind")
	has(t, "nw-gold", gold, noTermsHold, `<span class="row warn">no terms or benefits page yet</span>`, "Reject", "Edit")
	hasNot(t, "nw-gold", gold, "/nw-gold/confirm", "network unknown", "own page")
	// Held for both reasons: both are said, and the network can be set meanwhile.
	plain := e.row("nw-plain", "?open=northwind")
	has(t, "nw-plain", plain, noTermsHold, "Cannot confirm yet: network unknown: set it first.", ">Set network</button>")
	hasNot(t, "nw-plain", plain, "/nw-plain/confirm", "Set network and confirm")

	for show, want := range map[string]string{"terms": "nw-gold nw-plain", "network": "nw-plain", "ready": "nw-x-000"} {
		if got := rows(e.get("/discovered?show=" + show)); got != want {
			t.Errorf("show=%s lists %q, want %q", show, got, want)
		}
	}

	// Refused on a direct POST, whatever the form says, and nothing is kept of it.
	for card, want := range map[string][]string{
		"nw-gold":  {"card nw-gold cannot be confirmed yet: no page with its terms or benefits was read yet"},
		"nw-plain": {"card nw-plain cannot be confirmed yet: no page with its terms or benefits was read yet", "network unknown"},
	} {
		r := e.post("/discovered/products/"+card+"/confirm", nil)
		if r.Code != 409 || e.identity(card) != "none" {
			t.Errorf("confirm %s: %d %s", card, r.Code, e.identity(card))
		}
		contains(t, r, want...)
	}
	r := e.post("/discovered/products/nw-plain/confirm", url.Values{"network": {"rupay"}})
	if r.Code != 409 || e.str(`SELECT network FROM card_products WHERE id = 'nw-plain'`) != "<null>" {
		t.Errorf("network and confirm in one step on a held card: %d", r.Code)
	}

	// Out of both bulk actions, with the reason.
	r = e.selected("", url.Values{"do": {"confirm"}, "card": {"nw-gold", "nw-plain", "nw-x-000"}})
	if !strings.Contains(r.Loc, "n=1") || !strings.Contains(r.Loc, "skip=terms%3Anw-gold") || !strings.Contains(r.Loc, "skip=terms%3Anw-plain") {
		t.Errorf("selected: %d %s", r.Code, r.Loc)
	}
	contains(t, e.get(strings.SplitN(r.Loc, "#", 2)[0]), "no page with its terms or benefits was read yet")
	form := e.confirmAllForm("northwind")
	form.Add("fact", e.str(`SELECT id::text FROM extracted_facts WHERE entity_id = 'nw-gold' AND field = 'identity'`))
	if r := e.post("/discovered/issuers/northwind/confirm-all", form); r.Code != 303 || e.identity("nw-gold") != "none" {
		t.Errorf("the bank's button confirmed a held card: %d %s", r.Code, r.Loc)
	}

	// /banks counts them apart.
	contains(t, e.get("/banks"), "2 on hold: no terms page.")
	nw := e.bankRowHTML("northwind", "/banks")
	has(t, "/banks", nw, `show=terms#i-northwind">2 without terms</a>`, "on hold: no terms or benefits page")

	// A document alone is enough once it was read, and the row lists it.
	e.addPage("nw-gold", "https://northwind.example/gold-mitc.pdf", "document", "pdf", false)
	has(t, "nw-gold", e.row("nw-gold", "?open=northwind"), noTermsHold,
		`<a href="https://northwind.example/gold-mitc.pdf" target="_blank" rel="noreferrer noopener">Link of document</a> <span class="muted">PDF, not fetched yet</span>`)
	e.exec(`UPDATE sources SET last_fetched_at = now(), last_sha256 = encode(sha256(convert_to(url, 'UTF8')), 'hex') WHERE url LIKE '%gold-mitc.pdf'`)
	gold = e.row("nw-gold", "?open=northwind")
	has(t, "nw-gold", gold, `Link of document</a> <span class="muted">PDF</span>`, "/nw-gold/confirm")
	hasNot(t, "nw-gold", gold, "Cannot confirm yet", "no terms or benefits page")
	if r := e.post("/discovered/products/nw-gold/confirm", nil); r.Code != 303 || e.identity("nw-gold") != "approved" {
		t.Errorf("confirm with a document: %d %s", r.Code, e.identity("nw-gold"))
	}
}

// What counts as a page of the card, and what only looks like one.
func TestWhichPagesCount(t *testing.T) {
	const listing = "https://northwind.example/cards"
	hash := strings.Repeat("a", 64)
	for name, c := range map[string]struct {
		setup func(*env)
		state string // shown beside the link; "" for a page that counts
		none  bool   // no link at all
	}{
		"read":        {setup: func(e *env) { e.addPage("nw-gold", "https://northwind.example/g", "product", "html", true) }},
		"not fetched": {setup: func(e *env) { e.addPage("nw-gold", "https://northwind.example/g", "product", "html", false) }, state: "not fetched yet"},
		"refused": {setup: func(e *env) {
			e.addPage("nw-gold", "https://northwind.example/g", "product", "html", false)
			e.exec(`UPDATE sources SET fetch_state = 'blocked', active = false WHERE url = 'https://northwind.example/g'`)
		}, state: "refuses us"},
		"no text": {setup: func(e *env) {
			e.addPage("nw-gold", "https://northwind.example/g", "product", "html", false)
			e.exec(`INSERT INTO raw_documents (sha256, content, content_type, byte_size) VALUES (encode(sha256('scan'::bytea), 'hex'), 'scan'::bytea, 'application/pdf', 4)`)
			e.exec(`UPDATE sources SET last_fetched_at = now(), last_sha256 = encode(sha256('scan'::bytea), 'hex') WHERE url = 'https://northwind.example/g'`)
		}, state: "fetched, not read yet"},
		"leads to the listing page": {setup: func(e *env) {
			e.addPage("nw-gold", "https://northwind.example/g", "product", "html", true)
			e.exec(`INSERT INTO sources (url, tier, source_type, format, issuer_id, role, last_text_sha256) VALUES ($1, 2, 'issuer_page', 'html', 'northwind', 'index', $2)`, listing, hash)
			e.exec(`UPDATE sources SET last_text_sha256 = $1 WHERE url = 'https://northwind.example/g'`, hash)
		}, state: "shows only the bank&#39;s listing page"},
		"the listing page itself": {setup: func(e *env) {
			e.addPage("nw-gold", listing, "index", "html", true)
		}, none: true},
		"another card's document that is its own page": {setup: func(e *env) {
			e.addPage("nw-plain", "https://northwind.example/g", "document", "html", true)
			e.setPage("https://northwind.example/g", "Northwind Plain and Northwind Gold"+cardPageText)
			e.exec(`UPDATE card_products SET product_url = 'https://northwind.example/g' WHERE id = 'nw-gold'`)
		}},
	} {
		t.Run(name, func(t *testing.T) {
			e := newEnv(t)
			e.seedDiscovered()
			e.dropPages("nw-gold")
			e.exec(`UPDATE card_products SET product_url = NULL WHERE id = 'nw-gold'`)
			c.setup(e)
			row := e.row("nw-gold", "?open=northwind")
			held := c.none || c.state != ""
			if got := strings.Contains(row, noTermsHold); got != held {
				t.Errorf("on hold %v, want %v\n%s", got, held, row)
			}
			if c.state != "" {
				has(t, name, row, c.state+"</span>")
			}
			want := 303
			if held {
				want = 409
			}
			if r := e.post("/discovered/products/nw-gold/confirm", nil); r.Code != want {
				t.Errorf("confirm: %d, want %d", r.Code, want)
			}
		})
	}
}

// A card on several networks has one page, held for the card the others were made from.
func TestVariantsShareTheirCardsPage(t *testing.T) {
	e := newEnv(t)
	e.seedVariants()
	e.dropPages("nw-jade-credit-rupay", "nw-mastercard-jade-credit")
	has(t, "rupay", e.row("nw-jade-credit-rupay", "?open=northwind"), noTermsHold)
	e.addPage("nw-jade-credit", "https://northwind.example/cards/jade", "product", "html", true)
	row := e.row("nw-jade-credit-rupay", "?open=northwind")
	hasNot(t, "rupay", row, "Cannot confirm yet")
	has(t, "rupay", row, `<a href="https://northwind.example/cards/jade" target="_blank" rel="noreferrer noopener">Card&#39;s own page</a>`)
	// A card that only shares words with it has no part in that page.
	has(t, "mastercard", e.row("nw-mastercard-jade-credit", "?open=northwind"), noTermsHold)
	if r := e.post("/discovered/products/nw-jade-credit-rupay/confirm", nil); r.Code != 303 {
		t.Errorf("confirm the variant: %d", r.Code)
	}
}

// A listed card is past the question: its new name can be confirmed without a page.
func TestListedCardIsNeverOnHoldForTerms(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.addFact(2, "card_product", "td-blue", "identity", `{"issuer_id":"tidewater","name":"Tidewater Sky","network":"rupay"}`, "staging", "Tidewater Sky")
	e.dropPages("td-blue")
	hasNot(t, "td-blue", e.row("td-blue", "?open=tidewater"), "no terms or benefits page")
	if r := e.post("/discovered/products/td-blue/confirm", nil); r.Code != 303 {
		t.Errorf("confirm a new name: %d", r.Code)
	}
}

// Migration 0011: cards confirmed before the rule wait again, ready or on hold like any other.
func TestResetCardsGoThroughTheHold(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.exec(`INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, lifecycle)
	  VALUES ('td-bare', 'tidewater', 'Tidewater Bare', 'Bare', 'credit', 'visa', 'listed')`)
	e.addFact(2, "card_product", "td-bare", "identity", `{"issuer_id":"tidewater","name":"Tidewater Bare","network":"visa"}`, "published", "Tidewater Bare")
	e.dropPages("td-bare")
	e.post("/discovered/products/nw-gold/confirm", nil)
	reset, err := os.ReadFile("../../../db/migrations/0011_reset_confirmed_cards.sql")
	if err != nil {
		t.Fatal(err)
	}
	e.exec(string(reset))

	if got := rows(e.get("/discovered?show=ready")); got != "nw-gold td-blue" {
		t.Errorf("ready: %q", got)
	}
	if got := rows(e.get("/discovered?show=terms")); got != "td-bare" {
		t.Errorf("on hold: %q", got)
	}
	if e.lifecycle("nw-classic") != "listed" { // it has no identity fact: not found by discover
		t.Error("a card discover did not find was reset")
	}
	if got := e.identity("tidewater"); got != "none" || e.str(`SELECT status FROM extracted_facts WHERE entity_id = 'tidewater'`) != "published" {
		t.Error("the bank was reset too")
	}
	if got := e.ledgerKinds(); strings.Count(got, "owner_cleared") != 3 {
		t.Errorf("ledger: %s", got)
	}
	contains(t, e.get("/ledger"), "reset: a card is confirmed only after its terms or benefits page was read")
	if r := e.post("/discovered/products/td-blue/confirm", nil); r.Code != 303 {
		t.Errorf("confirm again: %d", r.Code)
	}
}

// setPage makes text the stored text of a source, as if the nightly run had read it.
func (e *env) setPage(url, text string) {
	e.t.Helper()
	e.exec(`INSERT INTO raw_documents (sha256, content, content_type, byte_size)
	  VALUES (encode(sha256(convert_to($1, 'UTF8')), 'hex'), convert_to($1, 'UTF8'), 'text/html', octet_length($1)) ON CONFLICT DO NOTHING`, text)
	e.exec(`INSERT INTO raw_document_pages (document_sha256, page_no, text)
	  VALUES (encode(sha256(convert_to($1, 'UTF8')), 'hex'), 1, $1) ON CONFLICT DO NOTHING`, text)
	e.exec(`UPDATE sources SET last_fetched_at = now(), last_sha256 = encode(sha256(convert_to($2, 'UTF8')), 'hex') WHERE url = $1`, url, text)
}

// Text that was read counts only when it says something about the card.
func TestWhatAPageMustSay(t *testing.T) {
	const page, doc = "https://northwind.example/g", "https://northwind.example/mitc.pdf"
	filler := strings.Repeat(" Use it in shops and online, at home and abroad.", 12)
	about := "Northwind Gold Credit Card. Annual fee Rs. 500. Reward points on every purchase." + filler
	mitc := "Most important terms of all credit cards. Interest, late payment charges and fees." + filler
	for name, c := range map[string]struct {
		page, doc string // "" for none
		state     string // beside the link that decides; "" when the card can be confirmed
	}{
		"about the card":                {page: about},
		"in another order and case":     {page: "The GOLD card by Northwind: annual fee, rewards." + filler},
		"an error page":                 {page: "Page not found. " + about, state: "says the page is not there"},
		"an error page, longer":         {page: "Oops! The page you are looking for does not exist. " + about, state: "says the page is not there"},
		"a login wall":                  {page: "Log in to see your offers, benefits and fees." + filler, state: "does not name this card"},
		"a block page":                  {page: "Access Denied. Northwind Gold: fees, rewards." + filler, state: "says the page is not there"},
		"a page about a kind of card":   {page: "Our travel cards. Compare fees, rewards and lounge visits." + filler, state: "does not name this card"},
		"thirty words":                  {page: "Northwind Gold Credit Card. Annual fee Rs. 500. Reward points on every purchase.", state: "has too little text"},
		"nothing but a name":            {page: "Northwind Gold Credit Card." + filler, state: "states no fees, benefits or terms"},
		"terms for all cards, linked":   {page: "Northwind Gold Credit Card." + filler, doc: mitc},
		"terms linked from a dead page": {page: "Page not found. Northwind Gold." + filler, doc: mitc, state: "does not name this card"},
		"terms that name the card":      {doc: "Terms and conditions, Northwind Gold: fees, interest." + filler},
	} {
		t.Run(name, func(t *testing.T) {
			e := newEnv(t)
			e.seedDiscovered()
			e.dropPages("nw-gold")
			e.exec(`UPDATE card_products SET product_url = NULL WHERE id = 'nw-gold'`)
			if c.page != "" {
				e.addPage("nw-gold", page, "product", "html", false)
				e.setPage(page, c.page)
			}
			if c.doc != "" {
				e.addPage("nw-gold", doc, "document", "pdf", false)
				e.setPage(doc, c.doc)
			}
			row := e.row("nw-gold", "?open=northwind")
			if got := strings.Contains(row, noTermsHold); got != (c.state != "") {
				t.Errorf("on hold %v\n%s", got, row)
			}
			want := 303
			if c.state != "" {
				want = 409
				has(t, name, row, c.state+"</span>")
			}
			if r := e.post("/discovered/products/nw-gold/confirm", nil); r.Code != want {
				t.Errorf("confirm: %d, want %d", r.Code, want)
			}
		})
	}
}

// A page read again, or a card renamed, is judged anew although texts are remembered.
func TestPagesAreJudgedByWhatTheySayNow(t *testing.T) {
	const page = "https://northwind.example/g"
	e := newEnv(t)
	e.seedDiscovered()
	e.dropPages("nw-gold")
	e.addPage("nw-gold", page, "product", "html", false)
	e.setPage(page, "Northwind Aurum Credit Card"+cardPageText)
	has(t, "before", e.row("nw-gold", "?open=northwind"), "does not name this card", noTermsHold)
	if r := e.post("/discovered/products/nw-gold/edit", url.Values{"name": {"Northwind Aurum"}}); r.Code != 303 {
		t.Fatalf("rename: %d", r.Code)
	}
	hasNot(t, "renamed", e.row("nw-gold", "?open=northwind"), noTermsHold)
	e.setPage(page, "This page is no longer available."+cardPageText)
	has(t, "gone", e.row("nw-gold", "?open=northwind"), "says the page is not there", noTermsHold)
}

func TestPrintsACardsName(t *testing.T) {
	for _, c := range []struct {
		page, name string
		want       bool
	}{
		{"Northwind Bank Regalia Gold Credit Card", "Regalia Gold Credit Card", true},
		{"Regalia Credit Card", "Regalia Gold Credit Card", false},
		{"The Goldfinch card", "Gold Card", false},
		{"MakeMyTrip Card", "Make My Trip Card", true},
		{"Women\u2019s Savings Debit Card", "Women's Savings Debit Card", true},
		{"RuPay Debit Card for all", "Northwind RuPay Debit Card", true},
		{"Our credit cards", "Northwind RuPay Debit Card", false},
	} {
		names := cardNames([]string{c.name}, "Northwind Bank", "Northwind")
		if got := len(names) == 1 && prints(foldText(c.page), names[0]); got != c.want {
			t.Errorf("%q on %q: %v, want %v (%q)", c.name, c.page, got, c.want, names)
		}
	}
}
