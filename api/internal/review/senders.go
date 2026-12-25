package review

// Senders nobody has verified (decisions.md P38, server-interfaces.md 3.4 and 3.5).
//
// Template generation records a sender header it has never seen as a `senders`
// row with status `unverified` and no issuer. Here the owner assigns it to an
// issuer, which makes it `active` and puts it in the next snapshot, or retires
// it, after which no template request for it is accepted. A retired sender can
// be restored. Every change writes an `owner_review` ledger row, entity type
// `sender`, field `status`.

import (
	"context"
	"errors"
	"net/http"
	"net/url"
	"slices"
	"strconv"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
)

var senderKinds = []string{"transactional", "service", "promotional"}

type unverifiedSender struct {
	ID, DisplayName, Kind string
	CreatedAt             time.Time
	Requests              int
	LastRequest           *time.Time
	Templates             []string // candidates that name it
	// Others were returned for its messages but do not name it: an unverified
	// sender never widens a template the owner has decided on.
	Others []string
}

type registrySender struct {
	ID, DisplayName, Kind string
	// Issuer is nil only for a sender with no issuer (never an active one).
	IssuerID, Issuer *string
}

type issuerSenders struct {
	ID, Issuer string
	Open       bool
	Senders    []registrySender
}

// sendersPerPage is how many unverified senders one page lists.
const sendersPerPage = 100

// unverifiedSQL is every unverified sender that holds all the words $1.
const unverifiedSQL = `s.status = 'unverified' AND NOT EXISTS (
  SELECT 1 FROM unnest($1::text[]) w WHERE strpos(lower(s.id || ' ' || s.display_name), w) = 0)`

// sendersView is the search and the page number of an address.
func sendersView(q url.Values) (text string, words []string, page int) {
	text, words = searchText(q.Get("q"))
	page, _ = strconv.Atoi(q.Get("page"))
	return text, words, max(1, page)
}

// sendersQuery is the end of an address of /senders.
func sendersQuery(text string, page int) string {
	q := url.Values{}
	if text != "" {
		q.Set("q", text)
	}
	if page > 1 {
		q.Set("page", strconv.Itoa(page))
	}
	return queryPart(q)
}

// keepSearch returns to the search and page the form's address carried.
func keepSearch(f postFunc) postFunc {
	return func(r *http.Request) (string, error) {
		to, err := f(r)
		if err != nil {
			return "", err
		}
		text, _, page := sendersView(r.URL.Query())
		return to + strings.Replace(sendersQuery(text, page), "?", "&", 1), nil
	}
}

