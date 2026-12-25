package platform

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"testing"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

func writeFiles(t *testing.T, dir string, files map[string]string) {
	t.Helper()
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	for name, body := range files {
		if err := os.WriteFile(filepath.Join(dir, name), []byte(body), 0o644); err != nil {
			t.Fatal(err)
		}
	}
}

func recorded(t *testing.T, pool *pgxpool.Pool) []string {
	t.Helper()
	rows, err := pool.Query(context.Background(), `SELECT name FROM schema_migrations ORDER BY applied_at, name`)
	if err != nil {
		t.Fatalf("query schema_migrations: %v", err)
	}
	names, err := pgx.CollectRows(rows, pgx.RowTo[string])
	if err != nil {
		t.Fatal(err)
	}
	return names
}

func tableExists(t *testing.T, pool *pgxpool.Pool, name string) bool {
	t.Helper()
	var ok bool
	if err := pool.QueryRow(context.Background(), `SELECT to_regclass($1) IS NOT NULL`, name).Scan(&ok); err != nil {
		t.Fatal(err)
	}
	return ok
}

func countRows(t *testing.T, pool *pgxpool.Pool, table string) int {
	t.Helper()
	var n int
	if err := pool.QueryRow(context.Background(), `SELECT count(*) FROM `+table).Scan(&n); err != nil {
		t.Fatal(err)
	}
	return n
}

func equalStrings(a, b []string) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

func repoMigrationsDir(t *testing.T) string {
	t.Helper()
	_, file, _, _ := runtime.Caller(0)
	// api/internal/platform -> repo root
	dir := filepath.Join(filepath.Dir(file), "..", "..", "..", "db", "migrations")
	if _, err := os.Stat(dir); err != nil {
		t.Skipf("db/migrations not found: %v", err)
	}
	return dir
}

func TestMigrateAppliesInOrderOnceAndRecords(t *testing.T) {
	pool := newTestPool(t)
	ctx := context.Background()
	root := t.TempDir()
	migs := filepath.Join(root, "migrations")
	seeds := filepath.Join(root, "seeds")

	// 0002 depends on 0001 and 0010 on 0002, so wrong order fails. Lexical order
	// puts 0010 after 0002. Non-.sql files and directories are ignored.
	writeFiles(t, migs, map[string]string{
		"0001_a.sql":  "CREATE TABLE a (id int PRIMARY KEY);\nCREATE TABLE a_log (n int);",
		"0002_b.sql":  "CREATE TABLE b (a_id int REFERENCES a(id));",
		"0010_c.sql":  "ALTER TABLE b ADD COLUMN note text;\nCREATE FUNCTION f() RETURNS int LANGUAGE plpgsql AS $$\nBEGIN\n  RETURN 1;\nEND;\n$$;",
		"README.md":   "not a migration",
		"0003_x.sql~": "garbage",
	})
	if err := os.Mkdir(filepath.Join(migs, "0004_dir.sql"), 0o755); err != nil {
		t.Fatal(err)
	}
	writeFiles(t, seeds, map[string]string{
		"0001_rows.sql": "INSERT INTO a (id) VALUES (1), (2);",
	})

	if err := Migrate(ctx, pool, migs, seeds, nil); err != nil {
		t.Fatalf("first Migrate: %v", err)
	}
	want := []string{"0001_a", "0002_b", "0010_c", "seed:0001_rows"}
	if got := recorded(t, pool); !equalStrings(got, want) {
		t.Fatalf("recorded = %v, want %v", got, want)
	}
	if n := countRows(t, pool, "a"); n != 2 {
		t.Fatalf("seed rows = %d", n)
	}

	// Second run is a no-op: CREATE TABLE without IF NOT EXISTS and the seed
	// insert would both fail or duplicate if re-run.
	if err := Migrate(ctx, pool, migs, seeds, nil); err != nil {
		t.Fatalf("second Migrate: %v", err)
	}
	if n := countRows(t, pool, "a"); n != 2 {
		t.Fatalf("seed ran twice: rows = %d", n)
	}
	if n := countRows(t, pool, "schema_migrations"); n != 4 {
		t.Fatalf("schema_migrations rows = %d", n)
	}

	// A later migration and a later seed are picked up; earlier ones are not re-run.
	writeFiles(t, migs, map[string]string{"0011_d.sql": "CREATE TABLE d (x int);"})
	writeFiles(t, seeds, map[string]string{"0002_more.sql": "INSERT INTO a (id) VALUES (3);"})
	if err := Migrate(ctx, pool, migs, seeds, nil); err != nil {
		t.Fatalf("third Migrate: %v", err)
	}
	if !tableExists(t, pool, "d") {
		t.Error("table d missing")
	}
	if n := countRows(t, pool, "a"); n != 3 {
		t.Errorf("rows = %d, want 3", n)
	}
	// So is one whose number is below the newest applied: two branches may land out of order.
	writeFiles(t, migs, map[string]string{"0009_late.sql": "CREATE TABLE late (x int);"})
	if err := Migrate(ctx, pool, migs, seeds, nil); err != nil {
		t.Fatalf("fourth Migrate: %v", err)
	}
	if !tableExists(t, pool, "late") {
		t.Error("migration 0009 was passed over because 0010 and 0011 are applied")
	}
	var seedRows int
	if err := pool.QueryRow(ctx, `SELECT count(*) FROM schema_migrations WHERE name LIKE 'seed:%'`).Scan(&seedRows); err != nil {
		t.Fatal(err)
	}
	if seedRows != 2 {
		t.Errorf("seed records = %d", seedRows)
	}

	// A number left free earlier and used after a higher one was applied still runs.
	writeFiles(t, migs, map[string]string{"0009_late.sql": "CREATE TABLE late (x int);"})
	if err := Migrate(ctx, pool, migs, seeds, nil); err != nil {
		t.Fatalf("fourth Migrate: %v", err)
	}
	if !tableExists(t, pool, "late") {
		t.Error("table late missing")
	}
}

