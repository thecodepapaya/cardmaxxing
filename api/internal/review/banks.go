package review

// Banks: a read-only page over everything the catalog knows about each bank of
// the registry (server-interfaces.md 3.5): its listing pages and whether they
// answer, its cards by state, senders, templates and benefit rules. A fixed
// number of queries, whatever the number of banks.

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"slices"
	"strings"
	"time"
)

// Listing page states, worst news last. They are worked out from the `sources`
// row, which has no such column.
const (
	pageRead    = "read"    // discover has read it
	pageUnread  = "unread"  // fetched, not read yet
	pageNever   = "never"   // not requested yet
	pageWaits   = "waits"   // never read; refused us, and waits for the monthly night with ScrapingBee
	pageFailing = "failing" // the last request failed; tried again another night
	pageRefused = "refused" // blocked after six failures in a row, or robots.txt
	pageRender  = "render"  // the page is empty without a browser
	pageOff     = "off"     // switched off
)

var pageStateLabels = map[string]string{pageRead: "read", pageUnread: "fetched, not read yet", pageNever: "not fetched yet",
	pageWaits:   "waits for the monthly ScrapingBee night",
	pageFailing: "last fetch failed", pageRefused: "refuses us", pageRender: "needs a full browser", pageOff: "switched off"}

type listingPage struct {
	URL         string
	State       string
	Step        string     // the fetch step that last read it (sources.fetch_step)
	LastFetched *time.Time // the last time it answered
	Error       *string    // of the latest failed fetch, while it fails
}

// Label is the page's state in words, and whether its site only answers ScrapingBee.
func (p listingPage) Label() string {
	label := pageStateLabels[p.State]
	if (p.State == pageRead || p.State == pageUnread) && strings.HasPrefix(p.Step, "scrapingbee") {
		label += ", through ScrapingBee"
	}
	return label
}

func listingState(active bool, fetchState string, fetched *time.Time, failures int, read, waits bool) string {
	switch {
	case fetchState == "blocked" || fetchState == "disallowed":
		return pageRefused
	case !active:
		return pageOff
	case fetchState == "needs_render":
		return pageRender
	case failures > 0:
		return pageFailing
	case fetched == nil && waits:
		return pageWaits
	case fetched == nil:
		return pageNever
	case !read:
		return pageUnread
	}
	return pageRead
}

// sitemapState is what is known of the bank's sitemap (decisions.md P47), kept apart
// from its listing pages: one of its pages is one card's, and most are tied to a card.
type sitemapState struct {
	Result *string // of the last walk; nil when there was none
	Off    bool    // switched off for this bank (db/seeds/issuers/sitemaps.json)
	Pages  int     // card pages the last walk found
	ToRead int     // pages of it that are no card's yet and wait to be read
}

// Label says it in a few words, "" before the first walk.
func (s sitemapState) Label() string {
	switch {
	case s.Off:
		return "sitemap not used"
	case s.Result == nil:
		return ""
	case *s.Result == "none":
		return "no sitemap"
	case strings.HasPrefix(*s.Result, "failed"):
		return "sitemap could not be read"
	}
	label := fmt.Sprintf("sitemap: %d card pages", s.Pages)
	if s.Pages == 1 {
		label = "sitemap: 1 card page"
	}
	if s.ToRead > 0 {
		label += fmt.Sprintf(", %d to read", s.ToRead)
	}
	return label
}

type bankCard struct {
	ID, Name, Kind string
	Network, URL   *string
	State          string // listed, waiting, confirmed or rejected
	NoTerms        bool   // waits and is on hold: no terms or benefits page of it was read
	Discontinued   bool
	Waits          bool // a decision is open on it, also for a listed card
}

