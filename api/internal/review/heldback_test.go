package review

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"regexp"
	"strings"
	"testing"
	"time"
)

// Undo, several cards at once, search, asking first and paging (server-interfaces.md 3.5, P48).

// addCards adds n waiting Visa cards nw-x-000... to northwind.
func (e *env) addCards(n int) {
	e.t.Helper()
	for i := range n {
		id := fmt.Sprintf("nw-x-%03d", i)
		name := fmt.Sprintf("Northwind Xenon %03d", i)
		e.exec(`INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, lifecycle)
		  VALUES ($1, 'northwind', $2, $2, 'credit', 'visa', 'candidate')`, id, name)
		e.addFact(2, "card_product", id, "identity", fmt.Sprintf(`{"issuer_id":"northwind","name":%q,"network":"visa"}`, name), "conflict", name)
	}
}

// sure is the yes a question page asks for.
func sure(t *testing.T, r resp) string {
	t.Helper()
	m := regexp.MustCompile(`name="sure" value="([0-9]+-[0-9a-f]{16})"`).FindStringSubmatch(r.Body)
	if m == nil {
		t.Fatalf("no question: %d %s", r.Code, r.Body)
	}
	return m[1]
}

func (e *env) seen() string { return e.str(`SELECT max(id)::text FROM extracted_facts`) }

func (e *env) selected(query string, form url.Values) resp {
	if form.Get("seen") == "" {
		form.Set("seen", e.seen())
	}
	return e.post("/discovered/issuers/northwind/selected"+query, form)
}

// rows are the ids of the cards a page lists.
func rows(r resp) string {
	var out []string
	for _, m := range regexp.MustCompile(`<tr id="c-([a-z0-9-]+)"`).FindAllStringSubmatch(r.Body, -1) {
		out = append(out, m[1])
	}
	return strings.Join(out, " ")
}

func (e *env) fact(product string) string {
	return e.str(`SELECT status || ' ' || coalesce(review_decision, 'undecided') || ' ' || coalesce(status_reason, '-') || ' ' || coalesce(review_note, '-')
	FROM extracted_facts WHERE entity_id = $1 AND field = 'identity' ORDER BY id DESC LIMIT 1`, product)
}

// publishRejections is what the nightly publish stage does with rejected facts.
func (e *env) publishRejections() {
	e.exec(`UPDATE extracted_facts SET status = 'rejected', status_reason = 'review_rejected'
	WHERE status IN ('staging', 'conflict') AND review_decision = 'rejected'`)
}

func TestUndoRejectedCard(t *testing.T) {
	for _, published := range []bool{false, true} {
		t.Run(fmt.Sprintf("after publish %v", published), func(t *testing.T) {
			e := newEnv(t)
			e.seedDiscovered()
			waiting := e.get("/").Body
			r := e.post("/discovered/products/nw-classic-plus/reject", url.Values{"note": {"by mistake"}})
			e.post("/discovered/products/nw-plain/reject", nil)
			// The decision can be taken back where it was made.
			contains(t, e.get(strings.SplitN(r.Loc, "#", 2)[0]), "<b>Northwind Classic Plus</b>: Card rejected",
				`action="/discovered/products/nw-classic-plus/undo"`)
			if published {
				e.publishRejections()
			}
			page := e.get("/discovered?show=rejected")
			if got := rows(page); got != "nw-classic-plus nw-plain" {
				t.Fatalf("rejected filter lists %q", got)
			}
			contains(t, page, "Rejected (2)", "Note: by mistake", "2027-01-10 15:00 IST", `action="/discovered/products/nw-plain/undo?show=rejected"`)
			if strings.Contains(page.Body, "/nw-plain/reject") || strings.Contains(page.Body, "/nw-plain/confirm") {
				t.Error("a rejected card offers an action that can only fail")
			}
			contains(t, e.get("/discovered?open=northwind"), `<a href="/discovered?open=northwind&amp;show=rejected#i-northwind">2 rejected</a>`)

			r = e.post("/discovered/products/nw-classic-plus/undo?show=rejected", nil)
			if r.Loc != "/discovered?msg=disc_undone&open=northwind&show=rejected#c-nw-classic-plus" {
				t.Fatalf("undo: %d %s %s", r.Code, r.Loc, r.Body)
			}
			// As before the rejection: a candidate whose duplicate question is open again.
			if e.lifecycle("nw-classic-plus") != "candidate" || e.fact("nw-classic-plus") != "conflict undecided needs_review -" || e.openFlags("nw-classic-plus") != "1" {
				t.Errorf("after undo: %s, %s, %s open", e.lifecycle("nw-classic-plus"), e.fact("nw-classic-plus"), e.openFlags("nw-classic-plus"))
			}
			if r := e.post("/discovered/products/nw-classic-plus/confirm", nil); r.Code != 409 {
				t.Errorf("confirm with the duplicate question open again: %d", r.Code)
			}
			// It had no conflict and no network: staging, so that reconcile asks about it.
			e.post("/discovered/products/nw-plain/undo", nil)
			if e.fact("nw-plain") != "staging undecided network_unknown -" || e.openFlags("nw-plain") != "0" {
				t.Errorf("after undo: %s, %s open", e.fact("nw-plain"), e.openFlags("nw-plain"))
			}
			if e.get("/").Body != waiting {
				t.Error("the overview differs from before the rejections")
			}
			if got := e.ledgerKinds(); got != "owner_cleared nw-classic-plus; owner_cleared nw-plain" {
				t.Errorf("ledger: %s", got)
			}
			if got := e.str(`SELECT (old_value->>'lifecycle') || '>' || (new_value->>'lifecycle') || ' ' || (old_value->>'review_decision') || '>' || coalesce(new_value->>'review_decision', 'null')
			  FROM change_ledger WHERE entity_id = 'nw-plain'`); got != "rejected>candidate rejected>null" {
				t.Errorf("ledger values: %s", got)
			}
			// The rejection wrote no row: the undo's says when it was and why.
			if got := e.str(`SELECT note || '; ' || (old_value->>'reviewed_at') FROM change_ledger WHERE entity_id = 'nw-classic-plus'`); got !=
				"taken back on the review page: rejected 2027-01-10 15:00 IST (by mistake); 2027-01-10T09:30:00Z" {
				t.Errorf("ledger note: %s", got)
			}
			// Again: nothing to take back, no further row.
			if r := e.post("/discovered/products/nw-plain/undo", nil); !strings.Contains(r.Loc, "msg=unchanged") || strings.Count(e.ledgerKinds(), ";") != 1 {
				t.Errorf("undo twice: %d %s", r.Code, r.Loc)
			}
		})
	}
}

