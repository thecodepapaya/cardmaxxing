// Package templates holds the shared SMS template records: the Store used by
// the generation and review packages, the delta-sync endpoint, the validator
// (rules T01 to T11 of docs/specs/template-format.md) and a reference matcher.
package templates

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

// Template is the template object of template-format.md section 2.
type Template struct {
	FormatVersion  int             `json:"format_version"`
	ID             string          `json:"id"`
	Version        int64           `json:"version"`
	Senders        []string        `json:"senders"`
	EventType      string          `json:"event_type"`
	Rail           *string         `json:"rail"`
	FundingSource  string          `json:"funding_source"`
	Pattern        string          `json:"pattern"`
	Fields         json.RawMessage `json:"fields"`
	Priority       int             `json:"priority"`
	Status         string          `json:"status"`
	Origin         string          `json:"origin"`
	Description    string          `json:"description,omitempty"`
	ScrubbedSample string          `json:"scrubbed_sample,omitempty"`
}

// SyncPage is the response of GET /v1/templates.
type SyncPage struct {
	MaxVersion       int64      `json:"max_version"`
	NextSinceVersion int64      `json:"next_since_version"`
	HasMore          bool       `json:"has_more"`
	Templates        []Template `json:"templates"`
}

// ErrNotFound is returned when no template has the requested id.
var ErrNotFound = errors.New("template not found")

// Store reads and writes sms_templates.
type Store struct{ db *pgxpool.Pool }

// NewStore returns a Store on db.
func NewStore(db *pgxpool.Pool) *Store { return &Store{db: db} }

const columns = `id, version, format_version, senders, event_type, rail, funding_source,
	pattern, fields::text, priority, status, origin, description, scrubbed_sample`

func scan(r pgx.Row) (Template, error) {
	var t Template
	var fields string
	var desc, sample *string
	err := r.Scan(&t.ID, &t.Version, &t.FormatVersion, &t.Senders, &t.EventType, &t.Rail,
		&t.FundingSource, &t.Pattern, &fields, &t.Priority, &t.Status, &t.Origin, &desc, &sample)
	if err != nil {
		return Template{}, err
	}
	t.Fields = json.RawMessage(fields)
	if desc != nil {
		t.Description = *desc
	}
	if sample != nil {
		t.ScrubbedSample = *sample
	}
	return t, nil
}

// Sync returns the active and withdrawn records with version > sinceVersion,
// ascending, at most limit. Both reads share one snapshot so max_version is
// consistent with the page.
func (s *Store) Sync(ctx context.Context, sinceVersion int64, limit int) (SyncPage, error) {
	page := SyncPage{Templates: []Template{}}
	if limit < 1 {
		return page, fmt.Errorf("templates: limit must be positive")
	}
	tx, err := s.db.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.RepeatableRead, AccessMode: pgx.ReadOnly})
	if err != nil {
		return page, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	rows, err := tx.Query(ctx,
		`SELECT `+columns+` FROM sms_templates
		  WHERE status IN ('active','withdrawn') AND version > $1
		  ORDER BY version LIMIT $2`, sinceVersion, limit+1)
	if err != nil {
		return page, err
	}
	for rows.Next() {
		t, err := scan(rows)
		if err != nil {
			rows.Close()
			return page, err
		}
		if len(page.Templates) == limit {
			page.HasMore = true
			break
		}
		page.Templates = append(page.Templates, t)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return page, err
	}
	if err := tx.QueryRow(ctx,
		`SELECT coalesce(max(version), 0) FROM sms_templates WHERE status IN ('active','withdrawn')`,
	).Scan(&page.MaxVersion); err != nil {
		return page, err
	}
	if page.HasMore {
		page.NextSinceVersion = page.Templates[len(page.Templates)-1].Version
	} else {
		page.NextSinceVersion = page.MaxVersion
	}
	return page, nil
}

