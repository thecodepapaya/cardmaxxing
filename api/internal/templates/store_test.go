package templates

import (
	"context"
	"errors"
	"fmt"
	"testing"

	"github.com/jackc/pgx/v5/pgxpool"
)

func newStore(t *testing.T) (*Store, *pgxpool.Pool) {
	t.Helper()
	pool := newTestPool(t)
	ctx := context.Background()
	if _, err := pool.Exec(ctx, `INSERT INTO issuers (id, name, short_name) VALUES ('unit-bank', 'Unit Bank', 'Unit')`); err != nil {
		t.Fatal(err)
	}
	for _, s := range []string{"UNITBK", "OTHERBK"} {
		if _, err := pool.Exec(ctx, `INSERT INTO senders (id, issuer_id, display_name) VALUES ($1, 'unit-bank', $1)`, s); err != nil {
			t.Fatal(err)
		}
	}
	return NewStore(pool), pool
}

// tpl builds a distinct valid template; n varies id and pattern.
func tpl(n int) Template {
	t := spend()
	t.ID = fmt.Sprintf("unit-spend-%03d", n)
	t.Pattern = fmt.Sprintf(`^Variant%d Rs\.(?<amt>[0-9,]+) on card XX(?<card>[0-9]{4})`, n)
	return t
}

func TestInsertCandidateAssignsVersion(t *testing.T) {
	s, _ := newStore(t)
	ctx := context.Background()
	in := tpl(1)
	in.Version, in.Status = 999, "active" // both must be ignored
	in.Description = "unit test template"
	got, existed, err := s.InsertCandidate(ctx, in)
	if err != nil || existed {
		t.Fatalf("insert: %v existed=%v", err, existed)
	}
	if got.Status != "candidate" || got.Version < 1 || got.Version == 999 {
		t.Errorf("status %s version %d", got.Status, got.Version)
	}
	if got.Description != "unit test template" || got.Rail == nil || *got.Rail != "card" || got.FormatVersion != 1 {
		t.Errorf("round trip lost data: %+v", got)
	}
	if err := Validate(got); err != nil {
		t.Errorf("stored template should validate: %v", err)
	}
}

func TestInsertCandidateDeduplicatesByEventTypeAndPattern(t *testing.T) {
	s, _ := newStore(t)
	ctx := context.Background()
	first, _, err := s.InsertCandidate(ctx, tpl(1))
	if err != nil {
		t.Fatal(err)
	}
	dup := tpl(1)
	dup.ID = "unit-different-id"
	again, existed, err := s.InsertCandidate(ctx, dup)
	if err != nil || !existed || again.ID != first.ID || again.Version != first.Version {
		t.Fatalf("dedupe: %+v existed=%v err=%v", again, existed, err)
	}
	// A second sender for an existing pattern widens the row and bumps its version.
	other := tpl(1)
	other.Senders = []string{"OTHERBK"}
	widened, existed, err := s.InsertCandidate(ctx, other)
	if err != nil || !existed || len(widened.Senders) != 2 || widened.Senders[1] != "OTHERBK" || widened.Version <= first.Version {
		t.Fatalf("widen: %+v existed=%v err=%v", widened, existed, err)
	}
	same, _, err := s.InsertCandidate(ctx, other)
	if err != nil || same.Version != widened.Version || len(same.Senders) != 2 {
		t.Errorf("repeat must not change anything: %+v %v", same, err)
	}
	// Same id, different pattern: a real conflict, reported as an error.
	clash := tpl(2)
	clash.ID = first.ID
	if _, _, err := s.InsertCandidate(ctx, clash); err == nil {
		t.Error("id clash with a different pattern must fail")
	}
}

func TestInsertCandidateRejectsUnknownSender(t *testing.T) {
	s, _ := newStore(t)
	bad := tpl(1)
	bad.Senders = []string{"NOSUCH"}
	if _, _, err := s.InsertCandidate(context.Background(), bad); err == nil {
		t.Error("sender outside the registry must be rejected by the database")
	}
}

