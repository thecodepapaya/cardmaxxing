package review

import (
	"context"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

const testPostgresImage = "postgres:19"

var (
	adminURL string // connection URL of the throwaway server's maintenance database
	dbSeq    atomic.Int64
	noDocker string
)

func TestMain(m *testing.M) {
	code := func() int {
		if out, err := exec.Command("docker", "info").CombinedOutput(); err != nil {
			noDocker = "docker unavailable: " + strings.TrimSpace(string(out))
			return m.Run()
		}
		out, err := exec.Command("docker", "run", "-d", "--rm", "-e", "POSTGRES_PASSWORD=pw",
			"-p", "127.0.0.1::5432", testPostgresImage).Output()
		if err != nil {
			noDocker = "cannot start postgres container: " + err.Error()
			return m.Run()
		}
		id := strings.TrimSpace(string(out))
		defer func() { _ = exec.Command("docker", "rm", "-f", "-v", id).Run() }()
		portOut, err := exec.Command("docker", "port", id, "5432/tcp").Output()
		if err != nil {
			noDocker = "docker port: " + err.Error()
			return m.Run()
		}
		line := strings.Split(strings.TrimSpace(string(portOut)), "\n")[0]
		port := line[strings.LastIndex(line, ":")+1:]
		adminURL = fmt.Sprintf("postgres://postgres:pw@127.0.0.1:%s/postgres?sslmode=disable", port)
		deadline := time.Now().Add(60 * time.Second)
		for {
			ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
			p, err := pgxpool.New(ctx, adminURL)
			if err == nil {
				err = p.Ping(ctx)
				p.Close()
			}
			cancel()
			if err == nil {
				break
			}
			if time.Now().After(deadline) {
				noDocker = "postgres did not become ready: " + err.Error()
				return m.Run()
			}
			time.Sleep(500 * time.Millisecond)
		}
		return m.Run()
	}()
	os.Exit(code)
}

var fixedNow = time.Date(2027, 1, 10, 9, 30, 0, 0, time.UTC)

type env struct {
	t   *testing.T
	db  *pgxpool.Pool
	mux muxes
}

type muxes struct{ m platform.Muxes }

// newEnv creates a fresh migrated database and registers the review routes.
func newEnv(t *testing.T) *env {
	t.Helper()
	return newEnvWith(t, platform.Config{})
}

func newEnvWith(t *testing.T, cfg platform.Config) *env {
	t.Helper()
	if noDocker != "" {
		t.Skip(noDocker)
	}
	ctx := context.Background()
	name := fmt.Sprintf("review_test_%d", dbSeq.Add(1))
	admin, err := pgxpool.New(ctx, adminURL)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := admin.Exec(ctx, "CREATE DATABASE "+name); err != nil {
		t.Fatal(err)
	}
	admin.Close()
	u, _ := url.Parse(adminURL)
	u.Path = "/" + name
	db, err := platform.OpenPool(ctx, u.String())
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(db.Close)
	_, file, _, _ := runtime.Caller(0)
	migrations := filepath.Join(filepath.Dir(file), "..", "..", "..", "db", "migrations")
	log := slog.New(slog.NewTextHandler(io.Discard, nil))
	if err := platform.Migrate(ctx, db, migrations, filepath.Join(t.TempDir(), "none"), log); err != nil {
		t.Fatal(err)
	}
	mx := platform.NewMuxes()
	if err := Register(mx, platform.Deps{Config: cfg, DB: db, Logger: log, Now: func() time.Time { return fixedNow }}); err != nil {
		t.Fatal(err)
	}
	return &env{t: t, db: db, mux: muxes{mx}}
}

func (e *env) exec(sql string, args ...any) {
	e.t.Helper()
	if _, err := e.db.Exec(context.Background(), sql, args...); err != nil {
		e.t.Fatalf("%v\n%s", err, sql)
	}
}

func (e *env) queryOne(dst any, sql string, args ...any) {
	e.t.Helper()
	if err := e.db.QueryRow(context.Background(), sql, args...).Scan(dst); err != nil {
		e.t.Fatalf("%v\n%s", err, sql)
	}
}

type resp struct {
	Code int
	Body string
	Loc  string
}

func (e *env) do(method, path string, form url.Values, hdr map[string]string) resp {
	e.t.Helper()
	var body io.Reader
	if form != nil {
		body = strings.NewReader(form.Encode())
	}
	req := httptest.NewRequest(method, path, body)
	req.Host = "localhost:8081"
	if form != nil {
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	}
	for k, v := range hdr {
		req.Header.Set(k, v)
	}
	rec := httptest.NewRecorder()
	e.mux.m.Internal.ServeHTTP(rec, req)
	return resp{rec.Code, rec.Body.String(), rec.Header().Get("Location")}
}

func (e *env) get(path string) resp { return e.do("GET", path, nil, nil) }
func (e *env) post(path string, form url.Values) resp {
	return e.do("POST", path, form, map[string]string{"Sec-Fetch-Site": "same-origin"})
}

func contains(t *testing.T, r resp, want ...string) {
	t.Helper()
	for _, w := range want {
		if !strings.Contains(r.Body, w) {
			t.Errorf("body missing %q\n%s", w, r.Body)
		}
	}
}

// seedBase inserts the fake issuer, sources, a run, one document with a page and a sender.
func (e *env) seedBase() {
	e.exec(`INSERT INTO issuers (id, name, short_name) VALUES ('example-bank', 'Example Bank', 'ExBank')`)
	e.exec(`INSERT INTO card_products (id, issuer_id, name, short_name, card_kind, network) VALUES ('example-gold', 'example-bank', 'Example Gold', 'Gold', 'credit', 'visa')`)
	e.exec(`INSERT INTO lounge_programmes (id, name, operator) VALUES ('fake-lounge-pass', 'Fake Lounge Pass', 'aggregator')`)
	e.exec(`INSERT INTO sources (url, tier, source_type, format, issuer_id) VALUES
	  ('https://example.test/terms.pdf', 1, 'issuer_document', 'pdf', 'example-bank'),
	  ('https://example.test/product', 2, 'issuer_page', 'html', 'example-bank'),
	  ('https://network.example.test/lounges', 3, 'lounge_programme_page', 'html', NULL),
	  ('https://community.example.test/thread', 4, 'community', 'html', NULL)`)
	e.exec(`INSERT INTO pipeline_runs (run_date, status, finished_at, stats) VALUES
	  ('2027-01-09', 'succeeded', now(), '{"facts": 3}'),
	  ('2027-01-10', 'failed', now(), '{}')`)
	e.exec(`UPDATE pipeline_runs SET error = 'extract stage crashed' WHERE run_date = '2027-01-10'`)
	e.exec(`INSERT INTO raw_documents (sha256, content, content_type, byte_size)
	  VALUES (encode(sha256('doc one'::bytea), 'hex'), 'doc one'::bytea, 'text/plain', 7)`)
	e.exec(`INSERT INTO raw_document_pages (document_sha256, page_no, text)
	  VALUES (encode(sha256('doc one'::bytea), 'hex'), 2, 'PAGE TWO TEXT: Lounge visits are limited to 4 per quarter.')`)
	e.exec(`INSERT INTO source_fetches (run_id, source_id, outcome, error)
	  SELECT r.id, s.id, 'error', 'connection reset' FROM pipeline_runs r, sources s
	  WHERE r.run_date = '2027-01-10' AND s.tier = 2`)
}

// addFact inserts a fact for the given source tier and returns its id. A card's
// identity fact comes with a page of the card that was read, as discover leaves it;
// dropPages takes that away.
func (e *env) addFact(sourceTier int, entityType, entityID, field, valueJSON, status, quote string) int64 {
	var id int64
	e.queryOne(&id, `
INSERT INTO extracted_facts (run_id, entity_type, entity_id, field, value, source_id, tier,
  citation_document_sha256, citation_page, citation_quote, citation_verified, status, published_at)
SELECT (SELECT id FROM pipeline_runs WHERE run_date = '2027-01-09'), $1, $2, $3, $4::jsonb, s.id, s.tier,
  encode(sha256('doc one'::bytea), 'hex'), 2, $6, true, $5, CASE WHEN $5 IN ('published','superseded') THEN now() END
FROM (SELECT * FROM sources WHERE tier = $7 ORDER BY id LIMIT 1) s RETURNING id`, entityType, entityID, field, valueJSON, status, quote, sourceTier)
	if entityType == "card_product" && field == "identity" {
		e.addPage(entityID, "https://pages.test/"+entityID, "product", "html", true)
	}
	return id
}

// cardPageText is what the pages of addPage say after the card's name.
var cardPageText = ". Joining fee and annual fee as below. Reward points on every purchase. " + strings.Repeat("The card is for everyday use in shops and online. ", 9)

// addPage registers a page or document of a card, read by the nightly run or not.
func (e *env) addPage(card, url, role, format string, read bool) {
	e.t.Helper()
	e.exec(`INSERT INTO raw_documents (sha256, content, content_type, byte_size) VALUES (encode(sha256(convert_to($1, 'UTF8')), 'hex'), convert_to($1, 'UTF8'), 'text/html', octet_length($1))
ON CONFLICT DO NOTHING`, url)
	e.exec(`INSERT INTO raw_document_pages (document_sha256, page_no, text)
SELECT encode(sha256(convert_to($2, 'UTF8')), 'hex'), 1, name || $3 FROM card_products WHERE id = $1 ON CONFLICT DO NOTHING`, card, url, cardPageText)
	e.exec(`INSERT INTO sources (url, tier, source_type, format, cadence, issuer_id, card_product_id, role, origin, description, last_fetched_at, last_sha256)
SELECT $2, 2, 'issuer_page', $4, 'monthly', p.issuer_id, p.id, $3, 'discovered', p.name || ': Link of ' || $3,
  CASE WHEN $5 THEN now() END, CASE WHEN $5 THEN encode(sha256(convert_to($2, 'UTF8')), 'hex') END
FROM card_products p WHERE p.id = $1 ON CONFLICT (url) DO NOTHING`, card, url, role, format, read)
}

// dropPages leaves cards with no page or document at all.
func (e *env) dropPages(cards ...string) {
	e.t.Helper()
	e.exec(`DELETE FROM sources WHERE card_product_id = ANY($1) AND url LIKE 'https://pages.test/%'`, cards)
}

func (e *env) addConflict(factID int64, existing *int64, kind string) int64 {
	var id int64
	e.queryOne(&id, `INSERT INTO conflicts (run_id, fact_id, existing_fact_id, kind, detail)
VALUES ((SELECT id FROM pipeline_runs WHERE run_date = '2027-01-09'), $1, $2, $3, 'values differ') RETURNING id`,
		factID, existing, kind)
	return id
}

func TestRegisterOnlyTouchesInternalMux(t *testing.T) {
	e := newEnv(t)
	rec := httptest.NewRecorder()
	e.mux.m.Public.ServeHTTP(rec, httptest.NewRequest("GET", "/conflicts", nil))
	if rec.Code != http.StatusNotFound {
		t.Fatalf("public mux served a review route: %d", rec.Code)
	}
	if r := e.get("/"); r.Code != 200 {
		t.Fatalf("index: %d", r.Code)
	}
}

func TestIndexCounts(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	newF := e.addFact(2, "card_product", "example-gold", "fees", `{"joining_paise":0,"annual_paise":99900}`, "conflict", "Annual fee is 999")
	old := e.addFact(1, "card_product", "example-gold", "fees", `{"joining_paise":0,"annual_paise":50000}`, "published", "Annual fee is 500")
	e.addConflict(newF, &old, "lower_tier_disagrees")
	r := e.get("/")
	if r.Code != 200 {
		t.Fatalf("code %d", r.Code)
	}
	contains(t, r, "Open conflicts", `href="/conflicts"><b>1</b>`, "2027-01-10: failed", "none yet")
}

func TestConflictQueueAndDetail(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	newF := e.addFact(2, "card_product", "example-gold", "fees", `{"joining_paise":0,"annual_paise":99900}`, "conflict", "Annual fee <b>999</b> rupees")
	old := e.addFact(1, "card_product", "example-gold", "fees", `{"joining_paise":0,"annual_paise":50000}`, "published", "Annual fee is 500")
	id := e.addConflict(newF, &old, "lower_tier_disagrees")

	list := e.get("/conflicts")
	contains(t, list, "lower tier disagrees", `{&#34;annual_paise&#34;:99900,&#34;joining_paise&#34;:0}`, `{&#34;annual_paise&#34;:50000,&#34;joining_paise&#34;:0}`,
		"tier 2", "tier 1", "https://example.test/product", "https://example.test/terms.pdf", "Annual fee is 500")
	if strings.Contains(list.Body, "<b>999</b>") {
		t.Error("quote was not HTML-escaped")
	}
	contains(t, list, "&lt;b&gt;999&lt;/b&gt;")

	detail := e.get(fmt.Sprintf("/conflicts/%d", id))
	contains(t, detail, "PAGE TWO TEXT", "Approve new fact", "Reject, keep existing", "New fact", "Existing fact")

	if r := e.get("/conflicts/99999"); r.Code != 404 {
		t.Errorf("missing conflict: %d", r.Code)
	}
	if r := e.get("/conflicts/abc"); r.Code != 404 {
		t.Errorf("bad id: %d", r.Code)
	}
}

func TestResolveAcceptAndReject(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	f1 := e.addFact(2, "card_product", "example-gold", "fees", `{"joining_paise":0,"annual_paise":99900}`, "conflict", "Annual fee is 999")
	old := e.addFact(1, "card_product", "example-gold", "fees", `{"joining_paise":0,"annual_paise":50000}`, "published", "Annual fee is 500")
	c1 := e.addConflict(f1, &old, "lower_tier_disagrees")
	f2 := e.addFact(2, "card_product", "example-gold", "joining_fee", `{"amount": 100}`, "conflict", "Joining fee is 100")
	c2 := e.addConflict(f2, nil, "needs_review")

	r := e.post(fmt.Sprintf("/conflicts/%d/resolve", c1), url.Values{"resolution": {"accept_new"}, "note": {"checked the PDF"}})
	if r.Code != 303 || !strings.HasPrefix(r.Loc, "/conflicts") {
		t.Fatalf("resolve: %d %q %s", r.Code, r.Loc, r.Body)
	}
	var status, res, note string
	e.queryOne(&status, `SELECT status FROM conflicts WHERE id = $1`, c1)
	e.queryOne(&res, `SELECT resolution FROM conflicts WHERE id = $1`, c1)
	e.queryOne(&note, `SELECT resolution_note FROM conflicts WHERE id = $1`, c1)
	if status != "resolved" || res != "accept_new" || note != "checked the PDF" {
		t.Errorf("conflict state %s %s %s", status, res, note)
	}
	var dec, fnote, fstatus string
	e.queryOne(&dec, `SELECT review_decision FROM extracted_facts WHERE id = $1`, f1)
	e.queryOne(&fnote, `SELECT review_note FROM extracted_facts WHERE id = $1`, f1)
	e.queryOne(&fstatus, `SELECT status FROM extracted_facts WHERE id = $1`, f1)
	if dec != "approved" || fnote != "checked the PDF" || fstatus != "conflict" {
		t.Errorf("fact state %s %s %s (status must be left for publish)", dec, fnote, fstatus)
	}
	var reviewedSet bool
	e.queryOne(&reviewedSet, `SELECT reviewed_at = $2 FROM extracted_facts WHERE id = $1`, f1, fixedNow)
	if !reviewedSet {
		t.Error("reviewed_at not set from the clock")
	}
	// The review page never writes the ledger.
	var n int
	e.queryOne(&n, `SELECT count(*) FROM change_ledger`)
	if n != 0 {
		t.Errorf("review wrote %d ledger rows; publish owns the ledger", n)
	}
	// Second decision on the same conflict is refused.
	if r := e.post(fmt.Sprintf("/conflicts/%d/resolve", c1), url.Values{"resolution": {"keep_existing"}}); r.Code != 409 {
		t.Errorf("double resolve: %d", r.Code)
	}
	e.queryOne(&dec, `SELECT review_decision FROM extracted_facts WHERE id = $1`, f1)
	if dec != "approved" {
		t.Errorf("double resolve changed decision to %s", dec)
	}

	r = e.post(fmt.Sprintf("/conflicts/%d/resolve", c2), url.Values{"resolution": {"keep_existing"}})
	if r.Code != 303 {
		t.Fatalf("reject: %d", r.Code)
	}
	e.queryOne(&dec, `SELECT review_decision FROM extracted_facts WHERE id = $1`, f2)
	if dec != "rejected" {
		t.Errorf("decision %s", dec)
	}
	// Resolved conflicts leave the queue.
	if q := e.get("/conflicts"); strings.Contains(q.Body, "needs_review") {
		t.Error("resolved conflict still queued")
	}
	if r := e.post(fmt.Sprintf("/conflicts/%d/resolve", c2), url.Values{"resolution": {"bogus"}}); r.Code != 400 && r.Code != 409 {
		t.Errorf("bogus resolution: %d", r.Code)
	}
}

func TestSecondQuotaSeriesIsRefused(t *testing.T) {
	const lounge = `{"product_id":"example-gold","benefit_type":"%s","quota":%s}`
	for _, tc := range []struct {
		name, kind, quota, otherStatus string
		otherDecision, otherEnds       any
		code                           int
	}{
		{"published", "domestic_airport_lounge", "2", "published", nil, nil, 409},
		{"approved, waiting for publish", "domestic_airport_lounge", "2", "conflict", "approved", nil, 409},
		{"waiting for review", "domestic_airport_lounge", "2", "conflict", nil, nil, 303},
		{"already over", "domestic_airport_lounge", "2", "published", nil, "2020-01-01", 303},
		{"other type", "international_airport_lounge", "2", "published", nil, nil, 303},
		{"no quota", "domestic_airport_lounge", "null", "published", nil, nil, 303},
	} {
		t.Run(tc.name, func(t *testing.T) {
			e := newEnv(t)
			e.seedBase()
			other := e.addFact(1, "benefit_rule", "example-gold.lounge", "rule",
				fmt.Sprintf(lounge, "domestic_airport_lounge", "4"), tc.otherStatus, "4 visits")
			e.exec(`UPDATE extracted_facts SET review_decision = $2::text, reviewed_at = CASE WHEN $2::text IS NOT NULL THEN now() END, effective_to = $3::text::date WHERE id = $1`,
				other, tc.otherDecision, tc.otherEnds)
			f := e.addFact(1, "benefit_rule", "example-gold.airport-visits", "rule",
				fmt.Sprintf(lounge, tc.kind, tc.quota), "conflict", "2 visits")
			c := e.addConflict(f, &other, "needs_review")
			path := fmt.Sprintf("/conflicts/%d/resolve", c)
			r := e.post(path, url.Values{"resolution": {"accept_new"}})
			if r.Code != tc.code {
				t.Fatalf("accept: got %d, want %d: %s", r.Code, tc.code, r.Body)
			}
			if tc.code == 303 {
				return
			}
			contains(t, r, "already has a counted benefit", "example-gold.lounge")
			var untouched bool
			e.queryOne(&untouched, `SELECT c.status = 'open' AND f.review_decision IS NULL
FROM conflicts c JOIN extracted_facts f ON f.id = c.fact_id WHERE c.id = $1`, c)
			if !untouched {
				t.Error("a refused acceptance changed the conflict or the fact")
			}
			if r := e.post(path, url.Values{"resolution": {"keep_existing"}}); r.Code != 303 {
				t.Errorf("keep_existing: %d", r.Code)
			}
		})
	}
}

func TestResolveRejectsBadResolution(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	f := e.addFact(2, "card_product", "example-gold", "fees", `{"joining_paise":0,"annual_paise":100}`, "conflict", "Annual fee")
	c := e.addConflict(f, nil, "needs_review")
	if r := e.post(fmt.Sprintf("/conflicts/%d/resolve", c), url.Values{"resolution": {"bogus"}}); r.Code != 400 {
		t.Errorf("got %d", r.Code)
	}
	var s string
	e.queryOne(&s, `SELECT status FROM conflicts WHERE id = $1`, c)
	if s != "open" {
		t.Errorf("status %s", s)
	}
}

func TestCSRFChecks(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	f := e.addFact(2, "card_product", "example-gold", "fees", `{"joining_paise":0,"annual_paise":100}`, "conflict", "Annual fee")
	c := e.addConflict(f, nil, "needs_review")
	path := fmt.Sprintf("/conflicts/%d/resolve", c)
	form := url.Values{"resolution": {"accept_new"}}
	for name, hdr := range map[string]map[string]string{
		"foreign origin": {"Origin": "http://evil.example"},
		"cross-site":     {"Sec-Fetch-Site": "cross-site"},
		"same-site":      {"Sec-Fetch-Site": "same-site"},
	} {
		if r := e.do("POST", path, form, hdr); r.Code != 403 {
			t.Errorf("%s: got %d", name, r.Code)
		}
	}
	var s string
	e.queryOne(&s, `SELECT status FROM conflicts WHERE id = $1`, c)
	if s != "open" {
		t.Fatalf("rejected request changed state: %s", s)
	}
	// Same-origin Origin header (test host is localhost:8081) is accepted.
	if r := e.do("POST", path, form, map[string]string{"Origin": "http://localhost:8081"}); r.Code != 303 {
		t.Errorf("same origin: %d %s", r.Code, r.Body)
	}
}

func TestMapLounge(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.exec(`INSERT INTO lounges (id, kind, location_code, location_name, city, zone, name, normalised_name) VALUES
	  ('del-t3-fake-one', 'airport', 'DEL', 'Delhi', 'Delhi', 'domestic', 'Fake One', 'fake one'),
	  ('del-t3-fake-two', 'airport', 'DEL', 'Delhi', 'Delhi', 'domestic', 'Fake Two', 'fake two')`)
	f := e.addFact(3, "lounge_listing", "fake-lounge-pass:DEL:fake lounge", "listing",
		`{"name": "Fake Lounge", "location_code": "DEL", "terminal": "T3", "kind": "airport"}`, "published", "Fake Lounge, Terminal 3")
	c := e.addConflict(f, nil, "lounge_match_ambiguous")

	d := e.get(fmt.Sprintf("/conflicts/%d", c))
	contains(t, d, "Map to a lounge", "Fake One (DEL", "Fake Two")
	// The generic resolve action refuses ambiguity conflicts.
	if r := e.post(fmt.Sprintf("/conflicts/%d/resolve", c), url.Values{"resolution": {"accept_new"}}); r.Code != 400 {
		t.Errorf("resolve of ambiguous: %d", r.Code)
	}
	if r := e.post(fmt.Sprintf("/conflicts/%d/map-lounge", c), url.Values{"lounge_id": {"nope"}}); r.Code != 400 {
		t.Errorf("unknown lounge: %d", r.Code)
	}
	r := e.post(fmt.Sprintf("/conflicts/%d/map-lounge", c), url.Values{"lounge_id": {"del-t3-fake-two"}, "note": {"terminal 3"}})
	if r.Code != 303 {
		t.Fatalf("map: %d %s", r.Code, r.Body)
	}
	var lid, method, raw, norm, prog, term string
	e.queryOne(&lid, `SELECT lounge_id FROM lounge_aliases`)
	e.queryOne(&method, `SELECT match_method FROM lounge_aliases`)
	e.queryOne(&raw, `SELECT raw_name FROM lounge_aliases`)
	e.queryOne(&norm, `SELECT normalised_name FROM lounge_aliases`)
	e.queryOne(&prog, `SELECT programme_id FROM lounge_aliases`)
	e.queryOne(&term, `SELECT raw_terminal FROM lounge_aliases`)
	if lid != "del-t3-fake-two" || method != "manual" || raw != "Fake Lounge" || norm != "fake lounge" || prog != "fake-lounge-pass" || term != "T3" {
		t.Errorf("alias %s %s %s %s %s %s", lid, method, raw, norm, prog, term)
	}
	var st string
	e.queryOne(&st, `SELECT status FROM conflicts WHERE id = $1`, c)
	if st != "resolved" {
		t.Errorf("conflict status %s", st)
	}
	// Doing it again is refused and adds no second alias.
	if r := e.post(fmt.Sprintf("/conflicts/%d/map-lounge", c), url.Values{"lounge_id": {"del-t3-fake-one"}}); r.Code != 409 {
		t.Errorf("repeat: %d", r.Code)
	}
}

func (e *env) seedTemplates() {
	e.exec(`INSERT INTO senders (id, issuer_id, display_name) VALUES ('FAKEBK', 'example-bank', 'Example Bank'), ('FAKEBX', 'example-bank', 'Example Bank 2')`)
	e.exec(`INSERT INTO sms_templates (id, senders, event_type, rail, funding_source, pattern, fields, priority, origin, description, scrubbed_sample)
	VALUES ('gen-0000000000000001', '{FAKEBK}', 'spend', 'card', 'credit_card',
	  '^Spent Rs (?<amount>[0-9,]+(?:\.[0-9]{1,2})?) on (?<card>[0-9]{4}) at (?<merchant>.+)$',
	  '{"amount": {"group": "amount"}, "card_last4": {"group": "card"}, "merchant": {"group": "merchant"}}', 90, 'generated',
	  'Card spend', 'Spent Rs {AMT} on {CARD4} at {MERCHANT}')`)
	e.exec(`INSERT INTO template_generation_requests (sender_id, scrubbed_text, scrubbed_sha256, status, template_id, served_from_cache, completed_at)
	SELECT 'FAKEBK', 'Spent Rs {AMT} on {CARD4} at {MERCHANT}', encode(sha256(convert_to('Spent Rs {AMT} on {CARD4} at {MERCHANT}', 'UTF8')), 'hex'), 'succeeded', 'gen-0000000000000001', c, now()
	FROM (VALUES (false), (true), (true)) v(c)`)
}

func TestTemplatesListActivateWithdraw(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedTemplates()
	l := e.get("/templates")
	contains(t, l, "gen-0000000000000001", "Spent Rs <mark", "Asked for 3 times", "Credit card spend",
		"waiting for you", "reads its example", ">Approve</button>", ">Reject</button>", "FAKEBK")
	if r := e.get("/templates?status=bogus"); r.Code != 400 {
		t.Errorf("bogus status: %d", r.Code)
	}
	var v0 int64
	e.queryOne(&v0, `SELECT version FROM sms_templates WHERE id = 'gen-0000000000000001'`)

	r := e.post("/templates/gen-0000000000000001/activate", url.Values{"note": {"looks right"}})
	if r.Code != 303 {
		t.Fatalf("activate: %d %s", r.Code, r.Body)
	}
	var st, note string
	var v1 int64
	var activated bool
	e.queryOne(&st, `SELECT status FROM sms_templates WHERE id = 'gen-0000000000000001'`)
	e.queryOne(&note, `SELECT review_note FROM sms_templates WHERE id = 'gen-0000000000000001'`)
	e.queryOne(&v1, `SELECT version FROM sms_templates WHERE id = 'gen-0000000000000001'`)
	e.queryOne(&activated, `SELECT activated_at IS NOT NULL FROM sms_templates WHERE id = 'gen-0000000000000001'`)
	if st != "active" || note != "looks right" || v1 <= v0 || !activated {
		t.Errorf("after activate: %s %q v%d->v%d activated=%v", st, note, v0, v1, activated)
	}
	if !strings.Contains(e.get("/templates?status=active").Body, "gen-0000000000000001") {
		t.Error("active list missing the template")
	}
	if strings.Contains(e.get("/templates").Body, "gen-0000000000000001") {
		t.Error("candidate list still shows the template")
	}
	// Activating twice is refused.
	if r := e.post("/templates/gen-0000000000000001/activate", nil); r.Code != 409 {
		t.Errorf("double activate: %d", r.Code)
	}
	// One click must not take a template off every phone.
	contains(t, e.get("/templates?status=active"), `name="confirm" value="1" required`)
	if r := e.post("/templates/gen-0000000000000001/withdraw", url.Values{"note": {"regression"}}); r.Code != 400 {
		t.Errorf("withdraw an active template without the tick: %d", r.Code)
	}
	if r := e.post("/templates/gen-0000000000000001/withdraw", url.Values{"note": {"regression"}, "confirm": {"1"}}); r.Code != 303 {
		t.Fatalf("withdraw: %d", r.Code)
	}
	var v2 int64
	e.queryOne(&st, `SELECT status FROM sms_templates WHERE id = 'gen-0000000000000001'`)
	e.queryOne(&v2, `SELECT version FROM sms_templates WHERE id = 'gen-0000000000000001'`)
	if st != "withdrawn" || v2 <= v1 {
		t.Errorf("after withdraw: %s v%d", st, v2)
	}
	if r := e.post("/templates/missing/activate", nil); r.Code != 404 {
		t.Errorf("missing template: %d", r.Code)
	}
}

func TestRejectCandidate(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedTemplates()
	if r := e.post("/templates/gen-0000000000000001/withdraw", url.Values{"note": {"bad pattern"}}); r.Code != 303 {
		t.Fatalf("%d", r.Code)
	}
	var st string
	e.queryOne(&st, `SELECT status FROM sms_templates WHERE id = 'gen-0000000000000001'`)
	if st != "withdrawn" {
		t.Errorf("status %s", st)
	}
}

func TestEditSenders(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedTemplates()
	var v0 int64
	e.queryOne(&v0, `SELECT version FROM sms_templates WHERE id = 'gen-0000000000000001'`)
	if r := e.post("/templates/gen-0000000000000001/senders", url.Values{"senders": {"FAKEBK, NOSUCH"}}); r.Code != 400 {
		t.Errorf("unknown sender: %d", r.Code)
	}
	if r := e.post("/templates/gen-0000000000000001/senders", url.Values{"senders": {" , "}}); r.Code != 400 {
		t.Errorf("empty senders: %d", r.Code)
	}
	if r := e.post("/templates/gen-0000000000000001/senders", url.Values{"senders": {"fakebx, FAKEBK, fakebk"}}); r.Code != 303 {
		t.Fatalf("edit: %d %s", r.Code, r.Body)
	}
	var senders []string
	var v1 int64
	e.queryOne(&senders, `SELECT senders FROM sms_templates WHERE id = 'gen-0000000000000001'`)
	e.queryOne(&v1, `SELECT version FROM sms_templates WHERE id = 'gen-0000000000000001'`)
	if len(senders) != 2 || senders[0] != "FAKEBK" || senders[1] != "FAKEBX" || v1 <= v0 {
		t.Errorf("senders %v v%d->v%d", senders, v0, v1)
	}
	if r := e.post("/templates/nope/senders", url.Values{"senders": {"FAKEBK"}}); r.Code != 404 {
		t.Errorf("missing: %d", r.Code)
	}
}

func TestLedgerByNight(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	f1 := e.addFact(1, "card_product", "example-gold", "fees", `{"joining_paise":0,"annual_paise":50000}`, "published", "Annual fee is 500")
	f2 := e.addFact(1, "card_product", "example-gold", "fees", `{"joining_paise":0,"annual_paise":75000}`, "staging", "Annual fee is 750 <i>only</i>")
	e.exec(`UPDATE extracted_facts SET status='superseded', superseded_by=$2 WHERE id=$1`, f1, f2)
	e.exec(`UPDATE extracted_facts SET status='published', published_at=now() WHERE id=$1`, f2)
	e.exec(`INSERT INTO change_ledger (night, change_kind, reason, entity_type, entity_id, field, old_value, new_value,
	  fact_id, previous_fact_id, source_id, tier, citation_document_sha256, citation_page, citation_quote, note)
	  SELECT '2027-01-09', 'changed', 'auto_publish_tier1', 'card_product', 'example-gold', 'fees',
	  '{"amount": 500}', '{"amount": 750}', $2, $1, s.id, 1, encode(sha256('doc one'::bytea), 'hex'), 2,
	  'Annual fee is 750 <i>only</i>', 'fee revised' FROM sources s WHERE s.tier = 1`, f1, f2)
	e.exec(`INSERT INTO change_ledger (night, change_kind, reason, entity_type, entity_id, field, new_value,
	  fact_id, source_id, tier, citation_document_sha256, citation_quote)
	  SELECT '2027-01-08', 'added', 'review_approved', 'card_product', 'example-gold', 'joining_fee',
	  '{"amount": 100}', $1, s.id, 1, encode(sha256('doc one'::bytea), 'hex'), 'Joining fee 100' FROM sources s WHERE s.tier = 1`, f2)

	latest := e.get("/ledger")
	contains(t, latest, "<h2>2027-01-09</h2>", "auto publish tier1", "tier 1", `{&#34;amount&#34;:500}`, `{&#34;amount&#34;:750}`,
		"https://example.test/terms.pdf", "fee revised", "page 2", "fees", "2027-01-08")
	if strings.Contains(latest.Body, "<i>only</i>") {
		t.Error("ledger quote not escaped")
	}
	if strings.Contains(latest.Body, "Joining fee 100") {
		t.Error("default night shows another night's rows")
	}
	older := e.get("/ledger?night=2027-01-08")
	contains(t, older, "review approved", "Joining fee 100", "added")
	if r := e.get("/ledger?night=2027-02-01"); r.Code != 200 || !strings.Contains(r.Body, "No changes recorded") {
		t.Errorf("empty night: %d", r.Code)
	}
	if r := e.get("/ledger?night=yesterday"); r.Code != 400 {
		t.Errorf("bad night: %d", r.Code)
	}
}

func TestEmptyLedger(t *testing.T) {
	e := newEnv(t)
	r := e.get("/ledger")
	if r.Code != 200 || !strings.Contains(r.Body, "The ledger is empty") {
		t.Errorf("%d", r.Code)
	}
}

func TestRunsSignalsSnapshots(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	runs := e.get("/runs")
	contains(t, runs, "2027-01-10", "failed", "extract stage crashed", "connection reset", "https://example.test/product", "2027-01-09")

	if strings.Contains(runs.Body, "ScrapingBee") {
		t.Error("ScrapingBee shown for a night without it")
	}
	e.exec(`UPDATE pipeline_runs SET scrapingbee_credits = 19, stats = '{"fetch": {"scrapingbee": {"requests": 7, "credits": 13,
	  "credits_by_step": {"scrapingbee": 3, "scrapingbee_js": 10}, "rescued": {"scrapingbee": 2, "scrapingbee_js": 1},
	  "unserved": 4, "credits_left": 0, "stopped": "no credits left <x>"}}}' WHERE run_date = '2027-01-10'`)
	contains(t, e.get("/runs"), "ScrapingBee: 7 requests, 19 credits this night, 3 without JavaScript, 10 with JavaScript.",
		"Pages it read, 2 without JavaScript, 1 with JavaScript.", "4 went without.", "Credits left: 0.", "no credits left &lt;x&gt;")
	e.exec(`UPDATE pipeline_runs SET scrapingbee_credits = 41, stats = '{"fetch": {"scrapingbee": {"requests": 4, "credits": 41,
	  "credits_by_step": {"scrapingbee": 1, "scrapingbee_js": 5, "scrapingbee_premium": 10, "scrapingbee_premium_js": 25},
	  "rescued": {"scrapingbee_premium_js": 1}, "unserved": 0, "credits_left": 9, "stopped": null}}}' WHERE run_date = '2027-01-10'`)
	contains(t, e.get("/runs"), "1 without JavaScript, 5 with JavaScript, 10 premium without JavaScript, 25 premium with JavaScript.",
		"Pages it read, 1 premium with JavaScript.")
	e.exec(`UPDATE pipeline_runs SET scrapingbee_credits = 0, stats = '{"fetch": {"scrapingbee": null, "paid_pages_left": 12}}' WHERE run_date = '2027-01-10'`)
	contains(t, e.get("/runs"), "Waiting for the monthly ScrapingBee night: 12 pages.")
	e.exec(`UPDATE pipeline_runs SET scrapingbee_credits = 19, stats = '{}' WHERE run_date = '2027-01-10'`) // killed before it could report
	contains(t, e.get("/runs"), "ScrapingBee: 19 credits this night. No report")

	if strings.Contains(e.get("/runs").Body, "SMS header list") {
		t.Error("the header list shown for a night that did not look at it")
	}
	for stats, want := range map[string]string{
		`{"outcome": "off"}`: "",
		`{"outcome": "same_file", "reason": null, "as_on": "2027-01-09"}`:                                             "SMS header list: no new list (as on 2027-01-09).</p>",
		`{"outcome": "updated", "as_on": "2027-01-10", "bank_headers": 1414, "other_headers": 9, "senders_added": 1}`: "SMS header list: updated from a new list (as on 2027-01-10). 1414 bank headers, 9 of other businesses, 1 new bank sender.",
		`{"outcome": "refused", "reason": "rows: 5 <x>"}`:                                                             `a new list was refused, the old one stays. <span class="warn">rows: 5 &lt;x&gt;</span> What to do: deploy/README.md`,
	} {
		e.exec(`UPDATE pipeline_runs SET stats = jsonb_build_object('headers', $1::jsonb) WHERE run_date = '2027-01-10'`, stats)
		body := e.get("/runs").Body
		if want == "" && strings.Contains(body, "SMS header list") || !strings.Contains(body, want) {
			t.Errorf("%s: want %q on the page", stats, want)
		}
	}
	if strings.Contains(e.get("/runs").Body, "Exchange rates") {
		t.Error("exchange rates shown for a run that did not ask")
	}
	e.exec(`UPDATE pipeline_runs SET stats = '{"fx_rates": {"error": null, "newest": "2027-01-08", "refused": {"TRY": "2027-01-07"}}}' WHERE run_date = '2027-01-10'`)
	contains(t, e.get("/runs"), "Exchange rates: newest of 2027-01-08.", "TRY from 2027-01-07 left out")
	e.exec(`UPDATE pipeline_runs SET stats = '{"fx_rates": {"error": "HTTPError: <503>", "newest": "2027-01-06", "refused": {}}}' WHERE run_date = '2027-01-10'`)
	contains(t, e.get("/runs"), "newest of 2027-01-06.", "Not fetched this night: HTTPError: &lt;503&gt;")

	e.exec(`UPDATE sources SET last_changed_at = $1 WHERE tier = 4`, fixedNow.Add(-24*time.Hour))
	sig := e.get("/signals")
	contains(t, sig, "https://community.example.test/thread")
	e.exec(`UPDATE sources SET last_changed_at = $1 WHERE tier = 4`, fixedNow.AddDate(0, 0, -40))
	if strings.Contains(e.get("/signals").Body, "community.example.test") {
		t.Error("stale signal listed")
	}

	e.exec(`INSERT INTO catalog_snapshots (version, schema_version, content, size_bytes, sha256, changelog)
	  VALUES (1, 1, '\x7b7d', 2, encode(sha256('\x7b7d'::bytea), 'hex'), '[{"a":1},{"b":2}]')`)
	snap := e.get("/snapshots")
	contains(t, snap, "v1", "44136fa3")
	idx := e.get("/")
	contains(t, idx, "v1")
}

func TestSecurityHeaders(t *testing.T) {
	e := newEnv(t)
	req := httptest.NewRequest("GET", "/", nil)
	req.Host = "localhost:8081"
	rec := httptest.NewRecorder()
	Protect(platform.Config{}, time.Now, e.mux.m.Internal).ServeHTTP(rec, req)
	checkSecurityHeaders(t, "internal /", rec.Header())
	if !strings.HasPrefix(rec.Header().Get("Content-Type"), "text/html") {
		t.Errorf("content type %q", rec.Header().Get("Content-Type"))
	}
}

func TestRebindingHostRejected(t *testing.T) {
	e := newEnv(t)
	for _, method := range []string{"GET", "POST"} {
		req := httptest.NewRequest(method, "/conflicts", nil)
		req.Host = "attacker.example:8081"
		req.Header.Set("Origin", "http://attacker.example:8081")
		rec := httptest.NewRecorder()
		e.mux.m.Internal.ServeHTTP(rec, req)
		if method == "GET" && rec.Code != 403 {
			t.Errorf("GET with foreign host: %d", rec.Code)
		}
	}
	req := httptest.NewRequest("POST", "/templates/gen-0000000000000001/activate", nil)
	req.Host = "attacker.example:8081"
	req.Header.Set("Origin", "http://attacker.example:8081")
	rec := httptest.NewRecorder()
	e.mux.m.Internal.ServeHTTP(rec, req)
	if rec.Code != 403 {
		t.Errorf("POST with foreign host: %d", rec.Code)
	}
}

func TestSendersSameSetNoVersionBump(t *testing.T) {
	e := newEnv(t)
	e.seedBase()
	e.seedTemplates()
	id := "gen-0000000000000001"
	e.post("/templates/"+id+"/senders", url.Values{"senders": {"FAKEBK, FAKEBX"}})
	var v1, v2 int64
	e.queryOne(&v1, `SELECT version FROM sms_templates WHERE id = $1`, id)
	if r := e.post("/templates/"+id+"/senders", url.Values{"senders": {"FAKEBX, FAKEBK"}}); r.Code != 303 {
		t.Fatalf("%d", r.Code)
	}
	e.queryOne(&v2, `SELECT version FROM sms_templates WHERE id = $1`, id)
	if v1 != v2 {
		t.Errorf("version bumped %d -> %d", v1, v2)
	}
}
