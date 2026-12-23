package templating

import (
	"context"
	"errors"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

// PGRepo is the Postgres implementation of Repo.
type PGRepo struct{ db *pgxpool.Pool }

// NewPGRepo returns a Repo backed by db.
func NewPGRepo(db *pgxpool.Pool) *PGRepo { return &PGRepo{db: db} }

var _ Repo = (*PGRepo)(nil)

// SenderActive reports whether senderID is an active row of senders.
func (r *PGRepo) SenderActive(ctx context.Context, senderID string) (bool, error) {
	var ok bool
	err := r.db.QueryRow(ctx,
		`SELECT EXISTS (SELECT 1 FROM senders WHERE id = $1 AND status = 'active')`, senderID).Scan(&ok)
	return ok, err
}

// CachedTemplateID implements Repo.
func (r *PGRepo) CachedTemplateID(ctx context.Context, senderID, sha string) (string, bool, error) {
	var id string
	err := r.db.QueryRow(ctx,
		`SELECT r.template_id
		   FROM template_generation_requests r
		   JOIN sms_templates t ON t.id = r.template_id
		  WHERE r.sender_id = $1 AND r.scrubbed_sha256 = $2
		    AND r.status = 'succeeded' AND t.status <> 'withdrawn'
		  ORDER BY r.created_at DESC, r.id DESC
		  LIMIT 1`, senderID, sha).Scan(&id)
	if errors.Is(err, pgx.ErrNoRows) {
		return "", false, nil
	}
	if err != nil {
		return "", false, err
	}
	return id, true, nil
}

// CountModelRequestsSince implements Repo.
func (r *PGRepo) CountModelRequestsSince(ctx context.Context, since time.Time) (int, error) {
	var n int
	err := r.db.QueryRow(ctx,
		`SELECT count(*) FROM template_generation_requests
		  WHERE served_from_cache = false AND created_at >= $1`, since).Scan(&n)
	return n, err
}

// InsertCacheHit implements Repo.
func (r *PGRepo) InsertCacheHit(ctx context.Context, rec RequestRecord, templateID string) error {
	_, err := r.db.Exec(ctx,
		`INSERT INTO template_generation_requests
		   (sender_id, scrubbed_text, scrubbed_sha256, event_type_hint, status, template_id,
		    served_from_cache, created_at, completed_at)
		 VALUES ($1, $2, $3, $4, 'succeeded', $5, true, $6, $6)`,
		rec.SenderID, rec.ScrubbedText, rec.SHA256, rec.EventTypeHint, templateID, rec.CreatedAt)
	return err
}

// dailyCapLockKey names the advisory lock that serialises the daily cap
// check with the insert of a pending row.
const dailyCapLockKey = "template_daily_cap"

// InsertPending implements Repo. The count and the insert run in one
// transaction under a transaction-scoped advisory lock, so concurrent
// requests cannot together pass the cap.
func (r *PGRepo) InsertPending(ctx context.Context, rec RequestRecord, since time.Time, limit int) (id int64, ok bool, err error) {
	tx, err := r.db.Begin(ctx)
	if err != nil {
		return 0, false, err
	}
	defer tx.Rollback(ctx) //nolint:errcheck // no-op after Commit
	if _, err := tx.Exec(ctx, `SELECT pg_advisory_xact_lock(hashtext($1))`, dailyCapLockKey); err != nil {
		return 0, false, err
	}
	var n int
	if err := tx.QueryRow(ctx,
		`SELECT count(*) FROM template_generation_requests
		  WHERE served_from_cache = false AND created_at >= $1`, since).Scan(&n); err != nil {
		return 0, false, err
	}
	if n >= limit {
		return 0, false, nil
	}
	if err := tx.QueryRow(ctx,
		`INSERT INTO template_generation_requests
		   (sender_id, scrubbed_text, scrubbed_sha256, event_type_hint, status, served_from_cache, created_at)
		 VALUES ($1, $2, $3, $4, 'pending', false, $5)
		 RETURNING id`,
		rec.SenderID, rec.ScrubbedText, rec.SHA256, rec.EventTypeHint, rec.CreatedAt).Scan(&id); err != nil {
		return 0, false, err
	}
	if err := tx.Commit(ctx); err != nil {
		return 0, false, err
	}
	return id, true, nil
}

// Complete implements Repo.
func (r *PGRepo) Complete(ctx context.Context, id int64, c Completion) error {
	status := "failed"
	var templateID, model, errText *string
	if c.Succeeded {
		status = "succeeded"
		templateID = &c.TemplateID
	}
	if c.Model != "" {
		model = &c.Model
	}
	if c.Error != "" {
		errText = &c.Error
	}
	var prompt, completion *int
	if c.PromptTokens > 0 || c.CompletionTokens > 0 {
		prompt, completion = &c.PromptTokens, &c.CompletionTokens
	}
	tag, err := r.db.Exec(ctx,
		`UPDATE template_generation_requests
		    SET status = $2, template_id = $3, model = $4, error = $5,
		        prompt_tokens = $6, completion_tokens = $7, latency_ms = $8,
		        completed_at = greatest(now(), created_at)
		  WHERE id = $1 AND status = 'pending'`,
		id, status, templateID, model, errText, prompt, completion, max(c.LatencyMS, 0))
	if err != nil {
		return err
	}
	if tag.RowsAffected() != 1 {
		return errors.New("templating: request row not pending")
	}
	return nil
}
