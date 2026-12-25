package templating

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"thecodepapaya.dev/cardmaxxing/api/internal/openrouter"
	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
	"thecodepapaya.dev/cardmaxxing/api/internal/ratelimit"
	"thecodepapaya.dev/cardmaxxing/api/internal/scrubcheck"
	"thecodepapaya.dev/cardmaxxing/api/internal/templates"
)

const testToken = "test-app-token-0123456789abcdefghijklmnop"

// All texts below are synthetic and already scrubbed.
const auSample = "INR {AMT} spent on AU Bank Credit Card XX{CARD4} at {MERCHANT} on {DATE:dd-MM-yyyy} {TIME:HH:mm:ss}. Avl Lmt INR {BAL}"

const auPattern = `^INR (?<amt>[0-9,]+(?:\.[0-9]{1,2})?) spent on AU Bank Credit Card XX(?<card>[0-9]{4}) at (?<merchant>.+?) on (?<date>[0-9]{2}-[0-9]{2}-[0-9]{4}) (?<time>[0-9]{2}:[0-9]{2}:[0-9]{2})\. Avl Lmt INR (?<lim>[0-9,]+(?:\.[0-9]{1,2})?)$`

func auOutput(pattern string) string {
	out := map[string]any{
		"event_type":     "spend",
		"rail":           "card",
		"funding_source": "credit_card",
		"pattern":        pattern,
		"fields": []map[string]any{
			{"field": "amount", "group": "amt", "format": nil},
			{"field": "card_last4", "group": "card", "format": nil},
			{"field": "merchant", "group": "merchant", "format": nil},
			{"field": "txn_date", "group": "date", "format": "dd-MM-yyyy"},
			{"field": "txn_time", "group": "time", "format": "HH:mm:ss"},
			{"field": "available_limit", "group": "lim", "format": nil},
		},
		"description": "AU Bank credit card spend with available limit.",
	}
	b, _ := json.Marshal(out)
	return string(b)
}

// fakeRepo is an in-memory Repo.
type fakeRepo struct {
	mu       sync.Mutex
	senders  map[string]string // id -> "active", "retired", "promotional" or "unverified"
	rows     []fakeRow
	withdraw map[string]bool // template ids that are withdrawn
	failNext error
	// completeFails makes this many Complete calls fail before succeeding.
	completeFails int
	completeCalls int
}

type fakeRow struct {
	RequestRecord
	status    string
	cache     bool
	completed Completion
}

func newFakeRepo() *fakeRepo {
	return &fakeRepo{senders: map[string]string{"AUBANK": "active", "HDFCBK": "active", "OLDBNK": "retired", "NWPROM": "promotional"}, withdraw: map[string]bool{}}
}

func (r *fakeRepo) SenderRefused(_ context.Context, id string) (bool, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.failNext != nil {
		err := r.failNext
		r.failNext = nil
		return false, err
	}
	st := r.senders[id]
	return st == "retired" || st == "promotional", nil
}

func (r *fakeRepo) senderStatus(id string) string {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.senders[id]
}

func (r *fakeRepo) CachedTemplateID(_ context.Context, sender, sha string) (string, bool, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	for i := len(r.rows) - 1; i >= 0; i-- {
		row := r.rows[i]
		id := row.completed.TemplateID
		if row.SenderID == sender && row.SHA256 == sha && row.status == "succeeded" && !r.withdraw[id] {
			return id, true, nil
		}
	}
	return "", false, nil
}

func (r *fakeRepo) CountModelRequestsSince(_ context.Context, since time.Time) (int, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	n := 0
	for _, row := range r.rows {
		if !row.cache && !row.CreatedAt.Before(since) {
			n++
		}
	}
	return n, nil
}

func (r *fakeRepo) InsertCacheHit(_ context.Context, rec RequestRecord, id string) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.rows = append(r.rows, fakeRow{RequestRecord: rec, status: "succeeded", cache: true,
		completed: Completion{Succeeded: true, TemplateID: id}})
	return nil
}