func TestMigrateMissingSeedsDirIsFine(t *testing.T) {
	pool := newTestPool(t)
	migs := filepath.Join(t.TempDir(), "m")
	writeFiles(t, migs, map[string]string{"0001_a.sql": "CREATE TABLE a (id int);"})
	if err := Migrate(context.Background(), pool, migs, filepath.Join(t.TempDir(), "absent"), nil); err != nil {
		t.Fatalf("Migrate: %v", err)
	}
	if got := recorded(t, pool); !equalStrings(got, []string{"0001_a"}) {
		t.Errorf("recorded = %v", got)
	}
}

func TestMigrateMissingMigrationsDirFails(t *testing.T) {
	pool := newTestPool(t)
	err := Migrate(context.Background(), pool, filepath.Join(t.TempDir(), "absent"), "", nil)
	if err == nil {
		t.Fatal("expected an error for a missing migrations directory")
	}
}

func TestMigrateFailureRollsBackThatFileOnly(t *testing.T) {
	pool := newTestPool(t)
	ctx := context.Background()
	migs := filepath.Join(t.TempDir(), "m")
	writeFiles(t, migs, map[string]string{
		"0001_ok.sql":    "CREATE TABLE ok (id int);",
		"0002_bad.sql":   "CREATE TABLE half (id int);\nTHIS IS NOT SQL;",
		"0003_after.sql": "CREATE TABLE after_bad (id int);",
	})
	err := Migrate(ctx, pool, migs, "", nil)
	if err == nil || !strings.Contains(err.Error(), "0002_bad") {
		t.Fatalf("err = %v, want failure naming 0002_bad", err)
	}
	if got := recorded(t, pool); !equalStrings(got, []string{"0001_ok"}) {
		t.Errorf("recorded = %v", got)
	}
	if !tableExists(t, pool, "ok") {
		t.Error("0001 should have committed")
	}
	if tableExists(t, pool, "half") {
		t.Error("0002 should have rolled back entirely")
	}
	if tableExists(t, pool, "after_bad") {
		t.Error("0003 must not run after a failure")
	}

	// Fixing the file lets the next run continue from where it stopped.
	writeFiles(t, migs, map[string]string{"0002_bad.sql": "CREATE TABLE half (id int);"})
	if err := Migrate(ctx, pool, migs, "", nil); err != nil {
		t.Fatalf("Migrate after fix: %v", err)
	}
	if got := recorded(t, pool); !equalStrings(got, []string{"0001_ok", "0002_bad", "0003_after"}) {
		t.Errorf("recorded = %v", got)
	}

	// The advisory lock was released: another session can take it at once.
	var got bool
	if err := pool.QueryRow(ctx, `SELECT pg_try_advisory_lock(hashtext('schema_migrations'))`).Scan(&got); err != nil {
		t.Fatal(err)
	}
	if !got {
		t.Error("advisory lock still held after Migrate returned")
	}
}

func TestMigrateConcurrentRunnersApplyOnce(t *testing.T) {
	pool := newTestPool(t)
	migs := filepath.Join(t.TempDir(), "m")
	writeFiles(t, migs, map[string]string{
		"0001_a.sql": "CREATE TABLE a (id int); SELECT pg_sleep(0.2);",
		"0002_b.sql": "CREATE TABLE b (id int);",
	})
	// Each runner gets its own pool so they hold separate sessions.
	pools := []*pgxpool.Pool{pool}
	for range 3 {
		p, err := OpenPool(context.Background(), dbURL(t, currentDatabase(t, pool)))
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(p.Close)
		pools = append(pools, p)
	}
	var wg sync.WaitGroup
	errs := make([]error, len(pools))
	for i, p := range pools {
		wg.Go(func() { errs[i] = Migrate(context.Background(), p, migs, "", nil) })
	}
	wg.Wait()
	for i, err := range errs {
		if err != nil {
			t.Errorf("runner %d: %v", i, err)
		}
	}
	if got := recorded(t, pool); !equalStrings(got, []string{"0001_a", "0002_b"}) {
		t.Errorf("recorded = %v", got)
	}
}

