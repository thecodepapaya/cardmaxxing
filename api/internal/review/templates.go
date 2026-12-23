package review

import (
	"errors"
	"net/http"
	"sort"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
)

type tplRow struct {
	ID          string
	Version     int64
	Senders     []string
	EventType   string
	Rail        *string
	Funding     string
	Pattern     string
	Fields      string
	Priority    int
	Status      string
	Origin      string
	Description *string
	Sample      *string
	ReviewNote  *string
	CreatedAt   time.Time
	Requests    int
	Cached      int
}

var tplStatuses = []string{"candidate", "active", "withdrawn"}

func (s *server) templates(r *http.Request) (string, any, error) {
	status := r.URL.Query().Get("status")
	if status == "" {
		status = "candidate"
	}
	valid := false
	for _, v := range tplStatuses {
		valid = valid || v == status
	}
	if !valid {
		return "", nil, badRequest("status must be candidate, active or withdrawn")
	}
	rows, err := s.db.Query(r.Context(), `
SELECT t.id, t.version, t.senders, t.event_type, t.rail, t.funding_source, t.pattern, t.fields::text,
       t.priority, t.status, t.origin, t.description, t.scrubbed_sample, t.review_note, t.created_at,
       count(g.id) FILTER (WHERE NOT g.served_from_cache),
       count(g.id) FILTER (WHERE g.served_from_cache)
FROM sms_templates t LEFT JOIN template_generation_requests g ON g.template_id = t.id
WHERE t.status = $1
GROUP BY t.id ORDER BY t.created_at DESC, t.id LIMIT 200`, status)
	if err != nil {
		return "", nil, err
	}
	defer rows.Close()
	var out []tplRow
	for rows.Next() {
		var t tplRow
		var fields string
		if err := rows.Scan(&t.ID, &t.Version, &t.Senders, &t.EventType, &t.Rail, &t.Funding, &t.Pattern, &fields,
			&t.Priority, &t.Status, &t.Origin, &t.Description, &t.Sample, &t.ReviewNote, &t.CreatedAt,
			&t.Requests, &t.Cached); err != nil {
			return "", nil, err
		}
		t.Fields = compactJSON([]byte(fields))
		out = append(out, t)
	}
	if err := rows.Err(); err != nil {
		return "", nil, err
	}
	return "templates", map[string]any{
		"Nav": "templates", "Status": status, "Statuses": tplStatuses, "Rows": out,
		"Msg": r.URL.Query().Get("msg"),
	}, nil
}

func (s *server) setTemplateStatus(target string) postFunc {
	allowedFrom := map[string][]string{
		"active":    {"candidate", "withdrawn"},
		"withdrawn": {"candidate", "active"},
	}[target]
	msg := map[string]string{"active": "activated", "withdrawn": "withdrawn"}[target]
	return func(r *http.Request) (string, error) {
		id := r.PathValue("id")
		note := trimNote(r.PostFormValue("note"))
		tag, err := s.db.Exec(r.Context(), `
UPDATE sms_templates SET status = $2, review_note = coalesce($3, review_note)
WHERE id = $1 AND status = ANY($4)`, id, target, note, allowedFrom)
		if err != nil {
			return "", err
		}
		if tag.RowsAffected() == 0 {
			var cur string
			err := s.db.QueryRow(r.Context(), `SELECT status FROM sms_templates WHERE id = $1`, id).Scan(&cur)
			if errors.Is(err, pgx.ErrNoRows) {
				return "", notFound("template")
			}
			if err != nil {
				return "", err
			}
			return "", conflictErr("template %s is %s and cannot become %s", id, cur, target)
		}
		return "/templates?status=candidate&msg=" + msg, nil
	}
}

func (s *server) setSenders(r *http.Request) (string, error) {
	id := r.PathValue("id")
	var senders []string
	seen := map[string]bool{}
	for _, p := range strings.Split(r.PostFormValue("senders"), ",") {
		p = strings.ToUpper(strings.TrimSpace(p))
		if p != "" && !seen[p] {
			seen[p] = true
			senders = append(senders, p)
		}
	}
	if len(senders) == 0 || len(senders) > 50 {
		return "", badRequest("give between 1 and 50 sender ids, comma separated")
	}
	sort.Strings(senders)
	ctx := r.Context()
	rows, err := s.db.Query(ctx, `SELECT id FROM senders WHERE id = ANY($1)`, senders)
	if err != nil {
		return "", err
	}
	known := map[string]bool{}
	for rows.Next() {
		var sid string
		if err := rows.Scan(&sid); err != nil {
			rows.Close()
			return "", err
		}
		known[sid] = true
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return "", err
	}
	for _, sid := range senders {
		if !known[sid] {
			return "", badRequest("sender %q is not in the sender registry", sid)
		}
	}
	var status string
	err = s.db.QueryRow(ctx, `UPDATE sms_templates SET senders = $2 WHERE id = $1 RETURNING status`, id, senders).Scan(&status)
	if errors.Is(err, pgx.ErrNoRows) {
		return "", notFound("template")
	}
	if err != nil {
		return "", err
	}
	return "/templates?status=" + status + "&msg=senders", nil
}