func (r *fakeRepo) InsertPending(_ context.Context, rec RequestRecord, since time.Time, limit int) (int64, bool, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if strings.Contains(rec.ScrubbedText, "0000") {
		panic("unscrubbed text reached the repository")
	}
	n := 0
	for _, row := range r.rows {
		if !row.cache && !row.CreatedAt.Before(since) {
			n++
		}
	}
	if n >= limit {
		return 0, false, nil
	}
	if _, ok := r.senders[rec.SenderID]; !ok {
		r.senders[rec.SenderID] = "unverified"
	}
	r.rows = append(r.rows, fakeRow{RequestRecord: rec, status: "pending"})
	return int64(len(r.rows)), true, nil
}

func (r *fakeRepo) Complete(_ context.Context, id int64, c Completion) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.completeCalls++
	if r.completeFails > 0 {
		r.completeFails--
		return errors.New("transient database error")
	}
	row := &r.rows[id-1]
	if row.status != "pending" {
		return errors.New("not pending")
	}
	row.status = "failed"
	if c.Succeeded {
		row.status = "succeeded"
	}
	row.completed = c
	return nil
}

func (r *fakeRepo) last() fakeRow {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.rows[len(r.rows)-1]
}

// fakeStore is an in-memory TemplateStore.
type fakeStore struct {
	mu   sync.Mutex
	byID map[string]templates.Template
	next int64
}

func newFakeStore() *fakeStore { return &fakeStore{byID: map[string]templates.Template{}, next: 7000} }

func (s *fakeStore) InsertCandidate(_ context.Context, t templates.Template) (templates.Template, bool, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for id, e := range s.byID {
		if e.EventType == t.EventType && e.Pattern == t.Pattern {
			found := false
			for _, snd := range e.Senders {
				found = found || snd == t.Senders[0]
			}
			if !found {
				e.Senders = append(append([]string(nil), e.Senders...), t.Senders[0])
				s.next++
				e.Version = s.next
				s.byID[id] = e
			}
			return e, true, nil
		}
	}
	s.next++
	t.Version = s.next
	t.Status = "candidate"
	s.byID[t.ID] = t
	return t, false, nil
}

func (s *fakeStore) Get(_ context.Context, id string) (templates.Template, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	t, ok := s.byID[id]
	if !ok {
		return templates.Template{}, errors.New("not found")
	}
	return t, nil
}

type env struct {
	repo  *fakeRepo
	store *fakeStore
	llm   *openrouter.Fake
	svc   *Service
	h     http.Handler
	now   time.Time
}

func newEnv(t *testing.T, burst int) *env {
	t.Helper()
	e := &env{repo: newFakeRepo(), store: newFakeStore(), llm: &openrouter.Fake{},
		now: time.Date(2026, 12, 23, 15, 0, 0, 0, ist)}
	e.svc = &Service{Repo: e.repo, Store: e.store, LLM: e.llm, Validate: templates.Validate,
		Now: func() time.Time { return e.now }, DailyCap: 5}
	e.h = Handler(testToken, ratelimit.New(60, burst, func() time.Time { return e.now }), nil, e.svc)
	return e
}

type reply struct {
	code  int
	body  map[string]any
	retry string
}

func (e *env) post(t *testing.T, token, body string) reply {
	t.Helper()
	r := httptest.NewRequest(http.MethodPost, "/v1/templates/generate", strings.NewReader(body))
	r.RemoteAddr = "192.0.2.10:5555"
	if token != "" {
		r.Header.Set("X-App-Token", token)
	}
	rec := httptest.NewRecorder()
	e.h.ServeHTTP(rec, r)
	var m map[string]any
	if err := json.Unmarshal(rec.Body.Bytes(), &m); err != nil {
		t.Fatalf("response is not JSON: %q", rec.Body.String())
	}
	// Every response, whatever its status, must be uncacheable (a CDN sits in front).
	if cc := rec.Header().Get("Cache-Control"); cc != "no-store" {
		t.Errorf("status %d: Cache-Control = %q, want no-store", rec.Code, cc)
	}
	return reply{code: rec.Code, body: m, retry: rec.Header().Get("Retry-After")}
}

func errCode(r reply) string {
	e, _ := r.body["error"].(map[string]any)
	s, _ := e["code"].(string)
	return s
}