type bankRow struct {
	ID, Name                                     string
	Website, Type                                *string
	Pages                                        []listingPage
	Sitemap                                      sitemapState
	Cards                                        []bankCard
	Listed, Waiting, Confirmed, Rejected         int
	WithNetwork, NoNetwork                       int // of the cards not rejected
	Senders, ActiveTemplates, CandidateTemplates int
	ListedWaiting                                int // counted both as listed and as waiting
	NoTerms                                      int // of the waiting: on hold, no terms or benefits page read
	Rules, SnapshotCards                         int
	LoungeRules                                  int // of the rules: lounge visits, shown on /lounges
	InSnapshot, Open                             bool
	BankWaits                                    bool // the bank itself waits for a decision
}

var issuerTypeLabels = map[string]string{"public": "public sector bank", "private": "private bank", "foreign": "foreign bank",
	"small_finance": "small finance bank", "payments": "payments bank", "nbfc": "card company (NBFC)",
	"cooperative": "co-operative bank", "rrb": "regional rural bank"}

// Kind is the kind of institution, "" when the registry does not say.
func (b *bankRow) Kind() string {
	if b.Type == nil {
		return ""
	}
	return issuerTypeLabels[*b.Type]
}

// PageCounts are the bank's listing pages by state, e.g. "2 read".
func (b *bankRow) PageCounts() []pageCount {
	var out []pageCount
	for _, st := range []string{pageRead, pageUnread, pageNever, pageWaits, pageFailing, pageRefused, pageRender, pageOff} {
		n := 0
		for _, p := range b.Pages {
			if p.State == st {
				n++
			}
		}
		if n > 0 {
			out = append(out, pageCount{n, st, pageStateLabels[st]})
		}
	}
	return out
}

type pageCount struct {
	N            int
	State, Label string
}

// WhyNoCards says why the bank has no card at all, or "" when it has one.
func (b *bankRow) WhyNoCards() string {
	if len(b.Cards) > 0 {
		return ""
	}
	if b.Sitemap.ToRead > 0 {
		return "Card pages from its sitemap were not read yet."
	}
	if len(b.Pages) == 0 {
		return "No listing page is known for this bank."
	}
	has := map[string]bool{}
	for _, p := range b.Pages {
		has[p.State] = true
	}
	for _, x := range []struct{ state, why string }{
		{pageRead, "Its page was read and no card was found on it."},
		{pageUnread, "Its page was fetched but not read yet."},
		{pageNever, "Its page was not fetched yet."},
		{pageWaits, "Its page refused us and waits for the monthly ScrapingBee night."},
		{pageFailing, "The last fetch of its page failed. It is tried again."},
		{pageRefused, "Its site refuses us."},
		{pageRender, "Its page shows no cards without a full browser."},
	} {
		if has[x.state] {
			return x.why
		}
	}
	return "Its listing pages are switched off."
}

// bankTotals are the figures at the top of the page.
type bankTotals struct {
	Banks, BanksInSnapshot, SnapshotCards int
	Listed, Waiting, Confirmed, Rejected  int
	ListedWaiting, BanksWaiting, NoTerms  int
	PagesAnswering, PagesRefusing         int
	PagesRender, PagesNever, PagesOff     int
	PagesWaiting                          int
	SendersActive, SendersUnverified      int
	TemplatesActive, TemplatesCandidate   int
	Rules, LoungesConfirmed               int
	SnapshotVersion                       *int64
	SnapshotAt, RunDate, RunStarted       *time.Time
	RunStatus                             *string
}

var bankSorts = []option{{"attention", "Needs attention first"}, {"name", "Name"}, {"cards", "Most cards"}}