// Discover stops reading the sitemap page of a rejected card; Undo has it read again.
func TestUndoReadsTheSitemapPageAgain(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	const base = "https://www.northwind.example/cards/"
	for _, s := range []struct{ url, card, state string }{
		{base + "gold", "nw-gold", "ok"}, {base + "gold?second", "nw-gold", "ok"}, {base + "plain", "nw-plain", "blocked"}} {
		e.exec(`INSERT INTO sources (url, tier, source_type, format, cadence, issuer_id, card_product_id, role, origin, sitemap_url, active, fetch_state)
		  VALUES ($1, 2, 'issuer_page', 'html', 'monthly', 'northwind', $2, 'product', 'discovered', 'https://www.northwind.example/sitemap.xml', false, $3)`, s.url, s.card, s.state)
	}
	e.exec(`INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, lifecycle)
	  VALUES ('nw-gold-rupay', 'northwind', 'Northwind Gold', 'Gold', 'credit', 'rupay', 'rejected')`)
	e.exec(`UPDATE card_products SET lifecycle = 'rejected', product_url = $1 WHERE id = 'nw-gold'`, base+"gold")
	e.exec(`UPDATE card_products SET lifecycle = 'rejected', product_url = $1 WHERE id = 'nw-plain'`, base+"plain")
	active := func() string {
		return e.str(`SELECT coalesce(string_agg(replace(url, $1, ''), ',' ORDER BY url), '') FROM sources WHERE sitemap_url IS NOT NULL AND active`, base)
	}
	e.post("/discovered/products/nw-plain/undo", nil)
	if active() != "" {
		t.Errorf("a page the bank blocks was switched on: %s", active())
	}
	for _, id := range []string{"nw-gold-rupay", "nw-gold"} { // a variant reads the page of the card it hangs off
		e.exec(`UPDATE sources SET active = false WHERE sitemap_url IS NOT NULL`)
		e.post("/discovered/products/"+id+"/undo", nil)
		if active() != "gold" {
			t.Errorf("after undo of %s: %q active", id, active())
		}
	}
}

func TestUndoSameCardTakesTheAliasBack(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	aliases := func() string {
		return e.str(`SELECT array_to_string(aliases, ',') FROM card_products WHERE id = 'nw-classic'`)
	}
	same := url.Values{"same_as": {"nw-classic"}}
	e.post("/discovered/products/nw-classic-plus/edit", same)
	contains(t, e.get("/discovered?show=rejected"), "Note: same card as nw-classic")
	e.post("/discovered/products/nw-classic-plus/undo", nil)
	if e.lifecycle("nw-classic-plus") != "candidate" || aliases() != "" {
		t.Errorf("after undo: %s, aliases %q", e.lifecycle("nw-classic-plus"), aliases())
	}
	if got := e.ledgerKinds(); got != "owner_rejected nw-classic-plus; owner_confirmed nw-classic; owner_cleared nw-classic; owner_cleared nw-classic-plus" {
		t.Errorf("ledger: %s", got)
	}
	// A plain rejection later is not taken for "the same card", and an alias that was there before stays.
	e.exec(`UPDATE card_products SET aliases = '{Northwind Classic Plus}' WHERE id = 'nw-classic'`)
	e.post("/discovered/products/nw-classic-plus/reject", nil)
	e.post("/discovered/products/nw-classic-plus/undo", nil)
	e.post("/discovered/products/nw-classic-plus/edit", same)
	e.post("/discovered/products/nw-classic-plus/undo", nil)
	if aliases() != "Northwind Classic Plus" {
		t.Errorf("an alias the decision did not add was removed: %q", aliases())
	}
}

