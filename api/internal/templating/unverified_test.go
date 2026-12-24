package templating

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"

	"thecodepapaya.dev/cardmaxxing/api/internal/openrouter"
	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
	"thecodepapaya.dev/cardmaxxing/api/internal/ratelimit"
	"thecodepapaya.dev/cardmaxxing/api/internal/templates"
)

// Tests for senders nobody has verified (server-interfaces.md 3.4 steps 2
// and 6, section 1 rule 8; decisions.md P38). Every bank name, sender key and
// text here is invented and already scrubbed.

var (
	nwSample = strings.ReplaceAll(auSample, "AU Bank", "Northwind Bank")
	// Not anchored at the end, so one pattern serves texts with a trailing remark.
	nwPattern = strings.TrimSuffix(strings.ReplaceAll(auPattern, "AU Bank", "Northwind Bank"), "$")
)

func nwOutput() string { return auOutput(nwPattern) }

func nwReply() openrouter.FakeReply {
	return openrouter.FakeReply{Response: platform.ChatResponse{Content: nwOutput(), Model: "fake/model", PromptTokens: 10, CompletionTokens: 5}}
}

// TestValidSenderID is the shape rule of step 2.
func TestValidSenderID(t *testing.T) {
	good := []string{"NWBANK", "TDWTRB", "NW", "A1", "1A", "N0RTH1", "ZZTEST", strings.Repeat("N", 20), "A123456", "123456Z654321"}
	bad := []string{"", "N", "12", "567678", "919000000001", "+919000000001", strings.Repeat("N", 21),
		"A9000000001", "9000000001Z", "NW9000000NW", "9999999999999999999Z", // a phone number with letters round it
		"nwbank", "NwBANK", "AD-NWBANK", "NWBANK-S", "NW BANK", " NWBANK", "NWBANK ", "NWBANK\n", "NW_BANK", "NW.BANK",
		"NWBÄNK", "ＮＷＢＡＮＫ", "१२३४AB", "NWBANK\x00"}
	for _, id := range good {
		if !validSenderID(id) {
			t.Errorf("%q should be a valid sender id", id)
		}
	}
	for _, id := range bad {
		if validSenderID(id) {
			t.Errorf("%q should not be a valid sender id", id)
		}
	}
}

// TestUnknownSenderGetsTemplate: a sender the registry has never held is
// served like any other, and recorded once as unverified.
func TestUnknownSenderGetsTemplate(t *testing.T) {
	e := newEnv(t, 10)
	e.llm.Replies = []openrouter.FakeReply{nwReply()}

	r := e.post(t, testToken, reqBody("NWBANK", nwSample, "spend"))
	if r.code != http.StatusOK || r.body["cached"] != false {
		t.Fatalf("status %d body %v", r.code, r.body)
	}
	tpl := r.body["template"].(map[string]any)
	if tpl["status"] != "candidate" || tpl["origin"] != "generated" || tpl["priority"] != float64(90) {
		t.Fatalf("template = %v", tpl)
	}
	if s := tpl["senders"].([]any); len(s) != 1 || s[0] != "NWBANK" {
		t.Fatalf("senders = %v", s)
	}
	if st := e.repo.senderStatus("NWBANK"); st != "unverified" {
		t.Fatalf("sender status = %q", st)
	}
	// The model got exactly what it gets for a listed sender.
	calls := e.llm.Calls()
	if len(calls) != 1 || len(calls[0].Messages) != 2 || calls[0].Messages[0].Content != systemPrompt ||
		calls[0].Messages[1].Content != "Sender id: NWBANK\nEvent type hint: spend\nScrubbed SMS:\n"+nwSample {
		t.Fatalf("chat request = %+v", calls)
	}

	// The cached path is unchanged: same sender and text, no model call.
	r = e.post(t, testToken, reqBody("NWBANK", nwSample, ""))
	if r.code != http.StatusOK || r.body["cached"] != true || len(e.llm.Calls()) != 1 {
		t.Fatalf("second: %d %v calls=%d", r.code, r.body, len(e.llm.Calls()))
	}
	if len(e.repo.senders) != 5 {
		t.Fatalf("senders = %v", e.repo.senders)
	}
}

