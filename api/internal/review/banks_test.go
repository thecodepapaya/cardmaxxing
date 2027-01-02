package review

import (
	"net/http/httptest"
	"net/url"
	"regexp"
	"strings"
	"testing"
	"time"
)

// bankRowHTML is the page's part about one bank, with the runs of space closed up.
func (e *env) bankRowHTML(id, path string) string {
	e.t.Helper()
	_, rest, ok := strings.Cut(e.get(path).Body, `<tr id="b-`+id+`">`)
	if !ok {
		e.t.Fatalf("%s has no row for %s", path, id)
	}
	row, _, _ := strings.Cut(rest, `<tr id="b-`)
	return regexp.MustCompile(`\s+`).ReplaceAllString(row, " ")
}

func TestBanksPageCounts(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.seedTemplates()
	e.exec(`INSERT INTO issuers (id, name, short_name, website, issuer_type) VALUES
	  ('harbor', 'Harbor Bank', 'Harbor', 'https://www.harbor.example/', 'private'),
	  ('quiet', 'Quiet Bank', 'Quiet', NULL, NULL)`)
	e.exec(`UPDATE card_products SET lifecycle = 'rejected' WHERE id = 'nw-gold'`)
	e.exec(`INSERT INTO sources (url, tier, source_type, format, issuer_id, role, last_fetched_at, discovered_text_sha256, active, fetch_state, consecutive_errors) VALUES
	  ('https://northwind.example/cards', 2, 'issuer_page', 'html', 'northwind', 'index', now(), repeat('a', 64), true, 'ok', 0),
	  ('https://northwind.example/debit', 2, 'issuer_page', 'html', 'northwind', 'index', NULL, NULL, true, 'ok', 0),
	  ('https://harbor.example/cards', 2, 'issuer_page', 'html', 'harbor', 'index', NULL, NULL, false, 'blocked', 6)`)
	e.exec(`INSERT INTO source_fetches (run_id, source_id, outcome, error)
	  SELECT r.id, s.id, 'error', '403 <b>Forbidden</b>' FROM pipeline_runs r, sources s
	  WHERE r.run_date = '2027-01-10' AND s.url = 'https://harbor.example/cards'`)
	e.addLoungeRule()
	e.exec(`INSERT INTO catalog_snapshots (version, schema_version, content, size_bytes, sha256)
	  SELECT 7, 1, c, length(c), encode(sha256(c), 'hex')
	  FROM (SELECT convert_to('{"issuers":[{"id":"example-bank"},{"id":"tidewater"}],"products":[{"id":"example-gold","issuer_id":"example-bank"}]}', 'UTF8') c) x`)

	// A page that waits for the monthly night with ScrapingBee says so.
	e.exec(`INSERT INTO sources (url, tier, source_type, format, issuer_id, role) VALUES
	  ('https://harbor.example/waits', 2, 'issuer_page', 'html', 'harbor', 'index')`)
	e.exec(`INSERT INTO source_fetches (run_id, source_id, outcome, fetch_step)
	  SELECT r.id, s.id, 'skipped', 'waits_paid' FROM pipeline_runs r, sources s
	  WHERE r.run_date = '2027-01-10' AND s.url = 'https://harbor.example/waits'`)
	contains(t, e.get("/banks"), "1 not fetched yet, 1 waiting for ScrapingBee", "1 waits for the monthly ScrapingBee night")
	e.exec(`DELETE FROM source_fetches WHERE fetch_step = 'waits_paid'`)
	e.exec(`DELETE FROM sources WHERE url = 'https://harbor.example/waits'`)

	page := e.get("/banks")
	if page.Code != 200 {
		t.Fatalf("code %d\n%s", page.Code, page.Body)
	}
	// seedDiscovered has 5 cards of its banks and seedBase one; nw-gold is rejected here.
	contains(t, page, "<b>5</b>Banks known", "1 with a card on phones, 1 waiting for you", "<b>1</b>Cards on phones", "3 listed in the catalog",
		"<b>3</b>Cards waiting", "1 of them already listed. 0 confirmed, 1 rejected",
		"<b>1</b>Listing pages answer", "1 refuse or fail, 0 need a browser, 1 not fetched yet",
		"<b>1</b>Benefit rules", "<b>v7</b>Snapshot on phones", `<b class="bad">failed</b>Last nightly run`, `href="/runs"`)

	nw := e.bankRowHTML("northwind", "/banks")
	for _, want := range []string{
		`data-l="Listed">1</td>`, `<a href="/discovered?open=northwind#i-northwind">3</a><span class="row muted">1 already listed</span>`, `data-l="Rejected"><a href="/discovered?open=northwind&amp;show=rejected#i-northwind">1</a></td>`,
		`data-l="Network known">2<span class="row id warn">1 not stated</span>`, "1 read", "1 not fetched yet",
		"4 cards, 2 listing pages", `<span class="tag ok">listed</span><span class="tag warn">needs a look</span>`,
		`<a href="https://northwind.example/cards/gold" target="_blank" rel="noreferrer noopener">Northwind Gold</a>`,
		`<span class="tag bad">rejected</span>`, `data-l="On phones"><span class="tag">no</span>`,
	} {
		if !strings.Contains(nw, want) {
			t.Errorf("northwind: no %q in\n%s", want, nw)
		}
	}
	ex := e.bankRowHTML("example-bank", "/banks")
	for _, want := range []string{`data-l="Rules">1<span class="row"><a href="/lounges?show=cards&amp;open=example-bank#b-example-bank">1 for lounges</a>`, `data-l="On phones"><span class="tag ok">1 card</span>`,
		`<a href="/senders?open=example-bank#s-example-bank">`} {
		if !strings.Contains(ex, want) {
			t.Errorf("example-bank: no %q in\n%s", want, ex)
		}
	}
	hb := e.bankRowHTML("harbor", "/banks")
	for _, want := range []string{"No cards: Its site refuses us.", "private bank", "1 refuses us", "403 &lt;b&gt;Forbidden"} {
		if !strings.Contains(hb, want) {
			t.Errorf("harbor: no %q in\n%s", want, hb)
		}
	}
	if !strings.Contains(e.bankRowHTML("quiet", "/banks"), "No cards: No listing page is known for this bank.") {
		t.Error("quiet: the page does not say why it has no card")
	}

	// Banks that wait come first, then those with no card; the other orders are by name and by cards.
	order := func(path string) string {
		var ids []string
		for _, m := range regexp.MustCompile(`<tr id="b-([a-z-]+)"`).FindAllStringSubmatch(e.get(path).Body, -1) {
			ids = append(ids, m[1])
		}
		return strings.Join(ids, " ")
	}
	for path, want := range map[string]string{
		"/banks":            "northwind harbor quiet example-bank tidewater",
		"/banks?sort=name":  "example-bank harbor northwind quiet tidewater",
		"/banks?sort=cards": "northwind example-bank tidewater harbor quiet",
	} {
		if got := order(path); got != want {
			t.Errorf("%s: %s, want %s", path, got, want)
		}
	}
	if r := e.get("/banks?sort=x"); r.Code != 400 {
		t.Errorf("unknown sort: %d", r.Code)
	}
	if r := e.post("/banks", nil); r.Code != 405 {
		t.Errorf("POST /banks: %d", r.Code)
	}
}