func reqBody(sender, text string, hint string) string {
	m := map[string]any{"sender_id": sender, "scrubbed_text": text, "scrub_rules": scrubcheck.SHA256}
	if hint != "" {
		m["event_type_hint"] = hint
	}
	b, _ := json.Marshal(m)
	return string(b)
}

func TestGenerateSuccessThenCache(t *testing.T) {
	e := newEnv(t, 10)
	e.llm.Replies = []openrouter.FakeReply{{Response: platform.ChatResponse{
		Content: auOutput(auPattern), Model: "openai/gpt-6-luna", PromptTokens: 900, CompletionTokens: 200}}}

	r := e.post(t, testToken, reqBody("AUBANK", auSample, "spend"))
	if r.code != http.StatusOK {
		t.Fatalf("status %d body %v", r.code, r.body)
	}
	if r.body["cached"] != false {
		t.Fatalf("cached = %v", r.body["cached"])
	}
	tpl := r.body["template"].(map[string]any)
	wantID := TemplateID("spend", auPattern)
	checks := map[string]any{
		"id": wantID, "status": "candidate", "origin": "generated", "priority": float64(90),
		"format_version": float64(1), "scrubbed_sample": auSample, "pattern": auPattern, "rail": "card",
	}
	for k, want := range checks {
		if tpl[k] != want {
			t.Errorf("template.%s = %v, want %v", k, tpl[k], want)
		}
	}
	if s := tpl["senders"].([]any); len(s) != 1 || s[0] != "AUBANK" {
		t.Errorf("senders = %v", s)
	}
	if !strings.HasPrefix(wantID, "gen-") || len(wantID) != 20 {
		t.Errorf("id %q", wantID)
	}

	// The model saw only fixed instructions, the sender, the hint and the text.
	calls := e.llm.Calls()
	if len(calls) != 1 {
		t.Fatalf("llm calls = %d", len(calls))
	}
	c := calls[0]
	if c.Temperature != 0 || c.SchemaName == "" || len(c.JSONSchema) == 0 || len(c.Messages) != 2 {
		t.Fatalf("chat request = %+v", c)
	}
	if c.Messages[0].Content != systemPrompt {
		t.Error("system message is not the fixed prompt")
	}
	wantUser := "Sender id: AUBANK\nEvent type hint: spend\nScrubbed SMS:\n" + auSample
	if c.Messages[1].Content != wantUser {
		t.Errorf("user message = %q", c.Messages[1].Content)
	}

	row := e.repo.last()
	if row.status != "succeeded" || row.cache || row.completed.TemplateID != wantID ||
		row.completed.PromptTokens != 900 || row.completed.CompletionTokens != 200 || row.completed.Model != "openai/gpt-6-luna" {
		t.Fatalf("request row = %+v", row)
	}
	if row.EventTypeHint == nil || *row.EventTypeHint != "spend" {
		t.Fatalf("hint not recorded")
	}

	// Same sender and text again: answered from the database, no model call.
	r = e.post(t, testToken, reqBody("AUBANK", auSample, ""))
	if r.code != http.StatusOK || r.body["cached"] != true {
		t.Fatalf("second: %d %v", r.code, r.body)
	}
	if r.body["template"].(map[string]any)["id"] != wantID {
		t.Fatal("cache returned another template")
	}
	if len(e.llm.Calls()) != 1 {
		t.Fatal("cache hit called the model")
	}
	if row := e.repo.last(); !row.cache || row.status != "succeeded" {
		t.Fatalf("cache row = %+v", row)
	}

	// A withdrawn template is not served from cache, and a model answer
	// that matches the withdrawn row is refused rather than handed out.
	e.repo.withdraw[wantID] = true
	w := e.store.byID[wantID]
	w.Status = "withdrawn"
	e.store.byID[wantID] = w
	e.llm.Replies = []openrouter.FakeReply{{Response: platform.ChatResponse{Content: auOutput(auPattern)}}}
	r = e.post(t, testToken, reqBody("AUBANK", auSample, ""))
	if r.code != http.StatusBadGateway || errCode(r) != "invalid_model_output" || len(e.llm.Calls()) != 2 {
		t.Fatalf("after withdrawal: %d %v calls=%d", r.code, r.body, len(e.llm.Calls()))
	}
	if row := e.repo.last(); row.status != "failed" || row.completed.Error != "withdrawn_template" {
		t.Fatalf("row = %+v", row)
	}
}