// A confirmation can be taken back until publish has listed the card.
func TestUndoConfirmation(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.post("/discovered/products/nw-gold/confirm", nil)
	page := e.get("/discovered?show=confirmed")
	contains(t, page, "Confirmed, not published yet (1)", `action="/discovered/products/nw-gold/undo?show=confirmed"`)
	if rows(page) != "nw-gold" {
		t.Errorf("confirmed filter lists %q", rows(page))
	}
	e.post("/discovered/products/nw-gold/undo", nil)
	if e.fact("nw-gold") != "conflict undecided needs_review -" || e.openFlags("nw-gold") != "1" || e.ledgerKinds() != "owner_cleared nw-gold" {
		t.Errorf("after undo: %s, %s open, ledger %s", e.fact("nw-gold"), e.openFlags("nw-gold"), e.ledgerKinds())
	}
	if r := e.post("/discovered/products/td-blue/undo", nil); r.Code != 409 || e.lifecycle("td-blue") != "listed" {
		t.Errorf("undo of a published card: %d %s", r.Code, e.lifecycle("td-blue"))
	}
	if got := e.str(`SELECT status FROM extracted_facts WHERE entity_id = 'td-blue'`); got != "published" {
		t.Errorf("published fact is %s", got)
	}
}

// The refused new name of a listed card is found and taken back; the card stays listed.
func TestUndoRefusedNameOfAListedCard(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.addFact(2, "card_product", "td-blue", "identity", `{"name":"Tidewater Azure"}`, "conflict", "Tidewater Azure")
	e.post("/discovered/products/td-blue/reject", nil)
	e.publishRejections()
	contains(t, e.get("/discovered?show=rejected"), "new name rejected", "The page prints it as <b>Tidewater Azure</b>")
	e.post("/discovered/products/td-blue/undo", nil)
	if e.lifecycle("td-blue") != "listed" || !strings.HasPrefix(e.fact("td-blue"), "staging undecided") {
		t.Errorf("after undo: %s, %s", e.lifecycle("td-blue"), e.fact("td-blue"))
	}
}

func TestUndoBank(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	for _, action := range []string{"reject", "confirm"} {
		show := map[string]string{"reject": "rejected", "confirm": "confirmed"}[action]
		r := e.post("/discovered/issuers/northwind/"+action, nil)
		contains(t, e.get(strings.SplitN(r.Loc, "#", 2)[0]), `<form method="post" action="/discovered/issuers/northwind/undo"><button type="submit">Undo</button>`)
		contains(t, e.get("/discovered?show="+show), `id="i-northwind"`, "Undo: the bank waits again")
		if action == "reject" {
			e.publishRejections()
		}
		if r := e.post("/discovered/issuers/northwind/undo?show="+show, nil); r.Code != 303 || !strings.Contains(r.Loc, "msg=disc_issuer_undone") {
			t.Fatalf("undo %s: %d %s", action, r.Code, r.Body)
		}
		if e.fact("northwind") != "conflict undecided needs_review -" || e.openFlags("northwind") != "1" {
			t.Errorf("undo %s: %s, %s open", action, e.fact("northwind"), e.openFlags("northwind"))
		}
	}
	if got := e.ledgerKinds(); got != "owner_cleared northwind; owner_cleared northwind" {
		t.Errorf("ledger: %s", got)
	}
	if r := e.post("/discovered/issuers/tidewater/undo", nil); !strings.Contains(r.Loc, "msg=unchanged") {
		t.Errorf("undo of a published bank: %d %s", r.Code, r.Loc)
	}
	if r := e.post("/discovered/issuers/nope/undo", nil); r.Code != 404 {
		t.Errorf("missing bank: %d", r.Code)
	}
}

