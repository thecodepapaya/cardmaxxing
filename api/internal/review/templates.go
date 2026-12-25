package review

// What the owner's decisions on /templates do; the page itself is templates_page.go.

import (
	"errors"
	"net/http"
	"slices"
	"sort"
	"strings"

	"github.com/jackc/pgx/v5"

	"thecodepapaya.dev/cardmaxxing/api/internal/templates"
)

func (s *server) setTemplateStatus(target string) postFunc {
	allowedFrom := map[string][]string{
		"active":    {"candidate", "withdrawn"},
		"withdrawn": {"candidate", "active"},
	}[target]
	return func(r *http.Request) (string, error) {
		id := r.PathValue("id")
		note := trimNote(r.PostFormValue("note"))
		t := templates.Template{ID: id}
		var oldNote *string
		err := s.db.QueryRow(r.Context(), `
SELECT status, review_note, version, format_version, senders, event_type, rail, funding_source, pattern, fields, priority,
       origin, coalesce(description, ''), coalesce(scrubbed_sample, '') FROM sms_templates WHERE id = $1`, id).Scan(
			&t.Status, &oldNote, &t.Version, &t.FormatVersion, &t.Senders, &t.EventType, &t.Rail, &t.FundingSource,
			&t.Pattern, &t.Fields, &t.Priority, &t.Origin, &t.Description, &t.ScrubbedSample)
		cur := t.Status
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
		if target == "active" {
			// A template that misreads its own example would misread real messages
			// on every phone (P61). A sender without a bank is no reason (P38).
			if e := s.exampleOf(t); e.Problem != "" {
				return "", conflictErr("this template cannot go to phones: it fails its example. %s", e.Problem)
			}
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
		msg := "activated"
		if target == "withdrawn" {
			msg = map[string]string{"candidate": "tpl_rejected", "active": "withdrawn"}[cur]
		}
		return "/templates?msg=" + msg, nil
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
	var current []string
	err = s.db.QueryRow(ctx, `SELECT senders FROM sms_templates WHERE id = $1`, id).Scan(&current)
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
			return "/templates?msg=senders", nil
		}
	}
	if _, err := s.db.Exec(ctx, `UPDATE sms_templates SET senders = $2 WHERE id = $1`, id, senders); err != nil {
		return "", err
	}
	return "/templates?msg=senders", nil
}