// TestUnknownSenderRecordedOnlyAfterEveryGate walks the gates before step 6
// with a sender the registry does not hold: none of them may record it.
func TestUnknownSenderRecordedOnlyAfterEveryGate(t *testing.T) {
	noRow := func(t *testing.T, e *env, r reply, status int, code string) {
		t.Helper()
		if r.code != status || errCode(r) != code {
			t.Fatalf("got %d %q, want %d %q", r.code, errCode(r), status, code)
		}
		if st := e.repo.senderStatus("NWBANK"); st != "" {
			t.Fatalf("sender recorded with status %q", st)
		}
		if len(e.llm.Calls()) != 0 {
			t.Fatal("the model was called")
		}
	}
	t.Run("no app token", func(t *testing.T) {
		e := newEnv(t, 10)
		noRow(t, e, e.post(t, "", reqBody("NWBANK", nwSample, "")), 401, "unauthorized")
	})
	t.Run("rate limited", func(t *testing.T) {
		e := newEnv(t, 1)
		// The one token goes to a request that fails the scrub check.
		if r := e.post(t, testToken, reqBody("NWBANK", "Card XX1234 used", "")); r.code != 422 {
			t.Fatalf("first: %d", r.code)
		}
		noRow(t, e, e.post(t, testToken, reqBody("NWBANK", nwSample, "")), 429, "rate_limited")
	})
	t.Run("unscrubbed", func(t *testing.T) {
		e := newEnv(t, 10)
		noRow(t, e, e.post(t, testToken, reqBody("NWBANK", "Rs.500 spent on card XX{CARD4}", "")), 422, "unscrubbed_text")
	})
	t.Run("daily cap", func(t *testing.T) {
		e := newEnv(t, 10)
		e.svc.DailyCap = 1
		e.llm.Replies = []openrouter.FakeReply{{Response: platform.ChatResponse{Content: auOutput(auPattern)}}}
		if r := e.post(t, testToken, reqBody("AUBANK", auSample, "")); r.code != 200 {
			t.Fatalf("first: %d %v", r.code, r.body)
		}
		r := e.post(t, testToken, reqBody("NWBANK", nwSample, ""))
		if r.code != 429 || errCode(r) != "daily_cap_reached" || e.repo.senderStatus("NWBANK") != "" || len(e.llm.Calls()) != 1 {
			t.Fatalf("got %d %v, sender %q", r.code, r.body, e.repo.senderStatus("NWBANK"))
		}
	})
	t.Run("no model configured", func(t *testing.T) {
		e := newEnv(t, 10)
		e.svc.LLM = nil
		noRow(t, e, e.post(t, testToken, reqBody("NWBANK", nwSample, "")), 503, "llm_unavailable")
	})
	t.Run("sender lookup fails", func(t *testing.T) {
		e := newEnv(t, 10)
		e.repo.failNext = context.DeadlineExceeded
		noRow(t, e, e.post(t, testToken, reqBody("NWBANK", nwSample, "")), 500, "internal")
	})
}

// --- against Postgres ------------------------------------------------------

type pgEnv struct {
	pool *pgxpool.Pool
	llm  *openrouter.Fake
	svc  *Service
	srv  *httptest.Server
}

func newPGEnv(t *testing.T, burst, dailyCap int) *pgEnv {
	t.Helper()
	pool := newTestPool(t)
	e := &pgEnv{pool: pool, llm: &openrouter.Fake{}}
	e.svc = &Service{Repo: NewPGRepo(pool), Store: templates.NewStore(pool), LLM: e.llm,
		Validate: templates.Validate, Now: time.Now, DailyCap: dailyCap}
	e.srv = httptest.NewServer(Handler(testToken, ratelimit.New(600, burst, time.Now), nil, e.svc))
	t.Cleanup(e.srv.Close)
	return e
}

// Values a careless handler could store about the caller. None may appear in
// any table after a request.
var clientMarkers = []string{"203.0.113.77", "198.51.100.23", "ClientAgentMarker", "device-marker-5f2c", "127.0.0.1", testToken}

func (e *pgEnv) post(t *testing.T, body string) (int, string) {
	t.Helper()
	req, _ := http.NewRequest(http.MethodPost, e.srv.URL+"/v1/templates/generate", strings.NewReader(body))
	req.Header.Set("X-App-Token", testToken)
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("User-Agent", "ClientAgentMarker/1.0")
	req.Header.Set("X-Forwarded-For", "203.0.113.77")
	req.Header.Set("CF-Connecting-IP", "198.51.100.23")
	req.Header.Set("X-Device-Id", "device-marker-5f2c")
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = res.Body.Close() }()
	return res.StatusCode, readAll(t, res)
}

