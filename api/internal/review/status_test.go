package review

import (
	"encoding/json"
	"net/http/httptest"
	"testing"
	"time"
)

func TestComputeStatus(t *testing.T) {
	now := fixedNow
	at := func(d time.Duration) *time.Time { x := now.Add(-d); return &x }
	run := func(status string, finishedAgo *time.Duration) *statusRunRow {
		r := &statusRunRow{runDate: time.Date(2027, 1, 10, 0, 0, 0, 0, time.UTC), status: status, startedAt: now.Add(-2 * time.Hour)}
		if finishedAgo != nil {
			r.finishedAt = at(*finishedAgo)
		}
		return r
	}
	hour := time.Hour
	maxAge := 36 * time.Hour
	cases := []struct {
		name      string
		in        statusInput
		want      string
		wantFresh time.Duration // expected fresh age; -1 = null
	}{
		{"no snapshot, no run", statusInput{}, "empty", -1},
		{"no snapshot, failed run", statusInput{lastRun: run("failed", &hour), lastFinished: "failed"}, "empty", -1},
		{"fresh snapshot", statusInput{snapVersion: 3, snapCreated: at(2 * time.Hour)}, "ok", 2 * time.Hour},
		{"old snapshot, recent succeeded run", statusInput{snapVersion: 3, snapCreated: at(100 * time.Hour),
			lastRun: run("succeeded", &hour), lastFinished: "succeeded", lastSucceeded: at(time.Hour)}, "ok", time.Hour},
		{"old snapshot, old run", statusInput{snapVersion: 3, snapCreated: at(100 * time.Hour),
			lastFinished: "succeeded", lastSucceeded: at(37 * time.Hour)}, "stale", 37 * time.Hour},
		{"exactly maxAge age is ok", statusInput{snapVersion: 3, snapCreated: at(maxAge)}, "ok", maxAge},
		{"last finished run failed", statusInput{snapVersion: 3, snapCreated: at(time.Hour),
			lastRun: run("failed", &hour), lastFinished: "failed", lastSucceeded: at(25 * time.Hour)}, "failed", time.Hour},
		{"running after a failure", statusInput{snapVersion: 3, snapCreated: at(time.Hour),
			lastRun: run("running", nil), lastFinished: "failed"}, "failed", time.Hour},
		{"running after a success", statusInput{snapVersion: 3, snapCreated: at(30 * time.Hour),
			lastRun: run("running", nil), lastFinished: "succeeded", lastSucceeded: at(26 * time.Hour)}, "ok", 26 * time.Hour},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			st := computeStatus(now, c.in, maxAge)
			if st.Status != c.want {
				t.Errorf("status %q, want %q", st.Status, c.want)
			}
			if st.MaxSnapshotAgeSeconds != int64(maxAge/time.Second) || st.Now != "2027-01-10T09:30:00Z" {
				t.Errorf("maxAge %d now %s", st.MaxSnapshotAgeSeconds, st.Now)
			}
			if c.wantFresh < 0 {
				if st.FreshAgeSeconds != nil || st.Snapshot != nil {
					t.Errorf("fresh/snapshot should be null: %+v", st)
				}
			} else if st.FreshAgeSeconds == nil || *st.FreshAgeSeconds != int64(c.wantFresh/time.Second) {
				t.Errorf("fresh age %v, want %v", st.FreshAgeSeconds, c.wantFresh)
			}
			if (st.LastRun != nil) != (c.in.lastRun != nil) {
				t.Errorf("last_run %+v", st.LastRun)
			}
		})
	}
}

func TestStatusRoute(t *testing.T) {
	e := newEnv(t)
	get := func() (int, map[string]any, string) {
		req := httptest.NewRequest("GET", "/status", nil)
		req.Host = "127.0.0.1:8081"
		rec := httptest.NewRecorder()
		e.mux.m.Internal.ServeHTTP(rec, req)
		var m map[string]any
		if err := json.Unmarshal(rec.Body.Bytes(), &m); err != nil {
			t.Fatalf("not JSON: %s", rec.Body.String())
		}
		return rec.Code, m, rec.Header().Get("Cache-Control")
	}
	code, m, cc := get()
	if code != 200 || m["status"] != "empty" || m["snapshot"] != nil || m["pack"] != nil || m["last_run"] != nil || cc != "no-store" {
		t.Fatalf("empty db: %d %v %q", code, m, cc)
	}
	if m["max_snapshot_age_seconds"] != float64(36*3600) {
		t.Errorf("maxAge age %v", m["max_snapshot_age_seconds"])
	}

	e.exec(`INSERT INTO packs (version, signed, key_id, created_at)
	        VALUES (7, 'x', 'test', '2027-01-08T20:31:00Z'), (6, 'x', 'test', '2027-01-07T20:31:00Z')`)
	e.exec(`INSERT INTO pipeline_runs (run_date, status, started_at, finished_at)
	        VALUES ('2027-01-08', 'succeeded', '2027-01-08T20:00:00Z', '2027-01-08T20:30:00Z'),
	               ('2027-01-09', 'failed',    '2027-01-09T20:00:00Z', '2027-01-09T20:10:00Z')`)
	e.exec(`INSERT INTO catalog_snapshots (version, schema_version, content, size_bytes, sha256, created_at, changelog)
	        SELECT 1, 1, '{}'::bytea, 2, encode(sha256('{}'::bytea), 'hex'), '2027-01-08T20:30:00Z', '[]'`)
	code, m, _ = get()
	if code != 200 || m["status"] != "failed" {
		t.Fatalf("after failed run: %d %v", code, m)
	}
	snap, _ := m["snapshot"].(map[string]any)
	if snap["version"] != float64(1) || snap["created_at"] != "2027-01-08T20:30:00Z" || snap["age_seconds"] != float64(37*3600) {
		t.Errorf("snapshot %v", snap)
	}
	if p, _ := m["pack"].(map[string]any); len(p) != 2 || p["version"] != float64(7) || p["created_at"] != "2027-01-08T20:31:00Z" {
		t.Errorf("pack %v", m["pack"])
	}
	lr, _ := m["last_run"].(map[string]any)
	if lr["run_date"] != "2027-01-09" || lr["status"] != "failed" || lr["finished_at"] != "2027-01-09T20:10:00Z" {
		t.Errorf("last_run %v", lr)
	}

	// The next night succeeds without a catalog change: no new snapshot, still ok.
	e.exec(`INSERT INTO pipeline_runs (run_date, status, started_at, finished_at)
	        VALUES ('2027-01-10', 'succeeded', '2027-01-10T08:00:00Z', '2027-01-10T08:30:00Z')`)
	code, m, _ = get()
	if code != 200 || m["status"] != "ok" || m["fresh_as_of"] != "2027-01-10T08:30:00Z" || m["fresh_age_seconds"] != float64(3600) {
		t.Fatalf("after succeeded run: %d %v", code, m)
	}

	// A foreign Host is refused.
	req := httptest.NewRequest("GET", "/status", nil)
	req.Host = "attacker.example"
	rec := httptest.NewRecorder()
	e.mux.m.Internal.ServeHTTP(rec, req)
	if rec.Code != 403 {
		t.Errorf("foreign host: %d", rec.Code)
	}
}
