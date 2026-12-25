package review

// The page of SMS templates (server-interfaces.md 3.5, Templates): grouped by
// bank and sender, each with one example message in which the parts the pattern
// captures are marked (templates_example.go).

import (
	"context"
	"net/http"
	"net/url"
	"slices"
	"sort"
	"strconv"
	"strings"
	"time"

	"thecodepapaya.dev/cardmaxxing/api/internal/templates"
)

// The filters of /templates.
const (
	tplWaiting   = "waiting"
	tplPhones    = "phones"
	tplWithdrawn = "withdrawn"
	tplProblems  = "problems"
)

// tplStatusFilter are the filters by the status they stand for, which an address
// may also name (?status=candidate).
var tplStatusFilter = map[string]string{"candidate": tplWaiting, "active": tplPhones, "withdrawn": tplWithdrawn}

// templatesPerPage is how many templates one page lists.
const templatesPerPage = 50

// tplView is the filter, search and page number of an address.
type tplView struct {
	Show, Q string
	words   []string
	page    int
}

func tplViewOf(q url.Values) (tplView, error) {
	v := tplView{Show: q.Get("show")}
	if st := q.Get("status"); v.Show == "" && st != "" {
		if v.Show = tplStatusFilter[st]; v.Show == "" {
			return v, badRequest("status must be candidate, active or withdrawn")
		}
	}
	if v.Show == "" {
		v.Show = tplWaiting
	}
	if !slices.Contains([]string{tplWaiting, tplPhones, tplWithdrawn, tplProblems}, v.Show) {
		return v, badRequest("show must be waiting, phones, withdrawn or problems")
	}
	v.Q, v.words = searchText(q.Get("q"))
	v.page, _ = strconv.Atoi(q.Get("page"))
	v.page = max(1, v.page)
	return v, nil
}

func (v tplView) values() url.Values {
	q := url.Values{}
	if v.Show != tplWaiting {
		q.Set("show", v.Show)
	}
	if v.Q != "" {
		q.Set("q", v.Q)
	}
	if v.page > 1 {
		q.Set("page", strconv.Itoa(v.page))
	}
	return q
}

// Query is the view as the end of an address, "" for the plain page.
func (v tplView) Query() string { return queryPart(v.values()) }

// With is the address part of the same search under another filter.
func (v tplView) With(show string) string { return tplView{Show: show, Q: v.Q}.Query() }

func (v tplView) pageLink(page, pages int) string {
	if page < 1 || page > pages {
		return ""
	}
	v.page = page
	return "/templates" + v.Query()
}

// keepTemplates returns to the view the form's address carried, at the template
// decided on or, when it has left the view, at the one after it.
func keepTemplates(f postFunc) postFunc {
	return func(r *http.Request) (string, error) {
		v, err := tplViewOf(r.URL.Query())
		if err != nil {
			return "", err
		}
		to, err := f(r)
		if err != nil {
			return "", err
		}
		q := v.values()
		q.Set("at", r.PathValue("id"))
		return to + "&" + q.Encode() + "#t-" + url.PathEscape(r.PathValue("id")), nil
	}
}

// tplRow is one template as the page shows it.
type tplRow struct {
	templates.Template
	Kind       string // what kind of message it reads, in words
	FieldsJSON string
	ReviewNote *string
	CreatedAt  time.Time
	WasActive  bool
	Asked      int // template requests answered with it
	LastAsked  *time.Time

	BankID, Bank string // "" when no sender it names is assigned
	From         []tplSender
	Unassigned   []string
	Retired      []string
	Example      tplExample
	Anchor       string // id of a template that has just left the view, above this one
}

// tplSender is a sender a template names: its status in the registry, and the
// name of its bank, "" when it has none.
type tplSender struct{ ID, Status, Bank string }

func (t tplRow) State() string {
	switch {
	case t.Status == "candidate":
		return "waiting"
	case t.Status == "active":
		return "phones"
	case t.WasActive:
		return "withdrawn"
	}
	return "rejected"
}

// Blocked reports that something comes before approving it.
func (t tplRow) Blocked() bool {
	return t.Example.Problem != "" || len(t.Unassigned) > 0 || len(t.Retired) > 0
}

