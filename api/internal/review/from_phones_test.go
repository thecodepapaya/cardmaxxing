package review

import (
	"fmt"
	"html"
	"net/url"
	"regexp"
	"strings"
	"testing"
	"time"

	"thecodepapaya.dev/cardmaxxing/api/internal/templates"
)

// phoneTemplate is addTemplate with an age, counted back from the page's clock.
func (e *env) phoneTemplate(n int, sender, pattern, sample string, age time.Duration) string {
	id := fmt.Sprintf("gen-%016d", n)
	e.exec(`INSERT INTO sms_templates (id, senders, event_type, rail, funding_source, pattern, fields, priority, origin, description, scrubbed_sample, created_at)
	VALUES ($1, ARRAY[$2], 'spend', 'card', 'credit_card', $3, $4::jsonb, 90, 'generated', 'x', $5, $6)`,
		id, sender, pattern+fmt.Sprintf("(?:%d)?", n), spendFields, sample, fixedNow.Add(-age))
	return id
}

const aDay = 24 * time.Hour

// fpRowOf is the HTML of one template's row on /banks/from-phones.
func fpRowOf(t *testing.T, body, id string) string {
	t.Helper()
	_, rest, ok := strings.Cut(body, `<tr id="t-`+id+`">`)
	if !ok {
		t.Fatalf("no row for %s in\n%s", id, body)
	}
	row, _, _ := strings.Cut(rest, "</td></tr>")
	return row
}

func TestFromPhones(t *testing.T) {
	e := newEnv(t)
	e.seedSenders()
	e.exec(`INSERT INTO sms_templates (id, senders, event_type, funding_source, pattern, fields, origin, status)
	VALUES ('hand-written', ARRAY['FAKEBK'], 'fee_charged', 'credit_card', '^Fee (?<amt>[0-9]+)$', '{"amount": {"group": "amt"}}', 'curated', 'active')`)
	old := e.phoneTemplate(1, "NWBANK", spendPattern, spendSample, 40*aDay)
	active := e.phoneTemplate(2, "FAKEBK", spendPattern, spendSample, 20*aDay)
	failing := e.phoneTemplate(3, "NWBANK", `^X`+spendPattern[1:], spendSample, 8*aDay)
	unassigned := e.phoneTemplate(4, "ZZTEST", spendPattern, spendSample, 3*aDay)
	newest := e.phoneTemplate(5, "NWBANK", spendPattern, spendSample, aDay)
	retired := e.phoneTemplate(6, "OLDSND", spendPattern, spendSample, 50*aDay)
	e.exec(`UPDATE sms_templates SET status = 'active' WHERE id = ANY($1)`, []string{active, old})
	e.exec(`UPDATE sms_templates SET status = 'withdrawn' WHERE id = $1`, old)
	e.exec(`INSERT INTO template_generation_requests (sender_id, scrubbed_text, scrubbed_sha256, status, template_id, served_from_cache, created_at, completed_at)
	SELECT 'NWBANK', 'x', encode(sha256('x'), 'hex'), 'succeeded', $1, n > 1, $2, $2 FROM generate_series(1, 3) n`, newest, fixedNow)

	contains(t, e.get("/banks"), `<a class="tile" href="/banks/from-phones"><b>6</b>Templates from phones<span class="muted">2 new in the last 7 days, 4 waiting for you</span></a>`)

	r := e.get("/banks/from-phones")
	if r.Code != 200 {
		t.Fatalf("code %d", r.Code)
	}
	body := r.Body
	has(t, "totals", body, "<b>6</b>Templates from phones", "<b>2</b>New in the last 7 days", "<b>4</b>New in the last 30 days",
		"<b>2</b>Banks<span class=\"muted\">and 1 template whose sender has no bank</span>",
		"All (6)", "Waiting for you (4)", "On phones (1)", "Withdrawn (1)", "Fail their example (1)",
		"4 templates, 3 waiting for you, newest 9 Jan 2027")
	hasNot(t, "read only, and no seeded one", body, "hand-written", `method="post"`, "No template has come from a phone yet")

	// By bank, the one with the newest template first, and its newest first.
	var ids []string
	for _, m := range regexp.MustCompile(`<tr id="t-([^"]+)"`).FindAllStringSubmatch(body, -1) {
		ids = append(ids, m[1])
	}
	if got, want := strings.Join(ids, " "), strings.Join([]string{newest, failing, old, retired, unassigned, active}, " "); got != want {
		t.Errorf("order %s, want %s", got, want)
	}

	has(t, "newest", fpRowOf(t, body, newest), "<b>Credit card spend</b>", "Sender NWBANK", "assigned to Northwind Bank", "waiting for you",
		`Rs <mark class="money">1,234.56&nbsp;<i>Amount</i></mark> spent on card`, `<dt>Merchant</dt><dd><mark class="who">ACME STORE</mark>`,
		"A message from a phone, with invented values.", "reads its example", "Written 9 Jan 2027", "Asked for 3 times, last on 10 Jan 2027",
		`<a href="/templates?at=`+newest+`#t-`+newest+`">Decide on it under Templates</a>`)
	hasNot(t, "newest", fpRowOf(t, body, newest), "{AMT}")
	has(t, "failing", fpRowOf(t, body, failing), "fails its example", "does not fit this message at all")
	has(t, "unassigned", fpRowOf(t, body, unassigned), "Sender ZZTEST", "not assigned to a bank yet")
	has(t, "retired", fpRowOf(t, body, retired), "Sender OLDSND", "retired")
	has(t, "active", fpRowOf(t, body, active), "on phones", "Open it under Templates")
	has(t, "withdrawn", fpRowOf(t, body, old), `<span class="tag bad">withdrawn</span>`)

	// Each link leads to the template on /templates.
	for _, m := range regexp.MustCompile(`href="(/templates\?[^"#]*)#t-([^"]+)"`).FindAllStringSubmatch(body, -1) {
		tplRowOf(t, e.get(strings.ReplaceAll(m[1], "&amp;", "&")).Body, m[2])
	}

	for path, want := range map[string][]string{
		"?show=failing":          {failing},
		"?show=phones":           {active},
		"?show=withdrawn":        {old},
		"?show=waiting&q=zztest": {unassigned},
		"?q=example+spend":       {active},
	} {
		got := e.get("/banks/from-phones" + path).Body
		if n := strings.Count(got, `<tr id="t-`); n != len(want) {
			t.Errorf("%s: %d rows", path, n)
		}
		fpRowOf(t, got, want[0])
	}
	contains(t, e.get("/banks/from-phones?q=%3Cb%3E"), "Nothing here matches “&lt;b&gt;”.")
	if r := e.get("/banks/from-phones?show=nope"); r.Code != 400 {
		t.Errorf("bad show: %d", r.Code)
	}
	if r := e.post("/banks/from-phones", nil); r.Code != 405 {
		t.Errorf("POST: %d", r.Code)
	}
}

