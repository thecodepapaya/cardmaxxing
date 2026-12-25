package review

// /lounges (lounges-and-benefits.md section 6): which lists of lounges there are, with
// where each was read and what the owner has decided; which list each card's lounge
// visits are spent at; and what is missing. The pages here only read; the actions are in
// lounge_decisions.go.

import (
	"context"
	"encoding/json"
	"net/http"
	"slices"
	"strconv"
	"strings"
	"time"
)

// room is one lounge on one list (a programme_lounges row).
type room struct {
	ID                               int64
	LoungeID, Name, Kind, Code, City string
	Terminal, Zone                   *string
	From, To                         *time.Time
	FactID                           *int64
	Decision                         *string
	DecidedAt, Missing               *time.Time
	Quote, SourceURL                 *string
	State                            string // confirmed, document, waiting, rejected or closed
	list                             string
	live                             bool // in force today and citable
}

// section is the heading a room stands under. Every airport lounge has a zone and no other (database).
func (x *room) section() string {
	switch {
	case x.Kind != "airport":
		return "Railway"
	case *x.Zone == "both":
		return "Domestic and international"
	}
	return strings.ToUpper((*x.Zone)[:1]) + (*x.Zone)[1:]
}

var roomSections = []string{"Domestic", "International", "Domestic and international", "Railway"}

// Label names the lounge outside a table: "Mumbai BOM T2: Adani Lounge".
func (x *room) Label() string { return roomLabel(x.City, x.Code, x.Terminal, x.Name) }

func roomLabel(city, code string, terminal *string, name string) string {
	if terminal != nil {
		code += " " + *terminal
	}
	return city + " " + code + ": " + name
}

// onPhones is what the data pack takes (scraper/pack/lounges.py), but for its table of places.
func (x *room) onPhones() bool { return x.live && (x.State == "confirmed" || x.State == "document") }

// opens reports whether a link of a rule of this type, with these zones, covers the room
// (lounges-and-benefits.md section 8).
func (x *room) opens(benefitType string, zones, except []string) bool {
	if benefitType == "lounge_guest_visit" || (benefitType == "railway_lounge") != (x.Kind != "airport") ||
		slices.Contains(except, x.LoungeID) {
		return false
	}
	if len(zones) == 0 {
		return true
	}
	return slices.Contains(zones, *x.Zone) ||
		*x.Zone == "both" && (slices.Contains(zones, "domestic") || slices.Contains(zones, "international"))
}

type listSource struct {
	URL, Kind string
	ReadAt    *time.Time
}

type loungeListRow struct {
	ID, Name, Publisher, Lifecycle                    string
	Issuer, Label                                     *string
	Sources                                           []listSource
	Domestic, International, Railway                  int
	Total, Waiting, Confirmed, Rejected, Cited, Alone int // Alone: waiting or confirmed with nothing to cite
	Cards                                             int
	rooms                                             []*room
}

// Undo reports whether the owner has decided anything on the list.
func (l *loungeListRow) Undo() bool { return l.Confirmed+l.Rejected > 0 }

var networkNames = map[string]string{"visa": "Visa", "mastercard": "Mastercard", "rupay": "RuPay", "diners": "Diners Club",
	"amex": "American Express", "aggregator": "Lounge programmes", "issuer": "Banks"}

// loadLists reads every list with its rooms, or one when id is given, by publisher and name.
func (s *server) loadLists(ctx context.Context, id string) ([]*loungeListRow, error) {
	rows, err := s.db.Query(ctx, `
SELECT g.id, g.name, coalesce(i.name, g.operator), g.lifecycle, g.issuer_id, g.label,
       (SELECT count(DISTINCT c.card_product_id) FROM card_programmes c
         WHERE c.programme_id = g.id AND c.owner_decision IS DISTINCT FROM 'rejected')
FROM lounge_programmes g LEFT JOIN issuers i ON i.id = g.issuer_id
WHERE $1 = '' OR g.id = $1`, id)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []*loungeListRow
	byID := map[string]*loungeListRow{}
	for rows.Next() {
		l := &loungeListRow{}
		if err := rows.Scan(&l.ID, &l.Name, &l.Publisher, &l.Lifecycle, &l.Issuer, &l.Label, &l.Cards); err != nil {
			return nil, err
		}
		if l.Label != nil && saidBy(l.Name, *l.Label) {
			l.Label = nil // its name says it
		}
		if n, ok := networkNames[l.Publisher]; ok {
			l.Publisher = n
		}
		out = append(out, l)
		byID[l.ID] = l
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}
	slices.SortFunc(out, func(a, b *loungeListRow) int {
		return strings.Compare(strings.ToLower(a.Publisher+"\t"+a.Name+"\t"+a.ID), strings.ToLower(b.Publisher+"\t"+b.Name+"\t"+b.ID))
	})
	rooms, err := s.loadRooms(ctx, id)
	if err != nil {
		return nil, err
	}
	for _, x := range rooms {
		byID[x.list].add(x)
	}
	return out, s.loadListSources(ctx, id, byID)
}

