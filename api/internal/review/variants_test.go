package review

import (
	"net/url"
	"strings"
	"testing"
)

// The cases of scraper/tests/discover/test_networks.py, test_variant_key: the
// page groups rows by the rule discover proposes them by.
func TestVariantKey(t *testing.T) {
	for name, want := range map[string]string{
		"Northwind Platinum Credit Card":           "platinum",
		"Northwind Bank RuPay Platinum Debit Card": "platinum",
		"PLATINUM Master Card":                     "platinum",
		"Visa Platinum Business Debit Card":        "platinum business",
		"American Express Gold & Go Card":          "gold and go",
		"RuPay Debit Card":                         "",
		"Debit Card":                               "",
	} {
		if got := variantKey(name, "Northwind", "Northwind Bank"); got != want {
			t.Errorf("variantKey(%q) = %q, want %q", name, got, want)
		}
	}
}

// seedVariants adds one card on three networks: Visa listed, RuPay proposed
// from the card's own page, Mastercard found under a name that says so.
func (e *env) seedVariants() {
	e.seedDiscovered()
	e.exec(`INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, co_brand, lifecycle) VALUES
	  ('nw-jade-credit', 'northwind', 'Northwind Jade Card', 'Jade', 'credit', 'visa', NULL, 'listed'),
	  ('nw-jade-credit-rupay', 'northwind', 'Northwind Jade Card', 'Jade', 'credit', 'rupay', 'Kettle <b>Cafe</b>', 'candidate'),
	  ('nw-mastercard-jade-credit', 'northwind', 'Mastercard Jade Card', 'Jade', 'credit', 'mastercard', NULL, 'candidate'),
	  ('nw-jade-debit', 'northwind', 'Northwind Jade Debit Card', 'Jade', 'debit', 'rupay', NULL, 'candidate')`)
	e.addFact(2, "card_product", "nw-jade-credit-rupay", "identity",
		`{"issuer_id":"northwind","name":"Northwind Jade Card","kind":"credit","network":"rupay","product_url":null,
		  "network_quote":"On Visa <i>and</i> RuPay","network_url":"https://northwind.example/cards/jade"}`, "conflict", "On Visa <i>and</i> RuPay")
	e.addFact(2, "card_product", "nw-mastercard-jade-credit", "identity",
		`{"issuer_id":"northwind","name":"Mastercard Jade Card","kind":"credit","network":"mastercard"}`, "conflict", "Mastercard Jade Card")
	e.addFact(2, "card_product", "nw-jade-debit", "identity",
		`{"issuer_id":"northwind","name":"Northwind Jade Debit Card","kind":"debit","network":"rupay"}`, "conflict", "Northwind Jade Debit Card")
}

func TestDiscoveredShowsNetworkCoBrandAndVariants(t *testing.T) {
	e := newEnv(t)
	e.seedVariants()
	r := e.get("/discovered?open=northwind")
	contains(t, r,
		`One card, several networks: Northwind Jade Card <span class="muted">2 below; already in the catalog: Northwind Jade Card, Visa</span>`,
		"<b>RuPay</b>", "On Visa &lt;i&gt;and&lt;/i&gt; RuPay", `href="https://northwind.example/cards/jade"`,
		"<b>Mastercard</b>", "in the card's name", "Kettle &lt;b&gt;Cafe&lt;/b&gt;", "none stated",
		"stating line not recorded", "not stated", "Set network and confirm")
	if n := strings.Count(r.Body, "One card, several networks"); n != 1 {
		t.Errorf("%d groups, want 1: a debit card is not a variant of a credit card", n)
	}
	// The variants stand together, whatever their names sort between.
	_, group, _ := strings.Cut(r.Body, "One card, several networks")
	first, second := strings.Index(group, "<code>nw-jade-credit-rupay</code>"), strings.Index(group, "<code>nw-mastercard-jade-credit</code>")
	if first < 0 || second < 0 || strings.Contains(group[min(first, second):max(first, second)], "<code>nw-jade-debit</code>") {
		t.Errorf("variants are not adjacent (%d, %d)", first, second)
	}

	// Renamed, a variant stays with its base; bulk confirm takes each variant.
	e.post("/discovered/products/nw-jade-credit-rupay/edit", url.Values{"name": {"Northwind Emerald"}})
	contains(t, e.get("/discovered?open=northwind"), "2 below; already in the catalog")
	if r := e.post("/discovered/issuers/northwind/confirm-all", e.confirmAllForm("northwind")); !strings.Contains(r.Loc, "confirmed=4") {
		t.Errorf("confirm-all: %d %s", r.Code, r.Loc)
	}
	if e.identity("nw-jade-credit-rupay") != "approved" || e.identity("nw-mastercard-jade-credit") != "approved" {
		t.Error("a variant was not confirmed in bulk")
	}
}

