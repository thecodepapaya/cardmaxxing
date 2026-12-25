package main

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
)

const extractionSchema = `{"type":"object","required":["facts"],"properties":{"facts":{"type":"array"}}}`
const templateSchema = `{"type":"object","properties":{"event_type":{},"rail":{},"funding_source":{},"pattern":{},"fields":{},"description":{}}}`

func chatBody(t *testing.T, schemaName, schema, system, user string) []byte {
	t.Helper()
	body := map[string]any{
		"model": "openai/gpt-6-luna",
		"messages": []map[string]any{
			{"role": "system", "content": system},
			{"role": "user", "content": user},
		},
		"temperature": 0,
		"response_format": map[string]any{
			"type":        "json_schema",
			"json_schema": map[string]any{"name": schemaName, "strict": true, "schema": json.RawMessage(schema)},
		},
	}
	b, err := json.Marshal(body)
	if err != nil {
		t.Fatal(err)
	}
	return b
}

func newTestServer(t *testing.T, mode string, canned []Canned) (*Server, *httptest.Server) {
	t.Helper()
	s, err := NewServer(mode, canned, true)
	if err != nil {
		t.Fatal(err)
	}
	ts := httptest.NewServer(s.Handler())
	t.Cleanup(ts.Close)
	return s, ts
}

type chatReply struct {
	Choices []struct {
		Message struct {
			Content string `json:"content"`
		} `json:"message"`
		FinishReason string `json:"finish_reason"`
	} `json:"choices"`
	Usage struct {
		PromptTokens     int `json:"prompt_tokens"`
		CompletionTokens int `json:"completion_tokens"`
	} `json:"usage"`
	Error *struct {
		Code    int    `json:"code"`
		Message string `json:"message"`
	} `json:"error"`
}

