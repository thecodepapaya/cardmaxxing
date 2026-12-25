package review

import (
	"context"
	"encoding/json"
	"fmt"
	"html"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"

	"thecodepapaya.dev/cardmaxxing/api/internal/templates"
)

const (
	spendPattern = `^Rs (?<amt>[0-9]+(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?) spent on card (?<card>[0-9]{4}) at (?<shop>.+?) on (?<date>[0-9]{2}-[A-Za-z]{3}-[0-9]{2})`
	spendFields  = `{"amount": {"group": "amt"}, "card_last4": {"group": "card"}, "merchant": {"group": "shop"}, "txn_date": {"group": "date", "format": "dd-MMM-yy"}}`
	spendSample  = `Rs {AMT} spent on card {CARD4} at {MERCHANT} on {DATE:dd-MMM-yy}. Not you? Call {PHONE}`
)

// addTemplate stores a generated card-spend template; n makes its id and pattern its own.
func (e *env) addTemplate(n int, sender, pattern, sample string) string {
	id := fmt.Sprintf("gen-%016d", n)
	e.exec(`INSERT INTO sms_templates (id, senders, event_type, rail, funding_source, pattern, fields, priority, origin, description, scrubbed_sample)
	VALUES ($1, ARRAY[$2], 'spend', 'card', 'credit_card', $3, $4::jsonb, 90, 'generated', 'x', $5)`,
		id, sender, pattern+fmt.Sprintf("(?:%d)?", n), spendFields, sample)
	return id
}

func (e *env) seedSenders() {
	e.seedBase()
	e.exec(`INSERT INTO issuers (id, name, short_name) VALUES ('northwind', 'Northwind Bank', 'Northwind')`)
	e.exec(`INSERT INTO senders (id, issuer_id, display_name, status) VALUES ('FAKEBK', 'example-bank', 'Example Bank', 'active'),
	  ('NWBANK', 'northwind', 'Northwind', 'active'), ('ZZTEST', NULL, 'ZZTEST', 'unverified'), ('OLDSND', 'northwind', 'Old', 'retired')`)
}

// tplRowOf is the HTML of one template's two table rows.
func tplRowOf(t *testing.T, body, id string) string {
	t.Helper()
	_, rest, ok := strings.Cut(body, `<tr id="t-`+id+`">`)
	if !ok {
		t.Fatalf("no row for %s", id)
	}
	row, _, _ := strings.Cut(rest, "</details></td></tr>")
	return row
}

var tagRe = regexp.MustCompile(`<[^>]*>`)

func has(t *testing.T, what, body string, want ...string) {
	t.Helper()
	for _, w := range want {
		if !strings.Contains(body, w) {
			t.Errorf("%s: missing %q in\n%s", what, w, body)
		}
	}
}

func hasNot(t *testing.T, what, body string, unwanted ...string) {
	t.Helper()
	for _, w := range unwanted {
		if strings.Contains(body, w) {
			t.Errorf("%s: unexpected %q in\n%s", what, w, body)
		}
	}
}