func (s *server) banks(r *http.Request) (string, any, error) {
	ctx := r.Context()
	q := r.URL.Query()
	sort := q.Get("sort")
	if sort == "" {
		sort = bankSorts[0].ID
	}
	if !slices.ContainsFunc(bankSorts, func(o option) bool { return o.ID == sort }) {
		return "", nil, badRequest("sort must be attention, name or cards")
	}
	var t bankTotals
	banks, byID, err := s.bankRows(ctx)
	if err != nil {
		return "", nil, err
	}
	if err := s.bankPages(ctx, byID); err != nil {
		return "", nil, err
	}
	if err := s.bankCards(ctx, byID); err != nil {
		return "", nil, err
	}
	if err := s.bankSnapshot(ctx, byID, &t); err != nil {
		return "", nil, err
	}
	if err := s.db.QueryRow(ctx, `
SELECT (SELECT count(*) FROM senders WHERE status = 'active'),
       (SELECT count(*) FROM senders WHERE status = 'unverified'),
       (SELECT count(*) FROM sms_templates WHERE status = 'active'),
       (SELECT count(*) FROM sms_templates WHERE status = 'candidate'),
       (SELECT count(*) FROM extracted_facts WHERE entity_type = 'benefit_rule' AND field = 'rule' AND status = 'published'),
       (SELECT count(*) FROM programme_lounges pl JOIN lounges l ON l.id = pl.lounge_id
        WHERE pl.fact_id IS NULL AND pl.owner_decision = 'confirmed' AND l.status = 'active')`).
		Scan(&t.SendersActive, &t.SendersUnverified, &t.TemplatesActive, &t.TemplatesCandidate, &t.Rules, &t.LoungesConfirmed); err != nil {
		return "", nil, err
	}
	if err := s.db.QueryRow(ctx, `SELECT run_date, status, started_at FROM pipeline_runs ORDER BY run_date DESC LIMIT 1`).
		Scan(&t.RunDate, &t.RunStatus, &t.RunStarted); err != nil && !noRows(err) {
		return "", nil, err
	}
	fromPhones, err := s.fromPhonesTotals(ctx)
	if err != nil {
		return "", nil, err
	}
	t.Banks = len(banks)
	for _, b := range banks {
		b.Open = b.ID == q.Get("open")
		t.Listed += b.Listed
		t.Waiting += b.Waiting
		t.Confirmed += b.Confirmed
		t.Rejected += b.Rejected
		t.ListedWaiting += b.ListedWaiting
		t.NoTerms += b.NoTerms
		if b.BankWaits {
			t.BanksWaiting++
		}
		for _, p := range b.Pages {
			switch p.State {
			case pageRead, pageUnread:
				t.PagesAnswering++
			case pageFailing, pageRefused:
				t.PagesRefusing++
			case pageRender:
				t.PagesRender++
			case pageNever:
				t.PagesNever++
			case pageWaits:
				t.PagesWaiting++
			case pageOff:
				t.PagesOff++
			}
		}
	}
	// The query returns them by name, and the sorts are stable.
	switch sort {
	case "attention":
		rank := func(b *bankRow) int {
			switch {
			case b.Waiting > 0 || b.BankWaits:
				return 0
			case len(b.Cards) == 0:
				return 1
			}
			return 2
		}
		slices.SortStableFunc(banks, func(a, b *bankRow) int {
			if d := rank(a) - rank(b); d != 0 {
				return d
			}
			return b.Waiting - a.Waiting
		})
	case "cards":
		slices.SortStableFunc(banks, func(a, b *bankRow) int { return len(b.Cards) - len(a.Cards) })
	}
	text, words := searchText(q.Get("q"))
	if text != "" {
		banks = slices.DeleteFunc(banks, func(b *bankRow) bool { return !b.find(words) })
	}
	return "banks", map[string]any{"Nav": "banks", "T": t, "Banks": banks, "Sort": sort, "Sorts": bankSorts,
		"FromPhones": fromPhones, "Q": text}, nil
}

// find reports whether the search is about the bank or one of its cards; when
// it takes a card to say so, the bank is opened to show it.
func (b *bankRow) find(words []string) bool {
	site := ""
	if b.Website != nil {
		site = *b.Website
	}
	if matches(words, b.Name, b.ID, site) {
		return true
	}
	if slices.ContainsFunc(b.Cards, func(c bankCard) bool { return matches(words, c.Name, c.ID, b.Name, b.ID) }) {
		b.Open = true
		return true
	}
	return false
}