// saidBy reports whether every word of the label is in the name already.
func saidBy(name, label string) bool {
	words := func(s string) []string {
		out := strings.FieldsFunc(strings.ToLower(s), func(c rune) bool { return c == ' ' || c == ',' || c == ':' })
		for i := range out {
			out[i] = strings.TrimSuffix(out[i], "s")
		}
		return out
	}
	have := words(name)
	return !slices.ContainsFunc(words(label), func(w string) bool { return !slices.Contains(have, w) })
}

func (l *loungeListRow) add(x *room) {
	l.rooms = append(l.rooms, x)
	if x.State == "closed" {
		return
	}
	l.Total++
	switch x.State {
	case "waiting":
		l.Waiting++
	case "confirmed":
		l.Confirmed++
	case "rejected":
		l.Rejected++
	default:
		l.Cited++
	}
	if x.Quote == nil && x.State != "rejected" {
		l.Alone++
	}
	switch x.section() {
	case "Railway":
		l.Railway++
	case "Domestic":
		l.Domestic++
	case "International":
		l.International++
	case "Domestic and international":
		l.Domestic++
		l.International++
	}
}

func (s *server) loadRooms(ctx context.Context, list string) ([]*room, error) {
	rows, err := s.db.Query(ctx, `
SELECT pl.programme_id, pl.id, l.id, l.name, l.kind, l.location_code, l.city, l.terminal, l.zone, l.status,
       pl.effective_from, pl.effective_to, pl.fact_id, pl.owner_decision, pl.owner_decided_at, pl.missing_since,
       coalesce(f.citation_quote, sc.raw_name), coalesce(fs.url, sc.url),
       (pl.effective_from IS NULL OR pl.effective_from <= $2::date) AND (pl.effective_to IS NULL OR pl.effective_to > $2::date)
         AND (f.status = 'published' OR (pl.fact_id IS NULL AND sc.url IS NOT NULL))
FROM programme_lounges pl
JOIN lounges l ON l.id = pl.lounge_id
LEFT JOIN extracted_facts f ON f.id = pl.fact_id
LEFT JOIN sources fs ON fs.id = f.source_id
LEFT JOIN LATERAL (
    SELECT a.raw_name, s.url FROM lounge_aliases a
    JOIN sources s ON s.id = a.source_id
    JOIN seed_documents d ON d.source_id = a.source_id
    WHERE pl.fact_id IS NULL AND a.lounge_id = pl.lounge_id AND a.programme_id = pl.programme_id AND s.tier BETWEEN 1 AND 3
    ORDER BY s.tier, d.retrieved_at DESC, a.source_id, a.id LIMIT 1) sc ON true
WHERE $1 = '' OR pl.programme_id = $1
ORDER BY l.city, l.location_code, l.terminal NULLS LAST, l.name, pl.id`, list, s.night())
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []*room
	for rows.Next() {
		x := &room{}
		var status string
		var live *bool
		if err := rows.Scan(&x.list, &x.ID, &x.LoungeID, &x.Name, &x.Kind, &x.Code, &x.City, &x.Terminal, &x.Zone, &status,
			&x.From, &x.To, &x.FactID, &x.Decision, &x.DecidedAt, &x.Missing, &x.Quote, &x.SourceURL, &live); err != nil {
			return nil, err
		}
		x.live = live != nil && *live
		switch {
		case status != "active":
			x.State = "closed"
		case x.Decision != nil:
			x.State = *x.Decision
		case x.FactID != nil:
			x.State = "document"
		default:
			x.State = "waiting"
		}
		out = append(out, x)
	}
	return out, rows.Err()
}