func TestTemplateStatesAndActions(t *testing.T) {
	e := newEnv(t)
	e.seedSenders()
	good := e.addTemplate(1, "FAKEBK", spendPattern, spendSample)
	copied := e.addTemplate(2, "FAKEBK", strings.Replace(spendPattern, `(?<amt>[0-9]+(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?)`, `(?<amt>1,234\.56)`, 1), spendSample)
	never := e.addTemplate(3, "FAKEBK", `^X`+spendPattern[1:], spendSample)
	unassigned := e.addTemplate(4, "ZZTEST", spendPattern, spendSample)
	retired := e.addTemplate(5, "OLDSND", spendPattern, spendSample)
	active := e.addTemplate(6, "NWBANK", spendPattern, spendSample)
	e.exec(`UPDATE sms_templates SET status = 'active' WHERE id = $1`, active)

	waiting := e.get("/templates").Body
	has(t, "tabs", waiting, "Waiting for you (5)", "On phones (1)", "Withdrawn (0)", "Problems (4)")
	approve, reject := `/activate"><button class="approve" type="submit">Approve</button>`, `<button class="reject" type="submit">Reject</button>`

	row := tplRowOf(t, waiting, good)
	has(t, "good", row, "Credit card spend", "waiting for you", approve, reject, "reads its example", "Written by the model",
		`Rs <mark class="money">1,234.56&nbsp;<i>Amount</i></mark> spent on card <mark class="cardno">4321&nbsp;<i>Card ending</i></mark> at `+
			`<mark class="who">ACME STORE&nbsp;<i>Merchant</i></mark> on <mark class="when">05-Nov-26&nbsp;<i>Date</i></mark>. Not you? Call 9000000001`,
		`<dt>Amount</dt><dd><mark class="money">₹1,234.56</mark>`, `<dt>Card ending</dt><dd><mark class="cardno">4321</mark>`,
		`<dt>Merchant</dt><dd><mark class="who">ACME STORE</mark>`, `<dt>Date</dt><dd><mark class="when">5 Nov 2026</mark>`,
		"Show the pattern", html.EscapeString("(?<amt>"))
	hasNot(t, "good", row, "fails its example", "{AMT}")

	row = tplRowOf(t, waiting, copied)
	has(t, "copied value", row, "fails its example", "not the same one with other values", reject, "Reject with this note", "T10")
	hasNot(t, "copied value", row, "/activate", "reads its example")
	row = tplRowOf(t, waiting, never)
	has(t, "no match", row, "fails its example", "does not fit this message at all", "Rs 1,234.56 spent")
	hasNot(t, "no match", row, "/activate", "<mark")
	row = tplRowOf(t, waiting, unassigned)
	has(t, "unassigned", row, `<a class="btn approve" href="/senders?q=ZZTEST">Assign the sender first</a>`, reject, "Approve anyway")
	hasNot(t, "unassigned", row, approve)
	has(t, "groups", waiting, "Sender not assigned to a bank", "<b>Example Bank</b>")
	row = tplRowOf(t, waiting, retired)
	has(t, "retired sender", row, "Sender OLDSND is retired", `href="/senders?q=OLDSND"`)

	problems := e.get("/templates?show=problems").Body
	hasNot(t, "problems", problems, `id="t-`+good+`"`, `id="t-`+active+`"`)
	for _, id := range []string{copied, never, unassigned, retired} {
		tplRowOf(t, problems, id)
	}

	row = tplRowOf(t, e.get("/templates?show=phones").Body, active)
	has(t, "active", row, "on phones", `name="confirm" value="1" required`, "Withdraw it")
	hasNot(t, "active", row, "/activate", reject)

	// Withdrawn and rejected are told apart; both can be approved.
	e.post("/templates/"+active+"/withdraw?show=phones", url.Values{"confirm": {"1"}, "note": {"cut off"}})
	e.post("/templates/"+good+"/withdraw", nil)
	gone := e.get("/templates?show=withdrawn").Body
	has(t, "withdrawn", tplRowOf(t, gone, active), `<span class="tag bad">withdrawn</span>`, "Put back on phones", "cut off")
	has(t, "rejected", tplRowOf(t, gone, good), `<span class="tag bad">rejected</span>`,
		`/activate?show=withdrawn"><button class="approve" type="submit">Approve</button>`)
}

// A decision returns to the filter and search it was made in, at the next template.
func TestTemplateDecisionKeepsThePlace(t *testing.T) {
	e := newEnv(t)
	e.seedSenders()
	a, b := e.addTemplate(1, "FAKEBK", spendPattern, spendSample), e.addTemplate(2, "FAKEBK", spendPattern, spendSample)
	r := e.post("/templates/"+a+"/activate?q=example", nil)
	if want := "/templates?msg=activated&at=" + a + "&q=example#t-" + a; r.Code != 303 || r.Loc != want {
		t.Fatalf("%d %s, want %s", r.Code, r.Loc, want)
	}
	has(t, "anchor", tplRowOf(t, e.get("/templates?at="+a+"&q=example").Body, b), `<span class="at" id="t-`+a+`"></span>`)
	r = e.post("/templates/"+a+"/withdraw?show=phones", url.Values{"confirm": {"1"}})
	if !strings.HasPrefix(r.Loc, "/templates?msg=withdrawn&") || !strings.Contains(r.Loc, "show=phones") {
		t.Errorf("withdraw: %s", r.Loc)
	}
	if r = e.post("/templates/"+b+"/withdraw", nil); !strings.HasPrefix(r.Loc, "/templates?msg=tpl_rejected&") {
		t.Errorf("reject: %s", r.Loc)
	}
	contains(t, e.get("/templates"), "Nothing waits for you.")
	// After the last one of a list the page stays at its end.
	e.post("/templates/"+a+"/activate", nil)
	c, d := e.addTemplate(3, "FAKEBK", spendPattern, spendSample), e.addTemplate(4, "FAKEBK", spendPattern, spendSample)
	e.post("/templates/"+d+"/withdraw", nil)
	has(t, "end of the list", tplRowOf(t, e.get("/templates?at="+d).Body, c), `<span class="at" id="t-`+d+`"></span>`)
	hasNot(t, "unknown at", e.get("/templates?at=nope").Body, `class="at"`, "nope")
	// A bad address changes nothing.
	if r := e.post("/templates/"+b+"/activate?show=nope", nil); r.Code != 400 {
		t.Errorf("bad show: %d", r.Code)
	}
	if got := e.str(`SELECT status FROM sms_templates WHERE id = $1`, b); got != "withdrawn" {
		t.Errorf("status %s", got)
	}
}