// TestListingPageThroughScrapingBee: a page says when its site answers only ScrapingBee.
func TestListingPageThroughScrapingBee(t *testing.T) {
	for want, p := range map[string]listingPage{
		"read, through ScrapingBee": {State: pageRead, Step: "scrapingbee_js"},
		"read":                      {State: pageRead, Step: "direct"},
		"last fetch failed":         {State: pageFailing, Step: "scrapingbee"},
	} {
		if got := p.Label(); got != want {
			t.Errorf("%+v: %q, want %q", p, got, want)
		}
	}
}

// TestBanksSitemap: a bank's sitemap is told apart from its listing pages, and its pages
// are no listing pages of the bank.
func TestBanksSitemap(t *testing.T) {
	e := newEnv(t)
	e.exec(`INSERT INTO issuers (id, name, short_name) VALUES ('m-ok', 'A', 'A'), ('m-none', 'B', 'B'), ('m-bad', 'C', 'C'), ('m-off', 'D', 'D'), ('m-new', 'E', 'E')`)
	e.exec(`INSERT INTO issuer_sitemaps (issuer_id, rules, result, card_pages) VALUES
	  ('m-ok', '{}', 'ok', 3), ('m-none', '{}', 'none', 0), ('m-bad', '{}', 'failed: <b>HTTP 403</b>', 0), ('m-off', '{"off": "too many files"}', NULL, 0)`)
	e.exec(`INSERT INTO sources (url, tier, source_type, format, issuer_id, role, origin, sitemap_url, active) SELECT
	  'https://a.example/credit-cards/' || n, 2, 'issuer_page', 'html', 'm-ok', 'sitemap', 'discovered', 'https://a.example/sitemap.xml', n < 3
	  FROM generate_series(1, 3) n`)
	contains(t, e.get("/banks"), "<b>0</b>Listing pages answer", "0 not fetched yet")
	for id, want := range map[string]string{
		"m-ok":   `none known</span><span class="row muted">sitemap: 3 card pages, 2 to read</span>`,
		"m-none": "no sitemap", "m-bad": "sitemap could not be read", "m-off": "sitemap not used", "m-new": "none known</span></td>",
	} {
		if row := e.bankRowHTML(id, "/banks"); !strings.Contains(row, want) {
			t.Errorf("%s: no %q in\n%s", id, want, row)
		}
	}
	if row := e.bankRowHTML("m-ok", "/banks"); !strings.Contains(row, "No cards: Card pages from its sitemap were not read yet.") {
		t.Errorf("m-ok: the page does not say why it has no card\n%s", row)
	}
}