// Every reason a ticked card is skipped, and that the others are done.
func TestSelectedConfirmSkipsAndSaysWhy(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.addCards(3)
	e.exec(`UPDATE card_products SET lifecycle = 'rejected' WHERE id = 'nw-x-002'`)
	e.exec(`INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, lifecycle)
	  VALUES ('nw-empty', 'northwind', 'Northwind Empty', 'Empty', 'credit', 'visa', 'candidate')`)
	e.addPage("nw-empty", "https://pages.test/nw-empty", "product", "html", true)
	e.exec(`INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, lifecycle) VALUES
	  ('nw-map', 'northwind', 'Northwind Map', 'Map', 'credit', 'visa', 'candidate'),
	  ('nw-name', 'northwind', 'Northwind Name', 'Name', 'credit', 'visa', 'candidate')`)
	e.addFact(2, "card_product", "nw-map", "identity", `{"name":"Northwind Map","network":"visa","sitemap_url":"https://www.northwind.example/sitemap.xml"}`, "conflict", "Northwind Map")
	e.addFact(2, "card_product", "nw-name", "identity", `{"name":"Northwind Name","network":"visa","name_check":"name"}`, "conflict", "Northwind Name")
	seen := e.seen()
	e.addFact(2, "card_product", "nw-x-001", "identity", `{"name":"Northwind Xenon One"}`, "staging", "late")
	r := e.selected("?show=ready", url.Values{"do": {"confirm"}, "seen": {seen}, "network": {"amex"}, "card": {"nw-map", "nw-name", "nw-gold", "nw-gold", "nw-x-000", "nw-x-001",
		"nw-x-002", "nw-plain", "nw-classic-plus", "nw-classic", "nw-empty", "td-blue", "no-such-card"}})
	if r.Code != 303 || !strings.HasPrefix(r.Loc, "/discovered?do=confirm&left=8&msg=bulk_cards&n=2&open=northwind&show=ready&skip=") || !strings.HasSuffix(r.Loc, "#i-northwind") {
		t.Fatalf("selected: %d %s %s", r.Code, r.Loc, r.Body)
	}
	page := e.get("/discovered?open=northwind&" + strings.SplitN(strings.SplitN(r.Loc, "?", 2)[1], "#", 2)[0])
	contains(t, page, "2 confirmed, 8 left as they were.",
		"<b>Northwind Classic Plus</b>: possible duplicate", "<b>Northwind Classic</b>: no longer on the bank", "<b>Northwind Plain</b>: no network yet",
		"<b>Northwind Xenon 001</b>: found or changed after", "<b>Northwind Xenon 002</b>: rejected", "<b>Northwind Empty</b>: not found on a page yet",
		"<b>Northwind Map</b>: known only from the bank&#39;s sitemap", "<b>Northwind Name</b>: name not settled")
	for id, want := range map[string]string{"nw-gold": "approved", "nw-x-000": "approved", "nw-x-001": "none", "nw-x-002": "none", "nw-plain": "none",
		"nw-classic-plus": "none", "td-blue": "none"} {
		if got := e.identity(id); got != want {
			t.Errorf("%s: %s, want %s", id, got, want)
		}
	}
	// The network field belongs to one card's form and is not applied to several.
	if got := e.str(`SELECT string_agg(DISTINCT network, ',') FROM card_products WHERE id IN ('nw-gold', 'nw-x-000')`); got != "visa" {
		t.Errorf("networks: %s", got)
	}
	if r := e.selected("", url.Values{"do": {"confirm"}, "card": {"nw-gold"}}); !strings.Contains(r.Loc, "skip=same%3Anw-gold") {
		t.Errorf("confirmed twice: %s", r.Loc)
	}
	if got := e.ledgerKinds(); got != "" {
		t.Errorf("ledger: %s (a confirmation is recorded by publish)", got)
	}
}

func TestSelectedNetworkRejectUndo(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.addCards(1)
	e.exec(`INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, lifecycle)
	  VALUES ('nw-plain-2', 'northwind', 'Northwind Plain', 'Plain', 'credit', 'rupay', 'candidate')`)
	e.exec(`INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, lifecycle) VALUES
	  ('nw-bare', 'northwind', 'Northwind Bare', 'Bare', 'credit', 'candidate')`)
	r := e.selected("", url.Values{"do": {"network"}, "set_network": {"rupay"}, "card": {"nw-plain", "nw-bare", "nw-gold"}})
	if r.Code != 303 || !strings.Contains(r.Loc, "n=1") || !strings.Contains(r.Loc, "skip=hasnet%3Anw-gold") || !strings.Contains(r.Loc, "skip=taken%3Anw-plain") {
		t.Fatalf("network: %d %s %s", r.Code, r.Loc, r.Body)
	}
	if got := e.str(`SELECT string_agg(id || ' ' || coalesce(network, '-'), ', ' ORDER BY id) FROM card_products WHERE id IN ('nw-bare', 'nw-gold', 'nw-plain')`); got != "nw-bare rupay, nw-gold visa, nw-plain -" {
		t.Errorf("networks: %s", got)
	}
	// A listed card has nothing to reject; one ledger row per card where the single action writes one.
	r = e.selected("", url.Values{"do": {"reject"}, "card": {"nw-gold", "nw-bare", "nw-classic"}})
	if !strings.Contains(r.Loc, "n=2") || !strings.Contains(r.Loc, "skip=listed%3Anw-classic") {
		t.Errorf("reject: %s", r.Loc)
	}
	r = e.selected("?show=rejected", url.Values{"do": {"undo"}, "all": {"1"}})
	if !strings.Contains(r.Loc, "n=2") || e.lifecycle("nw-gold") != "candidate" || e.lifecycle("nw-bare") != "candidate" {
		t.Errorf("undo: %s", r.Loc)
	}
	if r := e.selected("", url.Values{"do": {"undo"}, "card": {"nw-classic"}}); !strings.Contains(r.Loc, "skip=published%3Anw-classic") {
		t.Errorf("undo a published card: %s", r.Loc)
	}
	if got := e.ledgerKinds(); got != "owner_confirmed nw-bare; owner_cleared nw-bare; owner_cleared nw-gold" {
		t.Errorf("ledger: %s", got)
	}
	for name, form := range map[string]url.Values{
		"nothing ticked": {"do": {"confirm"}}, "unknown action": {"do": {"publish"}, "card": {"nw-gold"}}, "no network": {"do": {"network"}, "card": {"nw-gold"}},
		"bad network": {"do": {"network"}, "set_network": {"x"}, "card": {"nw-gold"}}, "bad seen": {"do": {"confirm"}, "card": {"nw-gold"}, "seen": {"x"}},
	} {
		if r := e.selected("", form); r.Code != 400 {
			t.Errorf("%s: %d", name, r.Code)
		}
	}
	if r := e.post("/discovered/issuers/nope/selected", url.Values{"do": {"confirm"}, "card": {"x"}, "seen": {"1"}}); r.Code != 404 {
		t.Errorf("missing bank: %d", r.Code)
	}
}