func TestTemplateSearchFiltersAndPages(t *testing.T) {
	e := newEnv(t)
	e.seedSenders()
	for n := 1; n <= templatesPerPage+3; n++ {
		e.addTemplate(n, "FAKEBK", spendPattern, spendSample)
	}
	nw := e.addTemplate(900, "NWBANK", spendPattern, spendSample)
	first := e.get("/templates").Body
	has(t, "page 1", first, "1 to 50 of 54, page 1 of 2", `href="/templates?page=2">Next</a>`, "53 templates, 50 on this page")
	hasNot(t, "page 1", first, nw)
	second := e.get("/templates?page=99").Body
	has(t, "last page", second, "51 to 54 of 54", nw)
	// The page that holds the template named by at.
	has(t, "at", e.get("/templates?at="+nw).Body, "51 to 54 of 54")
	for _, q := range []string{"nwbank", "Northwind spend", "NORTHWIND", nw} {
		body := e.get("/templates?q=" + url.QueryEscape(q)).Body
		has(t, q, body, "Waiting for you (1)", nw)
	}
	contains(t, e.get("/templates?q=%25"), "Nothing here matches")
	contains(t, e.get("/templates?show=phones&q=nwbank"), "On phones (0)", `name="show" value="phones"`)
	if r := e.get("/templates?show=nope"); r.Code != 400 {
		t.Errorf("bad show: %d", r.Code)
	}
}

// Every seeded template has a message in the bank's wording that it reads, so
// none is listed as a problem and each shows what phones take from it.
func TestSeededTemplatesReadTheirExamples(t *testing.T) {
	e := newEnv(t)
	dir := filepath.Join("..", "..", "..", "db", "seeds")
	for _, f := range []string{"0110_catalog_issuers.sql", "0300_sms_senders_templates.sql"} {
		sql, err := os.ReadFile(filepath.Join(dir, f))
		if err != nil {
			t.Fatal(err)
		}
		if _, err := e.db.Exec(context.Background(), string(sql)); err != nil {
			t.Fatalf("%s: %v", f, err)
		}
	}
	s := &server{db: e.db}
	var err error
	if s.examples, err = loadSeedExamples(); err != nil {
		t.Fatal(err)
	}
	rows, err := s.templateRows(context.Background(), "")
	if err != nil || len(rows) < 100 {
		t.Fatalf("%d templates, %v", len(rows), err)
	}
	for _, x := range s.withExamples(rows) {
		if x.Blocked() || len(x.Example.Parts) < 2 || len(x.Example.Values) == 0 || x.Example.FromPhone {
			t.Errorf("%s: %+v", x.ID, x.Example)
		}
	}
	body := e.get("/templates?show=phones&q=hdfc-cc-spend-v1").Body
	row := tplRowOf(t, body, "hdfc-cc-spend-v1")
	has(t, "hdfc", row, "An invented message.", "Written by hand",
		`Spent Rs.<mark class="money">1,249.00&nbsp;<i>Amount</i></mark> On HDFC Bank Card <mark class="cardno">4821&nbsp;<i>Card ending</i></mark>`,
		"₹1,249.00", "20 Dec 2026", "19:42:11")
	has(t, "from memory", tplRowOf(t, e.get("/templates?q=hdfc-cc-statement-v1").Body, "hdfc-cc-statement-v1"), "Wording from memory", "Total due")
}