type senderRow struct {
	issuer              *string
	display, kind, stat string
}

func (e *pgEnv) sender(t *testing.T, id string) (senderRow, bool) {
	t.Helper()
	var r senderRow
	var n int
	if err := e.pool.QueryRow(context.Background(), `SELECT count(*) FROM senders WHERE id = $1`, id).Scan(&n); err != nil {
		t.Fatal(err)
	}
	if n == 0 {
		return r, false
	}
	if err := e.pool.QueryRow(context.Background(),
		`SELECT issuer_id, display_name, kind, status FROM senders WHERE id = $1`, id).
		Scan(&r.issuer, &r.display, &r.kind, &r.stat); err != nil {
		t.Fatal(err)
	}
	return r, true
}

func (e *pgEnv) count(t *testing.T, sql string, args ...any) int {
	t.Helper()
	var n int
	if err := e.pool.QueryRow(context.Background(), sql, args...).Scan(&n); err != nil {
		t.Fatal(err)
	}
	return n
}

// dump returns every row of the three tables this handler writes, as JSON text.
func (e *pgEnv) dump(t *testing.T) string {
	t.Helper()
	var b strings.Builder
	for _, table := range []string{"senders", "template_generation_requests", "sms_templates"} {
		rows, err := e.pool.Query(context.Background(), `SELECT row_to_json(x)::text FROM `+table+` x`)
		if err != nil {
			t.Fatal(err)
		}
		for rows.Next() {
			var s string
			if err := rows.Scan(&s); err != nil {
				t.Fatal(err)
			}
			b.WriteString(s + "\n")
		}
		rows.Close()
		if err := rows.Err(); err != nil {
			t.Fatal(err)
		}
	}
	return b.String()
}