// The line a document states a network in stands with the name of the document (P85).
func TestDiscoveredNamesTheDocumentOfANetwork(t *testing.T) {
	const terms = "https://northwind.example/content/dam/cards/credit-cards/jade-card/pdfs/most-important-terms.pdf"
	e := newEnv(t)
	e.seedVariants()
	e.exec(`UPDATE extracted_facts SET value = value || jsonb_build_object('network_url', $1::text) WHERE entity_id = 'nw-jade-credit-rupay'`, terms)
	link := `<span class="row">in its document <a href="` + terms + `" target="_blank" rel="noreferrer noopener">Link of document</a> <span class="muted">PDF</span></span>`

	// Nobody's document, or another card's: the address alone.
	hasNot(t, "nw-jade-credit-rupay", e.row("nw-jade-credit-rupay", "?open=northwind"), "in its document")
	// The variant's documents are those of the card it was made from.
	e.addPage("nw-jade-credit", terms, "document", "pdf", true)
	has(t, "nw-jade-credit-rupay", e.row("nw-jade-credit-rupay", "?open=northwind"), "On Visa &lt;i&gt;and&lt;/i&gt; RuPay", link)
}

func TestDiscoveredSetNetworkAndConfirm(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.exec(`UPDATE extracted_facts SET status_reason = 'network_unknown' WHERE entity_id = 'nw-plain'`)
	confirm := func(product, network string) resp {
		return e.post("/discovered/products/"+product+"/confirm", url.Values{"network": {network}})
	}
	if r := confirm("nw-plain", ""); r.Code != 409 {
		t.Errorf("confirm with no network: %d", r.Code)
	}
	if r := confirm("nw-plain", "discover"); r.Code != 400 {
		t.Errorf("confirm with a network the catalog does not have: %d", r.Code)
	}
	// A card that may not be confirmed keeps its network too.
	if r := confirm("nw-classic-plus", "rupay"); r.Code != 409 {
		t.Errorf("confirm a flagged card: %d", r.Code)
	}
	if got := e.str(`SELECT network FROM card_products WHERE id = 'nw-classic-plus'`); got != "visa" || e.ledgerKinds() != "" {
		t.Errorf("a refused confirm changed the card: %s, ledger %q", got, e.ledgerKinds())
	}
	if r := confirm("nw-plain", "rupay"); r.Code != 303 || !strings.Contains(r.Loc, "msg=disc_confirmed") {
		t.Fatalf("set and confirm: %d %s", r.Code, r.Body)
	}
	if got := e.str(`SELECT network || ' ' || lifecycle FROM card_products WHERE id = 'nw-plain'`); got != "rupay candidate" || e.identity("nw-plain") != "approved" {
		t.Errorf("after set and confirm: %s %s", got, e.identity("nw-plain"))
	}
	if got := e.str(`SELECT status_reason FROM extracted_facts WHERE entity_id = 'nw-plain'`); got != "<null>" {
		t.Errorf("status_reason: %s", got)
	}
	if got := e.ledgerKinds(); got != "owner_confirmed nw-plain" {
		t.Errorf("ledger: %s", got)
	}
	contains(t, e.get("/discovered?open=northwind"), "set by you")

	// The same name on the same network is one card.
	e.exec(`INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, lifecycle)
	  VALUES ('nw-gold-2', 'northwind', 'Northwind Gold', 'Gold', 'credit', 'candidate')`)
	e.addFact(2, "card_product", "nw-gold-2", "identity", `{"issuer_id":"northwind","name":"Northwind Gold"}`, "conflict", "Northwind Gold")
	if r := confirm("nw-gold-2", "visa"); r.Code != 409 || e.identity("nw-gold-2") != "none" {
		t.Errorf("a second Gold on Visa: %d %s", r.Code, e.identity("nw-gold-2"))
	}
}