// loadListSources adds the pages and documents each list was read from, the best tier first.
func (s *server) loadListSources(ctx context.Context, id string, byID map[string]*loungeListRow) error {
	rows, err := s.db.Query(ctx, `
WITH used AS (
    SELECT programme_id, source_id FROM lounge_aliases WHERE programme_id IS NOT NULL
    UNION SELECT programme_id, id FROM sources WHERE programme_id IS NOT NULL
    UNION SELECT pl.programme_id, f.source_id FROM programme_lounges pl JOIN extracted_facts f ON f.id = pl.fact_id)
SELECT u.programme_id, s.url, s.tier, s.source_type, host.bank, greatest(d.retrieved_at,
       (SELECT max(sf.fetched_at) FROM source_fetches sf WHERE sf.source_id = s.id AND sf.document_sha256 IS NOT NULL))
FROM used u JOIN sources s ON s.id = u.source_id
LEFT JOIN seed_documents d ON d.source_id = s.id
LEFT JOIN LATERAL (
    SELECT i.name AS bank FROM issuers i, unnest(i.domains) dom
    WHERE '.' || split_part(split_part(s.url, '://', 2), '/', 1) LIKE '%.' || dom ORDER BY i.id LIMIT 1) host ON s.tier = 3
WHERE s.tier BETWEEN 1 AND 3 AND ($1 = '' OR u.programme_id = $1)
ORDER BY u.programme_id, s.tier, s.id`, id)
	if err != nil {
		return err
	}
	defer rows.Close()
	for rows.Next() {
		var list, sourceType string
		var tier int
		var bank *string
		var src listSource
		if err := rows.Scan(&list, &src.URL, &tier, &sourceType, &bank, &src.ReadAt); err != nil {
			return err
		}
		l := byID[list]
		if l == nil {
			continue
		}
		switch {
		case tier == 1:
			src.Kind = "Bank document"
		case tier == 2:
			src.Kind = "Bank page"
		case bank != nil:
			src.Kind = *bank + "'s copy of the list"
		case sourceType == "network_page":
			src.Kind = "The network's own list"
		default:
			src.Kind = "The lounge programme's own page"
		}
		l.Sources = append(l.Sources, src)
	}
	return rows.Err()
}

// loungeRule is a card's published lounge benefit.
type loungeRule struct {
	Product, Card, Issuer, Bank, Network string
	Series, Type, Words                  string
	Links                                []*cardLink
}

// Value names the rule in forms.
func (u *loungeRule) Value() string { return u.Product + "|" + u.Series }

// Choose is the form that gives the rule a list.
func (u *loungeRule) Choose() string { return linkFormPath(ruleRef{u.Product, u.Series}, "") }

// Linked reports whether some list is set and not rejected.
func (u *loungeRule) Linked() bool {
	return slices.ContainsFunc(u.Links, func(l *cardLink) bool { return l.State != "rejected" })
}

// cardLink is one card_programmes row.
type cardLink struct {
	ID                          int64
	Product, Card, Issuer, Bank string
	List, ListName, ListState   string
	Series                      string
	Zones, Except, ExceptNames  []string
	FactID                      *int64
	Quote                       *string
	Decision                    *string
	DecidedAt                   *time.Time
	State                       string // confirmed, document, waiting or rejected
	Opens, Waiting              int    // lounges on phones now, and those waiting for the owner
	Problem                     string // why the snapshot leaves it out
	Rooms                       bool   // the list has lounges
	Guest                       bool   // guest visits open no lounge by themselves
}

// Change is the form with this link's values.
func (l *cardLink) Change() string { return linkFormPath(ruleRef{l.Product, l.Series}, l.List) }

// Where says in words what the zones allow.
func (l *cardLink) Where() string {
	switch strings.Join(l.Zones, ",") {
	case "":
		return "every lounge on the list"
	case "abroad":
		return "only outside India"
	case "abroad,international":
		return "international lounges, in India and abroad"
	}
	return strings.Join(l.Zones, " and ") + " lounges only"
}

// ruleValue is what a benefit_rule fact says, as far as this page reads it.
type ruleValue struct {
	Quota     *int64  `json:"quota"`
	Unlimited bool    `json:"unlimited"`
	Period    *string `json:"period"`
	Limit     *struct {
		Quota  int64  `json:"quota"`
		Period string `json:"period"`
	} `json:"quota_limit"`
	Gate *struct {
		Paise  int64  `json:"threshold_paise"`
		Over   string `json:"measured_over"`
		Months *int   `json:"months"`
	} `json:"spend_gate"`
}