// TestPGUnknownSenderRecordedUnverified: one request from a sender with no
// row gives 200 and exactly one senders row, with no issuer and nothing about
// the caller anywhere in the database.
func TestPGUnknownSenderRecordedUnverified(t *testing.T) {
	e := newPGEnv(t, 50, 10)
	e.llm.Func = func(context.Context, platform.ChatRequest) (platform.ChatResponse, error) {
		return nwReply().Response, nil
	}
	before := e.count(t, `SELECT count(*) FROM senders`)

	code, body := e.post(t, reqBody("NWBANK", nwSample, "spend"))
	if code != 200 || !strings.Contains(body, `"cached":false`) || !strings.Contains(body, `"status":"candidate"`) {
		t.Fatalf("generate: %d %s", code, body)
	}
	row, ok := e.sender(t, "NWBANK")
	if !ok {
		t.Fatal("no senders row")
	}
	if row.issuer != nil || row.display != "NWBANK" || row.kind != "transactional" || row.stat != "unverified" {
		t.Fatalf("senders row = issuer %v, %q, %q, %q", row.issuer, row.display, row.kind, row.stat)
	}
	if got := e.count(t, `SELECT count(*) FROM senders`); got != before+1 {
		t.Fatalf("senders rows went from %d to %d", before, got)
	}
	if n := e.count(t, `SELECT count(*) FROM template_generation_requests WHERE sender_id = 'NWBANK' AND status = 'succeeded' AND NOT served_from_cache`); n != 1 {
		t.Fatalf("request rows = %d", n)
	}
	if n := e.count(t, `SELECT count(*) FROM sms_templates WHERE senders = ARRAY['NWBANK'] AND status = 'candidate' AND origin = 'generated'`); n != 1 {
		t.Fatalf("template rows = %d", n)
	}

	// Cached path unchanged; the sender row is not written again.
	var updated time.Time
	if err := e.pool.QueryRow(context.Background(), `SELECT updated_at FROM senders WHERE id = 'NWBANK'`).Scan(&updated); err != nil {
		t.Fatal(err)
	}
	code, body = e.post(t, reqBody("NWBANK", nwSample, ""))
	if code != 200 || !strings.Contains(body, `"cached":true`) || len(e.llm.Calls()) != 1 {
		t.Fatalf("cache: %d %s", code, body)
	}
	// A second model call for the same sender (other text) leaves the row alone too.
	code, body = e.post(t, reqBody("NWBANK", nwSample+" Thank you.", ""))
	if code != 200 || !strings.Contains(body, `"cached":false`) {
		t.Fatalf("second text: %d %s", code, body)
	}
	if got := e.count(t, `SELECT count(*) FROM senders`); got != before+1 {
		t.Fatalf("senders rows = %d, want %d", got, before+1)
	}
	if n := e.count(t, `SELECT count(*) FROM senders WHERE id = 'NWBANK' AND updated_at = $1`, updated); n != 1 {
		t.Fatal("the sender row was rewritten by a later request")
	}
	// A listed sender's row is untouched by a model request.
	e.llm.Func = func(context.Context, platform.ChatRequest) (platform.ChatResponse, error) {
		return platform.ChatResponse{Content: auOutput(auPattern)}, nil
	}
	if code, body := e.post(t, reqBody("AUBANK", auSample, "")); code != 200 {
		t.Fatalf("listed sender: %d %s", code, body)
	}
	if au, _ := e.sender(t, "AUBANK"); au.issuer == nil || *au.issuer != "au-test" || au.stat != "active" || au.display != "AU Test Bank" {
		t.Fatalf("AUBANK row changed: %+v", au)
	}

	// Nothing about the caller is stored, in any column of any table written.
	dump := e.dump(t)
	for _, m := range clientMarkers {
		if strings.Contains(dump, m) {
			t.Errorf("the database holds %q", m)
		}
	}
	// The senders table has no column that could hold it either.
	var cols string
	if err := e.pool.QueryRow(context.Background(),
		`SELECT string_agg(column_name, ',' ORDER BY column_name) FROM information_schema.columns WHERE table_name = 'senders'`).Scan(&cols); err != nil {
		t.Fatal(err)
	}
	if cols != "created_at,display_name,id,issuer_id,kind,status,updated_at" {
		t.Fatalf("senders columns = %s; check that none describes a client", cols)
	}

	// Once the owner assigns it to an issuer it is an ordinary listed sender.
	if _, err := e.pool.Exec(context.Background(), `UPDATE senders SET issuer_id = 'au-test', status = 'active' WHERE id = 'NWBANK'`); err != nil {
		t.Fatal(err)
	}
	if code, body := e.post(t, reqBody("NWBANK", nwSample, "")); code != 200 || !strings.Contains(body, `"cached":true`) {
		t.Fatalf("after assignment: %d %s", code, body)
	}
}

// TestPGRefusedSendersGetNoRow: a malformed or digits-only id, and a retired
// or promotional registry row, answer 422 unknown_sender; nothing is written.
func TestPGRefusedSendersGetNoRow(t *testing.T) {
	e := newPGEnv(t, 100, 10)
	ctx := context.Background()
	if _, err := e.pool.Exec(ctx, `
		INSERT INTO senders (id, issuer_id, display_name, kind) VALUES ('NWPROM', 'au-test', 'Northwind offers', 'promotional');
		INSERT INTO senders (id, issuer_id, display_name, kind, status) VALUES ('OLDPRM', 'au-test', 'Old offers', 'promotional', 'retired');
		INSERT INTO senders (id, display_name, kind, status) VALUES ('UNVPRM', 'UNVPRM', 'promotional', 'unverified');
	`); err != nil {
		t.Fatal(err)
	}
	before := e.dump(t)
	for _, id := range []string{"", "N", "567678", "919000000001", "A9000000001", "+919000000001", "nwbank", "AD-NWBANK", "NWBANK-S",
		strings.Repeat("N", 21), "NW BANK", "ＮＷＢＡＮＫ", "OLDBNK", "NWPROM", "OLDPRM", "UNVPRM"} {
		code, body := e.post(t, reqBody(id, nwSample, ""))
		if code != 422 || !strings.Contains(body, `"unknown_sender"`) {
			t.Errorf("sender %q: %d %s", id, code, body)
		}
	}
	if after := e.dump(t); after != before {
		t.Fatalf("a refused request changed the database:\n%s\n---\n%s", before, after)
	}
	if len(e.llm.Calls()) != 0 {
		t.Fatal("the model was called")
	}
}