func TestBanksPageWithNoData(t *testing.T) {
	e := newEnv(t)
	contains(t, e.get("/banks"), "No banks yet.", "<b>0</b>Banks known", "<b>none</b>Snapshot on phones", "<b>none</b>Last nightly run")
}

func TestBanksPageEscapesAndNeedsTheLogin(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	e.exec(`UPDATE issuers SET name = '<script>alert(1)</script>' || id`)
	e.exec(`UPDATE card_products SET name = '<img src=x>' || id`)
	e.exec(`ALTER TABLE card_products DROP CONSTRAINT card_products_product_url_check`)
	e.exec(`UPDATE card_products SET product_url = 'javascript:alert(1)'`)
	r := e.get("/banks")
	contains(t, r, "&lt;script&gt;", "&lt;img", "ZgotmplZ")
	for _, bad := range []string{"<script", "<img", `"javascript:`} {
		if strings.Contains(r.Body, bad) {
			t.Errorf("unescaped %s", bad)
		}
	}
	req := httptest.NewRequest("GET", "/banks", nil)
	req.Host = "localhost:8081"
	rec := httptest.NewRecorder()
	Protect(authCfg(), func() time.Time { return fixedNow }, e.mux.m.Internal).ServeHTTP(rec, req)
	if rec.Code != 401 {
		t.Errorf("without the login: %d", rec.Code)
	}
}

func TestListingState(t *testing.T) {
	at := time.Now()
	for _, c := range []struct {
		active   bool
		state    string
		fetched  *time.Time
		failures int
		read     bool
		waits    bool
		want     string
	}{
		{true, "ok", &at, 0, true, false, pageRead},
		{true, "ok", &at, 0, false, false, pageUnread},
		{true, "ok", nil, 0, false, false, pageNever},
		{true, "ok", nil, 0, false, true, pageWaits},
		{true, "ok", &at, 0, true, true, pageRead},
		{true, "ok", nil, 1, false, true, pageFailing},
		{true, "ok", &at, 2, true, false, pageFailing},
		{false, "blocked", &at, 6, true, false, pageRefused},
		{false, "disallowed", nil, 0, false, false, pageRefused},
		{true, "needs_render", &at, 0, false, false, pageRender},
		{false, "ok", nil, 0, false, false, pageOff},
	} {
		if got := listingState(c.active, c.state, c.fetched, c.failures, c.read, c.waits); got != c.want {
			t.Errorf("%+v: %s", c, got)
		}
	}
}