// bankRows loads every issuer with the counts one join each can give.
func (s *server) bankRows(ctx context.Context) ([]*bankRow, map[string]*bankRow, error) {
	rows, err := s.db.Query(ctx, `
SELECT i.id, i.name, i.website, i.issuer_type, coalesce(sn.n, 0), coalesce(tp.active, 0), coalesce(tp.candidate, 0),
       coalesce(br.n, 0), coalesce(br.lounges, 0), w.id IS NOT NULL,
       sm.result, coalesce(sm.rules ? 'off', false), coalesce(sm.card_pages, 0), coalesce(sp.n, 0)
FROM issuers i
LEFT JOIN issuer_sitemaps sm ON sm.issuer_id = i.id
LEFT JOIN (SELECT issuer_id, count(*) n FROM sources WHERE role = 'sitemap' AND active GROUP BY 1) sp ON sp.issuer_id = i.id
LEFT JOIN (SELECT issuer_id, count(*) n FROM senders WHERE status = 'active' GROUP BY 1) sn ON sn.issuer_id = i.id
LEFT JOIN (SELECT s.issuer_id, count(DISTINCT t.id) FILTER (WHERE t.status = 'active') active,
                  count(DISTINCT t.id) FILTER (WHERE t.status = 'candidate') candidate
           FROM sms_templates t CROSS JOIN LATERAL unnest(t.senders) x(sender) JOIN senders s ON s.id = x.sender
           GROUP BY 1) tp ON tp.issuer_id = i.id
LEFT JOIN (SELECT p.issuer_id, count(*) n,
                  count(DISTINCT (p.id, f.entity_id)) FILTER (WHERE f.value->>'benefit_type' = ANY($1)) lounges
           FROM extracted_facts f JOIN card_products p ON p.id = f.value->>'product_id'
           WHERE f.entity_type = 'benefit_rule' AND f.field = 'rule' AND f.status = 'published' GROUP BY 1) br ON br.issuer_id = i.id
LEFT JOIN (`+discoveredWaitingSQL+`) w(kind, id) ON w.kind = 'issuer' AND w.id = i.id
ORDER BY i.name, i.id`, loungeRuleTypes)
	if err != nil {
		return nil, nil, err
	}
	defer rows.Close()
	var out []*bankRow
	byID := map[string]*bankRow{}
	for rows.Next() {
		var b bankRow
		if err := rows.Scan(&b.ID, &b.Name, &b.Website, &b.Type, &b.Senders, &b.ActiveTemplates, &b.CandidateTemplates,
			&b.Rules, &b.LoungeRules, &b.BankWaits, &b.Sitemap.Result, &b.Sitemap.Off, &b.Sitemap.Pages, &b.Sitemap.ToRead); err != nil {
			return nil, nil, err
		}
		out = append(out, &b)
		byID[b.ID] = &b
	}
	return out, byID, rows.Err()
}

func (s *server) bankPages(ctx context.Context, banks map[string]*bankRow) error {
	rows, err := s.db.Query(ctx, `
SELECT s.issuer_id, s.url, s.active, s.fetch_state, s.fetch_step, s.last_fetched_at, s.consecutive_errors,
       s.discovered_text_sha256 IS NOT NULL, e.error,
       EXISTS (SELECT 1 FROM source_fetches w WHERE w.source_id = s.id AND w.fetch_step = 'waits_paid'
               AND w.fetched_at > coalesce(s.last_fetched_at, '-infinity'))
FROM sources s
LEFT JOIN LATERAL (SELECT f.error FROM source_fetches f WHERE f.source_id = s.id AND f.outcome = 'error'
                   ORDER BY f.fetched_at DESC, f.id DESC LIMIT 1) e ON s.consecutive_errors > 0 OR s.fetch_state = 'blocked'
WHERE s.role = 'index' ORDER BY s.url`)
	if err != nil {
		return err
	}
	defer rows.Close()
	for rows.Next() {
		var p listingPage
		var issuer, fetchState string
		var active, read, waits bool
		var failures int
		if err := rows.Scan(&issuer, &p.URL, &active, &fetchState, &p.Step, &p.LastFetched, &failures, &read, &p.Error, &waits); err != nil {
			return err
		}
		p.State = listingState(active, fetchState, p.LastFetched, failures, read, waits)
		if p.Error != nil {
			c := clip(*p.Error, 200)
			p.Error = &c
		}
		if b := banks[issuer]; b != nil {
			b.Pages = append(b.Pages, p)
		}
	}
	return rows.Err()
}