// TestPGUnknownSenderRowOnlyAfterGates: the scrub check, the rate limit, the
// daily cap and the model check all come before the row.
func TestPGUnknownSenderRowOnlyAfterGates(t *testing.T) {
	absent := func(t *testing.T, e *pgEnv, id string) {
		t.Helper()
		if _, ok := e.sender(t, id); ok {
			t.Fatalf("sender %s was recorded", id)
		}
		if n := e.count(t, `SELECT count(*) FROM template_generation_requests WHERE sender_id = $1`, id); n != 0 {
			t.Fatalf("%d request rows for %s", n, id)
		}
	}
	t.Run("scrub failures", func(t *testing.T) {
		e := newPGEnv(t, 100, 10)
		for _, text := range []string{"Card XX1234 used at {MERCHANT}", "Rs.500 debited", "Rs.{AMT} sent to someone@okbank",
			"Rs.{AMT} spent. See https://example.com/x", "   ", "Rs.{AMT}\ndebited", strings.Repeat("Rs.{AMT} ", 223)} {
			if code, body := e.post(t, reqBody("NWBANK", text, "")); code != 422 || strings.Contains(body, "unknown_sender") {
				t.Fatalf("%q: %d %s", text, code, body)
			}
		}
		absent(t, e, "NWBANK")
	})
	t.Run("rate limit", func(t *testing.T) {
		e := newPGEnv(t, 1, 10)
		if code, _ := e.post(t, reqBody("NWBANK", "Card XX1234 used", "")); code != 422 {
			t.Fatalf("first: %d", code)
		}
		if code, body := e.post(t, reqBody("NWBANK", nwSample, "")); code != 429 || !strings.Contains(body, "rate_limited") {
			t.Fatalf("second: %d %s", code, body)
		}
		absent(t, e, "NWBANK")
	})
	t.Run("daily cap", func(t *testing.T) {
		e := newPGEnv(t, 100, 1)
		e.llm.Func = func(context.Context, platform.ChatRequest) (platform.ChatResponse, error) {
			return nwReply().Response, nil
		}
		if code, body := e.post(t, reqBody("NWBANK", nwSample, "")); code != 200 {
			t.Fatalf("first: %d %s", code, body)
		}
		// The cap is spent: a second unknown sender gets 429 and no row.
		if code, body := e.post(t, reqBody("TDWTRB", nwSample, "")); code != 429 || !strings.Contains(body, "daily_cap_reached") {
			t.Fatalf("second: %d %s", code, body)
		}
		absent(t, e, "TDWTRB")
		if len(e.llm.Calls()) != 1 {
			t.Fatalf("model calls = %d", len(e.llm.Calls()))
		}
		// The repository refuses on its own count too (the handler's first
		// count can be stale under concurrency).
		day := time.Now().Add(-time.Hour)
		text := "repo cap {AMT}"
		if _, ok, err := e.svc.Repo.InsertPending(context.Background(),
			RequestRecord{SenderID: "MRDNBK", ScrubbedText: text, SHA256: sha(text), CreatedAt: time.Now()}, day, 1); err != nil || ok {
			t.Fatalf("InsertPending over cap: ok=%v err=%v", ok, err)
		}
		absent(t, e, "MRDNBK")
	})
	t.Run("no model configured", func(t *testing.T) {
		e := newPGEnv(t, 100, 10)
		e.svc.LLM = nil
		if code, body := e.post(t, reqBody("NWBANK", nwSample, "")); code != 503 || !strings.Contains(body, "llm_unavailable") {
			t.Fatalf("%d %s", code, body)
		}
		absent(t, e, "NWBANK")
	})
	t.Run("database refuses the text", func(t *testing.T) {
		// Even if the handler's check were bypassed, the request row's CHECK
		// fails and the sender row rolls back with it.
		e := newPGEnv(t, 100, 10)
		text := "Card XX4821 used"
		if _, _, err := e.svc.Repo.InsertPending(context.Background(),
			RequestRecord{SenderID: "NWBANK", ScrubbedText: text, SHA256: sha(text), CreatedAt: time.Now()}, time.Now().Add(-time.Hour), 10); err == nil {
			t.Fatal("unscrubbed text stored")
		}
		absent(t, e, "NWBANK")
	})
}

