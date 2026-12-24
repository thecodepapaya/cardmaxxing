package templating

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"thecodepapaya.dev/cardmaxxing/api/internal/openrouter"
	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

// Database tests run against TEST_DATABASE_URL when it is set, otherwise
// against a throwaway postgres container started on a random loopback port
// and removed at the end. Without either they are skipped.

const testPostgresImage = "postgres:19"

var (
	adminURL    string
	skipDBMsg   string
	dbCounter   atomic.Int64
	containerID string
)

func TestMain(m *testing.M) {
	adminURL = os.Getenv("TEST_DATABASE_URL")
	if adminURL == "" && os.Getenv("TEMPLATING_SKIP_DOCKER") == "" {
		if err := startContainer(); err != nil {
			skipDBMsg = "no TEST_DATABASE_URL and docker postgres unavailable: " + err.Error()
		}
	} else if adminURL == "" {
		skipDBMsg = "TEMPLATING_SKIP_DOCKER set and no TEST_DATABASE_URL"
	}
	code := m.Run()
	if containerID != "" {
		_ = exec.Command("docker", "rm", "-f", "-v", containerID).Run()
	}
	os.Exit(code)
}

func startContainer() error {
	if _, err := exec.LookPath("docker"); err != nil {
		return err
	}
	out, err := exec.Command("docker", "run", "-d", "--rm",
		"-e", "POSTGRES_USER=test", "-e", "POSTGRES_PASSWORD=test", "-e", "POSTGRES_DB=postgres",
		"-p", "127.0.0.1::5432", testPostgresImage).Output()
	if err != nil {
		return fmt.Errorf("docker run: %w", err)
	}
	containerID = strings.TrimSpace(string(out))
	out, err = exec.Command("docker", "port", containerID, "5432/tcp").Output()
	if err != nil {
		return fmt.Errorf("docker port: %w", err)
	}
	hostPort := strings.TrimSpace(strings.Split(strings.TrimSpace(string(out)), "\n")[0])
	adminURL = fmt.Sprintf("postgres://test:test@%s/postgres?sslmode=disable", hostPort)
	deadline := time.Now().Add(60 * time.Second)
	for {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		conn, err := pgx.Connect(ctx, adminURL)
		if err == nil {
			err = conn.Ping(ctx)
			_ = conn.Close(ctx)
		}
		cancel()
		if err == nil {
			return nil
		}
		if time.Now().After(deadline) {
			return fmt.Errorf("postgres did not become ready: %w", err)
		}
		time.Sleep(500 * time.Millisecond)
	}
}

func dbURL(database string) string {
	i := strings.LastIndex(adminURL, "/")
	q := strings.Index(adminURL[i:], "?")
	if q < 0 {
		return adminURL[:i+1] + database
	}
	return adminURL[:i+1] + database + adminURL[i+q:]
}

// newTestPool creates a fresh, migrated database with two synthetic senders.
func newTestPool(t *testing.T) *pgxpool.Pool {
	t.Helper()
	if skipDBMsg != "" {
		t.Skip(skipDBMsg)
	}
	ctx := context.Background()
	name := fmt.Sprintf("templating_test_%d_%d", os.Getpid(), dbCounter.Add(1))
	admin, err := pgx.Connect(ctx, adminURL)
	if err != nil {
		t.Fatalf("connect admin: %v", err)
	}
	defer func() { _ = admin.Close(ctx) }()
	if _, err := admin.Exec(ctx, "CREATE DATABASE "+name); err != nil {
		t.Fatalf("create database: %v", err)
	}
	pool, err := platform.OpenPool(ctx, dbURL(name))
	if err != nil {
		t.Fatalf("open pool: %v", err)
	}
	t.Cleanup(func() {
		pool.Close()
		admin, err := pgx.Connect(context.Background(), adminURL)
		if err != nil {
			return
		}
		defer func() { _ = admin.Close(context.Background()) }()
		_, _ = admin.Exec(context.Background(), "DROP DATABASE IF EXISTS "+name+" WITH (FORCE)")
	})
	if err := platform.Migrate(ctx, pool, "../../../db/migrations", t.TempDir(), nil); err != nil {
		t.Fatalf("migrate: %v", err)
	}
	if _, err := pool.Exec(ctx, `
		INSERT INTO issuers (id, name, short_name) VALUES ('au-test', 'AU Test Bank', 'AU Test');
		INSERT INTO senders (id, issuer_id, display_name) VALUES ('AUBANK', 'au-test', 'AU Test Bank');
		INSERT INTO senders (id, issuer_id, display_name, status) VALUES ('OLDBNK', 'au-test', 'Old sender', 'retired');
	`); err != nil {
		t.Fatalf("seed: %v", err)
	}
	return pool
}