func TestGenerateRejectsBadRequests(t *testing.T) {
	e := newEnv(t, 100)
	long := strings.Repeat("Rs.{AMT} ", 223) // 2007 code points
	cases := []struct {
		name, token, body string
		status            int
		code              string
	}{
		{"no token", "", reqBody("AUBANK", auSample, ""), 401, "unauthorized"},
		{"wrong token", testToken + "x", reqBody("AUBANK", auSample, ""), 401, "unauthorized"},
		{"not json", testToken, "{", 400, "bad_request"},
		{"unknown field", testToken, `{"sender_id":"AUBANK","scrubbed_text":"x {AMT}","device":"d"}`, 400, "bad_request"},
		{"trailing data", testToken, `{"sender_id":"AUBANK","scrubbed_text":"x {AMT}"} {}`, 400, "bad_request"},
		{"missing sender", testToken, `{"scrubbed_text":"x {AMT}"}`, 400, "bad_request"},
		{"sender not a string", testToken, `{"sender_id":7,"scrubbed_text":"x {AMT}"}`, 400, "bad_request"},
		{"sender lower case", testToken, reqBody("au-bank", auSample, ""), 422, "unknown_sender"},
		{"sender with hyphen", testToken, reqBody("AD-NWBANK", auSample, ""), 422, "unknown_sender"},
		{"sender too short", testToken, reqBody("N", auSample, ""), 422, "unknown_sender"},
		{"sender too long", testToken, reqBody(strings.Repeat("N", 21), auSample, ""), 422, "unknown_sender"},
		{"sender empty", testToken, reqBody("", auSample, ""), 422, "unknown_sender"},
		{"sender digits only", testToken, reqBody("567678", auSample, ""), 422, "unknown_sender"},
		{"sender phone number", testToken, reqBody("919000000001", auSample, ""), 422, "unknown_sender"},
		{"sender with plus", testToken, reqBody("+919000000001", auSample, ""), 422, "unknown_sender"},
		{"sender non-ascii letter", testToken, reqBody("NWBÄNK", auSample, ""), 422, "unknown_sender"},
		{"sender full-width", testToken, reqBody("ＮＷＢＡＮＫ", auSample, ""), 422, "unknown_sender"},
		{"sender with newline", testToken, reqBody("NWBANK\n", auSample, ""), 422, "unknown_sender"},
		{"retired sender", testToken, reqBody("OLDBNK", auSample, ""), 422, "unknown_sender"},
		{"promotional sender", testToken, reqBody("NWPROM", auSample, ""), 422, "unknown_sender"},
		{"unknown sender, card digits", testToken, reqBody("ZZTEST", "Spent on card XX1234 at {MERCHANT}", ""), 422, "unscrubbed_text"},
		{"unknown sender, amount", testToken, reqBody("ZZTEST", "Rs.500 spent on card XX{CARD4}", ""), 422, "unscrubbed_text"},
		{"unknown sender, too long", testToken, reqBody("ZZTEST", long, ""), 422, "text_too_long"},
		{"missing text", testToken, `{"sender_id":"AUBANK"}`, 400, "bad_request"},
		{"empty text", testToken, reqBody("AUBANK", "", ""), 400, "bad_request"},
		{"rules hash upper case", testToken, `{"sender_id":"AUBANK","scrubbed_text":"x {AMT}","scrub_rules":"` + strings.Repeat("A", 64) + `"}`, 400, "bad_request"},
		{"rules hash short", testToken, `{"sender_id":"AUBANK","scrubbed_text":"x {AMT}","scrub_rules":"abc"}`, 400, "bad_request"},
		{"bad hint", testToken, reqBody("AUBANK", auSample, "purchase"), 400, "bad_request"},
		{"too long", testToken, reqBody("AUBANK", long, ""), 422, "text_too_long"},
		{"card digits", testToken, reqBody("AUBANK", "Spent on card XX1234 at {MERCHANT}", ""), 422, "unscrubbed_text"},
		{"phone", testToken, reqBody("AUBANK", "Rs.{AMT} spent. Call 18000000000", ""), 422, "unscrubbed_text"},
		{"amount", testToken, reqBody("AUBANK", "Rs.500 spent on card XX{CARD4}", ""), 422, "unscrubbed_text"},
		{"amount inr", testToken, reqBody("AUBANK", "INR 75.20 spent on card XX{CARD4}", ""), 422, "unscrubbed_text"},
		{"vpa", testToken, reqBody("AUBANK", "Rs.{AMT} sent to someone@okbank", ""), 422, "unscrubbed_text"},
		{"url", testToken, reqBody("AUBANK", "Rs.{AMT} spent. Details https://example.com/x", ""), 422, "unscrubbed_text"},
		{"full-width digits", testToken, reqBody("AUBANK", "Spent on card XX１２３４ at {MERCHANT}", ""), 422, "unscrubbed_text"},
		{"devanagari digits", testToken, reqBody("AUBANK", "Spent on card XX१२३४ at {MERCHANT}", ""), 422, "unscrubbed_text"},
		{"mixed-script digits", testToken, reqBody("AUBANK", "Spent on card XX12３४ at {MERCHANT}", ""), 422, "unscrubbed_text"},
		{"devanagari amount", testToken, reqBody("AUBANK", "Rs.५ spent on card XX{CARD4}", ""), 422, "unscrubbed_text"},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			r := e.post(t, c.token, c.body)
			if r.code != c.status || errCode(r) != c.code {
				t.Fatalf("got %d %q, want %d %q", r.code, errCode(r), c.status, c.code)
			}
			if msg, _ := r.body["error"].(map[string]any)["message"].(string); strings.Contains(msg, "XX") || strings.Contains(msg, "okbank") {
				t.Fatalf("error message echoes request content: %q", msg)
			}
		})
	}
	if len(e.llm.Calls()) != 0 || len(e.repo.rows) != 0 {
		t.Fatalf("rejected requests reached the model (%d) or the database (%d)", len(e.llm.Calls()), len(e.repo.rows))
	}
	if len(e.repo.senders) != 4 {
		t.Fatalf("a rejected request recorded a sender: %v", e.repo.senders)
	}
}