func post(t *testing.T, url string, body []byte, auth bool) (int, chatReply) {
	t.Helper()
	req, _ := http.NewRequest(http.MethodPost, url+"/chat/completions", bytes.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	if auth {
		req.Header.Set("Authorization", "Bearer test-key")
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = resp.Body.Close() }()
	var r chatReply
	if err := json.NewDecoder(resp.Body).Decode(&r); err != nil {
		t.Fatal(err)
	}
	return resp.StatusCode, r
}

func content(t *testing.T, r chatReply) map[string]any {
	t.Helper()
	if len(r.Choices) != 1 {
		t.Fatalf("want 1 choice, got %d", len(r.Choices))
	}
	var m map[string]any
	if err := json.Unmarshal([]byte(r.Choices[0].Message.Content), &m); err != nil {
		t.Fatalf("content is not JSON: %v", err)
	}
	return m
}

var cannedFacts = Canned{
	Name:  "doc-a",
	Match: []string{"E2E-DOC-A"},
	Kind:  KindExtraction,
	Content: json.RawMessage(`{"facts":[{"entity_type":"issuer","entity_id":"e2e-bank","field":"typical_grace_days",
		"value_json":"20","effective_from":null,"effective_to":null,"page":1,"quote":"due 20 days after the statement"}]}`),
	Status: 200,
}

func TestExtractionCannedMatch(t *testing.T) {
	_, ts := newTestServer(t, ModeNormal, []Canned{cannedFacts})
	status, r := post(t, ts.URL, chatBody(t, "catalog_facts", extractionSchema, "sys", "=== Page 1 ===\nE2E-DOC-A text"), true)
	if status != 200 {
		t.Fatalf("status %d", status)
	}
	m := content(t, r)
	facts := m["facts"].([]any)
	if len(facts) != 1 || facts[0].(map[string]any)["quote"] != "due 20 days after the statement" {
		t.Fatalf("unexpected facts %v", facts)
	}
	if r.Choices[0].FinishReason != "stop" || r.Usage.PromptTokens < 1 || r.Usage.CompletionTokens < 1 {
		t.Fatalf("bad envelope %+v", r)
	}
}

func TestExtractionDefaultIsEmpty(t *testing.T) {
	_, ts := newTestServer(t, ModeNormal, []Canned{cannedFacts})
	_, r := post(t, ts.URL, chatBody(t, "catalog_facts", extractionSchema, "sys", "some other document"), true)
	if facts := content(t, r)["facts"].([]any); len(facts) != 0 {
		t.Fatalf("want no facts, got %v", facts)
	}
}

func TestFabricatedCitationByMarker(t *testing.T) {
	_, ts := newTestServer(t, ModeNormal, []Canned{cannedFacts})
	user := "E2E-DOC-A\nFAKE-OPENROUTER-MODE:fabricated-citation"
	_, r := post(t, ts.URL, chatBody(t, "catalog_facts", extractionSchema, "sys", user), true)
	f := content(t, r)["facts"].([]any)[0].(map[string]any)
	if f["quote"] != FabricatedQuote {
		t.Fatalf("quote not fabricated: %v", f["quote"])
	}
	if strings.Contains(user, FabricatedQuote) {
		t.Fatal("fabricated quote must not occur in the input")
	}
}

func TestFabricatedCitationServerMode(t *testing.T) {
	s, ts := newTestServer(t, ModeNormal, []Canned{cannedFacts})
	req, _ := http.NewRequest(http.MethodPut, ts.URL+"/_admin/mode", strings.NewReader(`{"mode":"fabricated-citation"}`))
	resp, err := http.DefaultClient.Do(req)
	if err != nil || resp.StatusCode != 200 {
		t.Fatalf("put mode: %v %v", err, resp)
	}
	_ = resp.Body.Close()
	_, r := post(t, ts.URL, chatBody(t, "catalog_facts", extractionSchema, "sys", "E2E-DOC-A"), true)
	if q := content(t, r)["facts"].([]any)[0].(map[string]any)["quote"]; q != FabricatedQuote {
		t.Fatalf("quote %v", q)
	}
	if s.mode != ModeFabricatedCitation {
		t.Fatal("mode not stored")
	}
}

// The fixture 35 scrubbed sample must derive exactly the fixture's pattern.
func TestDeriveTemplateMatchesSpecFixture(t *testing.T) {
	raw, err := os.ReadFile(filepath.Join("..", "..", "docs", "specs", "fixtures", "templates", "35-generated-template-and-rehydration.json"))
	if err != nil {
		t.Skipf("spec fixture not available: %v", err)
	}
	var fx struct {
		Templates []struct {
			Pattern        string         `json:"pattern"`
			Fields         map[string]any `json:"fields"`
			ScrubbedSample string         `json:"scrubbed_sample"`
		} `json:"templates"`
		Rehydration []struct {
			Text string `json:"text"`
		} `json:"rehydration"`
	}
	if err := json.Unmarshal(raw, &fx); err != nil {
		t.Fatal(err)
	}
	want := fx.Templates[0]
	got, err := DeriveTemplate(want.ScrubbedSample, "spend")
	if err != nil {
		t.Fatal(err)
	}
	if got["pattern"] != want.Pattern {
		t.Fatalf("pattern\n got %s\nwant %s", got["pattern"], want.Pattern)
	}
	gotFields, _ := json.Marshal(got["fields"])
	wantFields, _ := json.Marshal(want.Fields)
	if string(gotFields) != string(wantFields) {
		t.Fatalf("fields\n got %s\nwant %s", gotFields, wantFields)
	}
	re := regexp.MustCompile(want.Pattern)
	for _, rh := range fx.Rehydration {
		if !re.MatchString(rh.Text) {
			t.Fatalf("derived pattern does not match %q", rh.Text)
		}
	}
}

func TestDeriveTemplateUPIBankAccount(t *testing.T) {
	got, err := DeriveTemplate("Rs.{AMT} debited from A/c XX{ACCT} to {VPA} on {DATE:dd-MMM-yy}. UPI Ref {REF}. Bal Rs.{BAL}", "")
	if err != nil {
		t.Fatal(err)
	}
	if got["rail"] != "upi" || got["funding_source"] != "bank_account" {
		t.Fatalf("rail/funding %v %v", got["rail"], got["funding_source"])
	}
	fields := got["fields"].(map[string]any)
	for _, f := range []string{"amount", "account_suffix", "vpa", "txn_date", "upi_ref", "available_balance"} {
		if _, ok := fields[f]; !ok {
			t.Fatalf("missing field %s in %v", f, fields)
		}
	}
	if p := got["pattern"].(string); strings.Contains(p, "._-]") { // rule T02: a - in a class is escaped
		t.Fatalf("pattern outside the dialect: %s", p)
	}
	re := regexp.MustCompile(got["pattern"].(string))
	sms := "Rs.1,234.56 debited from A/c XX5566 to merchant01@ybl on 05-Nov-26. UPI Ref 600112345678. Bal Rs.98,765.43"
	m := re.FindStringSubmatch(sms)
	if m == nil {
		t.Fatalf("pattern %s does not match %q", got["pattern"], sms)
	}
	if m[re.SubexpIndex("acct")] != "5566" || m[re.SubexpIndex("ref")] != "600112345678" {
		t.Fatalf("bad captures %v", m)
	}
}

func TestTemplateDerivedFromPrompt(t *testing.T) {
	_, ts := newTestServer(t, ModeNormal, nil)
	user := "Sender: TESTBK\nEvent type hint: refund\nScrubbed text: Rs.{AMT} refunded to card XX{CARD4} by {MERCHANT}"
	status, r := post(t, ts.URL, chatBody(t, "sms_template", templateSchema, "Placeholders like {AMT} and {BAL} ...", user), true)
	if status != 200 {
		t.Fatalf("status %d %+v", status, r.Error)
	}
	m := content(t, r)
	if m["event_type"] != "refund" {
		t.Fatalf("event_type %v", m["event_type"])
	}
	if m["pattern"] != `^Rs\.(?<amt>[0-9,]+(?:\.[0-9]{1,2})?) refunded to card XX(?<card>[0-9]{4}) by (?<merchant>.+?)$` {
		t.Fatalf("pattern %v", m["pattern"])
	}
}

func TestTemplateFromJSONUserMessage(t *testing.T) {
	_, ts := newTestServer(t, ModeNormal, nil)
	user := `{"sender_id":"TESTBK","scrubbed_text":"Paid Rs.{AMT} on card XX{CARD4}","event_type_hint":"spend"}`
	_, r := post(t, ts.URL, chatBody(t, "template", templateSchema, "sys", user), true)
	if p := content(t, r)["pattern"]; p != `^Paid Rs\.(?<amt>[0-9,]+(?:\.[0-9]{1,2})?) on card XX(?<card>[0-9]{4})$` {
		t.Fatalf("pattern %v", p)
	}
}

func TestInvalidTemplateMarker(t *testing.T) {
	_, ts := newTestServer(t, ModeNormal, nil)
	user := "Scrubbed text: Rs.{AMT} spent on card XX{CARD4} FAKE-OPENROUTER-MODE:invalid-template"
	_, r := post(t, ts.URL, chatBody(t, "template", templateSchema, "sys", user), true)
	p := content(t, r)["pattern"].(string)
	if !strings.Contains(p, "(?=") || !strings.Contains(strings.ReplaceAll(p, `\`, ""), "{AMT}") {
		t.Fatalf("pattern is not invalid as promised: %s", p)
	}
}

func TestCannedTemplateWinsOverDerivation(t *testing.T) {
	c := Canned{Name: "t", Match: []string{"MARKER-T"}, Kind: KindTemplate,
		Content: json.RawMessage(`{"event_type":"spend","rail":"card","funding_source":"credit_card","pattern":"^x","fields":{"amount":{"group":"a"}},"description":"canned"}`), Status: 200}
	_, ts := newTestServer(t, ModeNormal, []Canned{c})
	_, r := post(t, ts.URL, chatBody(t, "template", templateSchema, "sys", "Scrubbed text: MARKER-T {AMT}"), true)
	if d := content(t, r)["description"]; d != "canned" {
		t.Fatalf("description %v", d)
	}
}

func TestUnavailableAndAuth(t *testing.T) {
	_, ts := newTestServer(t, ModeNormal, nil)
	status, r := post(t, ts.URL, chatBody(t, "catalog_facts", extractionSchema, "sys", "x FAKE-OPENROUTER-MODE:unavailable"), true)
	if status != 503 || r.Error == nil || r.Error.Code != 503 {
		t.Fatalf("want 503 error, got %d %+v", status, r.Error)
	}
	status, _ = post(t, ts.URL, chatBody(t, "catalog_facts", extractionSchema, "sys", "x"), false)
	if status != 401 {
		t.Fatalf("want 401 without key, got %d", status)
	}
}

func TestCannedErrorStatus(t *testing.T) {
	c := Canned{Name: "boom", Match: []string{"BOOM"}, Kind: KindAny, Status: 500}
	_, ts := newTestServer(t, ModeNormal, []Canned{c})
	status, r := post(t, ts.URL, chatBody(t, "catalog_facts", extractionSchema, "sys", "BOOM"), true)
	if status != 500 || r.Error == nil {
		t.Fatalf("want 500 error, got %d", status)
	}
}

func TestRequestLog(t *testing.T) {
	_, ts := newTestServer(t, ModeNormal, []Canned{cannedFacts})
	post(t, ts.URL, chatBody(t, "catalog_facts", extractionSchema, "sys", "E2E-DOC-A"), true)
	post(t, ts.URL, chatBody(t, "catalog_facts", extractionSchema, "sys", "nothing"), false)
	resp, err := http.Get(ts.URL + "/_admin/requests")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = resp.Body.Close() }()
	var out struct {
		Requests []Recorded `json:"requests"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&out); err != nil {
		t.Fatal(err)
	}
	if len(out.Requests) != 2 {
		t.Fatalf("want 2 recorded, got %d", len(out.Requests))
	}
	r0, r1 := out.Requests[0], out.Requests[1]
	if !r0.AuthHeader || r0.Kind != KindExtraction || r0.Canned != "doc-a" || r0.SchemaName != "catalog_facts" || r0.Status != 200 {
		t.Fatalf("bad record %+v", r0)
	}
	if r1.AuthHeader || r1.Status != 401 {
		t.Fatalf("bad record %+v", r1)
	}
	if _, ok := r0.Headers["Authorization"]; ok {
		t.Fatal("authorization header must not be recorded")
	}
	req, _ := http.NewRequest(http.MethodDelete, ts.URL+"/_admin/requests", nil)
	if resp, err := http.DefaultClient.Do(req); err != nil || resp.StatusCode != 204 {
		t.Fatalf("clear: %v", err)
	}
}

func TestLoadCanned(t *testing.T) {
	dir := t.TempDir()
	write := func(name, body string) {
		if err := os.WriteFile(filepath.Join(dir, name), []byte(body), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	write("b.json", `{"match":["B"],"kind":"template","content":{"pattern":"^b"}}`)
	write("a.json", `{"name":"first","match":["A"],"content":{"facts":[]}}`)
	cs, err := LoadCanned(dir)
	if err != nil {
		t.Fatal(err)
	}
	if len(cs) != 2 || cs[0].Name != "first" || cs[1].Name != "b" || cs[0].Kind != KindAny || cs[1].Status != 200 {
		t.Fatalf("bad load %+v", cs)
	}
	write("c.json", `{"match":["C"],"content":{},"unknown":1}`)
	if _, err := LoadCanned(dir); err == nil {
		t.Fatal("unknown property must be rejected")
	}
}

func TestTemplateFieldsShapedAsArrayWhenAsked(t *testing.T) {
	_, ts := newTestServer(t, ModeNormal, nil)
	arraySchema := `{"type":"object","properties":{"pattern":{"type":"string"},"fields":{"type":"array","items":{"type":"object","properties":{"field":{},"group":{},"format":{}}}}}}`
	user := "Sender id: TESTBK\nEvent type hint: spend\nScrubbed SMS:\nPaid Rs.{AMT} on card XX{CARD4} on {DATE:dd-MM-yy}"
	_, r := post(t, ts.URL, chatBody(t, "sms_template", arraySchema, "sys", user), true)
	fields, ok := content(t, r)["fields"].([]any)
	if !ok || len(fields) != 3 {
		t.Fatalf("fields not an array of 3: %v", content(t, r)["fields"])
	}
	first := fields[0].(map[string]any)
	if first["field"] != "amount" || first["group"] != "amt" || first["format"] != nil {
		t.Fatalf("first field %v", first)
	}
	last := fields[2].(map[string]any)
	if last["field"] != "txn_date" || last["format"] != "dd-MM-yy" {
		t.Fatalf("last field %v", last)
	}
}

const discoverySchema = `{"type":"object","required":["cards"],"properties":{"cards":{"type":"array"}}}`

func discoveryMessage(links ...string) string {
	lines := []string{"Issuer: Northwind Bank", "Page: http://127.0.0.1:4000/cards.html (part 1 of 1)", "",
		"Cards of this issuer already known (use the same spelling only when the page does):", "(none)", "",
		"Links on this page (text | URL):"}
	for _, l := range links {
		lines = append(lines, "- a card | "+l)
	}
	if len(links) == 0 {
		lines = append(lines, "(none)")
	}
	lines = append(lines, "", "Page text:", "[page 1]", "NW-LISTING Northwind Summit Credit Card", "Northwind Harbor Debit Card")
	return strings.Join(lines, "\n")
}

func TestDiscoveryDefaultIsEmpty(t *testing.T) {
	s, ts := newTestServer(t, ModeNormal, nil)
	code, r := post(t, ts.URL, chatBody(t, "listed_cards", discoverySchema, "list cards", discoveryMessage()), true)
	if code != 200 {
		t.Fatalf("status %d", code)
	}
	if cards := content(t, r)["cards"].([]any); len(cards) != 0 {
		t.Fatalf("want no cards, got %v", cards)
	}
	if got := s.log[0].Kind; got != KindDiscovery {
		t.Fatalf("kind %q, want discovery", got)
	}
}

func TestDiscoveryCannedProductURLIsChosenFromTheOfferedLinks(t *testing.T) {
	canned := []Canned{{
		Name: "listing", Match: []string{"NW-LISTING"}, Kind: KindDiscovery, Status: 200,
		Content: json.RawMessage(`{"cards": [
			{"name": "Northwind Summit Credit Card", "kind": "credit", "networks": [{"network": "visa", "quote": "x"}], "co_brand": null,
			 "quote": "Northwind Summit Credit Card", "product_url": "/summit.html"},
			{"name": "Northwind Harbor Debit Card", "kind": "debit", "networks": [], "co_brand": null,
			 "quote": "Northwind Harbor Debit Card", "product_url": null},
			{"name": "Northwind Gale Credit Card", "kind": "credit", "networks": [], "co_brand": null,
			 "quote": "x", "product_url": "/not-offered.html"},
			{"name": "Northwind Mist Credit Card", "kind": "credit", "networks": [], "co_brand": null,
			 "quote": "x", "product_url": ".html"}]}`),
	}}
	_, ts := newTestServer(t, ModeNormal, canned)
	msg := discoveryMessage("http://127.0.0.1:4000/summit.html", "http://127.0.0.1:4000/breeze.html")
	code, r := post(t, ts.URL, chatBody(t, "listed_cards", discoverySchema, `Choose "product_url" from the list "Links on this page".`, msg), true)
	if code != 200 {
		t.Fatalf("status %d", code)
	}
	cards := content(t, r)["cards"].([]any)
	got := make([]any, len(cards))
	for i, c := range cards {
		got[i] = c.(map[string]any)["product_url"]
	}
	// An ending one link has; null kept; an ending no link has; an ending two links have.
	want := []any{"http://127.0.0.1:4000/summit.html", nil, nil, nil}
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("product_url %d: got %v, want %v", i, got[i], want[i])
		}
	}
	// An extraction request with the same text does not get the discovery reply.
	code, r = post(t, ts.URL, chatBody(t, "facts", extractionSchema, "extract", msg), true)
	if code != 200 || len(content(t, r)["facts"].([]any)) != 0 {
		t.Fatalf("extraction request answered with the discovery reply (status %d)", code)
	}
}

func TestDiscoveryFabricatedCitation(t *testing.T) {
	canned := []Canned{{
		Name: "listing", Match: []string{"NW-LISTING"}, Kind: KindDiscovery, Status: 200,
		Content: json.RawMessage(`{"cards": [{"name": "Northwind Summit Credit Card", "kind": "credit",
			"networks": [], "co_brand": null, "quote": "Northwind Summit Credit Card", "product_url": null}]}`),
	}}
	_, ts := newTestServer(t, ModeFabricatedCitation, canned)
	_, r := post(t, ts.URL, chatBody(t, "listed_cards", discoverySchema, "list cards", discoveryMessage()), true)
	card := content(t, r)["cards"].([]any)[0].(map[string]any)
	if card["quote"] != FabricatedQuote {
		t.Fatalf("quote %q", card["quote"])
	}
}