func TestRegisterEndToEndWithPostgres(t *testing.T) {
	pool := newTestPool(t)
	ctx := context.Background()
	fake := &openrouter.Fake{Func: func(ctx context.Context, req platform.ChatRequest) (platform.ChatResponse, error) {
		return platform.ChatResponse{Content: auOutput(auPattern), Model: "openai/gpt-6-luna", PromptTokens: 800, CompletionTokens: 150}, nil
	}}
	mux := platform.Muxes{Public: http.NewServeMux(), Internal: http.NewServeMux()}
	deps := platform.Deps{
		Config: platform.Config{AppToken: testToken, TemplateRatePerMinute: 60, TemplateRateBurst: 20, TemplateDailyCap: 3},
		DB:     pool,
		Now:    time.Now,
		LLM:    fake,
	}
	if err := Register(mux, deps); err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(mux.Public)
	defer srv.Close()

	post := func(body string) (int, string) {
		req, _ := http.NewRequest(http.MethodPost, srv.URL+"/v1/templates/generate", strings.NewReader(body))
		req.Header.Set("X-App-Token", testToken)
		req.Header.Set("Content-Type", "application/json")
		res, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer func() { _ = res.Body.Close() }()
		return res.StatusCode, readAll(t, res)
	}

	// A retired sender is refused.
	if code, body := post(reqBody("OLDBNK", auSample, "")); code != 422 || !strings.Contains(body, "unknown_sender") {
		t.Fatalf("retired sender: %d %s", code, body)
	}

	code, body := post(reqBody("AUBANK", auSample, "spend"))
	if code != 200 || !strings.Contains(body, `"cached":false`) {
		t.Fatalf("generate: %d %s", code, body)
	}
	id := TemplateID("spend", auPattern)
	var status, origin, sample string
	var priority int
	var version int64
	if err := pool.QueryRow(ctx, `SELECT status, origin, scrubbed_sample, priority, version FROM sms_templates WHERE id = $1`, id).
		Scan(&status, &origin, &sample, &priority, &version); err != nil {
		t.Fatalf("stored template: %v", err)
	}
	if status != "candidate" || origin != "generated" || sample != auSample || priority != 90 || version < 1 {
		t.Fatalf("stored %s %s %q %d %d", status, origin, sample, priority, version)
	}
	if !strings.Contains(body, fmt.Sprintf(`"version":%d`, version)) {
		t.Fatalf("response does not carry the stored version: %s", body)
	}

	var reqStatus, model string
	var tid *string
	var cache bool
	var prompt, completion, latency *int
	if err := pool.QueryRow(ctx, `SELECT status, template_id, served_from_cache, model, prompt_tokens, completion_tokens, latency_ms
		FROM template_generation_requests ORDER BY id DESC LIMIT 1`).
		Scan(&reqStatus, &tid, &cache, &model, &prompt, &completion, &latency); err != nil {
		t.Fatal(err)
	}
	if reqStatus != "succeeded" || tid == nil || *tid != id || cache || model != "openai/gpt-6-luna" ||
		prompt == nil || *prompt != 800 || completion == nil || *completion != 150 || latency == nil {
		t.Fatalf("request row: %s %v %v %s %v %v", reqStatus, tid, cache, model, prompt, completion)
	}

	// Identical request: cache hit, no model call, recorded as such.
	code, body = post(reqBody("AUBANK", auSample, ""))
	if code != 200 || !strings.Contains(body, `"cached":true`) {
		t.Fatalf("cache: %d %s", code, body)
	}
	if n := len(fake.Calls()); n != 1 {
		t.Fatalf("model calls = %d", n)
	}
	var cacheRows int
	if err := pool.QueryRow(ctx, `SELECT count(*) FROM template_generation_requests WHERE served_from_cache AND status = 'succeeded'`).Scan(&cacheRows); err != nil {
		t.Fatal(err)
	}
	if cacheRows != 1 {
		t.Fatalf("cache rows = %d", cacheRows)
	}

	// Withdrawn templates are not served from cache, and a model answer
	// equal to the withdrawn row is refused (502), never handed out.
	if _, err := pool.Exec(ctx, `UPDATE sms_templates SET status = 'withdrawn' WHERE id = $1`, id); err != nil {
		t.Fatal(err)
	}
	code, body = post(reqBody("AUBANK", auSample, ""))
	if code != 502 || !strings.Contains(body, "invalid_model_output") || len(fake.Calls()) != 2 {
		t.Fatalf("after withdrawal: %d %s", code, body)
	}
	var lastErr string
	if err := pool.QueryRow(ctx, `SELECT error FROM template_generation_requests ORDER BY id DESC LIMIT 1`).Scan(&lastErr); err != nil {
		t.Fatal(err)
	}
	if lastErr != "withdrawn_template" {
		t.Fatalf("error column = %q", lastErr)
	}

	// Invalid model output is recorded as failed with the rule code.
	fake.Func = func(ctx context.Context, req platform.ChatRequest) (platform.ChatResponse, error) {
		return platform.ChatResponse{Content: auOutput(strings.ReplaceAll(auPattern, "[0-9]{4}", `\d{4}`))}, nil
	}
	code, body = post(reqBody("AUBANK", auSample+" Thank you.", ""))
	if code != 502 || !strings.Contains(body, "T02") {
		t.Fatalf("invalid output: %d %s", code, body)
	}
	var errText string
	if err := pool.QueryRow(ctx, `SELECT error FROM template_generation_requests ORDER BY id DESC LIMIT 1`).Scan(&errText); err != nil {
		t.Fatal(err)
	}
	if !strings.HasPrefix(errText, "T02:") {
		t.Fatalf("error column = %q", errText)
	}

	// Daily cap of 3 model calls is now reached.
	code, body = post(reqBody("AUBANK", auSample+" Regards.", ""))
	if code != 429 || !strings.Contains(body, "daily_cap_reached") {
		t.Fatalf("cap: %d %s", code, body)
	}

	// Unscrubbed text never reaches the database.
	code, _ = post(reqBody("AUBANK", "INR {AMT} spent on card XX4821", ""))
	if code != 422 {
		t.Fatalf("unscrubbed: %d", code)
	}
	var leaked int
	if err := pool.QueryRow(ctx, `SELECT count(*) FROM template_generation_requests WHERE scrubbed_text LIKE '%4821%'`).Scan(&leaked); err != nil {
		t.Fatal(err)
	}
	if leaked != 0 {
		t.Fatal("unscrubbed text stored")
	}
}

