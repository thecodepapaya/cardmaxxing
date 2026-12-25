package review

// The templates that came from phones (server-interfaces.md 3.5, Templates from
// phones): written by POST /v1/templates/generate from a scrubbed message
// somebody agreed to send, origin `generated`. A read-only page under /banks;
// the owner decides on /templates. Nothing says who sent a message, because the
// server does not store it.

import (
	"context"
	"net/http"
	"net/url"
	"slices"
	"strconv"
	"strings"
	"time"
)

const (
	originPhones = "generated" // sms_templates.origin; the other one is "curated"
	fpAll        = "all"
	fpFailing    = "failing"
)

var fpFilters = []option{{fpAll, "All"}, {tplWaiting, "Waiting for you"}, {tplPhones, "On phones"},
	{tplWithdrawn, "Withdrawn"}, {fpFailing, "Fail their example"}}

// fpTotals are the figures of the tile on /banks and of the page's own tiles.
type fpTotals struct {
	All, Waiting, Week, Month int
	Banks, NoBank             int // banks with one; templates whose sender has no bank
}

func (s *server) fromPhonesTotals(ctx context.Context) (t fpTotals, err error) {
	week, month := s.fpSince()
	err = s.db.QueryRow(ctx, `
SELECT count(*), count(*) FILTER (WHERE status = 'candidate'), count(*) FILTER (WHERE created_at >= $2), count(*) FILTER (WHERE created_at >= $3)
FROM sms_templates WHERE origin = $1`, originPhones, week, month).Scan(&t.All, &t.Waiting, &t.Week, &t.Month)
	return t, err
}

func (s *server) fpSince() (week, month time.Time) {
	now := s.now()
	return now.Add(-7 * 24 * time.Hour), now.Add(-30 * 24 * time.Hour)
}

// fpBank is one bank's templates, newest first.
type fpBank struct {
	ID, Name string
	Open     bool
	Total    int       // in the view, on every page
	Waiting  int       // of Total
	Newest   time.Time // of the view
	Rows     []tplRow  // on this page
}

type fpTab struct {
	Label, Link string
	N           int
	On          bool
}

func (t tplRow) fpIn(show string) bool {
	switch show {
	case fpAll:
		return true
	case fpFailing:
		return t.Status != "withdrawn" && t.Example.Problem != ""
	}
	return tplStatusFilter[t.Status] == show
}

// About says what the message is about when its kind does not.
func (t tplRow) About() string {
	if k := strings.ToLower(t.Kind); strings.Contains(k, "card") || strings.Contains(k, "account") {
		return ""
	}
	if t.FundingSource == "credit_card" {
		return "On a credit card"
	}
	return "On a bank account"
}

// Link is the template's place on /templates, where it is decided on.
func (t tplRow) Link() string {
	q := tplView{Show: tplStatusFilter[t.Status]}.values()
	q.Set("at", t.ID)
	return "/templates?" + q.Encode() + "#t-" + url.PathEscape(t.ID)
}

func fpLink(show, text string, page int) string {
	q := url.Values{}
	if show != fpAll {
		q.Set("show", show)
	}
	if text != "" {
		q.Set("q", text)
	}
	if page > 1 {
		q.Set("page", strconv.Itoa(page))
	}
	return "/banks/from-phones" + queryPart(q)
}

func (s *server) fromPhones(r *http.Request) (string, any, error) {
	ctx := r.Context()
	show := r.URL.Query().Get("show")
	if show == "" {
		show = fpAll
	}
	if !slices.ContainsFunc(fpFilters, func(o option) bool { return o.ID == show }) {
		return "", nil, badRequest("show must be all, waiting, phones, withdrawn or failing")
	}
	text, words := searchText(r.URL.Query().Get("q"))
	page, _ := strconv.Atoi(r.URL.Query().Get("page"))

	totals, err := s.fromPhonesTotals(ctx)
	if err != nil {
		return "", nil, err
	}
	all, err := s.templateRows(ctx, originPhones)
	if err != nil {
		return "", nil, err
	}
	// How often phones asked at all: the empty page says so when nothing came of it.
	asked := 0
	if len(all) == 0 {
		if err := s.db.QueryRow(ctx, `SELECT count(*) FROM template_generation_requests`).Scan(&asked); err != nil {
			return "", nil, err
		}
	}

	counts, seen, banks := map[string]int{}, map[string]bool{}, map[string]*fpBank{}
	var rows []tplRow
	for _, t := range all {
		if t.BankID == "" {
			totals.NoBank++
		} else if !seen[t.BankID] {
			seen[t.BankID] = true
			totals.Banks++
		}
		if !matches(words, t.Bank, t.BankID, strings.Join(t.Senders, " "), t.Kind, t.Description, t.ID) {
			continue
		}
		for _, f := range fpFilters {
			if t.fpIn(f.ID) {
				counts[f.ID]++
			}
		}
		if !t.fpIn(show) {
			continue
		}
		b := banks[t.BankID]
		if b == nil {
			b = &fpBank{ID: t.BankID, Name: t.Bank}
			banks[t.BankID] = b
		}
		b.Total++
		if t.Status == "candidate" {
			b.Waiting++
		}
		if t.CreatedAt.After(b.Newest) {
			b.Newest = t.CreatedAt
		}
		rows = append(rows, t)
	}
	// The bank with the newest template first, and its newest first.
	slices.SortStableFunc(rows, func(x, y tplRow) int {
		if x.BankID != y.BankID {
			if d := banks[y.BankID].Newest.Compare(banks[x.BankID].Newest); d != 0 {
				return d
			}
			return strings.Compare(x.BankID, y.BankID)
		}
		return y.CreatedAt.Compare(x.CreatedAt)
	})
	total := len(rows)
	pages := max(1, (total+templatesPerPage-1)/templatesPerPage)
	page = min(max(1, page), pages)
	first := (page - 1) * templatesPerPage
	rows = s.withExamples(rows[first:min(total, first+templatesPerPage)])
	var list []*fpBank
	for _, t := range rows {
		b := banks[t.BankID]
		if len(b.Rows) == 0 {
			b.Open = text != "" || total <= 10
			list = append(list, b)
		}
		b.Rows = append(b.Rows, t)
	}

	var tabs []fpTab
	for _, f := range fpFilters {
		tabs = append(tabs, fpTab{f.Label, fpLink(f.ID, text, 1), counts[f.ID], f.ID == show})
	}
	data := map[string]any{"Nav": "banks", "T": totals, "Asked": asked, "Tabs": tabs, "Show": show, "Q": text,
		"Clear": fpLink(show, "", 1), "Banks": list, "Total": total, "Pages": pages, "Page": page,
		"First": min(total, first+1), "Last": first + len(rows), "Newer": "", "Older": ""}
	if page > 1 {
		data["Newer"] = fpLink(show, text, page-1)
	}
	if page < pages {
		data["Older"] = fpLink(show, text, page+1)
	}
	return "from-phones", data, nil
}