// Every figure of /banks on a fixture whose answers are known, and the same
// figures on the pages it links to.
func TestBanksFiguresAgreeWithTheOtherPages(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	// Northwind: a card on two networks, one variant confirmed and one waiting for its network.
	e.exec(`INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network, lifecycle) VALUES
	  ('nw-duo', 'northwind', 'Northwind Duo', 'Duo', 'credit', 'visa', 'candidate'),
	  ('nw-duo-rupay', 'northwind', 'Northwind Duo', 'Duo', 'credit', 'rupay', 'candidate'),
	  ('nw-old', 'northwind', 'Northwind Old', 'Old', 'credit', NULL, 'rejected')`)
	e.addFact(2, "card_product", "nw-duo", "identity", `{"name":"Northwind Duo","network":"visa"}`, "staging", "Northwind Duo Visa")
	e.addFact(2, "card_product", "nw-duo-rupay", "identity", `{"name":"Northwind Duo","network":"rupay"}`, "staging", "Northwind Duo RuPay")
	if r := e.post("/discovered/products/nw-duo/confirm", nil); r.Code != 303 {
		t.Fatalf("confirm nw-duo: %d", r.Code)
	}
	e.exec(`INSERT INTO issuers (id, name, short_name) VALUES ('blank', 'Blank Bank', 'Blank')`)
	e.exec(`INSERT INTO sources (url, tier, source_type, format, issuer_id, role, last_fetched_at, discovered_text_sha256, active, fetch_state, consecutive_errors) VALUES
	  ('https://blank.example/render', 2, 'issuer_page', 'html', 'blank', 'index', now(), NULL, true, 'needs_render', 0),
	  ('https://blank.example/off', 2, 'issuer_page', 'html', 'blank', 'index', NULL, NULL, false, 'ok', 0),
	  ('https://northwind.example/blocked', 2, 'issuer_page', 'html', 'northwind', 'index', now(), NULL, false, 'blocked', 6),
	  ('https://northwind.example/failing', 2, 'issuer_page', 'html', 'northwind', 'index', now(), repeat('b', 64), true, 'ok', 1),
	  ('https://northwind.example/unread', 2, 'issuer_page', 'html', 'northwind', 'index', now(), NULL, true, 'ok', 0),
	  ('https://northwind.example/no-listing', 2, 'issuer_page', 'html', 'northwind', 'product', now(), NULL, true, 'ok', 0)`)
	e.exec(`INSERT INTO senders (id, issuer_id, display_name, status) VALUES
	  ('NWACTA', 'northwind', 'Northwind', 'active'), ('NWACTB', 'northwind', 'Northwind', 'active'),
	  ('NWGONE', 'northwind', 'Northwind', 'retired'), ('NWNEWA', NULL, 'NWNEWA', 'unverified'), ('NWNEWB', NULL, 'NWNEWB', 'unverified')`)
	e.exec(`INSERT INTO catalog_snapshots (version, schema_version, content, size_bytes, sha256)
	  SELECT v, 1, c, length(c), encode(sha256(c), 'hex')
	  FROM (VALUES (3, '{"issuers":[],"products":[]}'), (4, '{"issuers":[{"id":"northwind"},{"id":"tidewater"}],"products":[{"id":"nw-classic","issuer_id":"northwind"}]}')) x(v, j),
	       LATERAL (SELECT convert_to(j, 'UTF8') c) y`)

	page := e.get("/banks")
	contains(t, page, "<b>4</b>Banks known", "1 with a card on phones, 1 waiting for you", "<b>1</b>Cards on phones", "3 listed in the catalog",
		"<b>5</b>Cards waiting", "1 of them already listed. 1 confirmed, 1 rejected",
		"<b>1</b>Listing pages answer", "2 refuse or fail, 1 need a browser, 0 not fetched yet, 1 off",
		"<b>v4</b>Snapshot on phones", "<span class=\"muted\">2 unverified</span>")

	nw := e.bankRowHTML("northwind", "/banks")
	for _, want := range []string{
		`data-l="Listed">1</td>`, `#i-northwind">5</a><span class="row muted">1 already listed</span><span class="row muted">1 confirmed</span>`,
		`data-l="Rejected"><a href="/discovered?open=northwind&amp;show=rejected#i-northwind">1</a></td>`, `data-l="Network known">5<span class="row id warn">1 not stated</span>`,
		`#s-northwind">2</a>`, "7 cards, 3 listing pages", "1 refuses us", "1 last fetch failed", "1 fetched, not read yet",
		`<span class="tag ok">1 card</span>`,
	} {
		if !strings.Contains(nw, want) {
			t.Errorf("northwind: no %q in\n%s", want, nw)
		}
	}
	for id, want := range map[string]string{
		"tidewater": `<span class="tag">name only</span>`, "example-bank": `<span class="tag">no</span>`,
		"blank": "No cards: Its page shows no cards without a full browser.",
	} {
		if row := e.bankRowHTML(id, "/banks"); !strings.Contains(row, want) {
			t.Errorf("%s: no %q in\n%s", id, want, row)
		}
	}
	// The same data on the pages the figures link to: 5 cards and 1 bank.
	contains(t, e.get("/discovered"), "<b>6</b> cards and banks wait", "5 waiting, 1 confirmed, 1 rejected")
	contains(t, e.get("/"), `href="/discovered"><b>6</b>`)
	contains(t, e.get("/senders?open=northwind"), "Unverified (2)", `id="s-northwind" open`)
}

