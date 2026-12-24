package review

// Senders nobody has verified (decisions.md P38, server-interfaces.md 3.4 and 3.5).
//
// Template generation records a sender header it has never seen as a `senders`
// row with status `unverified` and no issuer. Here the owner assigns it to an
// issuer, which makes it `active` and puts it in the next snapshot, or retires
// it, after which no template request for it is accepted.

import (
	"context"
	"errors"
	"net/http"
	"slices"
	"strings"
	"time"

	"github.com/jackc/pgx/v5/pgconn"
)

var senderKinds = []string{"transactional", "service", "promotional"}

type unverifiedSender struct {
	ID, DisplayName, Kind string
	CreatedAt             time.Time
	Requests              int
	LastRequest           *time.Time
	Templates             []string
}

type registrySender struct {
	ID, DisplayName, Kind string
	// Issuer is nil only for a sender with no issuer (never an active one).
	IssuerID, Issuer *string
}

type issuerSenders struct {
	Issuer  string
	Senders []registrySender
}

func (s *server) senders(r *http.Request) (string, any, error) {
	ctx := r.Context()
	rows, err := s.db.Query(ctx, `
SELECT s.id, s.display_name, s.kind, s.created_at,
       (SELECT count(*) FROM template_generation_requests g WHERE g.sender_id = s.id),
       (SELECT max(g.created_at) FROM template_generation_requests g WHERE g.sender_id = s.id),
       ARRAY(SELECT t.id FROM sms_templates t WHERE s.id = ANY(t.senders) AND t.status = 'candidate' ORDER BY t.id)
FROM senders s WHERE s.status = 'unverified'
ORDER BY 5 DESC, s.created_at, s.id LIMIT 500`)
	if err != nil {
		return "", nil, err
	}
	var waiting []unverifiedSender
	for rows.Next() {
		var u unverifiedSender
		if err := rows.Scan(&u.ID, &u.DisplayName, &u.Kind, &u.CreatedAt, &u.Requests, &u.LastRequest, &u.Templates); err != nil {
			rows.Close()
			return "", nil, err
		}
		waiting = append(waiting, u)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return "", nil, err
	}

	// issuer_id is NULL for an unverified sender and may be for a retired one,
	// so the join is a left join and both columns scan into pointers.
	rows, err = s.db.Query(ctx, `
SELECT s.id, s.display_name, s.kind, s.status, s.issuer_id, i.name
FROM senders s LEFT JOIN issuers i ON i.id = s.issuer_id
WHERE s.status IN ('active', 'retired') ORDER BY i.name NULLS LAST, s.id`)
	if err != nil {
		return "", nil, err
	}
	var active []*issuerSenders
	var retired []registrySender
	activeCount := 0
	for rows.Next() {
		var x registrySender
		var status string
		if err := rows.Scan(&x.ID, &x.DisplayName, &x.Kind, &status, &x.IssuerID, &x.Issuer); err != nil {
			rows.Close()
			return "", nil, err
		}
		if status == "retired" {
			retired = append(retired, x)
			continue
		}
		name := ""
		if x.Issuer != nil {
			name = *x.Issuer
		}
		if n := len(active); n == 0 || active[n-1].Issuer != name {
			active = append(active, &issuerSenders{Issuer: name})
		}
		g := active[len(active)-1]
		g.Senders = append(g.Senders, x)
		activeCount++
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return "", nil, err
	}
	issuers, err := s.issuerOptions(ctx)
	if err != nil {
		return "", nil, err
	}
	return "senders", map[string]any{
		"Nav": "senders", "Msg": r.URL.Query().Get("msg"), "Waiting": waiting, "Active": active,
		"ActiveCount": activeCount, "Retired": retired, "Issuers": issuers, "Kinds": senderKinds,
	}, nil
}