// "All listed here" is the cards of this bank in this view, and more than a
// handful is asked about, listing exactly what would happen.
func TestSelectedAllAsksFirst(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.addCards(8)
	const at = "?q=xenon&show=ready"
	page := e.get("/discovered" + at)
	contains(t, page, "All 8 cards listed here", `action="/discovered/issuers/northwind/selected?q=xenon&amp;show=ready"`, `form="t-northwind"`)
	approved := func() string {
		return e.str(`SELECT count(*)::text FROM extracted_facts WHERE review_decision = 'approved'`)
	}
	form := url.Values{"do": {"confirm"}, "all": {"1"}, "note": {`"><b>x`}}
	ask := e.selected(at, form)
	if ask.Code != 200 || approved() != "0" {
		t.Fatalf("not asked: %d, %s approved", ask.Code, approved())
	}
	contains(t, ask, "Confirm 8 cards of Northwind Bank?", "Nothing has changed yet", "<li>Northwind Xenon 007, Visa</li>",
		`name="all" value="1"`, `name="note" value="&#34;&gt;&lt;b&gt;x"`, `href="/discovered?open=northwind&amp;q=xenon&amp;show=ready#i-northwind"`)
	// One was decided meanwhile: 8 is no longer the number, so it asks again.
	e.post("/discovered/products/nw-x-000/reject", nil)
	form.Set("sure", sure(t, ask))
	ask = e.selected(at, form)
	contains(t, ask, "Confirm 7 cards of Northwind Bank?", "The list changed since you were asked")
	// As many cards, but another one: a yes is to the rows that were listed, not to their number.
	form.Set("sure", sure(t, ask))
	e.exec(`UPDATE card_products SET network = NULL WHERE id = 'nw-x-001'`)
	e.post("/discovered/products/nw-x-000/undo", nil)
	if ask = e.selected(at, form); ask.Code != 200 || approved() != "0" {
		t.Fatalf("a yes to other rows was taken: %d, %s approved", ask.Code, approved())
	}
	contains(t, ask, "Confirm 7 cards of Northwind Bank?", "Northwind Xenon 000")
	form.Set("sure", sure(t, ask))
	// Nor to another action, or outside the filter.
	for name, r := range map[string]resp{
		"reject":     e.selected(at, url.Values{"do": {"reject"}, "all": {"1"}, "sure": form["sure"]}),
		"bad filter": e.selected("?show=bogus", form),
	} {
		if r.Code == 303 || approved() != "0" || e.lifecycle("nw-x-003") != "candidate" {
			t.Errorf("%s with that yes: %d", name, r.Code)
		}
	}
	if r := e.selected(at, form); r.Code != 303 || approved() != "7" || e.identity("nw-gold") != "none" || e.identity("northwind") != "none" {
		t.Errorf("confirmed: %d, %s approved, gold %s", r.Code, approved(), e.identity("nw-gold"))
	}
}

func TestConfirmAllAsksAboveAHandful(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.addCards(8)
	form := e.confirmAllForm("northwind")
	ask := e.post("/discovered/issuers/northwind/confirm-all?show=ready", form)
	if ask.Code != 200 || e.identity("northwind") != "none" || e.identity("nw-gold") != "none" {
		t.Fatalf("confirm-all: %d, bank %s", ask.Code, e.identity("northwind"))
	}
	contains(t, ask, "Confirm 9 cards of Northwind Bank?", "The bank itself is confirmed too.", "<b>Northwind Plain</b>: no network yet",
		`action="/discovered/issuers/northwind/confirm-all?show=ready"`, `name="fact" value="`+form["fact"][0]+`"`)
	form.Set("sure", sure(t, ask))
	if r := e.post("/discovered/issuers/northwind/confirm-all", form); r.Code != 303 || !strings.Contains(r.Loc, "confirmed=9") {
		t.Errorf("confirm-all: %d %s", r.Code, r.Loc)
	}
}