func TestTemplateExampleEscapedAndScrubbed(t *testing.T) {
	e := newEnvWith(t, publicCfg())
	e.seedSenders()
	const x = `<script>alert(1)</script>`
	id := e.addTemplate(1, "FAKEBK", strings.Replace(spendPattern, "spent", regexp.QuoteMeta(x), 1), `Rs {AMT} `+x+` on card {CARD4} at `+x+` on {DATE:dd-MMM-yy}`)
	// Digits the scrubber would have hidden: the text is not shown at all.
	leak := e.addTemplate(2, "FAKEBK", spendPattern, `Rs 987.65 spent on card {CARD4} at {MERCHANT} on {DATE:dd-MMM-yy}`)
	rec := e.public("GET", publicBase+"/templates", nil, signedIn(nil))
	body := rec.Body.String()
	hasNot(t, "page", body, "<script", "987.65")
	row := tplRowOf(t, body, id)
	has(t, "marked", row, `<mark class="who">`+html.EscapeString(x)+`&nbsp;<i>Merchant</i></mark>`, `action="`+publicBase+`/templates/`+id+`/activate"`)
	if text := html.UnescapeString(tagRe.ReplaceAllString(row, "")); !strings.Contains(text, x) {
		t.Error("the example text is not on the page")
	}
	row = tplRowOf(t, body, leak)
	has(t, "hidden", row, "may hold personal details", "fails its example", "The pattern is not shown either")
	hasNot(t, "hidden", row, "/activate", "<pre>", "spent on card")
	checkSecurityHeaders(t, "/templates", rec.Header())
	if rec := e.public("GET", publicBase+"/templates", nil, nil); rec.Code != 401 {
		t.Errorf("no login: %d", rec.Code)
	}
	if rec := e.public("POST", publicBase+"/templates/"+id+"/activate", url.Values{}, signedIn(map[string]string{"Sec-Fetch-Site": "cross-site"})); rec.Code != 403 {
		t.Errorf("cross-site: %d", rec.Code)
	}
}

func TestIndianGrouping(t *testing.T) {
	for n, want := range map[int64]string{0: "0", 999: "999", 1000: "1,000", 123456: "1,23,456", 12345678: "1,23,45,678"} {
		if got := grouped(n); got != want {
			t.Errorf("%d: %s", n, got)
		}
	}
	if got := valueText("amount", int64(1250), "USD"); got != "USD 12.50" {
		t.Error(got)
	}
}

// What fails its example cannot reach phones, whatever the address says; a sender
// without a bank is no reason to refuse (P38, P61).
func TestApproveRefusedWhenTheExampleFails(t *testing.T) {
	e := newEnv(t)
	e.seedSenders()
	for n, c := range []struct{ sender, pattern, sample, problem string }{
		{"FAKEBK", `^X` + spendPattern[1:], spendSample, "does not fit this message"},
		{"FAKEBK", spendPattern, "Rs 987.65 spent on card {CARD4} at {MERCHANT} on {DATE:dd-MMM-yy}", "personal details"},
		{"FAKEBK", spendPattern, "Rs {AMT} spent on card {CARD4} at {MERCHANT} on {DATE:dd}", ""},
		{"ZZTEST", spendPattern, spendSample, "ok"},
	} {
		id := e.addTemplate(n+1, c.sender, c.pattern, c.sample)
		r := e.post("/templates/"+id+"/activate", url.Values{"note": {"anyway"}})
		status := e.str(`SELECT status FROM sms_templates WHERE id = $1`, id)
		if c.problem == "ok" {
			if r.Code != 303 || status != "active" {
				t.Errorf("%s: %d, %s", c.sender, r.Code, status)
			}
			continue
		}
		if r.Code != 409 || status != "candidate" || !strings.Contains(r.Body, "cannot go to phones") || !strings.Contains(r.Body, c.problem) {
			t.Errorf("%d: %d, %s\n%s", n, r.Code, status, r.Body)
		}
	}
}

func markTemplate(pattern, fields string) templates.Template {
	rail := "card"
	return templates.Template{FormatVersion: 1, ID: "mark-test-v1", Senders: []string{"FAKEBK"}, EventType: "spend", Rail: &rail,
		FundingSource: "credit_card", Pattern: pattern, Fields: []byte(fields), Priority: 1, Status: "candidate", Origin: "curated"}
}