// TestPGUnknownSenderDailyBound: at most DailyCap unverified rows can appear
// in a day, however many distinct senders ask.
func TestPGUnknownSenderDailyBound(t *testing.T) {
	const dailyCap = 4
	e := newPGEnv(t, 200, dailyCap)
	e.llm.Func = func(context.Context, platform.ChatRequest) (platform.ChatResponse, error) {
		return platform.ChatResponse{}, platform.ErrLLMUnavailable
	}
	var wg sync.WaitGroup
	codes := make(chan int, 30)
	for i := 0; i < 30; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			code, _ := e.post(t, reqBody(fmt.Sprintf("ZZTEST%c", 'A'+i%26), nwSample, ""))
			codes <- code
		}(i)
	}
	wg.Wait()
	close(codes)
	got := map[int]int{}
	for c := range codes {
		got[c]++
	}
	if got[503] != dailyCap || got[429] != 30-dailyCap {
		t.Fatalf("status counts = %v", got)
	}
	if n := e.count(t, `SELECT count(*) FROM senders WHERE status = 'unverified'`); n > dailyCap || n == 0 {
		t.Fatalf("unverified senders = %d, cap %d", n, dailyCap)
	}
	// Every unverified row belongs to an admitted request.
	if n := e.count(t, `SELECT count(*) FROM senders s WHERE status = 'unverified'
		AND NOT EXISTS (SELECT 1 FROM template_generation_requests r WHERE r.sender_id = s.id)`); n != 0 {
		t.Fatalf("%d unverified senders without a request", n)
	}
}

// TestPGSameUnknownSenderConcurrently: many phones meeting the same new
// header at once give one row and no error.
func TestPGSameUnknownSenderConcurrently(t *testing.T) {
	e := newPGEnv(t, 200, 100)
	e.llm.Func = func(context.Context, platform.ChatRequest) (platform.ChatResponse, error) {
		return nwReply().Response, nil
	}
	var wg sync.WaitGroup
	fails := make(chan string, 12)
	for i := 0; i < 12; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			if code, body := e.post(t, reqBody("NWBANK", nwSample+strings.Repeat(" x", i), "")); code != 200 {
				fails <- fmt.Sprintf("%d %s", code, body)
			}
		}(i)
	}
	wg.Wait()
	close(fails)
	for f := range fails {
		t.Error(f)
	}
	if n := e.count(t, `SELECT count(*) FROM senders WHERE id = 'NWBANK' AND status = 'unverified' AND issuer_id IS NULL`); n != 1 {
		t.Fatalf("NWBANK rows = %d", n)
	}
}

// TestPGUnverifiedSenderFailedGeneration: the row is written with the request
// row, so a model failure leaves it (the request is recorded as failed).
func TestPGUnverifiedSenderFailedGeneration(t *testing.T) {
	e := newPGEnv(t, 100, 10)
	e.llm.Func = func(context.Context, platform.ChatRequest) (platform.ChatResponse, error) {
		return platform.ChatResponse{Content: `{"event_type":"spend"}`}, nil
	}
	if code, body := e.post(t, reqBody("NWBANK", nwSample, "")); code != 502 || !strings.Contains(body, "invalid_model_output") {
		t.Fatalf("%d %s", code, body)
	}
	if row, ok := e.sender(t, "NWBANK"); !ok || row.stat != "unverified" || row.issuer != nil {
		t.Fatalf("sender row = %+v, %v", row, ok)
	}
	if n := e.count(t, `SELECT count(*) FROM template_generation_requests WHERE sender_id = 'NWBANK' AND status = 'failed'`); n != 1 {
		t.Fatalf("failed request rows = %d", n)
	}
	if n := e.count(t, `SELECT count(*) FROM sms_templates`); n != 0 {
		t.Fatalf("templates = %d", n)
	}
}