// InsertCandidate stores t as a candidate (Version and Status are ignored). If
// a row with the same event_type and pattern exists it is returned with
// existed = true.
func (s *Store) InsertCandidate(ctx context.Context, t Template) (Template, bool, error) {
	if existing, err := s.byPattern(ctx, t.EventType, t.Pattern); err == nil {
		got, err := s.addSender(ctx, existing, t)
		return got, true, err
	} else if !errors.Is(err, ErrNotFound) {
		return Template{}, false, err
	}
	fields := t.Fields
	if len(fields) == 0 {
		fields = json.RawMessage(`{}`)
	}
	format := t.FormatVersion
	if format == 0 {
		format = 1
	}
	var desc, sample *string
	if t.Description != "" {
		desc = &t.Description
	}
	if t.ScrubbedSample != "" {
		sample = &t.ScrubbedSample
	}
	tag, err := s.db.Exec(ctx,
		`INSERT INTO sms_templates
		   (id, format_version, senders, event_type, rail, funding_source, pattern, fields,
		    priority, status, origin, description, scrubbed_sample, version)
		 VALUES ($1,$2,$3,$4,$5,$6,$7,$8::jsonb,$9,'candidate',$10,$11,$12,0)
		 ON CONFLICT DO NOTHING`,
		t.ID, format, t.Senders, t.EventType, t.Rail, t.FundingSource, t.Pattern, string(fields),
		t.Priority, t.Origin, desc, sample)
	if err != nil {
		return Template{}, false, err
	}
	if tag.RowsAffected() == 1 {
		got, err := s.Get(ctx, t.ID)
		return got, false, err
	}
	// Lost a race on the pattern index (or the id).
	if existing, err := s.byPattern(ctx, t.EventType, t.Pattern); err == nil {
		got, err := s.addSender(ctx, existing, t)
		return got, true, err
	}
	return Template{}, false, fmt.Errorf("templates: id %q is already used by a different template", t.ID)
}

// addSender appends t.Senders[0] to an existing row that lacks it. The
// trigger gives the row a new version, so phones receive the wider sender list.
func (s *Store) addSender(ctx context.Context, existing, t Template) (Template, error) {
	if len(t.Senders) == 0 || contains(existing.Senders, t.Senders[0]) {
		return existing, nil
	}
	got, err := scan(s.db.QueryRow(ctx,
		`UPDATE sms_templates SET senders = array_append(senders, $2)
		  WHERE id = $1 AND NOT ($2 = ANY(senders)) RETURNING `+columns, existing.ID, t.Senders[0]))
	if errors.Is(err, pgx.ErrNoRows) { // someone else added it first
		return s.Get(ctx, existing.ID)
	}
	return got, err
}

func (s *Store) byPattern(ctx context.Context, eventType, pattern string) (Template, error) {
	t, err := scan(s.db.QueryRow(ctx,
		`SELECT `+columns+` FROM sms_templates WHERE event_type = $1 AND md5(pattern) = md5($2) AND pattern = $2`,
		eventType, pattern))
	if errors.Is(err, pgx.ErrNoRows) {
		return Template{}, ErrNotFound
	}
	return t, err
}

// Get returns one template by id.
func (s *Store) Get(ctx context.Context, id string) (Template, error) {
	t, err := scan(s.db.QueryRow(ctx, `SELECT `+columns+` FROM sms_templates WHERE id = $1`, id))
	if errors.Is(err, pgx.ErrNoRows) {
		return Template{}, ErrNotFound
	}
	return t, err
}

// ListByStatus returns up to limit templates with the status, oldest first.
func (s *Store) ListByStatus(ctx context.Context, status string, limit int) ([]Template, error) {
	rows, err := s.db.Query(ctx,
		`SELECT `+columns+` FROM sms_templates WHERE status = $1 ORDER BY created_at, id LIMIT $2`,
		status, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []Template{}
	for rows.Next() {
		t, err := scan(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, t)
	}
	return out, rows.Err()
}

// SetStatus moves a template to active or withdrawn; the database trigger
// assigns the new version.
func (s *Store) SetStatus(ctx context.Context, id, status, note string) (Template, error) {
	if status != "active" && status != "withdrawn" {
		return Template{}, fmt.Errorf("templates: status must be active or withdrawn, got %q", status)
	}
	var n *string
	if note != "" {
		n = &note
	}
	t, err := scan(s.db.QueryRow(ctx,
		`UPDATE sms_templates SET status = $2, review_note = $3 WHERE id = $1 RETURNING `+columns,
		id, status, n))
	if errors.Is(err, pgx.ErrNoRows) {
		return Template{}, ErrNotFound
	}
	return t, err
}