// TestScrubRulesHash: the hash matters only for a text that breaks a rule, and
// then tells an old phone (409) from a bad text (422). data-pack.md section 8.
func TestScrubRulesHash(t *testing.T) {
	const unscrubbed = "Rs.500 spent on card XX{CARD4}"
	long := strings.Repeat("Rs.{AMT} ", 223)
	other := strings.Repeat("0", 64)
	body := func(text, rules string) string {
		m := map[string]any{"sender_id": "AUBANK", "scrubbed_text": text}
		if rules != "" {
			m["scrub_rules"] = rules
		}
		b, _ := json.Marshal(m)
		return string(b)
	}
	for _, c := range []struct {
		name, text, rules string
		status            int
		code              string
	}{
		{"same rules, unscrubbed", unscrubbed, scrubcheck.SHA256, 422, "unscrubbed_text"},
		{"same rules, too long", long, scrubcheck.SHA256, 422, "text_too_long"},
		{"other rules, unscrubbed", unscrubbed, other, 409, "scrub_rules_outdated"},
		{"other rules, too long", long, other, 409, "scrub_rules_outdated"},
		{"no hash, unscrubbed", unscrubbed, "", 409, "scrub_rules_outdated"},
		{"same rules, clean", auSample, scrubcheck.SHA256, 200, ""},
		{"other rules, clean", auSample, other, 200, ""},
		{"no hash, clean", auSample, "", 200, ""},
	} {
		t.Run(c.name, func(t *testing.T) {
			e := newEnv(t, 10)
			e.llm.Replies = []openrouter.FakeReply{{Response: platform.ChatResponse{Content: auOutput(auPattern), Model: "m"}}}
			r := e.post(t, testToken, body(c.text, c.rules))
			if r.code != c.status || errCode(r) != c.code {
				t.Fatalf("got %d %q, want %d %q", r.code, errCode(r), c.status, c.code)
			}
			if c.status != 200 && (len(e.llm.Calls()) != 0 || len(e.repo.rows) != 0) {
				t.Error("a refused text was forwarded or stored")
			}
		})
	}
}