func TestCardSearch(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.exec(`INSERT INTO issuers (id, name, short_name) VALUES ('lakeshore', 'Lakeshore 100% Bank', 'Lakeshore')`)
	e.exec(`INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, lifecycle) VALUES
	  ('ls-gold', 'lakeshore', 'Lakeshore Gold', 'Gold', 'credit', 'visa', 'candidate')`)
	for q, want := range map[string]string{
		"gold": "ls-gold nw-gold", "GOLD northwind": "nw-gold", "nw-plain": "nw-plain", "lakeshore": "ls-gold", "100%": "ls-gold",
		"%": "ls-gold", "_": "", "zzz": "", "' OR 1=1 --": "", "  gold \t ": "ls-gold nw-gold",
	} {
		r := e.get("/discovered?q=" + url.QueryEscape(q))
		if got := rows(r); r.Code != 200 || got != want {
			t.Errorf("q=%q lists %q, want %q (%d)", q, got, want, r.Code)
		}
	}
	page := e.get("/discovered?q=gold&show=ready")
	contains(t, page, `<details id="i-northwind" open`, "Ready to confirm (1)", "Needs a closer look (1)", `value="gold"`,
		`href="/discovered?q=gold&amp;show=network"`, `<a class="btn" href="/discovered?show=ready">Clear</a>`, "<b>6</b> cards and banks wait")
	// A search also finds listed cards: they have nothing to reject.
	if b := e.get("/discovered?q=td-blue"); rows(b) != "td-blue" || strings.Contains(b.Body, "/td-blue/reject") {
		t.Errorf("a published card offers a rejection that can only fail: %s", rows(b))
	}
	// The bulk button covers only what the search shows.
	contains(t, e.get("/discovered?q=northwind+gold"), "Confirm the bank and 1 card<")
	contains(t, e.get("/discovered?q=zzz"), "Nothing here matches “zzz”", "clear the search")
	if r := e.post("/discovered/products/nw-gold/confirm?q=gold%26x&show=ready", nil); r.Loc != "/discovered?did=nw-gold&msg=disc_confirmed&open=northwind&q=gold%26x&show=ready#c-nw-gold" {
		t.Errorf("returned to %s", r.Loc)
	}
	// Banks: by bank, or by a card, which opens the bank.
	contains(t, e.get("/banks?q=tidewater&sort=name"), `id="b-tidewater"`, "1 bank matches", `href="/banks?sort=cards&amp;q=tidewater"`)
	if b := e.get("/banks?q=nw-gold").Body; strings.Contains(b, `id="b-tidewater"`) || !strings.Contains(b, "<details open><summary>4 cards") {
		t.Error("a search for a card does not show its bank alone, opened")
	}
	contains(t, e.get("/banks?q=zzz"), "No bank or card matches “zzz”")
}

// What is typed in a search is escaped, cut and cleaned, and never followed.
func TestHostileSearch(t *testing.T) {
	e := newEnvWith(t, publicCfg())
	e.seedDiscovered()
	e.exec(`INSERT INTO senders (id, display_name, status) VALUES ('ZZTEST', 'ZZTEST', 'unverified')`)
	for _, v := range []string{`"><script>alert(1)</script>`, "a\r\nSet-Cookie: x=1", "//evil.example", "\x00\xff\xfe", strings.Repeat("é", 5000), "'; DROP TABLE senders; --", "\u202egold"} {
		q := url.QueryEscape(v)
		for _, p := range []string{"/discovered?q=", "/discovered?show=rejected&q=", "/banks?q=", "/senders?page=2&q="} {
			rec := e.public("GET", publicBase+p+q, nil, signedIn(nil))
			body := rec.Body.String()
			if rec.Code != 200 || strings.Contains(body, "<script") || strings.Contains(body, `href="//evil`) || strings.Contains(body, `action="//evil`) || strings.Contains(body, "\u202e") || strings.Contains(body, strings.Repeat("é", 81)) {
				t.Errorf("%s%.40s: %d or printed raw", p, q, rec.Code)
			}
			checkSecurityHeaders(t, p, rec.Header())
		}
		same := map[string]string{"Origin": "https://" + publicHost, "Sec-Fetch-Site": "same-origin"}
		for _, p := range []string{"/discovered/products/nw-gold/edit?q=", "/senders/ZZTEST/restore?page=9&q="} {
			rec := e.public("POST", publicBase+p+q, url.Values{}, signedIn(same))
			loc := rec.Header().Get("Location")
			if rec.Code != 303 || !regexp.MustCompile(`^/review/(discovered|senders)\?[A-Za-z0-9%&=_.+-]*(#c-nw-gold)?$`).MatchString(loc) || rec.Header().Get("Set-Cookie") != "" || len(loc) > 700 {
				t.Errorf("%s%.40s: %d %.200q", p, q, rec.Code, loc)
			}
		}
	}
	// The values of a bulk redirect are numbers, known reasons and loaded cards, or nothing.
	r := e.get("/discovered?msg=bulk_cards&do=confirm&n=1&left=2&open=northwind&skip=" + url.QueryEscape("dup:<b>evil") + "&skip=evil:nw-gold&skip=dup:nw-gold")
	contains(t, r, "1 confirmed, 2 left as they were", "<b>Northwind Gold</b>: possible duplicate")
	if strings.Contains(r.Body, "evil") {
		t.Error("a value of the address is printed")
	}
	if r := e.get("/discovered?msg=bulk_cards&do=evil&n=x&left=-4"); r.Code != 200 || strings.Contains(r.Body, "evil") {
		t.Errorf("bad bulk values: %d", r.Code)
	}
}