// TestMigrateRepoSeedsReachAnAlreadySeededDatabase uses the real db/seeds: a
// database seeded before D85 (every file but 0101 and 0102) gets the nine D85
// and two D86 spend categories on the next start, because they are in new files
// and 0100 is not re-applied.
func TestMigrateRepoSeedsReachAnAlreadySeededDatabase(t *testing.T) {
	migs := repoMigrationsDir(t)
	seeds := filepath.Join(filepath.Dir(migs), "seeds")
	added := map[string]bool{"0101_catalog_spend_categories_d85.sql": true, "0102_catalog_spend_categories_d86.sql": true}
	entries, err := os.ReadDir(seeds)
	if err != nil {
		t.Skipf("db/seeds not found: %v", err)
	}
	before := filepath.Join(t.TempDir(), "seeds")
	files := map[string]string{}
	for _, e := range entries {
		if e.IsDir() || filepath.Ext(e.Name()) != ".sql" || added[e.Name()] {
			continue
		}
		b, err := os.ReadFile(filepath.Join(seeds, e.Name()))
		if err != nil {
			t.Fatal(err)
		}
		files[e.Name()] = string(b)
	}
	writeFiles(t, before, files)

	pool := newTestPool(t)
	ctx := context.Background()
	if err := Migrate(ctx, pool, migs, before, nil); err != nil {
		t.Fatalf("Migrate before D85: %v", err)
	}
	if n := countRows(t, pool, "spend_categories"); n != 14 {
		t.Fatalf("spend_categories before D85 = %d, want 14", n)
	}
	if err := Migrate(ctx, pool, migs, seeds, nil); err != nil {
		t.Fatalf("Migrate with D85: %v", err)
	}
	var n int
	if err := pool.QueryRow(ctx, `SELECT count(*) FROM spend_categories WHERE id = ANY($1)`,
		[]string{"telecom", "healthcare", "transport", "apparel", "electronics", "gift_cards", "gaming", "donations", "investments",
			"tax", "tolls"}).Scan(&n); err != nil {
		t.Fatal(err)
	}
	if n != 11 {
		t.Errorf("D85 and D86 categories present = %d, want 11", n)
	}
	if total := countRows(t, pool, "spend_categories"); total != 25 {
		t.Errorf("spend_categories = %d, want 25", total)
	}
	got := recorded(t, pool)
	if len(got) < 2 || !equalStrings(got[len(got)-2:], []string{"seed:0101_catalog_spend_categories_d85", "seed:0102_catalog_spend_categories_d86"}) {
		t.Errorf("last records = %v, want the D85 and D86 seeds", got)
	}
}

// TestMigrateRepoSchema applies the real db/migrations against Postgres twice.
func TestMigrateRepoSchema(t *testing.T) {
	dir := repoMigrationsDir(t)
	pool := newTestPool(t)
	ctx := context.Background()
	if err := Migrate(ctx, pool, dir, filepath.Join(t.TempDir(), "no-seeds"), nil); err != nil {
		t.Fatalf("Migrate repo schema: %v", err)
	}
	got := recorded(t, pool)
	if len(got) == 0 || got[0] != "0001_init" {
		t.Fatalf("recorded = %v, want 0001_init first", got)
	}
	for _, table := range []string{"sms_templates", "catalog_snapshots", "template_generation_requests", "senders"} {
		if !tableExists(t, pool, table) {
			t.Errorf("table %s missing after 0001_init", table)
		}
	}
	if err := Migrate(ctx, pool, dir, "", nil); err != nil {
		t.Fatalf("second Migrate: %v", err)
	}
	if n := len(recorded(t, pool)); n != len(got) {
		t.Errorf("records changed on re-run: %d -> %d", len(got), n)
	}
}

func TestHealthHandlerWithDatabase(t *testing.T) {
	pool := newTestPool(t)
	h := HealthHandler(pool)

	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/healthz", nil))
	var body Health
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
		t.Fatal(err)
	}
	if rec.Code != http.StatusOK || body != (Health{Status: "ok", Database: "ok"}) {
		t.Fatalf("got %d %+v", rec.Code, body)
	}

	pool.Close()
	rec = httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/healthz", nil))
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
		t.Fatal(err)
	}
	if rec.Code != http.StatusServiceUnavailable || body != (Health{Status: "degraded", Database: "unreachable"}) {
		t.Fatalf("closed pool: got %d %+v", rec.Code, body)
	}
}