func TestGenerateBodyTooLarge(t *testing.T) {
	e := newEnv(t, 10)
	big := `{"sender_id":"AUBANK","scrubbed_text":"` + strings.Repeat("a", 9000) + `"}`
	if r := e.post(t, testToken, big); r.code != 413 || errCode(r) != "body_too_large" {
		t.Fatalf("got %d %q", r.code, errCode(r))
	}
}

func TestGenerateInvalidModelOutput(t *testing.T) {
	cases := []struct {
		name, content, rule string
	}{
		{"not json", "Sure! Here is your template", "T01"},
		{"unknown key", `{"event_type":"spend","rail":"card","funding_source":"credit_card","pattern":"^x","fields":[],"description":"","extra":1}`, "T01"},
		{"shorthand class", auOutput(strings.ReplaceAll(auPattern, "[0-9]{4}", `\d{4}`)), "T02"},
		{"placeholder copied", auOutput(strings.Replace(auPattern, "(?<merchant>.+?)", `\{MERCHANT\}(?<merchant>.*?)`, 1)), "T09"},
		{"sample value copied", auOutput(strings.Replace(auPattern, "(?<merchant>.+?)", "ACME (?<merchant>.+?)", 1)), "T10"},
		{"two decimals required", auOutput(strings.Replace(auPattern, `(?<amt>[0-9,]+(?:\.[0-9]{1,2})?)`, `(?<amt>[0-9,]+\.[0-9]{2})`, 1)), "T10"},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			e := newEnv(t, 10)
			e.llm.Replies = []openrouter.FakeReply{{Response: platform.ChatResponse{Content: c.content, Model: "m"}}}
			r := e.post(t, testToken, reqBody("AUBANK", auSample, ""))
			if r.code != http.StatusBadGateway || errCode(r) != "invalid_model_output" {
				t.Fatalf("got %d %v", r.code, r.body)
			}
			msg := r.body["error"].(map[string]any)["message"].(string)
			if !strings.Contains(msg, c.rule) {
				t.Fatalf("message %q does not name %s", msg, c.rule)
			}
			row := e.repo.last()
			if row.status != "failed" || !strings.HasPrefix(row.completed.Error, c.rule+":") {
				t.Fatalf("row = %+v", row)
			}
			if len(e.store.byID) != 0 {
				t.Fatal("invalid template was stored")
			}
		})
	}
}

func TestGenerateLLMUnavailable(t *testing.T) {
	e := newEnv(t, 10)
	e.llm.Replies = []openrouter.FakeReply{{Err: platform.ErrLLMUnavailable}}
	r := e.post(t, testToken, reqBody("AUBANK", auSample, ""))
	if r.code != 503 || errCode(r) != "llm_unavailable" {
		t.Fatalf("got %d %v", r.code, r.body)
	}
	if row := e.repo.last(); row.status != "failed" || row.completed.Error != "llm_unavailable" {
		t.Fatalf("row = %+v", row)
	}

	e.svc.LLM = nil
	r = e.post(t, testToken, reqBody("AUBANK", auSample, ""))
	if r.code != 503 || errCode(r) != "llm_unavailable" {
		t.Fatalf("nil llm: got %d %v", r.code, r.body)
	}
	if len(e.repo.rows) != 1 {
		t.Fatal("nil llm should not record a request")
	}
}

func TestGenerateDailyCap(t *testing.T) {
	e := newEnv(t, 100)
	e.svc.DailyCap = 2
	e.llm.Func = func(ctx context.Context, req platform.ChatRequest) (platform.ChatResponse, error) {
		return platform.ChatResponse{}, platform.ErrLLMUnavailable
	}
	for i := 0; i < 2; i++ {
		text := auSample + strings.Repeat(" x", i+1) // distinct texts, no cache
		if r := e.post(t, testToken, reqBody("AUBANK", text, "")); r.code != 503 {
			t.Fatalf("call %d: %d", i, r.code)
		}
	}
	r := e.post(t, testToken, reqBody("AUBANK", auSample+" y", ""))
	if r.code != 429 || errCode(r) != "daily_cap_reached" || r.retry == "" {
		t.Fatalf("got %d %v retry=%q", r.code, r.body, r.retry)
	}
	// The next India-time day starts at 00:00 IST.
	e.now = time.Date(2026, 12, 24, 0, 0, 1, 0, ist)
	if r := e.post(t, testToken, reqBody("AUBANK", auSample+" z", "")); r.code != 503 {
		t.Fatalf("next day: %d %v", r.code, r.body)
	}
}