func TestSendersPagingAndSearch(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedTemplates()
	e.exec(`INSERT INTO senders (id, display_name, status) SELECT 'QQ' || lpad(n::text, 4, '0'), 'QQ', 'unverified' FROM generate_series(1, 612) n`)
	seen := map[string]bool{}
	for p := 1; p <= 7; p++ {
		r := e.get(fmt.Sprintf("/senders?page=%d", p))
		for _, m := range regexp.MustCompile(`name="id" value="(QQ[0-9]+)"`).FindAllStringSubmatch(r.Body, -1) {
			seen[m[1]] = true
		}
	}
	if len(seen) != 612 {
		t.Errorf("the pages list %d of 612 senders", len(seen))
	}
	contains(t, e.get("/senders"), "Unverified (612)", "1 to 100 of 612, page 1 of 7", `href="/senders?page=2">Next`)
	contains(t, e.get("/senders?page=99"), "601 to 612 of 612, page 7 of 7", `href="/senders?page=6">Previous`)
	contains(t, e.get("/senders?page=-3"), "page 1 of 7")
	// The search looks through all of them, not one page.
	r := e.get("/senders?q=qq0605")
	contains(t, r, "Unverified (1)", "<code>QQ0605</code>", `action="/senders/QQ0605/retire?q=qq0605"`, "No active sender matches")
	if r := e.get("/senders?q=example+bank"); !strings.Contains(r.Body, `id="s-example-bank" open`) || !strings.Contains(r.Body, "Unverified (0)") {
		t.Error("search by bank")
	}
	contains(t, e.get("/senders?q=zzz"), "No sender matches “zzz”")
	if r := e.post("/senders/QQ0605/retire?q=qq0605&page=3", nil); r.Loc != "/senders?msg=sender_retired&page=3&q=qq0605" {
		t.Errorf("returned to %s", r.Loc)
	}
	// More than a handful at once is asked about.
	form := url.Values{"id": {"QQ0001", "QQ0002", "QQ0003", "QQ0004", "QQ0005", "QQ0006", "FAKEBK"}}
	ask := e.post("/senders/retire?page=2", form)
	if ask.Code != 200 || e.str(`SELECT count(*)::text FROM senders WHERE status = 'retired'`) != "1" {
		t.Fatalf("bulk retire did not ask: %d", ask.Code)
	}
	contains(t, ask, "Retire 6 senders?", "<li>QQ0006</li>", `action="/senders/retire?page=2"`)
	form.Set("sure", sure(t, ask))
	if r := e.post("/senders/retire?page=2", form); r.Code != 303 || e.str(`SELECT count(*)::text FROM senders WHERE status = 'retired'`) != "7" {
		t.Errorf("bulk retire: %d", r.Code)
	}
}

// The new routes need the login and a same-origin POST on both mounts, the
// question page carries the headers, and a GET changes nothing.
func TestHeldBackRoutesOnBothMounts(t *testing.T) {
	cfg := publicCfg()
	e := newEnvWith(t, cfg)
	e.seedDiscovered()
	e.addCards(7)
	e.exec(`UPDATE card_products SET lifecycle = 'rejected' WHERE id = 'nw-plain'`)
	form := url.Values{"do": {"confirm"}, "all": {"1"}, "seen": {e.seen()}}
	routes := []string{"/discovered/products/nw-plain/undo", "/discovered/issuers/northwind/undo", "/discovered/issuers/northwind/selected"}
	internal := Protect(cfg, func() time.Time { return fixedNow }, e.mux.m.Internal)
	send := func(mount, method, path string, hdr map[string]string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(method, path, strings.NewReader(form.Encode()))
		req.Host = publicHost
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		for k, v := range hdr {
			req.Header.Set(k, v)
		}
		rec := httptest.NewRecorder()
		h := internal
		if mount == "public" {
			req.URL.Path = publicBase + path
			h = http.Handler(e.mux.m.Public)
		}
		h.ServeHTTP(rec, req)
		checkSecurityHeaders(t, mount+" "+path, rec.Header())
		return rec
	}
	for _, mount := range []string{"internal", "public"} {
		for _, p := range routes {
			for name, c := range map[string]struct {
				hdr  map[string]string
				want int
			}{
				"no login":       {map[string]string{"Sec-Fetch-Site": "same-origin"}, 401},
				"foreign origin": {signedIn(map[string]string{"Origin": "https://evil.example"}), 403},
				"cross-site":     {signedIn(map[string]string{"Sec-Fetch-Site": "cross-site"}), 403},
			} {
				if rec := send(mount, "POST", p, c.hdr); rec.Code != c.want {
					t.Errorf("%s %s, %s: %d, want %d", mount, p, name, rec.Code, c.want)
				}
			}
			if rec := send(mount, "GET", p, signedIn(nil)); rec.Code != 405 {
				t.Errorf("%s GET %s: %d", mount, p, rec.Code)
			}
		}
		rec := send(mount, "POST", routes[2], signedIn(map[string]string{"Sec-Fetch-Site": "same-origin"}))
		if rec.Code != 200 || !strings.Contains(rec.Body.String(), "Confirm 8 cards of Northwind Bank?") {
			t.Errorf("%s question: %d", mount, rec.Code)
		}
		base := map[string]string{"internal": "", "public": publicBase}[mount]
		for _, m := range localURL.FindAllStringSubmatch(rec.Body.String(), -1) {
			if base != "" && !strings.HasPrefix(m[1], base+"/") {
				t.Errorf("%s question links to %s", mount, m[1])
			}
		}
	}
	if e.lifecycle("nw-plain") != "rejected" || e.ledgerKinds() != "" || e.str(`SELECT count(*)::text FROM extracted_facts WHERE review_decision IS NOT NULL`) != "0" {
		t.Error("a refused request, a GET or a question changed something")
	}
}