var ruleKinds = map[string]string{"domestic_airport_lounge": "domestic", "international_airport_lounge": "international",
	"airport_lounge": "airport", "railway_lounge": "railway", "lounge_guest_visit": "guest"}

var periodWords = map[string]string{"calendar_month": "month", "calendar_quarter": "quarter", "calendar_year": "year",
	"card_anniversary_year": "card year", "statement_cycle": "statement"}

// ruleWords is a lounge rule in one line: "2 domestic visits a quarter, after ₹50,000 in the previous quarter".
func ruleWords(benefitType string, value []byte) string {
	var v ruleValue
	if json.Unmarshal(value, &v) != nil {
		return ruleKinds[benefitType] + " visits"
	}
	period := ""
	if v.Period != nil {
		period = periodWords[*v.Period]
	}
	visits := " " + ruleKinds[benefitType] + " visits"
	out := strings.ToUpper(visits[1:2]) + visits[2:]
	switch {
	case v.Unlimited:
		out = "Unlimited" + visits
	case v.Quota != nil:
		if *v.Quota == 1 {
			visits = strings.TrimSuffix(visits, "s")
		}
		out = strconv.FormatInt(*v.Quota, 10) + visits
		if period != "" {
			out += " a " + period
		}
	}
	if v.Limit != nil {
		out += ", at most " + strconv.FormatInt(v.Limit.Quota, 10) + " a " + periodWords[v.Limit.Period]
	}
	if g := v.Gate; g != nil {
		out += ", after " + rupees(g.Paise)
		switch {
		case g.Over == "previous_months" && g.Months != nil:
			out += " in the previous " + strconv.Itoa(*g.Months) + " months"
		case period == "":
		case g.Over == "previous_period":
			out += " in the previous " + period
		default:
			out += " in the same " + period
		}
	}
	return out
}

// rupees prints whole rupees with Indian grouping: ₹1,00,000.
func rupees(paise int64) string {
	d := strconv.FormatInt(paise/100, 10)
	if len(d) > 3 {
		head, tail := d[:len(d)-3], d[len(d)-3:]
		for len(head) > 2 {
			head, tail = head[:len(head)-2], head[len(head)-2:]+","+tail
		}
		d = head + "," + tail
	}
	return "₹" + d
}

// loadRules reads the published lounge rules, one a series, by bank and card.
func (s *server) loadRules(ctx context.Context) ([]*loungeRule, error) {
	rows, err := s.db.Query(ctx, `
SELECT p.id, p.name, i.id, i.name, coalesce(p.network, ''), r.entity_id, r.value->>'benefit_type', r.value
FROM (SELECT DISTINCT ON (value->>'product_id', entity_id) entity_id, value FROM extracted_facts
      WHERE status = 'published' AND entity_type = 'benefit_rule' AND field = 'rule' AND value->>'benefit_type' = ANY($1)
      ORDER BY value->>'product_id', entity_id, id DESC) r
JOIN card_products p ON p.id = r.value->>'product_id'
JOIN issuers i ON i.id = p.issuer_id
ORDER BY lower(i.name), i.id, lower(p.name), p.id, r.entity_id`, loungeRuleTypes)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []*loungeRule
	for rows.Next() {
		u := &loungeRule{}
		var value []byte
		if err := rows.Scan(&u.Product, &u.Card, &u.Issuer, &u.Bank, &u.Network, &u.Series, &u.Type, &value); err != nil {
			return nil, err
		}
		u.Words = ruleWords(u.Type, value)
		out = append(out, u)
	}
	return out, rows.Err()
}