// Values from the address are only compared, never printed or followed.
func TestHostileAddressValues(t *testing.T) {
	e := newEnv(t)
	e.seedDiscovered()
	for _, v := range []string{"//evil.example", "https://evil.example/", "\r\nSet-Cookie: x=1", `"><script>alert(1)</script>`, "ready\r\nX: y"} {
		q := url.QueryEscape(v)
		for _, p := range []string{"/discovered?show=", "/discovered?open=", "/discovered?msg=", "/discovered?msg=bulk_discovered&confirmed=",
			"/senders?open=", "/senders?msg=", "/banks?open=", "/banks?sort=", "/lounges?show=cards&open=", "/lounges?msg=", "/lounges?show="} {
			if r := e.get(p + q); strings.Contains(r.Body, "evil.example") || strings.Contains(r.Body, "alert(1)") || strings.Contains(r.Body, "Set-Cookie") {
				t.Errorf("%s%s is printed on the page", p, q)
			}
		}
		if r := e.post("/discovered/products/nw-gold/edit?show="+q+"&open="+q+"&msg="+q, url.Values{"open": {v}}); r.Loc != "/discovered?msg=unchanged&open=northwind#c-nw-gold" {
			t.Errorf("show=%s: sent to %q", q, r.Loc)
		}
		if r := e.post("/discovered/products/"+url.PathEscape(v)+"/confirm?show=ready", nil); r.Loc != "" || r.Code == 303 {
			t.Errorf("card %q: %d %q", v, r.Code, r.Loc)
		}
	}
}

// The new page has the same guard and headers on both listeners.
func TestBanksHeadersOnBothListeners(t *testing.T) {
	cfg := publicCfg()
	e := newEnvWith(t, cfg)
	in := httptest.NewRecorder()
	req := httptest.NewRequest("GET", "/banks", nil)
	req.Host = "localhost:8081"
	req.SetBasicAuth(cfg.ReviewUser, cfg.ReviewPassword)
	Protect(cfg, func() time.Time { return fixedNow }, e.mux.m.Internal).ServeHTTP(in, req)
	for name, rec := range map[string]*httptest.ResponseRecorder{
		"internal": in, "public": e.public("GET", publicBase+"/banks", nil, signedIn(nil)), "public, no login": e.public("GET", publicBase+"/banks", nil, nil),
	} {
		want := 200
		if name == "public, no login" {
			want = 401
		}
		h := rec.Header()
		if rec.Code != want || h.Get("Cache-Control") != "no-store" || h.Get("X-Robots-Tag") != "noindex, nofollow" ||
			!strings.HasPrefix(h.Get("Content-Security-Policy"), "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'") {
			t.Errorf("%s: %d %v", name, rec.Code, h)
		}
	}
}