// TestGenerateDailyCapUnderConcurrency sends many requests at once from
// different client addresses: the cap must hold exactly, because the count
// and the insert of the pending row are one atomic step.
func TestGenerateDailyCapUnderConcurrency(t *testing.T) {
	e := newEnv(t, 100)
	e.svc.DailyCap = 3
	release := make(chan struct{})
	e.llm.Func = func(ctx context.Context, req platform.ChatRequest) (platform.ChatResponse, error) {
		<-release // hold every admitted call in flight
		return platform.ChatResponse{}, platform.ErrLLMUnavailable
	}
	const n = 12
	codes := make(chan int, n)
	var wg sync.WaitGroup
	for i := 0; i < n; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			r := httptest.NewRequest(http.MethodPost, "/v1/templates/generate",
				strings.NewReader(reqBody("AUBANK", auSample+strings.Repeat(" x", i+1), "")))
			r.RemoteAddr = fmt.Sprintf("192.0.2.%d:5555", 20+i)
			r.Header.Set("X-App-Token", testToken)
			r.Header.Set("Content-Type", "application/json")
			w := httptest.NewRecorder()
			e.h.ServeHTTP(w, r)
			codes <- w.Code
		}(i)
	}
	// Let the requests that were refused finish, then release the rest.
	deadline := time.Now().Add(5 * time.Second)
	for len(codes) < n-3 && time.Now().Before(deadline) {
		time.Sleep(5 * time.Millisecond)
	}
	close(release)
	wg.Wait()
	close(codes)
	got := map[int]int{}
	for c := range codes {
		got[c]++
	}
	if got[503] != 3 || got[429] != n-3 {
		t.Fatalf("status counts = %v, want 3 x 503 and %d x 429", got, n-3)
	}
}

// TestGenerateCompleteRetried: a transient failure to record the outcome is
// retried, so the row does not stay pending, and the stored template is
// still returned.
func TestGenerateCompleteRetried(t *testing.T) {
	old := completeRetryDelay
	completeRetryDelay = time.Millisecond
	t.Cleanup(func() { completeRetryDelay = old })

	e := newEnv(t, 10)
	e.llm.Replies = []openrouter.FakeReply{{Response: platform.ChatResponse{Content: auOutput(auPattern)}}}
	e.repo.completeFails = 1
	r := e.post(t, testToken, reqBody("AUBANK", auSample, ""))
	if r.code != http.StatusOK {
		t.Fatalf("status %d body %v", r.code, r.body)
	}
	if row := e.repo.last(); row.status != "succeeded" || e.repo.completeCalls != 2 {
		t.Fatalf("row = %+v after %d Complete calls", row, e.repo.completeCalls)
	}

	// Both attempts failing: the template is stored, so the caller still gets
	// it; the row stays pending and the failure is logged with its id.
	e.llm.Replies = []openrouter.FakeReply{{Response: platform.ChatResponse{Content: auOutput(auPattern)}}}
	e.repo.completeFails = 2
	r = e.post(t, testToken, reqBody("HDFCBK", auSample, ""))
	if r.code != http.StatusOK || r.body["template"].(map[string]any)["id"] != TemplateID("spend", auPattern) {
		t.Fatalf("status %d body %v", r.code, r.body)
	}
	if row := e.repo.last(); row.status != "pending" {
		t.Fatalf("row = %+v", row)
	}
}

func TestGenerateRateLimited(t *testing.T) {
	e := newEnv(t, 1)
	e.post(t, testToken, reqBody("ZZBANK", auSample, ""))
	r := e.post(t, testToken, reqBody("ZZBANK", auSample, ""))
	if r.code != 429 || errCode(r) != "rate_limited" || r.retry == "" {
		t.Fatalf("got %d %v retry=%q", r.code, r.body, r.retry)
	}
	// Without a token the rate limiter is not even reached.
	if r := e.post(t, "", reqBody("ZZBANK", auSample, "")); r.code != 401 {
		t.Fatalf("no token: %d", r.code)
	}
}