// loadLinks reads the card links, puts each at its rule and counts what it opens. The
// second result are those whose rule is not published.
func (s *server) loadLinks(ctx context.Context, rules []*loungeRule, lists []*loungeListRow) (all, noRule []*cardLink, err error) {
	rows, err := s.db.Query(ctx, `
SELECT c.id, p.id, p.name, i.id, i.name, g.id, g.name, g.lifecycle, coalesce(c.rule_series, ''), c.zones, c.except_lounges,
       c.fact_id, f.citation_quote, c.owner_decision, c.owner_decided_at
FROM card_programmes c
JOIN card_products p ON p.id = c.card_product_id JOIN issuers i ON i.id = p.issuer_id
JOIN lounge_programmes g ON g.id = c.programme_id
LEFT JOIN extracted_facts f ON f.id = c.fact_id
ORDER BY lower(i.name), i.id, lower(p.name), p.id, c.rule_series, g.name, c.id`)
	if err != nil {
		return nil, nil, err
	}
	defer rows.Close()
	byRule := map[string]*loungeRule{}
	for _, u := range rules {
		byRule[u.Value()] = u
	}
	byList := map[string]*loungeListRow{}
	for _, l := range lists {
		byList[l.ID] = l
	}
	for rows.Next() {
		l := &cardLink{}
		if err := rows.Scan(&l.ID, &l.Product, &l.Card, &l.Issuer, &l.Bank, &l.List, &l.ListName, &l.ListState, &l.Series,
			&l.Zones, &l.Except, &l.FactID, &l.Quote, &l.Decision, &l.DecidedAt); err != nil {
			return nil, nil, err
		}
		switch {
		case l.Decision != nil:
			l.State = *l.Decision
		case l.FactID != nil:
			l.State = "document"
		default:
			l.State = "waiting"
		}
		u := byRule[l.Product+"|"+l.Series]
		benefitType := ""
		if u != nil {
			benefitType = u.Type
			u.Links = append(u.Links, l)
			l.Problem = zonesProblem(u.Type, l.Zones)
			l.Guest = u.Type == "lounge_guest_visit"
		} else {
			noRule = append(noRule, l)
			l.Problem = "its lounge rule is not published"
		}
		if l.ListState != "listed" {
			l.Problem = "the list is not confirmed"
		}
		if list := byList[l.List]; list != nil {
			l.Rooms = list.Total > 0
			for _, x := range list.rooms {
				switch {
				case slices.Contains(l.Except, x.LoungeID):
					l.ExceptNames = append(l.ExceptNames, x.Label())
				case benefitType == "" || !x.opens(benefitType, l.Zones, l.Except):
				case x.onPhones():
					l.Opens++
				case x.State == "waiting":
					l.Waiting++
				}
			}
		}
		all = append(all, l)
	}
	return all, noRule, rows.Err()
}

// loungeBank is one bank's cards with a lounge rule.
type loungeBank struct {
	ID, Name string
	Open     bool
	NoList   int
	Rules    []*loungeRule
}

type loungeGap struct {
	ID, Title, Why string
	Rules          []*loungeRule
	Lists          []*loungeListRow
	Links          []*cardLink
	Rooms          []*gapRoom
}

type gapRoom struct {
	*room
	List, ListName string
}

// N is how many rows the gap has.
func (g loungeGap) N() int { return len(g.Rules) + len(g.Lists) + len(g.Links) + len(g.Rooms) }

func (s *server) lounges(r *http.Request) (string, any, error) {
	ctx := r.Context()
	show := r.URL.Query().Get("show")
	if show == "" {
		show = "lists"
	}
	if !slices.Contains([]string{"lists", "cards", "gaps"}, show) {
		return "", nil, badRequest("show is lists, cards or gaps")
	}
	lists, err := s.loadLists(ctx, "")
	if err != nil {
		return "", nil, err
	}
	rules, err := s.loadRules(ctx)
	if err != nil {
		return "", nil, err
	}
	links, noRule, err := s.loadLinks(ctx, rules, lists)
	if err != nil {
		return "", nil, err
	}
	gaps, missing := loungeGaps(lists, rules, links), 0
	for _, g := range gaps {
		missing += g.N()
	}
	banks := cardBanks(rules, r.URL.Query().Get("open"))
	return "lounges", map[string]any{
		"Nav": "lounges", "Msg": r.URL.Query().Get("msg"), "Show": show, "Lists": lists, "T": loungeTotals(lists, rules),
		"Banks": banks, "NoRule": noRule, "Gaps": gaps, "Missing": missing,
	}, nil
}

type loungeSums struct {
	Lists, Rooms, Domestic, International, Railway int // different lounges, however many lists name them
	OnPhones, Waiting, Rejected                    int // entries: a lounge on a list
	Rules, Linked                                  int
}