func TestGetAndListByStatus(t *testing.T) {
	s, _ := newStore(t)
	ctx := context.Background()
	for i := 1; i <= 3; i++ {
		if _, _, err := s.InsertCandidate(ctx, tpl(i)); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := s.Get(ctx, "unit-spend-404"); !errors.Is(err, ErrNotFound) {
		t.Errorf("Get missing: %v", err)
	}
	list, err := s.ListByStatus(ctx, "candidate", 2)
	if err != nil || len(list) != 2 || list[0].ID != "unit-spend-001" {
		t.Fatalf("list: %+v %v", list, err)
	}
	if _, err := s.SetStatus(ctx, "unit-spend-001", "active", "looks right"); err != nil {
		t.Fatal(err)
	}
	cands, _ := s.ListByStatus(ctx, "candidate", 10)
	act, _ := s.ListByStatus(ctx, "active", 10)
	if len(cands) != 2 || len(act) != 1 || act[0].ID != "unit-spend-001" {
		t.Errorf("candidates %d active %+v", len(cands), act)
	}
}

func TestSetStatusBumpsVersionAndValidatesInput(t *testing.T) {
	s, _ := newStore(t)
	ctx := context.Background()
	c, _, _ := s.InsertCandidate(ctx, tpl(1))
	a, err := s.SetStatus(ctx, c.ID, "active", "")
	if err != nil || a.Status != "active" || a.Version <= c.Version {
		t.Fatalf("activate: %+v %v", a, err)
	}
	w, err := s.SetStatus(ctx, c.ID, "withdrawn", "bank stopped sending it")
	if err != nil || w.Status != "withdrawn" || w.Version <= a.Version {
		t.Fatalf("withdraw: %+v %v", w, err)
	}
	same, err := s.SetStatus(ctx, c.ID, "withdrawn", "again")
	if err != nil || same.Version != w.Version {
		t.Errorf("a no-op update must not bump the version: %d vs %d (%v)", same.Version, w.Version, err)
	}
	if _, err := s.SetStatus(ctx, c.ID, "candidate", ""); err == nil {
		t.Error("candidate is not a valid target status")
	}
	if _, err := s.SetStatus(ctx, "unit-nope", "active", ""); !errors.Is(err, ErrNotFound) {
		t.Errorf("missing id: %v", err)
	}
}

// TestUnverifiedSenderNeverWidensADecidedTemplate: adding a sender gives the
// row a new version, which every phone gets, so for a sender nobody has
// verified it waits for the owner.
func TestUnverifiedSenderNeverWidensADecidedTemplate(t *testing.T) {
	s, pool := newStore(t)
	ctx := context.Background()
	if _, err := pool.Exec(ctx, `INSERT INTO senders (id, display_name, status) VALUES ('NEWBK', 'NEWBK', 'unverified'), ('NEWBK2', 'NEWBK2', 'unverified')`); err != nil {
		t.Fatal(err)
	}
	from := func(sender string) Template {
		c := tpl(1)
		c.Senders = []string{sender}
		got, existed, err := s.InsertCandidate(ctx, c)
		if err != nil || !existed {
			t.Fatalf("%s: existed=%v err=%v", sender, existed, err)
		}
		return got
	}
	if _, _, err := s.InsertCandidate(ctx, tpl(1)); err != nil {
		t.Fatal(err)
	}
	// A candidate waits for the owner anyway, who sees the senders on it.
	if got := from("NEWBK"); len(got.Senders) != 2 || got.Status != "candidate" {
		t.Fatalf("candidate: %+v", got)
	}
	active, err := s.SetStatus(ctx, tpl(1).ID, "active", "")
	if err != nil {
		t.Fatal(err)
	}
	if got := from("NEWBK2"); got.Version != active.Version || len(got.Senders) != 2 {
		t.Fatalf("an unverified sender widened an active template: %+v", got)
	}
	// A verified one does, as before.
	if got := from("OTHERBK"); got.Version <= active.Version || len(got.Senders) != 3 {
		t.Fatalf("active sender: %+v", got)
	}
	// And so does the same one, once the owner has assigned it.
	if _, err := pool.Exec(ctx, `UPDATE senders SET status = 'active', issuer_id = 'unit-bank' WHERE id = 'NEWBK2'`); err != nil {
		t.Fatal(err)
	}
	if got := from("NEWBK2"); len(got.Senders) != 4 {
		t.Fatalf("after assignment: %+v", got)
	}
}

func TestInsertCandidateAtSenderLimitReturnsRowUnchanged(t *testing.T) {
	s, pool := newStore(t)
	ctx := context.Background()
	base := tpl(1)
	base.Senders = nil
	for i := 0; i < 51; i++ {
		id := fmt.Sprintf("BK%02d", i)
		if _, err := pool.Exec(ctx, `INSERT INTO senders (id, issuer_id, display_name) VALUES ($1, 'unit-bank', $1)`, id); err != nil {
			t.Fatal(err)
		}
		if i < 50 {
			base.Senders = append(base.Senders, id)
		}
	}
	first, _, err := s.InsertCandidate(ctx, base)
	if err != nil {
		t.Fatal(err)
	}
	extra := tpl(1)
	extra.Senders = []string{"BK50"}
	got, existed, err := s.InsertCandidate(ctx, extra)
	if err != nil || !existed || len(got.Senders) != 50 || got.Version != first.Version {
		t.Fatalf("full sender list: %+v existed=%v err=%v", got, existed, err)
	}
}
