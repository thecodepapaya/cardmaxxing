package templates

import (
	"context"
	"fmt"
	"math/rand"
	"reflect"
	"sync"
	"testing"
)

// TestSyncPagingProperty: paging through the feed with random page sizes
// yields exactly the records of one big page, in strictly ascending version
// order, without candidates; re-reading from any cursor is repeatable.
func TestSyncPagingProperty(t *testing.T) {
	s, _ := newStore(t)
	ctx := context.Background()
	rng := rand.New(rand.NewSource(17))
	for i := 1; i <= 25; i++ {
		c, _, err := s.InsertCandidate(ctx, tpl(i))
		if err != nil {
			t.Fatal(err)
		}
		switch rng.Intn(3) {
		case 0: // stays candidate
		case 1:
			if _, err := s.SetStatus(ctx, c.ID, "active", ""); err != nil {
				t.Fatal(err)
			}
		case 2:
			if _, err := s.SetStatus(ctx, c.ID, "active", ""); err != nil {
				t.Fatal(err)
			}
			if _, err := s.SetStatus(ctx, c.ID, "withdrawn", ""); err != nil {
				t.Fatal(err)
			}
		}
	}
	all, err := s.Sync(ctx, 0, 1000)
	if err != nil || all.HasMore {
		t.Fatalf("full page: %v has_more=%v", err, all.HasMore)
	}
	for i, tp := range all.Templates {
		if tp.Status == "candidate" {
			t.Fatalf("candidate %s in the feed", tp.ID)
		}
		if i > 0 && tp.Version <= all.Templates[i-1].Version {
			t.Fatalf("versions not strictly ascending at %d", i)
		}
	}
	if n := len(all.Templates); n == 0 || all.Templates[n-1].Version != all.MaxVersion || all.NextSinceVersion != all.MaxVersion {
		t.Fatalf("max_version %d next %d", all.MaxVersion, all.NextSinceVersion)
	}
	for trial := 0; trial < 20; trial++ {
		var got []string
		since := int64(0)
		for pages := 0; ; pages++ {
			if pages > 100 {
				t.Fatal("paging does not terminate")
			}
			limit := 1 + rng.Intn(6)
			p, err := s.Sync(ctx, since, limit)
			if err != nil {
				t.Fatal(err)
			}
			again, _ := s.Sync(ctx, since, limit)
			if !reflect.DeepEqual(again, p) {
				t.Fatalf("Sync(%d,%d) not repeatable", since, limit)
			}
			if len(p.Templates) > limit {
				t.Fatalf("page of %d over limit %d", len(p.Templates), limit)
			}
			for _, tp := range p.Templates {
				got = append(got, fmt.Sprintf("%s@%d", tp.ID, tp.Version))
			}
			if p.NextSinceVersion < since {
				t.Fatalf("cursor went back from %d to %d", since, p.NextSinceVersion)
			}
			since = p.NextSinceVersion
			if !p.HasMore {
				break
			}
		}
		var want []string
		for _, tp := range all.Templates {
			want = append(want, fmt.Sprintf("%s@%d", tp.ID, tp.Version))
		}
		if fmt.Sprint(got) != fmt.Sprint(want) {
			t.Fatalf("paged feed differs:\n got %v\nwant %v", got, want)
		}
		if since != all.MaxVersion {
			t.Fatalf("final cursor %d, max %d", since, all.MaxVersion)
		}
	}
	// A cursor past the end is a valid, empty page.
	p, err := s.Sync(ctx, all.MaxVersion+1000, 10)
	if err != nil || len(p.Templates) != 0 || p.HasMore || p.MaxVersion != all.MaxVersion {
		t.Fatalf("past the end: %+v %v", p, err)
	}
}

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