func loungeTotals(lists []*loungeListRow, rules []*loungeRule) loungeSums {
	t := loungeSums{Rules: len(rules)}
	seen := map[string]bool{}
	for _, l := range lists {
		if l.Total > 0 {
			t.Lists++
		}
		t.OnPhones += l.Confirmed + l.Cited
		t.Waiting += l.Waiting
		t.Rejected += l.Rejected
		for _, x := range l.rooms {
			if seen[x.LoungeID] || x.State == "closed" {
				continue
			}
			seen[x.LoungeID] = true
			t.Rooms++
			switch x.section() {
			case "Railway":
				t.Railway++
			case "Domestic":
				t.Domestic++
			case "International":
				t.International++
			}
		}
	}
	for _, u := range rules {
		if u.Linked() {
			t.Linked++
		}
	}
	return t
}

func cardBanks(rules []*loungeRule, open string) []*loungeBank {
	var out []*loungeBank
	for _, u := range rules {
		if len(out) == 0 || out[len(out)-1].ID != u.Issuer {
			out = append(out, &loungeBank{ID: u.Issuer, Name: u.Bank, Open: u.Issuer == open})
		}
		b := out[len(out)-1]
		b.Rules = append(b.Rules, u)
		if !u.Linked() {
			b.NoList++
		}
	}
	if len(out) == 1 {
		out[0].Open = true
	}
	return out
}

// loungeGaps is what keeps a card from showing its lounges; only gaps with rows.
func loungeGaps(lists []*loungeListRow, rules []*loungeRule, links []*cardLink) []loungeGap {
	noList := loungeGap{ID: "no-list", Title: "Cards with visits and no list", Why: "The app shows how many visits are left, but not where. Give each its list."}
	left := loungeGap{ID: "left-out", Title: "Links that do not reach phones", Why: "The nightly snapshot leaves these out until the reason is gone."}
	none := loungeGap{ID: "opens-none", Title: "Links that open no lounge yet", Why: "The card has a list, but none of the lounges it would open is confirmed."}
	empty := loungeGap{ID: "empty", Title: "Lists with no lounges", Why: "Their publisher's list could not be read, or none was found. A card linked to one shows its visits and the publisher's own page."}
	unused := loungeGap{ID: "unused", Title: "Lists no card uses", Why: "Link the cards they belong to. A list alone shows nothing to anyone."}
	gone := loungeGap{ID: "gone", Title: "Lounges their list no longer names", Why: "You confirmed them, and a later reading of the list did not find them. Reject the ones that are gone."}
	alone := loungeGap{ID: "no-source", Title: "Lounges with nothing to cite", Why: "No stored document names them, so they do not reach phones even when confirmed."}
	for _, u := range rules {
		if !u.Linked() && u.Type != "lounge_guest_visit" {
			noList.Rules = append(noList.Rules, u)
		}
	}
	for _, l := range links {
		switch {
		case l.State == "rejected":
		case l.Problem != "":
			left.Links = append(left.Links, l)
		case l.Rooms && l.Opens == 0 && !l.Guest && !slices.Equal(l.Zones, []string{"abroad"}):
			none.Links = append(none.Links, l)
		}
	}
	for _, l := range lists {
		switch {
		case l.Total == 0:
			empty.Lists = append(empty.Lists, l)
		case l.Cards == 0:
			unused.Lists = append(unused.Lists, l)
		}
		for _, x := range l.rooms {
			g := &gapRoom{x, l.ID, l.Name}
			switch {
			case x.State == "closed" || x.State == "rejected":
			case x.Missing != nil:
				gone.Rooms = append(gone.Rooms, g)
			case x.Quote == nil:
				alone.Rooms = append(alone.Rooms, g)
			}
		}
	}
	var out []loungeGap
	for _, g := range []loungeGap{noList, none, left, gone, alone, empty, unused} {
		if g.N() > 0 {
			out = append(out, g)
		}
	}
	return out
}

type roomSection struct {
	ID, Name string
	Rooms    []*room
}

// loungeList is the page of one list.
func (s *server) loungeList(r *http.Request) (string, any, error) {
	ctx := r.Context()
	lists, err := s.loadLists(ctx, r.PathValue("list"))
	if err != nil {
		return "", nil, err
	}
	if len(lists) == 0 {
		return "", nil, notFound("lounge list")
	}
	l := lists[0]
	rules, err := s.loadRules(ctx)
	if err != nil {
		return "", nil, err
	}
	all, _, err := s.loadLinks(ctx, rules, lists)
	if err != nil {
		return "", nil, err
	}
	words := map[string]string{}
	for _, u := range rules {
		words[u.Value()] = u.Words
	}
	type use struct {
		*cardLink
		Words string
	}
	var uses []use
	for _, k := range all {
		if k.List == l.ID && k.State != "rejected" {
			uses = append(uses, use{k, words[k.Product+"|"+k.Series]})
		}
	}
	var sections []roomSection
	for i, name := range roomSections {
		sec := roomSection{ID: "z" + strconv.Itoa(i), Name: name}
		for _, x := range l.rooms {
			if x.section() == name {
				sec.Rooms = append(sec.Rooms, x)
			}
		}
		if len(sec.Rooms) > 0 {
			sections = append(sections, sec)
		}
	}
	return "lounge-list", map[string]any{"Nav": "lounges", "Msg": r.URL.Query().Get("msg"), "L": l, "Sections": sections, "Uses": uses,
		"Path": listPath(l.ID, "", 0)}, nil
}