// FromMemory reports a template written by hand and held back because nobody has
// seen the bank's real wording (db/seeds/templates/README.md).
func (t tplRow) FromMemory() bool { return t.Origin == "curated" && t.Status == "candidate" }

func (t tplRow) in(show string) bool {
	if show == tplProblems {
		return t.Status != "withdrawn" && t.Blocked()
	}
	return tplStatusFilter[t.Status] == show
}

type tplSenderGroup struct {
	Senders []string
	Rows    []tplRow
}

type tplBank struct {
	ID, Name string
	Open     bool
	Total    int // in the view, on every page
	Here     int // on this page
	Groups   []*tplSenderGroup
}

func (s *server) templates(r *http.Request) (string, any, error) {
	v, err := tplViewOf(r.URL.Query())
	if err != nil {
		return "", nil, err
	}
	all, err := s.templateRows(r.Context(), "")
	if err != nil {
		return "", nil, err
	}
	at := r.URL.Query().Get("at")
	counts, perBank := map[string]int{}, map[string]int{}
	var rows []tplRow
	atRow, passed := -1, false
	for _, t := range all {
		passed = passed || t.ID == at
		if !matches(v.words, t.Bank, t.BankID, strings.Join(t.Senders, " "), t.Kind, t.Description, t.ID) {
			continue
		}
		for _, show := range []string{tplWaiting, tplPhones, tplWithdrawn, tplProblems} {
			if t.in(show) {
				counts[show]++
			}
		}
		if !t.in(v.Show) {
			continue
		}
		if passed && atRow < 0 {
			atRow = len(rows)
			if t.ID != at {
				t.Anchor = at
			}
		}
		perBank[t.BankID]++
		rows = append(rows, t)
	}
	if passed && atRow < 0 && len(rows) > 0 {
		atRow = len(rows) - 1 // it was the last one: stay at the end of the list
		rows[atRow].Anchor = at
	}
	total := len(rows)
	pages := max(1, (total+templatesPerPage-1)/templatesPerPage)
	if atRow >= 0 {
		v.page = atRow/templatesPerPage + 1
	}
	v.page = min(v.page, pages)
	first := (v.page - 1) * templatesPerPage
	rows = s.withExamples(rows[first:min(total, first+templatesPerPage)])

	// What waits, what is wrong and what was searched for is there to be read;
	// a long rest is a list of banks to open.
	open := v.Q != "" || total <= 10 || v.Show == tplWaiting || v.Show == tplProblems
	var banks []*tplBank
	for i, t := range rows {
		if n := len(banks); n == 0 || banks[n-1].ID != t.BankID {
			banks = append(banks, &tplBank{ID: t.BankID, Name: t.Bank, Open: open, Total: perBank[t.BankID]})
		}
		b := banks[len(banks)-1]
		if n := len(b.Groups); n == 0 || !slices.Equal(b.Groups[n-1].Senders, t.Senders) {
			b.Groups = append(b.Groups, &tplSenderGroup{Senders: t.Senders})
		}
		g := b.Groups[len(b.Groups)-1]
		g.Rows = append(g.Rows, t)
		b.Here++
		b.Open = b.Open || first+i == atRow
	}
	return "templates", map[string]any{
		"Nav": "templates", "Msg": r.URL.Query().Get("msg"), "View": v, "Show": v.Show, "Q": v.Q, "Back": v.Query(),
		"Banks": banks, "Need": counts, "Total": total, "Pages": pages, "Page": v.page,
		"First": min(total, first+1), "Last": first + len(rows),
		"Newer": v.pageLink(v.page-1, pages), "Older": v.pageLink(v.page+1, pages),
	}, nil
}