func (s *server) issuerOptions(ctx context.Context) ([]option, error) {
	rows, err := s.db.Query(ctx, `SELECT id, name FROM issuers ORDER BY name, id`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []option
	for rows.Next() {
		var o option
		if err := rows.Scan(&o.ID, &o.Label); err != nil {
			return nil, err
		}
		out = append(out, o)
	}
	return out, rows.Err()
}

// assignSender gives a sender its issuer, kind and display name and makes it active.
func (s *server) assignSender(r *http.Request) (string, error) {
	id := r.PathValue("id")
	issuer := strings.TrimSpace(r.PostFormValue("issuer_id"))
	kind := strings.TrimSpace(r.PostFormValue("kind"))
	display := strings.Join(strings.Fields(r.PostFormValue("display_name")), " ")
	if issuer == "" {
		return "", badRequest("choose the issuer this sender belongs to")
	}
	if kind != "" && !slices.Contains(senderKinds, kind) {
		return "", badRequest("kind must be one of %s", strings.Join(senderKinds, ", "))
	}
	if len([]rune(display)) > 80 {
		return "", badRequest("display name is longer than 80 characters")
	}
	ctx := r.Context()
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var curIssuer *string
	var curKind, curDisplay, curStatus string
	err = tx.QueryRow(ctx, `SELECT issuer_id, kind, display_name, status FROM senders WHERE id = $1 FOR UPDATE`, id).
		Scan(&curIssuer, &curKind, &curDisplay, &curStatus)
	if noRows(err) {
		return "", notFound("sender")
	}
	if err != nil {
		return "", err
	}
	var issuerName string
	err = tx.QueryRow(ctx, `SELECT name FROM issuers WHERE id = $1`, issuer).Scan(&issuerName)
	if noRows(err) {
		return "", badRequest("unknown issuer")
	}
	if err != nil {
		return "", err
	}
	if kind == "" {
		kind = curKind
	}
	if display == "" {
		// An unverified row carries its own id as the name; the issuer's name is the better default.
		display = curDisplay
		if curStatus == "unverified" && curDisplay == id {
			display = issuerName
		}
	}
	if curStatus == "active" && curIssuer != nil && *curIssuer == issuer && curKind == kind && curDisplay == display {
		return "/senders?msg=unchanged", nil
	}
	if _, err := tx.Exec(ctx, `UPDATE senders SET issuer_id = $2, kind = $3, display_name = $4, status = 'active'
WHERE id = $1`, id, issuer, kind, display); err != nil {
		return "", err
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return "/senders?msg=sender_assigned", nil
}

// retireSender refuses a sender: template generation accepts no request for it any more.
func (s *server) retireSender(r *http.Request) (string, error) {
	id := r.PathValue("id")
	tag, err := s.db.Exec(r.Context(), `UPDATE senders SET status = 'retired' WHERE id = $1 AND status <> 'retired'`, id)
	var pe *pgconn.PgError
	if errors.As(err, &pe) && pe.Code == "23514" {
		// senders_issuer_unless_unverified (0007): a retired row must name an issuer.
		return "", conflictErr("sender %s has no issuer, and the schema lets only an unverified sender have none; "+
			"assign it to an issuer first, then retire it", id)
	}
	if err != nil {
		return "", err
	}
	if tag.RowsAffected() == 0 {
		var exists bool
		if err := s.db.QueryRow(r.Context(), `SELECT EXISTS (SELECT 1 FROM senders WHERE id = $1)`, id).Scan(&exists); err != nil {
			return "", err
		}
		if !exists {
			return "", notFound("sender")
		}
		return "/senders?msg=unchanged", nil
	}
	return "/senders?msg=sender_retired", nil
}

// countUnverifiedSenders is the overview count.
func countUnverifiedSenders(ctx context.Context, q querier) (int, error) {
	var n int
	err := q.QueryRow(ctx, `SELECT count(*) FROM senders WHERE status = 'unverified'`).Scan(&n)
	return n, err
}