// loungeLink is the form that says at which list a card's visits are spent. Without a
// script it takes two steps: the list, then its zones and exceptions.
func (s *server) loungeLink(r *http.Request) (string, any, error) {
	ctx := r.Context()
	q := r.URL.Query()
	lists, err := s.loadLists(ctx, "")
	if err != nil {
		return "", nil, err
	}
	rules, err := s.loadRules(ctx)
	if err != nil {
		return "", nil, err
	}
	if _, _, err := s.loadLinks(ctx, rules, lists); err != nil {
		return "", nil, err
	}
	i := slices.IndexFunc(rules, func(u *loungeRule) bool { return u.Value() == q.Get("rule") })
	if i < 0 {
		return "", nil, notFound("published lounge rule")
	}
	u := rules[i]
	data := map[string]any{"Nav": "lounges", "Rule": u}
	if q.Get("list") == "" {
		// The bank's own lists and its network's first.
		first := func(l *loungeListRow) int {
			switch {
			case l.Issuer != nil && *l.Issuer == u.Issuer:
				return 0
			case l.Issuer == nil && l.Publisher == networkNames[u.Network]:
				return 1
			}
			return 2
		}
		slices.SortStableFunc(lists, func(a, b *loungeListRow) int { return first(a) - first(b) })
		data["Lists"] = slices.DeleteFunc(lists, func(l *loungeListRow) bool { return l.Lifecycle != "listed" })
		return "lounge-link", data, nil
	}
	i = slices.IndexFunc(lists, func(l *loungeListRow) bool { return l.ID == q.Get("list") && l.Lifecycle == "listed" })
	if i < 0 {
		return "", nil, notFound("lounge list")
	}
	list := lists[i]
	type tick struct {
		Value, Label string
		On           bool
	}
	zones, except := "", []string(nil)
	for _, k := range u.Links {
		if k.List == list.ID {
			zones, except = strings.Join(k.Zones, ","), k.Except
		}
	}
	var rooms, others []tick
	for _, x := range list.rooms {
		if x.State != "closed" && (x.Kind != "airport") == (u.Type == "railway_lounge") {
			label, zone := x.Label(), strings.ToLower(x.section())
			if !strings.Contains(strings.ToLower(x.Name), "("+zone+")") {
				label += " (" + zone + ")"
			}
			rooms = append(rooms, tick{x.LoungeID, label, slices.Contains(except, x.LoungeID)})
		}
	}
	for _, o := range rules {
		has := slices.ContainsFunc(o.Links, func(k *cardLink) bool { return k.List == list.ID && k.State != "rejected" })
		if o != u && o.Issuer == u.Issuer && o.Type == u.Type && !has {
			others = append(others, tick{Value: o.Value(), Label: o.Card + ": " + o.Words})
		}
	}
	data["List"], data["Rooms"], data["Others"], data["Zones"], data["Excepted"] = list, rooms, others, zones, len(except)
	data["ZoneOptions"] = zoneOptions(u.Type)
	return "lounge-link", data, nil
}

type option struct{ ID, Label string }

// zoneOptions are the answers the form offers for a rule of this type; a railway rule has none.
func zoneOptions(benefitType string) []option {
	out := []option{{"domestic", "Domestic lounges only"}, {"international", "International lounges in India only"},
		{"abroad", "Lounges outside India only"}, {"abroad,international", "International lounges, in India and abroad"}}
	switch benefitType {
	case "railway_lounge":
		return nil
	case "international_airport_lounge":
		return append([]option{{"", "Choose: banks differ, and it is not guessed"}}, out[1:]...)
	}
	return append([]option{{"", "Every lounge on the list"}}, out...)
}