func (s *server) bankCards(ctx context.Context, banks map[string]*bankRow) error {
	sources, err := s.cardSources(ctx, s.db, nil)
	if err != nil {
		return err
	}
	rows, err := s.db.Query(ctx, `
SELECT p.issuer_id, p.id, p.name, p.card_kind, p.network, p.product_url, p.lifecycle, p.status = 'discontinued', w.id IS NOT NULL
FROM card_products p
LEFT JOIN (`+discoveredWaitingSQL+`) w(kind, id) ON w.kind = 'card_product' AND w.id = p.id
ORDER BY p.name, p.id`)
	if err != nil {
		return err
	}
	defer rows.Close()
	for rows.Next() {
		var c bankCard
		var issuer, lifecycle string
		if err := rows.Scan(&issuer, &c.ID, &c.Name, &c.Kind, &c.Network, &c.URL, &lifecycle, &c.Discontinued, &c.Waits); err != nil {
			return err
		}
		b := banks[issuer]
		if b == nil {
			continue
		}
		switch {
		case lifecycle == "rejected":
			c.State = "rejected"
			b.Rejected++
		case lifecycle == "listed":
			c.State = "listed"
			b.Listed++
		case c.Waits:
			c.State = "waiting"
		default:
			c.State = "confirmed"
			b.Confirmed++
		}
		if c.Waits {
			b.Waiting++
			if c.NoTerms = noTerms(lifecycle, sources[c.ID]); c.NoTerms {
				b.NoTerms++
			}
			if c.State == "listed" {
				b.ListedWaiting++
			}
		}
		if c.State != "rejected" {
			if c.Network == nil {
				b.NoNetwork++
			} else {
				b.WithNetwork++
			}
		}
		b.Cards = append(b.Cards, c)
	}
	return rows.Err()
}

// bankSnapshot reads from the latest snapshot itself which banks and cards phones have.
func (s *server) bankSnapshot(ctx context.Context, banks map[string]*bankRow, t *bankTotals) error {
	var content []byte
	err := s.db.QueryRow(ctx, `SELECT version, created_at, content FROM catalog_snapshots ORDER BY version DESC LIMIT 1`).
		Scan(&t.SnapshotVersion, &t.SnapshotAt, &content)
	if noRows(err) {
		return nil
	}
	if err != nil {
		return err
	}
	var doc struct {
		Issuers  []struct{ ID string }
		Products []struct {
			IssuerID string `json:"issuer_id"`
		}
	}
	if err := json.Unmarshal(content, &doc); err != nil {
		return fmt.Errorf("snapshot %d: %w", *t.SnapshotVersion, err)
	}
	for _, i := range doc.Issuers {
		if b := banks[i.ID]; b != nil {
			b.InSnapshot = true
		}
	}
	withCard := map[string]bool{}
	for _, p := range doc.Products {
		withCard[p.IssuerID] = true
		if b := banks[p.IssuerID]; b != nil {
			b.SnapshotCards++
		}
	}
	t.SnapshotCards, t.BanksInSnapshot = len(doc.Products), len(withCard)
	return nil
}

// shortURL is a link's text: the address without its scheme and "www.", clipped.
func shortURL(u string) string {
	_, rest, ok := strings.Cut(u, "://")
	if !ok {
		rest = u
	}
	return clip(strings.TrimSuffix(strings.TrimPrefix(rest, "www."), "/"), 60)
}