// templateRows are all templates, or those of one origin when it is not "", in
// the order the page lists them: by bank, the ones whose sender has none last,
// then by sender and kind. The order does not depend on the status, so a
// decision never moves a template. Of the example they carry only the problem;
// withExamples reads the rest for the rows a page shows.
func (s *server) templateRows(ctx context.Context, origin string) ([]tplRow, error) {
	type sender struct{ status, bankID, bank string }
	senders := map[string]sender{}
	rows, err := s.db.Query(ctx, `
SELECT s.id, s.status, coalesce(i.id, ''), coalesce(i.name, '') FROM senders s LEFT JOIN issuers i ON i.id = s.issuer_id
WHERE s.id IN (SELECT unnest(senders) FROM sms_templates)`)
	if err != nil {
		return nil, err
	}
	for rows.Next() {
		var id string
		var x sender
		if err := rows.Scan(&id, &x.status, &x.bankID, &x.bank); err != nil {
			rows.Close()
			return nil, err
		}
		senders[id] = x
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}

	rows, err = s.db.Query(ctx, `
SELECT t.id, t.version, t.format_version, t.senders, t.event_type, t.rail, t.funding_source, t.pattern, t.fields::text,
       t.priority, t.status, t.origin, coalesce(t.description, ''), coalesce(t.scrubbed_sample, ''),
       t.review_note, t.created_at, t.activated_at IS NOT NULL, coalesce(g.n, 0), g.last
FROM sms_templates t LEFT JOIN (
  SELECT template_id, count(*) AS n, max(created_at) AS last FROM template_generation_requests GROUP BY template_id
) g ON g.template_id = t.id
WHERE $1 = '' OR t.origin = $1`, origin)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []tplRow
	for rows.Next() {
		var t tplRow
		if err := rows.Scan(&t.ID, &t.Version, &t.FormatVersion, &t.Senders, &t.EventType, &t.Rail, &t.FundingSource,
			&t.Pattern, &t.FieldsJSON, &t.Priority, &t.Status, &t.Origin, &t.Description, &t.ScrubbedSample,
			&t.ReviewNote, &t.CreatedAt, &t.WasActive, &t.Asked, &t.LastAsked); err != nil {
			return nil, err
		}
		t.Fields = []byte(t.FieldsJSON)
		t.FieldsJSON = compactJSON(t.Fields)
		t.Kind = tplKind(t.EventType, t.Rail, t.FundingSource)
		for _, id := range t.Senders {
			x := senders[id]
			t.From = append(t.From, tplSender{id, x.status, x.bank})
			if t.BankID == "" {
				t.BankID, t.Bank = x.bankID, x.bank
			}
			switch x.status {
			case "unverified":
				t.Unassigned = append(t.Unassigned, id)
			case "retired":
				t.Retired = append(t.Retired, id)
			}
		}
		t.Example.Problem = s.problemOf(t.Template)
		out = append(out, t)
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}
	key := func(t *tplRow) []string {
		last := "0"
		if t.BankID == "" {
			last = "1"
		}
		return []string{last, strings.ToLower(t.Bank), t.BankID, strings.Join(t.Senders, ","), t.Kind, t.ID}
	}
	sort.Slice(out, func(i, j int) bool { return slices.Compare(key(&out[i]), key(&out[j])) < 0 })
	return out, nil
}

// tplKind says in words what kind of message a template reads.
func tplKind(event string, rail *string, funding string) string {
	by, card := "", funding == "credit_card"
	if rail != nil {
		by = *rail
	}
	switch event {
	case "spend":
		switch {
		case card && by == "upi":
			return "UPI payment from a credit card"
		case card:
			return "Credit card spend"
		case by == "card":
			return "Debit card spend"
		case by == "upi":
			return "UPI payment from a bank account"
		case by == "atm":
			return "Cash withdrawal"
		case by == "bank_transfer":
			return "Bank transfer sent"
		}
		return "Money taken from a bank account"
	case "refund":
		if card {
			return "Refund to a credit card"
		}
		return "Refund to a bank account"
	case "payment_received":
		switch {
		case card:
			return "Credit card bill paid"
		case by == "upi":
			return "UPI payment received"
		case by == "bank_transfer":
			return "Bank transfer received"
		}
		return "Money added to a bank account"
	case "statement_generated":
		return "New credit card bill"
	case "due_reminder":
		return "Bill due reminder"
	case "balance_update":
		if card {
			return "Card limit or outstanding"
		}
		return "Account balance"
	case "fee_charged":
		return "Fee charged"
	case "emi_conversion":
		return "Purchase turned into EMI"
	case "reward_points_credited":
		return "Reward points added"
	case "lounge_voucher_issued":
		return "Lounge voucher"
	case "terms_change":
		return "Change of terms"
	}
	return strings.ReplaceAll(event, "_", " ")
}