func TestFromPhonesEmpty(t *testing.T) {
	e := newEnv(t)
	e.seedSenders()
	e.exec(`INSERT INTO sms_templates (id, senders, event_type, funding_source, pattern, fields, origin)
	VALUES ('hand-written', ARRAY['FAKEBK'], 'fee_charged', 'credit_card', '^Fee (?<amt>[0-9]+)$', '{"amount": {"group": "amt"}}', 'curated')`)
	contains(t, e.get("/banks"), `<b>0</b>Templates from phones<span class="muted">none sent in yet</span>`)
	body := e.get("/banks/from-phones").Body
	has(t, "empty", body, "No template has come from a phone yet.", "its user can agree to send it in")
	hasNot(t, "empty", body, "Phones have asked", `role="search"`, `class="tiles"`, "hand-written")
	e.exec(`INSERT INTO template_generation_requests (sender_id, scrubbed_text, scrubbed_sha256, status, error, completed_at)
	SELECT 'FAKEBK', 'x', encode(sha256('x'), 'hex'), 'failed', 'T10', now() FROM generate_series(1, 2)`)
	contains(t, e.get("/banks/from-phones"), "Phones have asked 2 times so far, and no new template came of it.")
}

func TestFromPhonesPages(t *testing.T) {
	e := newEnv(t)
	e.seedSenders()
	for n := 1; n <= templatesPerPage+2; n++ {
		e.phoneTemplate(n, "FAKEBK", spendPattern, spendSample, time.Duration(n)*time.Hour)
	}
	contains(t, e.get("/banks/from-phones"), "1 to 50 of 52, page 1 of 2", `href="/banks/from-phones?page=2">Next</a>`, "52 templates, 50 on this page")
	contains(t, e.get("/banks/from-phones?show=waiting&page=99"), "51 to 52 of 52", `href="/banks/from-phones?show=waiting">Previous</a>`)
}

func TestTemplateAbout(t *testing.T) {
	for want, r := range map[string]tplRow{
		"":                  {Kind: "Credit card spend"},
		"On a credit card":  {Kind: "Fee charged", Template: templates.Template{FundingSource: "credit_card"}},
		"On a bank account": {Kind: "Cash withdrawal", Template: templates.Template{FundingSource: "bank_account"}},
	} {
		if got := r.About(); got != want {
			t.Errorf("%s: %q, want %q", r.Kind, got, want)
		}
	}
}

