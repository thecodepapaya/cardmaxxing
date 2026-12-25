package review

import (
	"errors"
	"net/http"
	"slices"
	"sort"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"

	"thecodepapaya.dev/cardmaxxing/api/internal/templates"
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
		var cur string
		var oldNote *string
		err := s.db.QueryRow(r.Context(), `SELECT status, review_note FROM sms_templates WHERE id = $1`, id).Scan(&cur, &oldNote)
		if errors.Is(err, pgx.ErrNoRows) {
			return "", notFound("template")
		}
		if err != nil {
			return "", err
		}
		if !slices.Contains(allowedFrom, cur) {
			return "", conflictErr("template %s is %s and cannot become %s", id, cur, target)
		}
		if cur == "active" && r.PostFormValue("confirm") == "" {
			return "", badRequest("this template is active: tick the box to confirm that phones should stop using it")
		}
		text := ""
		if note != nil {
			text = *note
		} else if oldNote != nil {
			text = *oldNote // an empty note keeps the earlier one
		}
		if _, err := templates.NewStore(s.db).SetStatus(r.Context(), id, target, text); err != nil {
			if errors.Is(err, templates.ErrNotFound) {
				return "", notFound("template")
			}
			return "", err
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
	rows, err := s.db.Query(ctx, `SELECT id, status FROM senders WHERE id = ANY($1)`, senders)
	if err != nil {
		return "", err
	}
	known := map[string]bool{}
	var retired []string
	for rows.Next() {
		var sid, sstatus string
		if err := rows.Scan(&sid, &sstatus); err != nil {
			rows.Close()
			return "", err
		}
		known[sid] = true
		// An unverified sender is accepted: activating a template that names one
		// is how a format for a bank nobody has assigned yet is shared.
		if sstatus == "retired" {
			retired = append(retired, sid)
		}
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
	if len(retired) > 0 {
		return "", badRequest("sender(s) %s are retired", strings.Join(retired, ", "))
	}
	var status string
	var current []string
	err = s.db.QueryRow(ctx, `SELECT status, senders FROM sms_templates WHERE id = $1`, id).Scan(&status, &current)
	if errors.Is(err, pgx.ErrNoRows) {
		return "", notFound("template")
	}
	if err != nil {
		return "", err
	}
	// Same set in any order: nothing to change, so no version bump for phones.
	if len(current) == len(senders) {
		same := true
		for _, c := range current {
			same = same && seen[c]
		}
		if same {
			return "/templates?status=" + status + "&msg=senders", nil
		}
	}
	if _, err := s.db.Exec(ctx, `UPDATE sms_templates SET senders = $2 WHERE id = $1`, id, senders); err != nil {
		return "", err
	}
	return "/templates?status=" + status + "&msg=senders", nil
}
