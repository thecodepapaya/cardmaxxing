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

// SenderRefused implements Repo. It reads only id, status and kind, so the
// nullable issuer_id of an unverified row (migration 0007) is never scanned.
func (r *PGRepo) SenderRefused(ctx context.Context, senderID string) (bool, error) {
	var refused bool
	err := r.db.QueryRow(ctx,
		`SELECT EXISTS (SELECT 1 FROM senders
		                 WHERE id = $1 AND (status = 'retired' OR kind = 'promotional'))`, senderID).Scan(&refused)
	return refused, err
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

// InsertPending implements Repo. The count and the inserts run in one
// transaction under a transaction-scoped advisory lock, so concurrent
// requests cannot together pass the cap, and an unverified sender row is
// written only for a request the cap admitted. An existing senders row is
// left untouched, whatever its status.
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
	if err := makeRoomForSender(ctx, tx, rec.SenderID, since); err != nil {
		return 0, false, err
	}
	if _, err := tx.Exec(ctx,
		`INSERT INTO senders (id, issuer_id, display_name, kind, status)
		 VALUES ($1, NULL, $1, 'transactional', 'unverified')
		 ON CONFLICT (id) DO NOTHING`, rec.SenderID); err != nil {
		return 0, false, err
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

// makeRoomForSender keeps the unverified senders at MaxUnverifiedSenders: when
// senderID would be one more, the oldest one that no template came from or
// names, and that nobody asked for since `since`, goes with its failed
// requests. The caller holds the daily cap lock.
func makeRoomForSender(ctx context.Context, tx pgx.Tx, senderID string, since time.Time) error {
	var full bool
	if err := tx.QueryRow(ctx,
		`SELECT NOT EXISTS (SELECT 1 FROM senders WHERE id = $1)
		    AND (SELECT count(*) FROM senders WHERE status = 'unverified') >= $2`,
		senderID, MaxUnverifiedSenders).Scan(&full); err != nil || !full {
		return err
	}
	var victim string
	err := tx.QueryRow(ctx,
		`SELECT s.id FROM senders s
		  WHERE s.status = 'unverified'
		    AND NOT EXISTS (SELECT 1 FROM template_generation_requests r
		                     WHERE r.sender_id = s.id AND (r.status = 'succeeded' OR r.created_at >= $1))
		    AND NOT EXISTS (SELECT 1 FROM sms_templates t WHERE s.id = ANY (t.senders))
		  ORDER BY s.created_at, s.id LIMIT 1 FOR UPDATE`, since).Scan(&victim)
	if errors.Is(err, pgx.ErrNoRows) {
		return ErrSendersFull
	}
	if err != nil {
		return err
	}
	if _, err := tx.Exec(ctx, `DELETE FROM template_generation_requests WHERE sender_id = $1`, victim); err != nil {
		return err
	}
	_, err = tx.Exec(ctx, `DELETE FROM senders WHERE id = $1`, victim)
	return err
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