// TestPGUnverifiedSenderDoesNotWidenAnActiveTemplate: the phone that asked
// gets the template with its own sender, on the fresh and the cached path;
// the stored row, which every other phone syncs, stays as the owner left it.
func TestPGUnverifiedSenderDoesNotWidenAnActiveTemplate(t *testing.T) {
	e := newPGEnv(t, 50, 10)
	e.llm.Func = func(context.Context, platform.ChatRequest) (platform.ChatResponse, error) {
		return platform.ChatResponse{Content: auOutput(auPattern)}, nil
	}
	if code, body := e.post(t, reqBody("AUBANK", auSample, "")); code != 200 {
		t.Fatalf("first: %d %s", code, body)
	}
	if _, err := e.pool.Exec(context.Background(), `UPDATE sms_templates SET status = 'active' WHERE origin = 'generated'`); err != nil {
		t.Fatal(err)
	}
	row := func() string {
		var s string
		if err := e.pool.QueryRow(context.Background(),
			`SELECT version || ' ' || array_to_string(senders, ',') FROM sms_templates WHERE origin = 'generated'`).Scan(&s); err != nil {
			t.Fatal(err)
		}
		return s
	}
	before := row()
	for _, cached := range []string{"false", "true"} {
		code, body := e.post(t, reqBody("NWBANK", auSample, ""))
		if code != 200 || !strings.Contains(body, `"cached":`+cached) || !strings.Contains(body, `["AUBANK","NWBANK"]`) {
			t.Fatalf("cached=%s: %d %s", cached, code, body)
		}
		if after := row(); after != before {
			t.Fatalf("cached=%s: the active template changed from %q to %q", cached, before, after)
		}
	}
}

// TestPGUnverifiedSendersAreBounded: a new sender takes the place of the oldest
// junk one, and is refused when every row there is worth keeping.
func TestPGUnverifiedSendersAreBounded(t *testing.T) {
	e := newPGEnv(t, 100, 100)
	ctx := context.Background()
	e.llm.Func = func(context.Context, platform.ChatRequest) (platform.ChatResponse, error) {
		return nwReply().Response, nil
	}
	if _, err := e.pool.Exec(ctx, `
		INSERT INTO senders (id, display_name, status, created_at)
		SELECT 'JUNK' || n, 'JUNK' || n, 'unverified', now() - make_interval(days => 900 - n) FROM generate_series(1, $1::int) n`,
		MaxUnverifiedSenders); err != nil {
		t.Fatal(err)
	}
	request := func(sender, status, age string) {
		t.Helper()
		if _, err := e.pool.Exec(ctx, `
			INSERT INTO template_generation_requests (sender_id, scrubbed_text, scrubbed_sha256, status, created_at, completed_at)
			SELECT $1, 'x', encode(sha256('x'), 'hex'), $2, now() - $3::interval, now()`, sender, status, age); err != nil {
			t.Fatal(err)
		}
	}
	request("JUNK1", "failed", "0") // asked for just now: kept
	request("JUNK2", "failed", "9 days")
	count := func() int { return e.count(t, `SELECT count(*) FROM senders WHERE status = 'unverified'`) }

	if code, body := e.post(t, reqBody("NWBANK", nwSample, "")); code != 200 {
		t.Fatalf("generate: %d %s", code, body)
	}
	if n := e.count(t, `SELECT count(*) FROM senders WHERE id IN ('JUNK1', 'NWBANK')`); n != 2 || count() != MaxUnverifiedSenders {
		t.Fatalf("kept %d of 2, %d unverified", n, count())
	}
	if n := e.count(t, `SELECT count(*) FROM senders WHERE id = 'JUNK2'`); n != 0 {
		t.Fatal("the oldest junk sender was not replaced")
	}

	// Everything left was asked for today: refuse, and write nothing.
	if _, err := e.pool.Exec(ctx, `
		INSERT INTO template_generation_requests (sender_id, scrubbed_text, scrubbed_sha256, status, served_from_cache, created_at, completed_at)
		SELECT id, 'x', encode(sha256('x'), 'hex'), 'failed', true, now(), now() FROM senders WHERE status = 'unverified'`); err != nil {
		t.Fatal(err)
	}
	calls := len(e.llm.Calls())
	code, body := e.post(t, reqBody("TDWTRB", nwSample, ""))
	if code != 429 || !strings.Contains(body, `"daily_cap_reached"`) {
		t.Fatalf("full: %d %s", code, body)
	}
	if _, ok := e.sender(t, "TDWTRB"); ok || len(e.llm.Calls()) != calls || count() != MaxUnverifiedSenders {
		t.Fatal("a refused request wrote or called something")
	}
	// Known senders are served as before.
	if code, body := e.post(t, reqBody("NWBANK", nwSample, "")); code != 200 {
		t.Fatalf("known sender: %d %s", code, body)
	}
}