// Anyone who has an app token can send a "scrubbed" text, so all of it is
// hostile: in the marks, the values, the bank's name, the sender and the search.
func TestFromPhonesHostileText(t *testing.T) {
	e := newEnvWith(t, publicCfg())
	e.seedSenders()
	const x = `"'><script>alert(1)</script><img src=x onerror=alert(1)>`
	const js = `javascript:alert(1)`
	hostile := e.phoneTemplate(1, "NWBANK", strings.Replace(spendPattern, "spent", regexp.QuoteMeta(x), 1),
		`Rs {AMT} `+x+` on card {CARD4} at `+x+js+` on {DATE:dd-MMM-yy}`, aDay)
	// Digits the scrubber would have hidden: stored under older rules, never shown.
	leak := e.phoneTemplate(2, "NWBANK", spendPattern, `Rs 987.65 spent on card {CARD4} at {MERCHANT} on {DATE:dd-MMM-yy}`, aDay)
	e.exec(`UPDATE issuers SET name = $1 WHERE id = 'northwind'`, x)

	get := func(query string) string {
		rec := e.public("GET", publicBase+"/banks/from-phones"+query, nil, signedIn(nil))
		if rec.Code != 200 {
			t.Fatalf("%s: %d", query, rec.Code)
		}
		checkSecurityHeaders(t, query, rec.Header())
		return rec.Body.String()
	}
	q := url.QueryEscape(x)
	for _, query := range []string{"", "?q=nwbank", "?q=" + q, "?show=waiting&q=" + q, "?q=" + url.QueryEscape(js)} {
		body := get(query)
		hasNot(t, query, body, "<script", "<img", `href="javascript:`, `"`+x, "987.65")
	}
	has(t, "search box", get("?q="+q), `value="&#34;&#39;&gt;&lt;script&gt;`, "Showing what matches “&#34;")
	body := get("")
	row := fpRowOf(t, body, hostile)
	has(t, "marked", row, `<mark class="who">`+html.EscapeString(x+js)+`&nbsp;<i>Merchant</i></mark>`, "reads its example",
		`href="`+publicBase+`/templates?at=`+hostile+`#t-`+hostile+`"`)
	row = fpRowOf(t, body, leak)
	has(t, "hidden", row, "may hold personal details", "fails its example")
	hasNot(t, "hidden", row, "spent on card", "<mark")
}

func TestFromPhonesNeedsTheLogin(t *testing.T) {
	e := newEnvWith(t, publicCfg())
	path := publicBase + "/banks/from-phones"
	if rec := e.public("GET", path, nil, nil); rec.Code != 401 || strings.Contains(rec.Body.String(), "Templates from phones") {
		t.Errorf("no login: %d", rec.Code)
	}
	if rec := e.public("GET", "/banks/from-phones", nil, signedIn(nil)); rec.Code != 404 {
		t.Errorf("outside the path: %d", rec.Code)
	}
	same := map[string]string{"Origin": "https://" + publicHost, "Sec-Fetch-Site": "same-origin"}
	for _, m := range []string{"POST", "PUT", "DELETE"} {
		if rec := e.public(m, path, url.Values{}, signedIn(same)); rec.Code != 405 {
			t.Errorf("%s: %d", m, rec.Code)
		}
	}
	// Ten wrong passwords here lock the client out of every page.
	for range 10 {
		e.public("GET", path, nil, map[string]string{"Authorization": "Basic b3duZXI6d3Jvbmc="})
	}
	for _, p := range []string{path, publicBase + "/banks"} {
		if rec := e.public("GET", p, nil, signedIn(nil)); rec.Code != 429 {
			t.Errorf("%s after ten wrong passwords: %d", p, rec.Code)
		}
	}
}

// The count of a template that fails follows its senders: a kept answer does
// not outlive a change (problemOf).
func TestFromPhonesProblemIsNotStale(t *testing.T) {
	e := newEnv(t)
	e.seedSenders()
	id := e.phoneTemplate(1, "NWBANK", spendPattern, spendSample, aDay)
	for range 2 {
		contains(t, e.get("/banks/from-phones"), "Fail their example (0)")
	}
	e.exec(`UPDATE sms_templates SET senders = ARRAY['FAKEBK', 'ZZTEST'] WHERE id = $1`, id)
	body := e.get("/banks/from-phones").Body
	has(t, "after", body, "Fail their example (0)", "Sender FAKEBK", "Sender ZZTEST", "Example Bank")
	fail := e.phoneTemplate(2, "NWBANK", `^X`+spendPattern[1:], spendSample, aDay)
	contains(t, e.get("/banks/from-phones?show=failing"), "Fail their example (1)", fail)
	e.exec(`UPDATE sms_templates SET status = 'withdrawn' WHERE id = $1`, fail)
	contains(t, e.get("/banks/from-phones"), "Fail their example (0)", "Withdrawn (1)")
}

// The tile on /banks, the page and /templates count the same thing.
func TestFromPhonesCountsAgree(t *testing.T) {
	e := newEnv(t)
	e.seedSenders()
	for n, sender := range []string{"NWBANK", "FAKEBK", "ZZTEST", "OLDSND"} {
		e.phoneTemplate(n+1, sender, spendPattern, spendSample, aDay)
	}
	on := e.phoneTemplate(9, "NWBANK", spendPattern, spendSample, aDay)
	e.exec(`UPDATE sms_templates SET status = 'active' WHERE id = $1`, on)
	contains(t, e.get("/banks"), "<b>5</b>Templates from phones", "4 waiting for you")
	contains(t, e.get("/banks/from-phones"), "All (5)", "Waiting for you (4)", "On phones (1)")
	contains(t, e.get("/templates"), "Waiting for you (4)", "On phones (1)")
}