func (s *server) senders(r *http.Request) (string, any, error) {
	ctx := r.Context()
	text, words, page := sendersView(r.URL.Query())
	if words == nil {
		words = []string{}
	}
	var total int
	if err := s.db.QueryRow(ctx, `SELECT count(*) FROM senders s WHERE `+unverifiedSQL, words).Scan(&total); err != nil {
		return "", nil, err
	}
	pages := max(1, (total+sendersPerPage-1)/sendersPerPage)
	page = min(page, pages) // the last one may have been emptied
	rows, err := s.db.Query(ctx, `
SELECT s.id, s.display_name, s.kind, s.created_at,
       (SELECT count(*) FROM template_generation_requests g WHERE g.sender_id = s.id),
       (SELECT max(g.created_at) FROM template_generation_requests g WHERE g.sender_id = s.id),
       ARRAY(SELECT t.id FROM sms_templates t WHERE s.id = ANY(t.senders) AND t.status = 'candidate' ORDER BY t.id),
       ARRAY(SELECT DISTINCT t.id FROM template_generation_requests g JOIN sms_templates t ON t.id = g.template_id
             WHERE g.sender_id = s.id AND t.status = 'active' AND NOT s.id = ANY(t.senders) ORDER BY t.id)
FROM senders s WHERE `+unverifiedSQL+`
ORDER BY 5 DESC, s.created_at, s.id LIMIT $2 OFFSET $3`, words, sendersPerPage, (page-1)*sendersPerPage)
	if err != nil {
		return "", nil, err
	}
	var waiting []unverifiedSender
	for rows.Next() {
		var u unverifiedSender
		if err := rows.Scan(&u.ID, &u.DisplayName, &u.Kind, &u.CreatedAt, &u.Requests, &u.LastRequest, &u.Templates, &u.Others); err != nil {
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
		bank := ""
		if x.Issuer != nil {
			bank = *x.Issuer + " " + *x.IssuerID
		}
		if !matches(words, x.ID, x.DisplayName, bank) {
			continue
		}
		if status == "retired" {
			retired = append(retired, x)
			continue
		}
		name, issuer := "", ""
		if x.Issuer != nil {
			name, issuer = *x.Issuer, *x.IssuerID
		}
		if n := len(active); n == 0 || active[n-1].Issuer != name {
			active = append(active, &issuerSenders{ID: issuer, Issuer: name, Open: text != "" || (issuer != "" && issuer == r.URL.Query().Get("open"))})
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
		"Q": text, "Back": sendersQuery(text, page), "Total": total, "Pages": pages, "Page": page,
		"First": min(total, (page-1)*sendersPerPage+1), "Last": (page-1)*sendersPerPage + len(waiting),
		"Newer": pageLink(text, page-1, pages), "Older": pageLink(text, page+1, pages),
	}, nil
}

// pageLink is the address of a page of unverified senders, "" when there is none.
func pageLink(text string, page, pages int) string {
	if page < 1 || page > pages {
		return ""
	}
	return "/senders" + sendersQuery(text, page)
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
	var issuerName string
	err := s.db.QueryRow(r.Context(), `SELECT name FROM issuers WHERE id = $1`, issuer).Scan(&issuerName)
	unknownIssuer := noRows(err)
	if err != nil && !unknownIssuer {
		return "", err
	}
	return s.changeSender(r, id, func(cur senderRow) (senderRow, string, error) {
		if unknownIssuer {
			return cur, "", badRequest("unknown issuer")
		}
		neu := senderRow{IssuerID: &issuer, Kind: kind, Display: display, Status: "active"}
		if neu.Kind == "" {
			neu.Kind = cur.Kind
		}
		if neu.Display == "" {
			// A row nobody assigned carries its own id as the name; the issuer's name is the better default.
			neu.Display = cur.Display
			if cur.IssuerID == nil && cur.Display == id {
				neu.Display = issuerName
			}
		}
		if cur.Status == "active" && cur.IssuerID != nil && *cur.IssuerID == issuer &&
			cur.Kind == neu.Kind && cur.Display == neu.Display {
			return cur, "", nil
		}
		return neu, "sender_assigned", nil
	})
}

// retireSender refuses a sender: template generation accepts no request for it
// any more, and the next snapshot leaves it out. Retiring an active sender drops
// a bank's messages on every phone, so the form must confirm it.
func (s *server) retireSender(r *http.Request) (string, error) {
	id := r.PathValue("id")
	return s.changeSender(r, id, func(cur senderRow) (senderRow, string, error) {
		if cur.Status == "retired" {
			return cur, "", nil
		}
		if cur.Status == "active" && r.PostFormValue("confirm") == "" {
			return cur, "", badRequest("%s is active: tick the box to confirm that phones should stop knowing it", id)
		}
		cur.Status = "retired"
		return cur, "sender_retired", nil
	})
}

// restoreSender undoes a retirement: a sender with an issuer is active again, one
// without waits as unverified.
func (s *server) restoreSender(r *http.Request) (string, error) {
	return s.changeSender(r, r.PathValue("id"), func(cur senderRow) (senderRow, string, error) {
		switch {
		case cur.Status != "retired":
			return cur, "", nil
		case cur.IssuerID == nil:
			cur.Status = "unverified"
			return cur, "sender_unretired", nil
		}
		cur.Status = "active"
		return cur, "sender_restored", nil
	})
}

// retireSenders retires the ticked unverified senders. An id that is not
// unverified any more is left as it is.
func (s *server) retireSenders(r *http.Request) (string, error) {
	ids := r.PostForm["id"]
	if len(ids) == 0 {
		return "", badRequest("tick at least one sender")
	}
	ctx := r.Context()
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	slices.Sort(ids) // one lock order
	retired := 0
	var names []string
	for _, id := range slices.Compact(ids) {
		cur, err := lockSender(ctx, tx, id)
		var he *httpError
		if errors.As(err, &he) {
			continue
		}
		if err != nil {
			return "", err
		}
		if cur.Status != "unverified" {
			continue
		}
		next := cur
		next.Status = "retired"
		if err := s.saveSender(ctx, tx, id, cur, next, trimNote(r.PostFormValue("note"))); err != nil {
			return "", err
		}
		retired++
		names = append(names, id)
	}
	if retired == 0 {
		return "/senders?msg=unchanged", nil
	}
	if sure := sureOf(names, "retire"); retired > askAbove && !agreed(r, sure) {
		text, _, page := sendersView(r.URL.Query())
		n, back := strconv.Itoa(retired)+" senders", sendersQuery(text, page)
		a := &askFirst{Nav: "senders", Title: "Retire " + n + "?", Yes: "Yes, retire " + n, Danger: true, Sure: sure, Names: names,
			Text:   "No template request for them is accepted any more. Each can be restored under Retired.",
			Action: "/senders/retire" + back, Back: "/senders" + back}
		return "", a.repeat(r, "id", "note")
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return "/senders?msg=senders_retired", nil
}

type senderRow struct {
	IssuerID              *string
	Kind, Display, Status string
}

// state is the sender as the ledger records it.
func (x senderRow) state() map[string]any {
	var issuer any
	if x.IssuerID != nil {
		issuer = *x.IssuerID
	}
	return map[string]any{"status": x.Status, "issuer_id": issuer, "kind": x.Kind, "display_name": x.Display,
		"decided_by": ownerBy}
}

func lockSender(ctx context.Context, tx pgx.Tx, id string) (senderRow, error) {
	var x senderRow
	err := tx.QueryRow(ctx, `SELECT issuer_id, kind, display_name, status FROM senders WHERE id = $1 FOR UPDATE`, id).
		Scan(&x.IssuerID, &x.Kind, &x.Display, &x.Status)
	if noRows(err) {
		return x, notFound("sender")
	}
	return x, err
}

// saveSender writes the row and its owner_review ledger row, which is what makes
// the next nightly run build a snapshot.
func (s *server) saveSender(ctx context.Context, tx pgx.Tx, id string, old, neu senderRow, note *string) error {
	if _, err := tx.Exec(ctx, `UPDATE senders SET issuer_id = $2, kind = $3, display_name = $4, status = $5 WHERE id = $1`,
		id, neu.IssuerID, neu.Kind, neu.Display, neu.Status); err != nil {
		return err
	}
	kind := map[string]string{"active": "owner_confirmed", "retired": "owner_rejected", "unverified": "owner_cleared"}[neu.Status]
	return s.writeLedger(ctx, tx, ledgerEntry{Kind: kind, EntityType: "sender", EntityID: id, Field: "status",
		Old: old.state(), New: neu.state(), Note: note})
}

// changeSender locks a sender, applies change and stores the result with its
// ledger row. change returns an empty message when there is nothing to do.
func (s *server) changeSender(r *http.Request, id string, change func(senderRow) (senderRow, string, error)) (string, error) {
	ctx := r.Context()
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	cur, err := lockSender(ctx, tx, id)
	if err != nil {
		return "", err
	}
	neu, msg, err := change(cur)
	if err != nil {
		return "", err
	}
	if msg == "" {
		return "/senders?msg=unchanged", nil
	}
	if err := s.saveSender(ctx, tx, id, cur, neu, trimNote(r.PostFormValue("note"))); err != nil {
		return "", err
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return "/senders?msg=" + msg, nil
}

// countUnverifiedSenders is the overview count.
func countUnverifiedSenders(ctx context.Context, q querier) (int, error) {
	var n int
	err := q.QueryRow(ctx, `SELECT count(*) FROM senders WHERE status = 'unverified'`).Scan(&n)
	return n, err
}