func TestPGRepoCountsByDay(t *testing.T) {
	pool := newTestPool(t)
	ctx := context.Background()
	repo := NewPGRepo(pool)
	day := time.Date(2026, 12, 23, 0, 0, 0, 0, ist)
	mk := func(at time.Time, text string) RequestRecord {
		return RequestRecord{SenderID: "AUBANK", ScrubbedText: text, SHA256: sha(text), CreatedAt: at}
	}
	if _, ok, err := repo.InsertPending(ctx, mk(day.Add(-time.Minute), "a {AMT}"), day.Add(-24*time.Hour), 10); err != nil || !ok {
		t.Fatal(ok, err)
	}
	id, ok, err := repo.InsertPending(ctx, mk(day.Add(time.Minute), "b {AMT}"), day, 10)
	if err != nil || !ok {
		t.Fatal(ok, err)
	}
	// Today already has one model request; with a cap of 1 nothing is inserted.
	if _, ok, err := repo.InsertPending(ctx, mk(day.Add(2*time.Minute), "c {AMT}"), day, 1); err != nil || ok {
		t.Fatalf("over cap: ok=%v err=%v", ok, err)
	}
	if err := repo.Complete(ctx, id, Completion{Error: "llm_unavailable", LatencyMS: 12}); err != nil {
		t.Fatal(err)
	}
	if err := repo.Complete(ctx, id, Completion{Error: "x"}); err == nil {
		t.Fatal("completing twice should fail")
	}
	n, err := repo.CountModelRequestsSince(ctx, day)
	if err != nil || n != 1 {
		t.Fatalf("count = %d, %v", n, err)
	}
	if _, found, err := repo.CachedTemplateID(ctx, "AUBANK", sha("b {AMT}")); err != nil || found {
		t.Fatalf("failed request must not be a cache source: %v %v", found, err)
	}
	if refused, err := repo.SenderRefused(ctx, "AUBANK"); err != nil || refused {
		t.Fatalf("AUBANK is active: refused=%v err=%v", refused, err)
	}
	if refused, err := repo.SenderRefused(ctx, "OLDBNK"); err != nil || !refused {
		t.Fatalf("OLDBNK is retired: refused=%v err=%v", refused, err)
	}
	if refused, err := repo.SenderRefused(ctx, "ZZTEST"); err != nil || refused {
		t.Fatalf("a sender with no row is not refused: refused=%v err=%v", refused, err)
	}
}

// TestPGRepoInsertPendingAtomic races many inserts against a cap: exactly
// cap rows may be inserted.
func TestPGRepoInsertPendingAtomic(t *testing.T) {
	pool := newTestPool(t)
	ctx := context.Background()
	repo := NewPGRepo(pool)
	day := time.Date(2026, 12, 23, 0, 0, 0, 0, ist)
	const n, limit = 20, 5
	var wg sync.WaitGroup
	var admitted atomic.Int64
	errs := make(chan error, n)
	for i := 0; i < n; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			text := fmt.Sprintf("race %c {AMT}", 'a'+i)
			_, ok, err := repo.InsertPending(ctx, RequestRecord{SenderID: "AUBANK", ScrubbedText: text,
				SHA256: sha(text), CreatedAt: day.Add(time.Hour)}, day, limit)
			if err != nil {
				errs <- err
			}
			if ok {
				admitted.Add(1)
			}
		}(i)
	}
	wg.Wait()
	close(errs)
	for err := range errs {
		t.Fatal(err)
	}
	if got := admitted.Load(); got != limit {
		t.Fatalf("admitted %d, want %d", got, limit)
	}
	if c, err := repo.CountModelRequestsSince(ctx, day); err != nil || c != limit {
		t.Fatalf("rows = %d, %v", c, err)
	}
}

func sha(s string) string {
	sum := sha256.Sum256([]byte(s))
	return hex.EncodeToString(sum[:])
}

func readAll(t *testing.T, res *http.Response) string {
	t.Helper()
	b, err := io.ReadAll(res.Body)
	if err != nil {
		t.Fatal(err)
	}
	return string(b)
}
