package templates

import (
	"context"
	"fmt"
	"sync"
	"testing"
)

// TestInsertCandidateConcurrentSamePattern: many concurrent inserts of one
// pattern from two senders leave exactly one row holding both senders.
func TestInsertCandidateConcurrentSamePattern(t *testing.T) {
	s, pool := newStore(t)
	ctx := context.Background()
	const n = 16
	var wg sync.WaitGroup
	errs := make(chan error, n)
	ids := make(chan string, n)
	for i := 0; i < n; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			c := tpl(1)
			c.ID = fmt.Sprintf("gen-race-%02d", i) // generated ids may differ; the pattern is the key
			c.Senders = []string{[]string{"UNITBK", "OTHERBK"}[i%2]}
			got, _, err := s.InsertCandidate(ctx, c)
			if err != nil {
				errs <- err
				return
			}
			ids <- got.ID
		}(i)
	}
	wg.Wait()
	close(errs)
	close(ids)
	for err := range errs {
		t.Fatal(err)
	}
	first := ""
	for id := range ids {
		if first == "" {
			first = id
		}
		if id != first {
			t.Fatalf("callers got different rows: %s and %s", first, id)
		}
	}
	var rows int
	if err := pool.QueryRow(ctx, `SELECT count(*) FROM sms_templates`).Scan(&rows); err != nil || rows != 1 {
		t.Fatalf("rows = %d, %v", rows, err)
	}
	got, err := s.Get(ctx, first)
	if err != nil {
		t.Fatal(err)
	}
	if len(got.Senders) != 2 || !contains(got.Senders, "UNITBK") || !contains(got.Senders, "OTHERBK") {
		t.Fatalf("senders = %v", got.Senders)
	}
	// Re-inserting is idempotent: same row, same version.
	again, existed, err := s.InsertCandidate(ctx, tpl(1))
	if err != nil || !existed || again.ID != got.ID || again.Version != got.Version {
		t.Fatalf("re-insert: %+v existed=%v err=%v", again, existed, err)
	}
}