// The marks are cut at the positions the pattern captured, not by looking for the text.
func TestExampleMarks(t *testing.T) {
	const amt, lim = `[0-9,]+(?:\.[0-9]{1,2})?`, `{"amount":{"group":"amt"},"available_limit":{"group":"lim"},"card_last4":{"group":"card"}`
	for _, c := range []struct{ name, pattern, fields, sms, marked, values string }{
		{"the same digits three times", `limit (?<lim>` + amt + `) card (?<card>[0-9]{4}) spent (?<amt>` + amt + `)$`, lim + `}`,
			"No 1234 limit 1234 card 1234 spent 1234",
			"No 1234 limit [1234|Limit left] card [1234|Card ending] spent [1234|Amount]", "Amount=₹1,234.00;Card ending=1234;Limit left=₹1,234.00"},
		{"lines and Unicode", `^₹(?<amt>` + amt + `) – कार्ड (?<card>[0-9]{4}) at (?<shop>.+?) ✓`,
			`{"amount":{"group":"amt"},"card_last4":{"group":"card"},"merchant":{"group":"shop"}}`,
			"\n₹50\u00a0–\r\n  कार्ड 4321\tat Café  दुकान 😀 ✓ ₹50",
			"₹[50|Amount] – कार्ड [4321|Card ending] at [Café दुकान 😀|Merchant] ✓ ₹50", "Amount=₹50.00;Card ending=4321;Merchant=Café दुकान 😀"},
		{"an optional group that is absent", `^Rs (?<amt>` + amt + `) card (?<card>[0-9]{4})(?: limit (?<lim>` + amt + `))?`, lim + `}`,
			"Rs 5 card 4321", "Rs [5|Amount] card [4321|Card ending]", "Amount=₹5.00;Card ending=4321"},
		{"a longer printed ending", `^Rs (?<amt>` + amt + `) card (?<card>[0-9]{4,8})`, `{"amount":{"group":"amt"},"card_last4":{"group":"card"}}`,
			"Rs 5 card 91234", "Rs [5|Amount] card [91234|Card ending]", "Amount=₹5.00;Card ending=1234"},
		{"one inside another, at its start", `^Rs (?<amt>` + amt + `) at (?<shop>(?<ref>[A-Z0-9]{6}) .+?) card (?<card>[0-9]{4})`,
			`{"amount":{"group":"amt"},"card_last4":{"group":"card"},"merchant":{"group":"shop"},"txn_ref":{"group":"ref"}}`,
			"Rs 5 at ABC123 STORE card 4321", "Rs [5|Amount] at [ABC123 STORE|Merchant] card [4321|Card ending]",
			"Amount=₹5.00;Card ending=4321;Merchant=ABC123 STORE;Reference=ABC123 inside Merchant"},
		{"a shop named like a date", `^(?<cur>[A-Z]{3}) (?<amt>` + amt + `) card (?<card>[0-9]{4}) at (?<shop>.+)$`,
			`{"amount":{"group":"amt"},"currency":{"group":"cur"},"card_last4":{"group":"card"},"merchant":{"group":"shop"}}`,
			"USD 12.5 card 4321 at 2026-01-02", "[USD|Currency] [12.5|Amount] card [4321|Card ending] at [2026-01-02|Merchant]",
			"Amount=USD 12.50;Currency=USD;Card ending=4321;Merchant=2026-01-02"},
	} {
		s := &server{examples: map[string]seedExample{"mark-test-v1": {ReceivedAt: generatedAt, SMS: c.sms}}}
		got := s.exampleOf(markTemplate(c.pattern, c.fields))
		var marked strings.Builder
		for _, p := range got.Parts {
			if p.Label == "" {
				marked.WriteString(p.Text)
			} else {
				fmt.Fprintf(&marked, "[%s|%s]", p.Text, p.Label)
			}
		}
		var values []string
		for _, v := range got.Values {
			x := v.Label + "=" + v.Text
			if v.Inside != "" {
				x += " inside " + v.Inside
			}
			values = append(values, x)
		}
		if got.Problem != "" || marked.String() != c.marked || strings.Join(values, ";") != c.values {
			t.Errorf("%s:\n%s\n%s\n%s %s", c.name, marked.String(), strings.Join(values, ";"), got.Problem, got.Detail)
		}
	}
}

// Every field and event type of the format has words on the page: a captured
// value without a name would be left out.
func TestEveryFieldAndEventHasWords(t *testing.T) {
	raw, err := os.ReadFile(filepath.Join("..", "..", "..", "docs", "specs", "template.schema.json"))
	if err != nil {
		t.Fatal(err)
	}
	var schema struct {
		Properties struct {
			EventType struct{ Enum []string } `json:"event_type"`
			Fields    struct {
				Properties map[string]json.RawMessage
			}
		}
	}
	if err := json.Unmarshal(raw, &schema); err != nil {
		t.Fatal(err)
	}
	known := map[string]bool{}
	for _, f := range tplFields {
		known[f.name] = true
	}
	if n := len(schema.Properties.Fields.Properties); n == 0 || n != len(known) {
		t.Errorf("%d fields in the schema, %d on the page", n, len(known))
	}
	for f := range schema.Properties.Fields.Properties {
		if !known[f] {
			t.Errorf("field %s has no label", f)
		}
	}
	if len(schema.Properties.EventType.Enum) == 0 {
		t.Error("no event types in the schema")
	}
	for _, ev := range schema.Properties.EventType.Enum {
		if k := tplKind(ev, nil, "credit_card"); k == strings.ReplaceAll(ev, "_", " ") {
			t.Errorf("event type %s has no words", ev)
		}
	}
}