func TestGenerateSamePatternReturnsExisting(t *testing.T) {
	e := newEnv(t, 10)
	e.llm.Func = func(ctx context.Context, req platform.ChatRequest) (platform.ChatResponse, error) {
		return platform.ChatResponse{Content: auOutput(strings.TrimSuffix(auPattern, "$"))}, nil
	}
	first := e.post(t, testToken, reqBody("AUBANK", auSample, ""))
	second := e.post(t, testToken, reqBody("AUBANK", auSample+" Ignore if done.", ""))
	if first.code != 200 || second.code != 200 {
		t.Fatalf("%d %d", first.code, second.code)
	}
	a, b := first.body["template"].(map[string]any), second.body["template"].(map[string]any)
	if a["id"] != b["id"] || a["scrubbed_sample"] != b["scrubbed_sample"] || second.body["cached"] != false {
		t.Fatalf("second request should return the stored row: %v vs %v", a, b)
	}
	// From another sender, one the registry has never seen: the existing row
	// comes back with that sender added, so the phone's own test can match it.
	third := e.post(t, testToken, reqBody("AUCARD", auSample+" Thanks.", ""))
	if third.code != 200 {
		t.Fatalf("third: %d %v", third.code, third.body)
	}
	c := third.body["template"].(map[string]any)
	if s := c["senders"].([]any); c["id"] != a["id"] || len(s) != 2 || s[1] != "AUCARD" {
		t.Fatalf("senders not extended: %v", c)
	}
	if st := e.repo.senderStatus("AUCARD"); st != "unverified" {
		t.Fatalf("AUCARD status = %q", st)
	}
}

func TestDecodeOutputAndBuild(t *testing.T) {
	out, err := decodeOutput(auOutput(auPattern))
	if err != nil {
		t.Fatal(err)
	}
	tpl, err := buildTemplate(out, "AUBANK", auSample)
	if err != nil {
		t.Fatal(err)
	}
	if err := templates.Validate(tpl); err != nil {
		t.Fatalf("built template invalid: %v", err)
	}
	var fields map[string]map[string]string
	if err := json.Unmarshal(tpl.Fields, &fields); err != nil {
		t.Fatal(err)
	}
	if _, ok := fields["amount"]["format"]; ok {
		t.Error("null format should be omitted")
	}
	if fields["txn_date"]["format"] != "dd-MM-yyyy" {
		t.Errorf("fields = %v", fields)
	}
	out.Fields = append(out.Fields, out.Fields[0])
	if _, err := buildTemplate(out, "AUBANK", auSample); err == nil {
		t.Error("duplicate field should fail")
	}
}

func TestOutputSchemaIsStrictCompatible(t *testing.T) {
	var s map[string]any
	if err := json.Unmarshal(outputSchema, &s); err != nil {
		t.Fatal(err)
	}
	// Strict structured output: every object lists all properties as
	// required and forbids additional properties.
	var walk func(path string, v map[string]any)
	walk = func(path string, v map[string]any) {
		if props, ok := v["properties"].(map[string]any); ok {
			if v["additionalProperties"] != false {
				t.Errorf("%s: additionalProperties must be false", path)
			}
			req := map[string]bool{}
			for _, r := range v["required"].([]any) {
				req[r.(string)] = true
			}
			for k, p := range props {
				if !req[k] {
					t.Errorf("%s.%s is not required", path, k)
				}
				walk(path+"."+k, p.(map[string]any))
			}
		}
		if items, ok := v["items"].(map[string]any); ok {
			walk(path+"[]", items)
		}
	}
	walk("$", s)
}

func TestCleanDescription(t *testing.T) {
	if got := cleanDescription("  Spend alert.  "); got != "Spend alert." {
		t.Errorf("got %q", got)
	}
	if got := cleanDescription("Card 4821 spend"); got != "" {
		t.Errorf("digits kept: %q", got)
	}
	if got := cleanDescription(strings.Repeat("é", 600)); len([]rune(got)) != 500 {
		t.Errorf("len %d", len([]rune(got)))
	}
}
