package templating

import (
	"context"
	"testing"
	"time"
)

// TestPGRepoDatabaseRefusesUnscrubbedText: the database repeats the
// four-digit rule and the hash check, so even a handler bug cannot store
// unscrubbed text or a text under the wrong hash.
func TestPGRepoDatabaseRefusesUnscrubbedText(t *testing.T) {
	pool := newTestPool(t)
	ctx := context.Background()
	repo := NewPGRepo(pool)
	day := time.Date(2026, 12, 23, 0, 0, 0, 0, ist)
	rec := func(text, hash string) RequestRecord {
		return RequestRecord{SenderID: "AUBANK", ScrubbedText: text, SHA256: hash, CreatedAt: day.Add(time.Hour)}
	}
	for _, text := range []string{"Card XX4821 used", "Call 9000000001", "1234"} {
		if _, _, err := repo.InsertPending(ctx, rec(text, sha(text)), day, 100); err == nil {
			t.Errorf("InsertPending stored %q", text)
		}
		if err := repo.InsertCacheHit(ctx, rec(text, sha(text)), "x"); err == nil {
			t.Errorf("InsertCacheHit stored %q", text)
		}
	}
	if _, _, err := repo.InsertPending(ctx, rec("Rs.{AMT} ok", sha("something else")), day, 100); err == nil {
		t.Error("stored a text under the wrong hash")
	}
	var n int
	if err := pool.QueryRow(ctx, `SELECT count(*) FROM template_generation_requests`).Scan(&n); err != nil || n != 0 {
		t.Fatalf("rows = %d, %v", n, err)
	}
}

// TestPGRepoCountIndiaDayBoundary: rows a millisecond before 00:00 IST belong
// to the previous day; rows at 00:00 IST (18:30 UTC the day before) to the new one.
func TestPGRepoCountIndiaDayBoundary(t *testing.T) {
	pool := newTestPool(t)
	ctx := context.Background()
	repo := NewPGRepo(pool)
	midnight := time.Date(2026, 12, 24, 0, 0, 0, 0, ist)
	if got := midnight.UTC(); got != time.Date(2026, 12, 23, 18, 30, 0, 0, time.UTC) {
		t.Fatalf("IST midnight in UTC = %s", got)
	}
	at := []time.Time{midnight.Add(-time.Millisecond), midnight, midnight.Add(23*time.Hour + 59*time.Minute)}
	for i, ts := range at {
		text := "boundary " + string(rune('a'+i)) + " {AMT}"
		if _, ok, err := repo.InsertPending(ctx, RequestRecord{SenderID: "AUBANK", ScrubbedText: text, SHA256: sha(text), CreatedAt: ts},
			ts.Add(-48*time.Hour), 100); err != nil || !ok {
			t.Fatalf("insert %d: %v %v", i, ok, err)
		}
	}
	if n, err := repo.CountModelRequestsSince(ctx, midnight); err != nil || n != 2 {
		t.Fatalf("since IST midnight: %d, %v", n, err)
	}
	if n, err := repo.CountModelRequestsSince(ctx, midnight.Add(-24*time.Hour)); err != nil || n != 3 {
		t.Fatalf("since the day before: %d, %v", n, err)
	}
	// A cache hit must reference a stored template.
	if err := repo.InsertCacheHit(ctx, RequestRecord{SenderID: "AUBANK", ScrubbedText: "boundary a {AMT}",
		SHA256: sha("boundary a {AMT}"), CreatedAt: midnight.Add(time.Hour)}, "gen-missing"); err == nil {
		t.Error("cache hit stored for a template that does not exist")
	}
}

// TestPGRepoCompleteOnce: completing a row twice fails the
// second time and leaves the first outcome in place.
func TestPGRepoCompleteOnce(t *testing.T) {
	pool := newTestPool(t)
	ctx := context.Background()
	repo := NewPGRepo(pool)
	text := "once {AMT}"
	id, ok, err := repo.InsertPending(ctx, RequestRecord{SenderID: "AUBANK", ScrubbedText: text, SHA256: sha(text),
		CreatedAt: time.Date(2026, 12, 23, 10, 0, 0, 0, ist)}, time.Date(2026, 12, 23, 0, 0, 0, 0, ist), 10)
	if err != nil || !ok {
		t.Fatal(ok, err)
	}
	if err := repo.Complete(ctx, id, Completion{Error: "T02: bad", LatencyMS: 5}); err != nil {
		t.Fatal(err)
	}
	if err := repo.Complete(ctx, id, Completion{Succeeded: true, TemplateID: "gen-0000000000000000"}); err == nil {
		t.Fatal("second Complete succeeded")
	}
	var status, errText string
	if err := pool.QueryRow(ctx, `SELECT status, error FROM template_generation_requests WHERE id = $1`, id).Scan(&status, &errText); err != nil {
		t.Fatal(err)
	}
	if status != "failed" || errText != "T02: bad" {
		t.Fatalf("row = %s %q", status, errText)
	}
	if err := repo.Complete(ctx, id+1000, Completion{Error: "x"}); err == nil {
		t.Fatal("Complete of a missing row succeeded")
	}
}