// A page the sitemap gave a rejected card becomes the card's own on Undo.
func TestUndoTakesAPageFoundMeanwhile(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.post("/discovered/products/nw-plain/reject", nil)
	e.exec(`INSERT INTO sources (url, tier, source_type, format, cadence, issuer_id, card_product_id, role, origin, sitemap_url, active)
	  VALUES ('https://www.northwind.example/cards/plain', 2, 'issuer_page', 'html', 'monthly', 'northwind', 'nw-plain', 'product', 'discovered', 'https://www.northwind.example/sitemap.xml', false)`)
	e.post("/discovered/products/nw-plain/undo", nil)
	if got := e.str(`SELECT p.product_url || ' ' || s.active FROM card_products p JOIN sources s ON s.card_product_id = p.id WHERE p.id = 'nw-plain'`); got != "https://www.northwind.example/cards/plain true" {
		t.Errorf("page: %s", got)
	}
}

// One approval left behind would still publish the card.
func TestUndoConfirmationClearsEveryApproval(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.post("/discovered/products/nw-gold/confirm", nil)
	e.exec(`UPDATE extracted_facts SET reviewed_at = reviewed_at - interval '1 day' WHERE entity_id = 'nw-gold'`)
	e.addFact(2, "card_product", "nw-gold", "identity", `{"name":"Northwind Gold Card"}`, "staging", "Northwind Gold Card")
	e.post("/discovered/products/nw-gold/confirm", nil)
	e.post("/discovered/products/nw-gold/undo", nil)
	if got := e.str(`SELECT count(*)::text FROM extracted_facts WHERE entity_id = 'nw-gold' AND review_decision IS NOT NULL`); got != "0" {
		t.Errorf("%s approvals left", got)
	}
}

// Publish locks the facts and then the card. An action that meets it gives up at
// once, whole, so that Postgres never has to stop the nightly run.
func TestActionsGiveWayToTheNightlyRun(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.addCards(2)
	e.post("/discovered/products/nw-gold/confirm", nil)
	ctx := context.Background()
	nightly, err := e.db.Begin(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = nightly.Rollback(ctx) }()
	if _, err := nightly.Exec(ctx, `SELECT id FROM extracted_facts WHERE entity_id = 'nw-gold' FOR UPDATE`); err != nil {
		t.Fatal(err)
	}
	codes := make(chan int, 2)
	go func() { codes <- e.post("/discovered/products/nw-gold/undo", nil).Code }()
	go func() {
		codes <- e.selected("", url.Values{"do": {"reject"}, "seen": {"999999"}, "card": {"nw-gold", "nw-x-000", "nw-x-001"}}).Code
	}()
	time.Sleep(100 * time.Millisecond) // both hold or wait for the card, and wait for the fact
	if _, err := nightly.Exec(ctx, `SELECT id FROM card_products WHERE id = 'nw-gold' FOR UPDATE`); err != nil {
		t.Fatalf("the nightly run was stopped: %v", err)
	}
	for range 2 {
		if c := <-codes; c != 409 {
			t.Errorf("an action during publish: %d, want 409", c)
		}
	}
	// Publish goes on and lists the card; after that the confirmation stands.
	for _, sql := range []string{`UPDATE extracted_facts SET status = 'published', published_at = now() WHERE entity_id = 'nw-gold'`,
		`UPDATE card_products SET lifecycle = 'listed' WHERE id = 'nw-gold'`} {
		if _, err := nightly.Exec(ctx, sql); err != nil {
			t.Fatal(err)
		}
	}
	if err := nightly.Commit(ctx); err != nil {
		t.Fatal(err)
	}
	if e.lifecycle("nw-x-000") != "candidate" || e.lifecycle("nw-x-001") != "candidate" || e.ledgerKinds() != "" {
		t.Error("an action that gave way changed something")
	}
	if r := e.post("/discovered/products/nw-gold/undo", nil); r.Code != 409 || !strings.Contains(r.Body, "is published") {
		t.Errorf("undo after publish: %d", r.Code)
	}
}

// Many cards left for one reason are a number and a fold, not a wall of names.
func TestManySkippedCardsAreFolded(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.addCards(12)
	e.exec(`UPDATE card_products SET network = NULL WHERE id > 'nw-x-005' AND id LIKE 'nw-x-%'`)
	contains(t, e.selected("", url.Values{"do": {"confirm"}, "all": {"1"}}), "Confirm 7 cards of Northwind Bank?",
		"<summary><b>7 cards</b>: no network yet", "<li>Northwind Xenon 011</li>", "<b>Northwind Classic Plus</b>: possible duplicate")
}
