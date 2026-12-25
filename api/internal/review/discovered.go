package review

// "Found on banks' sites" (decisions.md P37, server-interfaces.md 3.5).
//
// The scraper's discover stage reads each issuer's listing pages and stages an
// `identity` fact for the issuer and for every card it finds; the cards are
// `candidate` rows until the owner confirms them here. Confirming sets the
// fact's review decision, exactly as resolving a conflict does, and the nightly
// publish stage is what lists the card: nothing on this page publishes.
//
// Flags are open `needs_review` conflicts whose detail names them:
// `possible_duplicate_product: <existing id>` and `network_unknown` on a card's
// identity fact, `not_listed` on a fact of a listed card the listing page no
// longer shows. A card with no network is flagged whether or not a conflict
// says so. A card of which no page or document of its own was read is on hold until
// the nightly run has read one (cardpages.go; decisions.md P63). A card known only from the bank's sitemap (decisions.md P47) says so, and
// one whose page did not settle its name (`name_check` in the fact) waits until the
// owner renames it or says the name is right. Changes to a card row (rename, network, same card as another,
// discontinued) write `owner_review` ledger rows, entity type `card_product`,
// field `identity`.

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
	"github.com/jackc/pgx/v5/pgconn"
)

// discoveryConflictSQL is true for a conflict c of fact f that belongs to
// /discovered and is therefore left out of /conflicts and its count.
const discoveryConflictSQL = `(f.field = 'identity' OR coalesce(c.detail, '') LIKE 'not_listed%')`

var cardNetworks = []string{"visa", "mastercard", "rupay", "amex", "diners"}

// networkLabel is a network as its own name is written.
func networkLabel(network string) string {
	if l, ok := map[string]string{"visa": "Visa", "mastercard": "Mastercard", "rupay": "RuPay",
		"amex": "Amex", "diners": "Diners"}[network]; ok {
		return l
	}
	return network
}

const (
	flagDuplicate      = "possible_duplicate_product:"
	flagNotListed      = "not_listed"
	flagNetworkUnknown = "network_unknown"
)

// cardFlags are the open flags of one card.
type cardFlags struct {
	DupOf              string // existing product id the candidate resembles
	DupConflicts       []int64
	NotListedConflicts []int64
	NetworkUnknown     bool
	// NameCheck is why the name needs the owner: "name" (the page's heading and its
	// address disagree), "category" (it may name a kind of card), or "".
	NameCheck string
	// SitemapOnly: the card waits and is known only from the bank's sitemap, which
	// also lists cards no longer sold.
	SitemapOnly bool
	// NoTerms: the card is not in the catalog and no page or document of it was read.
	NoTerms bool
}

func (f *cardFlags) add(conflictID int64, detail string) {
	if i := strings.Index(detail, flagDuplicate); i >= 0 {
		rest := strings.TrimSpace(detail[i+len(flagDuplicate):])
		if j := strings.IndexAny(rest, " ;,"); j >= 0 {
			rest = rest[:j]
		}
		f.DupOf = rest
		f.DupConflicts = append(f.DupConflicts, conflictID)
	}
	if strings.Contains(detail, flagNotListed) {
		f.NotListedConflicts = append(f.NotListedConflicts, conflictID)
	}
	if strings.Contains(detail, flagNetworkUnknown) {
		f.NetworkUnknown = true
	}
}

// The filters of the page (?show=): which waiting cards to list.
const (
	showReady   = "ready"   // nothing is missing: can be confirmed as it is
	showTerms   = "terms"   // on hold: no terms or benefits page read; such a card is under network or check too when that is missing
	showNetwork = "network" // needs its network first
	showCheck   = "check"   // a possible duplicate, off its listing page, with an unsettled name, only in the sitemap, or with no reading

	// Decided already, listed to be taken back.
	showConfirmed = "confirmed" // not published yet
	showRejected  = "rejected"
)

// Needs is the filter a card belongs to, "" for one with nothing to decide or undo.
func (c *discCard) Needs() string {
	switch {
	case !c.NeedsOwner() && c.State == "approved" && c.Lifecycle != "rejected":
		return showConfirmed
	case !c.NeedsOwner() && (c.Lifecycle == "rejected" || c.Refused):
		return showRejected
	case !c.NeedsOwner():
		return ""
	case len(c.Flags.DupConflicts) > 0 || len(c.Flags.NotListedConflicts) > 0 ||
		c.Flags.NameCheck != "" || c.Flags.SitemapOnly:
		return showCheck
	case c.Network == nil:
		return showNetwork
	case c.State != "waiting":
		return showCheck
	case c.Flags.NoTerms:
		return showTerms
	}
	return showReady
}

// In reports whether the card is listed under a filter: the one it Needs, and the
// hold for terms beside it, because the owner can settle the other thing meanwhile.
func (c *discCard) In(show string) bool {
	return c.Needs() == show || (show == showTerms && c.NeedsOwner() && c.Flags.NoTerms)
}

// holds are the things a card waits for before it can be confirmed, all of them.
func holds(network *string, f cardFlags) []string {
	var out []string
	if f.NoTerms {
		out = append(out, "no page with its terms or benefits was read yet")
	}
	if network == nil {
		out = append(out, "network unknown: set it first")
	}
	return out
}

// inBulk reports whether the bulk button confirms the card. One known only from the
// bank's sitemap may no longer be sold, so the owner confirms each on its own row.
func inBulk(network *string, f cardFlags) bool {
	return len(f.DupConflicts) == 0 && len(f.NotListedConflicts) == 0 && f.NameCheck == "" &&
		len(holds(network, f)) == 0 && !f.SitemapOnly
}

// identityState summarises the identity facts of one issuer or card.
type identityState struct {
	State     string // waiting, approved, published, rejected or "" (no fact)
	Quote     string
	SourceURL string
	Facts     []int64 // the waiting facts, oldest first
	Name      string  // the name the shown waiting fact prints
	// The network the shown fact was staged with, and the literal line and page
	// that state it ("" when no page does, or for a fact older than the rule).
	FactNetwork, NetworkQuote, NetworkURL string
	// SitemapURL is the sitemap file that lists the card's page, for a card no
	// listing page has shown; NameCheck as in cardFlags. Both of the shown fact.
	SitemapURL, NameCheck string
	shown                 int // rank of the fact whose quote is shown

	// The owner's latest refusal, when there is one.
	Refused     bool
	RefusedAt   *time.Time
	RefusedNote *string
	RefusedName string
}

var stateRank = map[string]int{"rejected": 1, "published": 2, "approved": 3, "waiting": 4}

func factState(status string, decision *string) string {
	switch {
	case status == "published":
		return "published"
	case status == "rejected" || (decision != nil && *decision == "rejected"):
		return "rejected"
	case decision != nil && *decision == "approved":
		return "approved"
	}
	return "waiting"
}

// see folds one more fact in; facts arrive in id order, so a later fact of the
// same rank replaces the quote.
func (s *identityState) see(id int64, state string, f identityFact) {
	if state == "waiting" {
		s.Facts, s.Name = append(s.Facts, id), f.Name
	}
	if stateRank[state] > stateRank[s.State] {
		s.State = state
	}
	if stateRank[state] >= s.shown {
		s.shown, s.Quote, s.SourceURL = stateRank[state], f.Quote, f.SourceURL
		s.FactNetwork, s.NetworkQuote, s.NetworkURL = f.Network, f.NetworkQuote, f.NetworkURL
		s.SitemapURL, s.NameCheck = f.SitemapURL, f.NameCheck
	}
}

// identityFact is what the page shows of one identity fact.
type identityFact struct {
	Name, Quote, SourceURL, Network, NetworkQuote, NetworkURL, SitemapURL, NameCheck string
}

type discCard struct {
	ID, Name, ShortName, Kind string
	// PrintedName is the name the page prints for a listed card, when it is
	// another one and waits for a decision. Confirming it renames nothing.
	PrintedName       string
	Network, CoBrand  *string
	Lifecycle, Status string
	ProductURL        *string
	Sources           []cardSource  // its pages and documents
	Group             *variantGroup // set on the first card of a group
	Grouped           bool
	OwnerSet          bool // the owner chose its network here
	identityState
	Flags   cardFlags
	DupName string
	Holds   []string
	// Before are the ids of cards that stood before this one and are not shown:
	// their anchors, so a decided card leaves the page where it was.
	Before []string
	Tick   bool // can be chosen for a bulk action in this view
}

// NetworkFrom says where the card's network comes from: "owner" (set on this
// page), "name" (the card's name says it), "quote" (NetworkQuote states it),
// "unrecorded", or "" when the card has none.
func (c *discCard) NetworkFrom() string {
	switch {
	case c.Network == nil:
		return ""
	case c.OwnerSet:
		return "owner"
	case namesNetwork(c.Name, *c.Network):
		return "name"
	case c.NetworkQuote != "" && c.FactNetwork == *c.Network:
		return "quote"
	}
	return "unrecorded"
}

// NetworkDocument is the document of the card that NetworkQuote stands in, or nil when it
// is a page: a document's address is too long to tell which one it is.
func (c *discCard) NetworkDocument() *cardSource {
	for i := range c.Sources {
		if s := &c.Sources[i]; s.document && s.URL == c.NetworkURL {
			return s
		}
	}
	return nil
}

// NeedsOwner reports whether the card waits for a decision.
func (c *discCard) NeedsOwner() bool {
	if c.Lifecycle == "rejected" {
		return false
	}
	return c.State == "waiting" || (c.Lifecycle == "candidate" && c.State != "approved") ||
		len(c.Flags.DupConflicts) > 0 || len(c.Flags.NotListedConflicts) > 0
}

// Shown reports whether the card is listed under its issuer.
func (c *discCard) Shown() bool {
	return c.NeedsOwner() || (c.Lifecycle == "candidate" && c.State == "approved")
}

type discIssuer struct {
	ID, Name, ShortName string
	identityState
	Cards                        []*discCard
	Waiting, Confirmed, Rejected int
	Confirmable                  int
	// ConfirmFacts are the facts the bulk button confirms, exactly as shown.
	ConfirmFacts []int64
	Open         bool
	After        []string // as Before, after the last card
	Next         string   // the id of the next bank on the page
	Above        []string // anchors of the banks before this one that are not shown, and of their cards
	Ticks        int      // cards that can be ticked
	Result       *bulkResult
}

// NeedsOwner reports whether anything of the issuer waits for a decision.
func (i *discIssuer) NeedsOwner() bool { return i.State == "waiting" || i.Waiting > 0 }

// cardsPage is /discovered in one view.
type cardsPage struct {
	Issuers, Settled []*discIssuer
	Waiting          int            // cards and banks, whatever the view
	Need             map[string]int // cards per filter, of those the search finds
	Below            []string
	Seen             int64 // the highest identity fact id read
	cards            map[string]*discCard
	byID             map[string]*discIssuer
}

func (s *server) discovered(r *http.Request) (string, any, error) {
	q := r.URL.Query()
	if show := q.Get("show"); show != "" && !slices.Contains(cardFilters, show) {
		return "", nil, badRequest("show must be ready, terms, network, check, confirmed or rejected")
	}
	view := cardsViewOf(q)
	p, err := s.loadCards(r.Context(), view, q.Get("open"))
	if err != nil {
		return "", nil, err
	}
	data := map[string]any{
		"Nav": "discovered", "Issuers": p.Issuers, "Settled": p.Settled, "Waiting": p.Waiting,
		"Networks": cardNetworks, "Show": view.Show, "Need": p.Need, "Below": p.Below, "Seen": p.Seen,
		"View": view, "Back": view.Query(), "Q": view.Q,
	}
	switch msg := q.Get("msg"); msg {
	case "bulk_discovered": // the page says how many
		data["Bulk"] = true
		data["BulkConfirmed"], _ = strconv.Atoi(q.Get("confirmed"))
		data["BulkSkipped"], _ = strconv.Atoi(q.Get("skipped"))
	case "bulk_cards":
		res := bulkResultOf(q, p.cards)
		data["Result"] = res
		i := p.byID[q.Get("open")]
		if i != nil && slices.Contains(p.Issuers, i) {
			i.Result = res // beside its cards
		} else {
			data["ResultHere"] = true
		}
	default:
		data["Msg"] = msg
		// A decision just made can be taken back where it was made.
		if text := messageText(msg); text != "" {
			if c := p.cards[q.Get("did")]; c != nil && (c.Needs() == showConfirmed || c.Needs() == showRejected) {
				data["Msg"], data["Undo"] = "", map[string]string{"Name": c.Name, "Text": text, "Action": "products/" + c.ID}
			} else if i := p.byID[q.Get("did")]; i != nil && (i.State == "approved" || i.State == "rejected") {
				data["Msg"], data["Undo"] = "", map[string]string{"Name": i.Name, "Text": text, "Action": "issuers/" + i.ID}
			}
		}
	}
	return "discovered", data, nil
}

// loadCards reads what one view of the page shows; open is the bank to unfold.
func (s *server) loadCards(ctx context.Context, view cardsView, open string) (*cardsPage, error) {
	show := view.Show
	var seen int64
	rows, err := s.db.Query(ctx, `
SELECT p.id, p.issuer_id, p.name, p.short_name, p.card_kind, p.network, p.co_brand, p.lifecycle, p.status, p.product_url,
       EXISTS (SELECT 1 FROM change_ledger l WHERE l.reason = 'owner_review' AND l.entity_type = 'card_product'
               AND l.entity_id = p.id AND l.field = 'identity'
               AND l.old_value->>'network' IS DISTINCT FROM l.new_value->>'network')
FROM card_products p
WHERE p.lifecycle <> 'listed'
   OR EXISTS (SELECT 1 FROM extracted_facts f WHERE f.entity_type = 'card_product' AND f.entity_id = p.id
              AND f.field = 'identity')
   OR EXISTS (SELECT 1 FROM conflicts c JOIN extracted_facts f ON f.id = c.fact_id
              WHERE c.status = 'open' AND f.entity_type = 'card_product' AND f.entity_id = p.id
                AND c.detail LIKE 'not_listed%')
ORDER BY p.name, p.id`)
	if err != nil {
		return nil, err
	}
	cards := map[string]*discCard{}
	cardIssuer := map[string]string{}
	var cardOrder []string
	issuerIDs := map[string]bool{}
	for rows.Next() {
		var c discCard
		var issuer string
		if err := rows.Scan(&c.ID, &issuer, &c.Name, &c.ShortName, &c.Kind, &c.Network, &c.CoBrand, &c.Lifecycle, &c.Status, &c.ProductURL, &c.OwnerSet); err != nil {
			rows.Close()
			return nil, err
		}
		cards[c.ID] = &c
		cardIssuer[c.ID] = issuer
		cardOrder = append(cardOrder, c.ID)
		issuerIDs[issuer] = true
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}

	// Identity facts of issuers and cards, oldest first.
	issuerState := map[string]*identityState{}
	rows, err = s.db.Query(ctx, `
SELECT f.id, f.entity_type, f.entity_id, f.status, f.review_decision, coalesce(f.value->>'name', ''), f.citation_quote, s.url,
       coalesce(f.value->>'network', ''), coalesce(f.value->>'network_quote', ''), coalesce(f.value->>'network_url', ''),
       CASE WHEN f.value ? 'listing_url' THEN '' ELSE coalesce(f.value->>'sitemap_url', '') END, coalesce(f.value->>'name_check', '')
FROM extracted_facts f JOIN sources s ON s.id = f.source_id
WHERE f.field = 'identity' AND f.entity_type IN ('issuer', 'card_product') AND f.status <> 'superseded'
ORDER BY f.id`)
	if err != nil {
		return nil, err
	}
	for rows.Next() {
		var fid int64
		var typ, id, status string
		var f identityFact
		var decision *string
		if err := rows.Scan(&fid, &typ, &id, &status, &decision, &f.Name, &f.Quote, &f.SourceURL,
			&f.Network, &f.NetworkQuote, &f.NetworkURL, &f.SitemapURL, &f.NameCheck); err != nil {
			rows.Close()
			return nil, err
		}
		seen = max(seen, fid)
		state := factState(status, decision)
		if typ == "issuer" {
			st := issuerState[id]
			if st == nil {
				st = &identityState{}
				issuerState[id] = st
			}
			st.see(fid, state, f)
			issuerIDs[id] = true
		} else if c := cards[id]; c != nil {
			c.see(fid, state, f)
		}
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}

	// What the owner refused, to be found and taken back.
	rows, err = s.db.Query(ctx, `
SELECT entity_type, entity_id, reviewed_at, review_note, coalesce(value->>'name', '') FROM extracted_facts
WHERE field = 'identity' AND entity_type IN ('issuer', 'card_product') AND review_decision = 'rejected'
  AND status IN ('staging', 'conflict', 'rejected') ORDER BY reviewed_at, id`)
	if err != nil {
		return nil, err
	}
	for rows.Next() {
		var typ, id string
		x := identityState{Refused: true}
		if err := rows.Scan(&typ, &id, &x.RefusedAt, &x.RefusedNote, &x.RefusedName); err != nil {
			rows.Close()
			return nil, err
		}
		st := issuerState[id]
		if typ == "card_product" {
			st = nil
			if c := cards[id]; c != nil {
				st = &c.identityState
			}
		}
		if st != nil {
			st.Refused, st.RefusedAt, st.RefusedNote, st.RefusedName = true, x.RefusedAt, x.RefusedNote, x.RefusedName
		}
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}

	// Open flags.
	rows, err = s.db.Query(ctx, `
SELECT c.id, f.entity_id, coalesce(c.detail, '')
FROM conflicts c JOIN extracted_facts f ON f.id = c.fact_id
WHERE c.status = 'open' AND f.entity_type = 'card_product' AND `+discoveryConflictSQL+` ORDER BY c.id`)
	if err != nil {
		return nil, err
	}
	var dupIDs []string
	for rows.Next() {
		var cid int64
		var product, detail string
		if err := rows.Scan(&cid, &product, &detail); err != nil {
			rows.Close()
			return nil, err
		}
		if c := cards[product]; c != nil {
			c.Flags.add(cid, detail)
			if c.Flags.DupOf != "" {
				dupIDs = append(dupIDs, c.Flags.DupOf)
			}
		}
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}
	dupNames := map[string]string{}
	if len(dupIDs) > 0 {
		rows, err = s.db.Query(ctx, `SELECT id, name FROM card_products WHERE id = ANY($1)`, dupIDs)
		if err != nil {
			return nil, err
		}
		for rows.Next() {
			var id, name string
			if err := rows.Scan(&id, &name); err != nil {
				rows.Close()
				return nil, err
			}
			dupNames[id] = name
		}
		rows.Close()
		if err := rows.Err(); err != nil {
			return nil, err
		}
	}

	sources, err := s.cardSources(ctx, s.db, nil)
	if err != nil {
		return nil, err
	}
	ids := make([]string, 0, len(issuerIDs))
	for id := range issuerIDs {
		ids = append(ids, id)
	}
	issuers := map[string]*discIssuer{}
	var waiting, settled []*discIssuer
	listed, err := s.listedCards(ctx, ids)
	if err != nil {
		return nil, err
	}
	rows, err = s.db.Query(ctx, `SELECT id, name, short_name FROM issuers WHERE id = ANY($1) ORDER BY name, id`, ids)
	if err != nil {
		return nil, err
	}
	var issuerOrder []*discIssuer
	for rows.Next() {
		var i discIssuer
		if err := rows.Scan(&i.ID, &i.Name, &i.ShortName); err != nil {
			rows.Close()
			return nil, err
		}
		if st := issuerState[i.ID]; st != nil {
			i.identityState = *st
			i.ConfirmFacts = slices.Clone(st.Facts)
		}
		i.Open = i.ID == open || (show != "" && show != showReady) || view.Q != ""
		issuers[i.ID] = &i
		issuerOrder = append(issuerOrder, &i)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}
	need := map[string]int{}
	for _, id := range cardOrder {
		c := cards[id]
		i := issuers[cardIssuer[id]]
		if i == nil {
			continue
		}
		c.Flags.NetworkUnknown = c.Network == nil // an open conflict may still say so after it was set
		if c.Lifecycle == "listed" && c.identityState.Name != c.Name {
			c.PrintedName = c.identityState.Name
		}
		c.DupName = dupNames[c.Flags.DupOf]
		if c.State == "waiting" {
			c.Flags.NameCheck, c.Flags.SitemapOnly = c.NameCheck, c.SitemapURL != ""
		}
		c.Sources = sources[id]
		c.Flags.NoTerms = noTerms(c.Lifecycle, c.Sources)
		if u := c.ProductURL; u != nil && !slices.ContainsFunc(c.Sources, func(x cardSource) bool { return x.URL == *u }) {
			c.Sources = slices.Insert(c.Sources, 0, cardSource{URL: *u, Label: "Card's own page", State: pageStateLabels[pageNever]})
		}
		if c.State == "waiting" {
			c.Holds = holds(c.Network, c.Flags)
		}
		found := matches(view.words, c.Name, c.ShortName, c.PrintedName, c.ID, i.Name, i.ShortName, i.ID)
		switch {
		case c.Lifecycle == "rejected":
			i.Rejected++
		case c.NeedsOwner():
			i.Waiting++
			if found && c.State == "waiting" && inBulk(c.Network, c.Flags) {
				i.Confirmable++
				i.ConfirmFacts = append(i.ConfirmFacts, c.Facts...)
			}
		case c.State == "approved" || c.State == "published":
			i.Confirmed++
		}
		for _, f := range cardFilters {
			if found && c.In(f) {
				need[f]++
			}
		}
		switch {
		case found && (c.In(show) || (show == "" && c.Shown())):
			c.Before, i.After = i.After, nil
			if c.Tick = c.Pick(show); c.Tick {
				i.Ticks++
			}
			i.Cards = append(i.Cards, c)
		case i.Open:
			i.After = append(i.After, c.ID)
		}
	}
	total := 0
	var gone []string // anchors of what is not shown, for the next bank that is
	for _, i := range issuerOrder {
		if i.NeedsOwner() {
			total += i.Waiting
			if i.State == "waiting" {
				total++
			}
		}
		found := matches(view.words, i.Name, i.ShortName, i.ID)
		decided := map[string]string{"approved": showConfirmed, "rejected": showRejected}[i.State]
		if decided != "" && found {
			need[decided]++
		}
		visible := len(i.Cards) > 0 || (found && decided != "" && decided == show)
		if show == "" {
			visible = i.NeedsOwner()
			if view.Q != "" {
				visible = len(i.Cards) > 0 || (found && i.State == "waiting")
			}
		}
		if !visible {
			gone = append(gone, "i-"+i.ID)
			if i.Open {
				for _, c := range i.Cards {
					gone = append(gone, "c-"+c.ID)
				}
				for _, id := range i.After {
					gone = append(gone, "c-"+id)
				}
			}
		}
		if !visible && (show != "" || !found || i.NeedsOwner()) {
			continue
		}
		i.Cards = groupVariants([]string{i.Name, i.ShortName}, i.Cards, listed[i.ID])
		if visible {
			i.Above, gone = gone, nil
			waiting = append(waiting, i)
		} else {
			settled = append(settled, i)
		}
	}
	for n := range len(waiting) - 1 {
		waiting[n].Next = waiting[n+1].ID
	}
	return &cardsPage{Issuers: waiting, Settled: settled, Waiting: total, Need: need, Below: gone, Seen: seen,
		cards: cards, byID: issuers}, nil
}

// listedCards are the cards of the given issuers that are in the catalog.
func (s *server) listedCards(ctx context.Context, issuers []string) (map[string][]*discCard, error) {
	rows, err := s.db.Query(ctx, `SELECT id, issuer_id, name, card_kind, network FROM card_products
WHERE lifecycle = 'listed' AND issuer_id = ANY($1) ORDER BY name, id`, issuers)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string][]*discCard{}
	for rows.Next() {
		var c discCard
		var issuer string
		if err := rows.Scan(&c.ID, &issuer, &c.Name, &c.Kind, &c.Network); err != nil {
			return nil, err
		}
		out[issuer] = append(out[issuer], &c)
	}
	return out, rows.Err()
}

func discoveredRedirect(msg, issuer string, extra ...string) string {
	v := url.Values{"msg": {msg}}
	for i := 0; i+1 < len(extra); i += 2 {
		v.Set(extra[i], extra[i+1])
	}
	frag := ""
	if issuer != "" {
		v.Set("open", issuer)
		frag = "#i-" + issuer
	}
	return "/discovered?" + v.Encode() + frag
}

// keepPlace sends the owner back to where a form on /discovered was: with the
// filter and the search the form's address carried, and, when anchor is set, to the row of the
// {id} it was about instead of the top of its bank.
func keepPlace(anchor string, f postFunc) postFunc {
	return func(r *http.Request) (string, error) {
		to, err := f(r)
		if err != nil {
			return "", err
		}
		u, err := url.Parse(to)
		if err != nil {
			return "", err
		}
		if v := cardsViewOf(r.URL.Query()); v.Query() != "" {
			q := u.Query()
			v.addTo(q)
			u.RawQuery = q.Encode()
		}
		if anchor != "" {
			u.Fragment = anchor + r.PathValue("id")
		}
		return u.String(), nil
	}
}

// ---------------------------------------------------------------------------
// Shared steps
// ---------------------------------------------------------------------------

// begin opens the transaction of an action on /discovered. The nightly run locks
// the same rows, publish the facts before the card, so a wait gives up well before
// Postgres looks for a deadlock (1 s) and could stop the nightly run instead.
func (s *server) begin(ctx context.Context) (pgx.Tx, error) {
	tx, err := s.db.Begin(ctx)
	if err != nil {
		return nil, err
	}
	if _, err := tx.Exec(ctx, `SET LOCAL lock_timeout = '500ms'`); err != nil {
		_ = tx.Rollback(ctx)
		return nil, err
	}
	return tx, nil
}

// pendingIdentityFacts locks and returns the identity facts of an entity that
// publish has not settled yet, with their review decisions.
func pendingIdentityFacts(ctx context.Context, tx pgx.Tx, entityType, entityID string) (ids []int64, decisions []*string, err error) {
	rows, err := tx.Query(ctx, `SELECT id, review_decision FROM extracted_facts
WHERE entity_type = $1 AND entity_id = $2 AND field = 'identity' AND status IN ('staging', 'conflict')
ORDER BY id FOR UPDATE`, entityType, entityID)
	if err != nil {
		return nil, nil, err
	}
	defer rows.Close()
	for rows.Next() {
		var id int64
		var d *string
		if err := rows.Scan(&id, &d); err != nil {
			return nil, nil, err
		}
		ids = append(ids, id)
		decisions = append(decisions, d)
	}
	return ids, decisions, rows.Err()
}

// without returns the fact ids whose decision is not d; undecidedOnly keeps
// only facts with no decision at all.
func without(ids []int64, decisions []*string, d string, undecidedOnly bool) []int64 {
	var out []int64
	for i, id := range ids {
		switch {
		case decisions[i] == nil:
			out = append(out, id)
		case !undecidedOnly && *decisions[i] != d:
			out = append(out, id)
		}
	}
	return out
}

func hasDecision(decisions []*string, d string) bool {
	for _, x := range decisions {
		if x != nil && *x == d {
			return true
		}
	}
	return false
}

// decideFacts records the review decision on facts and resolves their open
// conflicts. Publish applies it.
func (s *server) decideFacts(ctx context.Context, tx pgx.Tx, ids []int64, decision string, note *string) error {
	if len(ids) == 0 {
		return nil
	}
	resolution := "keep_existing"
	if decision == "approved" {
		resolution = "accept_new"
	}
	now := s.now()
	if _, err := tx.Exec(ctx, `UPDATE extracted_facts SET review_decision = $2, reviewed_at = $3, review_note = $4
WHERE id = ANY($1)`, ids, decision, now, note); err != nil {
		return err
	}
	_, err := tx.Exec(ctx, `UPDATE conflicts SET status = 'resolved', resolution = $2, resolved_at = $3, resolution_note = $4
WHERE fact_id = ANY($1) AND status = 'open'`, ids, resolution, now, note)
	return err
}

func (s *server) resolveConflicts(ctx context.Context, tx pgx.Tx, ids []int64, resolution string, note *string) error {
	if len(ids) == 0 {
		return nil
	}
	_, err := tx.Exec(ctx, `UPDATE conflicts SET status = 'resolved', resolution = $2, resolved_at = $3, resolution_note = $4
WHERE id = ANY($1) AND status = 'open'`, ids, resolution, s.now(), note)
	return err
}

// hasPublishedIdentity reports whether the entity already has a published identity fact.
func hasPublishedIdentity(ctx context.Context, tx pgx.Tx, entityType, entityID string) (bool, error) {
	var ok bool
	err := tx.QueryRow(ctx, `SELECT EXISTS (SELECT 1 FROM extracted_facts WHERE entity_type = $1 AND entity_id = $2
AND field = 'identity' AND status = 'published')`, entityType, entityID).Scan(&ok)
	return ok, err
}

type cardRow struct {
	ID, IssuerID, Name, ShortName string
	Network                       *string
	Lifecycle, Status             string
	Aliases                       []string
}

func lockCard(ctx context.Context, tx pgx.Tx, id string) (*cardRow, error) {
	var c cardRow
	err := tx.QueryRow(ctx, `SELECT id, issuer_id, name, short_name, network, lifecycle, status, aliases
FROM card_products WHERE id = $1 FOR UPDATE`, id).
		Scan(&c.ID, &c.IssuerID, &c.Name, &c.ShortName, &c.Network, &c.Lifecycle, &c.Status, &c.Aliases)
	if noRows(err) {
		return nil, notFound("card")
	}
	if err != nil {
		return nil, err
	}
	if c.Aliases == nil {
		c.Aliases = []string{}
	}
	return &c, nil
}

// state is the card as the ledger records it.
func (c *cardRow) state() map[string]any {
	var network any
	if c.Network != nil {
		network = *c.Network
	}
	return map[string]any{"name": c.Name, "short_name": c.ShortName, "network": network,
		"aliases": slices.Clone(c.Aliases), "status": c.Status, "lifecycle": c.Lifecycle, "decided_by": ownerBy}
}

func (s *server) saveCard(ctx context.Context, tx pgx.Tx, c *cardRow) error {
	_, err := tx.Exec(ctx, `UPDATE card_products SET name = $2, short_name = $3, network = $4, lifecycle = $5,
  status = $6, aliases = $7 WHERE id = $1`, c.ID, c.Name, c.ShortName, c.Network, c.Lifecycle, c.Status, c.Aliases)
	var pe *pgconn.PgError
	if errors.As(err, &pe) {
		switch pe.Code {
		case "23505":
			return skipped("taken", conflictErr("this issuer already has a card with that name and network"))
		case "23514":
			return badRequest("the card row does not accept that value (%s)", pe.ConstraintName)
		}
	}
	return err
}

func (s *server) cardOpenFlags(ctx context.Context, tx pgx.Tx, products []string) (map[string]*cardFlags, error) {
	rows, err := tx.Query(ctx, `
SELECT c.id, f.entity_id, coalesce(c.detail, '')
FROM conflicts c JOIN extracted_facts f ON f.id = c.fact_id
WHERE c.status = 'open' AND f.entity_type = 'card_product' AND f.entity_id = ANY($1)
  AND `+discoveryConflictSQL+` ORDER BY c.id`, products)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]*cardFlags{}
	for _, p := range products {
		out[p] = &cardFlags{}
	}
	for rows.Next() {
		var cid int64
		var product, detail string
		if err := rows.Scan(&cid, &product, &detail); err != nil {
			return nil, err
		}
		out[product].add(cid, detail)
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}
	rows, err = tx.Query(ctx, `SELECT entity_id, coalesce(value->>'name_check', ''), value ? 'sitemap_url' AND NOT value ? 'listing_url'
FROM extracted_facts
WHERE entity_type = 'card_product' AND field = 'identity' AND entity_id = ANY($1)
  AND status IN ('staging', 'conflict') AND review_decision IS NULL AND value ?| ARRAY['name_check', 'sitemap_url']`, products)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	for rows.Next() {
		var product, check string
		var sitemapOnly bool
		if err := rows.Scan(&product, &check, &sitemapOnly); err != nil {
			return nil, err
		}
		if check != "" {
			out[product].NameCheck = check
		}
		out[product].SitemapOnly = out[product].SitemapOnly || sitemapOnly
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}
	sources, err := s.cardSources(ctx, tx, products)
	if err != nil {
		return nil, err
	}
	rows, err = tx.Query(ctx, `SELECT id, lifecycle FROM card_products WHERE id = ANY($1)`, products)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	for rows.Next() {
		var id, lifecycle string
		if err := rows.Scan(&id, &lifecycle); err != nil {
			return nil, err
		}
		out[id].NoTerms = noTerms(lifecycle, sources[id])
	}
	return out, rows.Err()
}

// settleName clears the name_check mark of a card's waiting facts; false when none has it.
func settleName(ctx context.Context, tx pgx.Tx, id string) (bool, error) {
	tag, err := tx.Exec(ctx, `UPDATE extracted_facts SET value = value - 'name_check'
WHERE entity_type = 'card_product' AND entity_id = $1 AND field = 'identity'
  AND status IN ('staging', 'conflict') AND value ? 'name_check'`, id)
	return tag.RowsAffected() > 0, err
}

func (s *server) cardLedger(ctx context.Context, tx pgx.Tx, kind, id string, old, neu map[string]any, note *string) error {
	return s.writeLedger(ctx, tx, ledgerEntry{Kind: kind, EntityType: "card_product", EntityID: id, Field: "identity",
		Old: old, New: neu, Note: note})
}

// ---------------------------------------------------------------------------
// Issuer actions
// ---------------------------------------------------------------------------

func (s *server) discoveredIssuerAction(r *http.Request) (string, error) {
	id, action := r.PathValue("id"), r.PathValue("action")
	if !slices.Contains([]string{"confirm", "reject", "confirm-all", "undo"}, action) {
		return "", notFound("action")
	}
	note := trimNote(r.PostFormValue("note"))
	ctx := r.Context()
	tx, err := s.begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var exists bool
	if err := tx.QueryRow(ctx, `SELECT EXISTS (SELECT 1 FROM issuers WHERE id = $1)`, id).Scan(&exists); err != nil {
		return "", err
	}
	if !exists {
		return "", notFound("issuer")
	}
	if action == "undo" {
		msg, err := s.undoIssuer(ctx, tx, id)
		if err != nil {
			return "", err
		}
		return discoveredRedirect(msg, id), tx.Commit(ctx)
	}
	ids, decisions, err := pendingIdentityFacts(ctx, tx, "issuer", id)
	if err != nil {
		return "", err
	}
	if action == "confirm-all" {
		shown, err := formIDs(r, "fact")
		if err != nil {
			return "", err
		}
		return s.confirmAll(ctx, tx, r, id, intersect(without(ids, decisions, "approved", true), shown), shown, note)
	}
	decision := map[string]string{"confirm": "approved", "reject": "rejected"}[action]
	todo := without(ids, decisions, decision, false)
	if len(todo) == 0 {
		published := false
		if action == "confirm" {
			if published, err = hasPublishedIdentity(ctx, tx, "issuer", id); err != nil {
				return "", err
			}
		}
		if published || hasDecision(decisions, decision) {
			return discoveredRedirect("unchanged", id), nil
		}
		return "", conflictErr("issuer %s has no staged identity fact to %s", id, action)
	}
	if err := s.decideFacts(ctx, tx, todo, decision, note); err != nil {
		return "", err
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	return discoveredRedirect("disc_issuer_"+action, id, "did", id), nil
}

// formIDs reads the record ids a form lists under name; none is a bad request.
func formIDs(r *http.Request, name string) (map[int64]bool, error) {
	out := map[int64]bool{}
	for _, v := range r.PostForm[name] {
		id, err := strconv.ParseInt(v, 10, 64)
		if err != nil || id < 1 {
			return nil, badRequest("%s must be a record id", name)
		}
		out[id] = true
	}
	if len(out) == 0 {
		return nil, badRequest("the form names nothing to confirm; reload the page")
	}
	return out, nil
}

func intersect(ids []int64, keep map[int64]bool) []int64 {
	var out []int64
	for _, id := range ids {
		if keep[id] {
			out = append(out, id)
		}
	}
	return out
}

// confirmAll confirms what the page showed (shown, fact ids) and is still
// undecided: the issuer's facts, and those of every card of it that has a
// network, a page or document of its own, no open flag and a settled name, and that a
// listing page shows. A fact staged after the page was loaded is never
// confirmed unseen. The cards it skips stay on the page.
func (s *server) confirmAll(ctx context.Context, tx pgx.Tx, r *http.Request, issuer string, issuerFacts []int64, shown map[int64]bool, note *string) (string, error) {
	if err := s.decideFacts(ctx, tx, issuerFacts, "approved", note); err != nil {
		return "", err
	}
	rows, err := tx.Query(ctx, `SELECT id, network, name FROM card_products
WHERE issuer_id = $1 AND lifecycle <> 'rejected' ORDER BY id FOR UPDATE`, issuer)
	if err != nil {
		return "", err
	}
	networks, names := map[string]*string{}, map[string]string{}
	var products []string
	for rows.Next() {
		var id, name string
		var network *string
		if err := rows.Scan(&id, &network, &name); err != nil {
			rows.Close()
			return "", err
		}
		networks[id], names[id] = network, name
		products = append(products, id)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return "", err
	}
	waiting := map[string][]int64{}
	rows, err = tx.Query(ctx, `SELECT id, entity_id FROM extracted_facts
WHERE entity_type = 'card_product' AND field = 'identity' AND status IN ('staging', 'conflict')
  AND review_decision IS NULL AND entity_id = ANY($1) ORDER BY id FOR UPDATE`, products)
	if err != nil {
		return "", err
	}
	for rows.Next() {
		var fid int64
		var product string
		if err := rows.Scan(&fid, &product); err != nil {
			rows.Close()
			return "", err
		}
		waiting[product] = append(waiting[product], fid)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return "", err
	}
	flags, err := s.cardOpenFlags(ctx, tx, products)
	if err != nil {
		return "", err
	}
	var approve []int64
	var done, changed []string
	var left []skippedCard
	confirmed, skipped := 0, 0
	for _, p := range products {
		if len(waiting[p]) == 0 {
			continue
		}
		seen := intersect(waiting[p], shown)
		if len(seen) == 0 || !inBulk(networks[p], *flags[p]) {
			skipped++
			why := blockKey(networks[p], *flags[p])
			if why == "" {
				why = "late"
			}
			left = append(left, skippedCard{why, p, names[p]})
			continue
		}
		confirmed++
		done = append(done, cardLine(names[p], networks[p]))
		changed = append(changed, p+"\t"+cardLine(names[p], networks[p]))
		approve = append(approve, seen...)
	}
	if err := s.decideFacts(ctx, tx, approve, "approved", note); err != nil {
		return "", err
	}
	if sure := sureOf(changed, "confirm-all", strconv.Itoa(len(issuerFacts))); confirmed > askAbove && !agreed(r, sure) {
		var bank string
		if err := tx.QueryRow(ctx, `SELECT name FROM issuers WHERE id = $1`, issuer).Scan(&bank); err != nil {
			return "", err
		}
		a := askCards("confirm", bank, "", confirmed, sure)
		if len(issuerFacts) > 0 {
			a.Text += " The bank itself is confirmed too."
		}
		return "", a.at(cardsViewOf(r.URL.Query()), issuer, "/confirm-all").list(done, left).repeat(r, "fact", "note")
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	if confirmed == 0 && skipped == 0 && len(issuerFacts) == 0 {
		return discoveredRedirect("unchanged", issuer), nil
	}
	return discoveredRedirect("bulk_discovered", issuer,
		"confirmed", strconv.Itoa(confirmed), "skipped", strconv.Itoa(skipped)), nil
}

// ---------------------------------------------------------------------------
// Card actions
// ---------------------------------------------------------------------------

func (s *server) discoveredProductAction(r *http.Request) (string, error) {
	id, action := r.PathValue("id"), r.PathValue("action")
	var do func(context.Context, pgx.Tx, *http.Request, *cardRow) (string, error)
	switch action {
	case "confirm":
		do = s.confirmCard
	case "reject":
		do = s.rejectCard
	case "edit":
		do = s.editCard
	case "discontinue", "keep":
		do = s.notListedCard
	case "undo":
		do = func(ctx context.Context, tx pgx.Tx, _ *http.Request, c *cardRow) (string, error) {
			return s.undoCard(ctx, tx, c)
		}
	default:
		return "", notFound("action")
	}
	ctx := r.Context()
	tx, err := s.begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	c, err := lockCard(ctx, tx, id)
	if err != nil {
		return "", err
	}
	msg, err := do(ctx, tx, r, c)
	if err != nil {
		return "", err
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	if slices.Contains([]string{"disc_confirmed", "disc_name_seen", "disc_rejected", "disc_same"}, msg) {
		return discoveredRedirect(msg, c.IssuerID, "did", c.ID), nil // with an Undo button
	}
	return discoveredRedirect(msg, c.IssuerID), nil
}

func (s *server) confirmCard(ctx context.Context, tx pgx.Tx, r *http.Request, c *cardRow) (string, error) {
	if c.Lifecycle == "rejected" {
		return "", skipped("rejected", conflictErr("card %s was rejected; undo that first, then confirm it", c.ID))
	}
	ids, decisions, err := pendingIdentityFacts(ctx, tx, "card_product", c.ID)
	if err != nil {
		return "", err
	}
	todo := without(ids, decisions, "approved", false)
	if len(todo) == 0 {
		published, err := hasPublishedIdentity(ctx, tx, "card_product", c.ID)
		if err != nil {
			return "", err
		}
		if published || hasDecision(decisions, "approved") {
			return "unchanged", nil
		}
		return "", skipped("nofact", conflictErr("card %s has no staged identity fact; it returns when its listing page is read again", c.ID))
	}
	// The form may carry the network, so that a card whose page states none is
	// decided in one step.
	old := c.state()
	changed, err := setNetwork(ctx, tx, r, c)
	if err != nil {
		return "", err
	}
	if changed {
		if err := s.saveCard(ctx, tx, c); err != nil {
			return "", err
		}
		if err := s.cardLedger(ctx, tx, "owner_confirmed", c.ID, old, c.state(),
			ownerNote(r, "network set on the review page")); err != nil {
			return "", err
		}
	}
	flags, err := s.cardOpenFlags(ctx, tx, []string{c.ID})
	if err != nil {
		return "", err
	}
	if f := flags[c.ID]; len(f.DupConflicts) > 0 {
		return "", skipped("dup", conflictErr("card %s may be the same card as %s; say it is the same or that it is not, then confirm", c.ID, f.DupOf))
	}
	if len(flags[c.ID].NotListedConflicts) > 0 {
		return "", skipped("gone", conflictErr("card %s is no longer on the listing page; keep it or mark it discontinued, then confirm", c.ID))
	}
	if flags[c.ID].NameCheck != "" {
		return "", conflictErr("the name of card %s is not settled; correct it or say it is right, then confirm", c.ID)
	}
	if h := holds(c.Network, *flags[c.ID]); len(h) > 0 {
		return "", skipped(blockKey(c.Network, *flags[c.ID]), conflictErr("card %s cannot be confirmed yet: %s", c.ID, strings.Join(h, "; ")))
	}
	if err := s.decideFacts(ctx, tx, todo, "approved", trimNote(r.PostFormValue("note"))); err != nil {
		return "", err
	}
	if c.Lifecycle == "listed" {
		return "disc_name_seen", nil
	}
	return "disc_confirmed", nil
}

func (s *server) rejectCard(ctx context.Context, tx pgx.Tx, r *http.Request, c *cardRow) (string, error) {
	ids, decisions, err := pendingIdentityFacts(ctx, tx, "card_product", c.ID)
	if err != nil {
		return "", err
	}
	todo := without(ids, decisions, "rejected", false)
	switch {
	case c.Lifecycle == "rejected" && len(todo) == 0:
		return "unchanged", nil
	case c.Lifecycle == "listed" && len(todo) == 0:
		if hasDecision(decisions, "rejected") {
			return "unchanged", nil
		}
		return "", skipped("listed", conflictErr("card %s is listed and has no staged identity fact to reject", c.ID))
	}
	if err := s.decideFacts(ctx, tx, todo, "rejected", trimNote(r.PostFormValue("note"))); err != nil {
		return "", err
	}
	// A listed card stays listed: only the new reading of its name is refused.
	// A rejected candidate keeps its row, so its id is never minted again.
	if c.Lifecycle == "candidate" {
		c.Lifecycle = "rejected"
		if err := s.saveCard(ctx, tx, c); err != nil {
			return "", err
		}
	}
	return "disc_rejected", nil
}

func addAlias(aliases []string, name string) []string {
	if name == "" || slices.Contains(aliases, name) {
		return aliases
	}
	return append(aliases, name)
}

func (s *server) editCard(ctx context.Context, tx pgx.Tx, r *http.Request, c *cardRow) (string, error) {
	if c.Lifecycle == "rejected" {
		return "", skipped("rejected", conflictErr("card %s was rejected; undo that first, then edit it", c.ID))
	}
	note := ownerNote(r, "card edited on the review page")
	if sameAs := strings.TrimSpace(r.PostFormValue("same_as")); sameAs != "" {
		return s.sameCard(ctx, tx, c, sameAs, note)
	}
	if r.PostFormValue("not_duplicate") != "" {
		flags, err := s.cardOpenFlags(ctx, tx, []string{c.ID})
		if err != nil {
			return "", err
		}
		f := flags[c.ID]
		if len(f.DupConflicts) == 0 {
			return "unchanged", nil
		}
		text := "not the same card as " + f.DupOf
		if n := trimNote(r.PostFormValue("note")); n != nil {
			text += ": " + *n
		}
		if err := s.resolveConflicts(ctx, tx, f.DupConflicts, "accept_new", &text); err != nil {
			return "", err
		}
		return "disc_distinct", nil
	}
	if r.PostFormValue("name_ok") != "" {
		settled, err := settleName(ctx, tx, c.ID)
		if err != nil {
			return "", err
		}
		if !settled {
			return "unchanged", nil
		}
		return "disc_name_ok", nil
	}

	old := c.state()
	changed := false
	if name := strings.Join(strings.Fields(r.PostFormValue("name")), " "); name != "" && name != c.Name {
		if len([]rune(name)) > 200 {
			return "", badRequest("name is longer than 200 characters")
		}
		// The old name stays findable, and discover keeps matching the listing page to this row.
		aliases := slices.DeleteFunc(slices.Clone(c.Aliases), func(a string) bool { return a == name })
		c.Aliases = addAlias(aliases, c.Name)
		c.Name = name
		changed = true
		if _, err := settleName(ctx, tx, c.ID); err != nil {
			return "", err
		}
	}
	if short := strings.Join(strings.Fields(r.PostFormValue("short_name")), " "); short != "" && short != c.ShortName {
		if len([]rune(short)) > 40 {
			return "", badRequest("short name is longer than 40 characters")
		}
		c.ShortName = short
		changed = true
	}
	if set, err := setNetwork(ctx, tx, r, c); err != nil {
		return "", err
	} else if set {
		changed = true
	}
	if !changed {
		return "unchanged", nil
	}
	if err := s.saveCard(ctx, tx, c); err != nil {
		return "", err
	}
	if err := s.cardLedger(ctx, tx, "owner_confirmed", c.ID, old, c.state(), note); err != nil {
		return "", err
	}
	return "disc_edited", nil
}

// setNetwork takes the form's network into c (not saved yet) and clears the
// network_unknown mark of its waiting facts; false when the form names none or
// the card's own.
func setNetwork(ctx context.Context, tx pgx.Tx, r *http.Request, c *cardRow) (bool, error) {
	network := strings.ToLower(strings.TrimSpace(r.PostFormValue("network")))
	if network == "" || (c.Network != nil && *c.Network == network) {
		return false, nil
	}
	if !slices.Contains(cardNetworks, network) {
		return false, badRequest("network must be one of %s", strings.Join(cardNetworks, ", "))
	}
	c.Network = &network
	_, err := tx.Exec(ctx, `UPDATE extracted_facts SET status_reason = NULL
WHERE entity_type = 'card_product' AND entity_id = $1 AND field = 'identity'
  AND status IN ('staging', 'conflict') AND status_reason = $2`, c.ID, flagNetworkUnknown)
	return true, err
}

// sameCard records that a candidate is an existing card under another name:
// the candidate is rejected (its row kept) and its name becomes an alias.
func (s *server) sameCard(ctx context.Context, tx pgx.Tx, c *cardRow, sameAs string, note *string) (string, error) {
	if sameAs == c.ID {
		return "", badRequest("a card cannot be the same as itself")
	}
	if c.Lifecycle != "candidate" {
		return "", conflictErr("card %s is %s; only a candidate can be folded into another card", c.ID, c.Lifecycle)
	}
	target, err := lockCard(ctx, tx, sameAs)
	var he *httpError
	if errors.As(err, &he) {
		return "", badRequest("same_as must be an existing card id")
	}
	if err != nil {
		return "", err
	}
	if target.IssuerID != c.IssuerID || target.Lifecycle == "rejected" {
		return "", badRequest("same_as must be a card of the same issuer that was not rejected")
	}
	ids, decisions, err := pendingIdentityFacts(ctx, tx, "card_product", c.ID)
	if err != nil {
		return "", err
	}
	text := "same card as " + target.ID
	if err := s.decideFacts(ctx, tx, without(ids, decisions, "rejected", false), "rejected", &text); err != nil {
		return "", err
	}
	old := c.state()
	c.Lifecycle = "rejected"
	if err := s.saveCard(ctx, tx, c); err != nil {
		return "", err
	}
	neu := c.state()
	neu["same_as"] = target.ID
	if err := s.cardLedger(ctx, tx, "owner_rejected", c.ID, old, neu, note); err != nil {
		return "", err
	}
	if c.Name != target.Name && !slices.Contains(target.Aliases, c.Name) {
		oldT := target.state()
		target.Aliases = addAlias(target.Aliases, c.Name)
		if err := s.saveCard(ctx, tx, target); err != nil {
			return "", err
		}
		if err := s.cardLedger(ctx, tx, "owner_confirmed", target.ID, oldT, target.state(), note); err != nil {
			return "", err
		}
	}
	return "disc_same", nil
}

// notListedCard settles a not_listed flag: the card is discontinued, or kept as it is.
func (s *server) notListedCard(ctx context.Context, tx pgx.Tx, r *http.Request, c *cardRow) (string, error) {
	action := r.PathValue("action")
	flags, err := s.cardOpenFlags(ctx, tx, []string{c.ID})
	if err != nil {
		return "", err
	}
	open := flags[c.ID].NotListedConflicts
	if len(open) == 0 {
		return "", conflictErr("card %s has no open not_listed flag", c.ID)
	}
	note := trimNote(r.PostFormValue("note"))
	if action == "keep" {
		if err := s.resolveConflicts(ctx, tx, open, "keep_existing", note); err != nil {
			return "", err
		}
		return "disc_kept", nil
	}
	if sure := sureOf([]string{c.ID}, "discontinue"); !agreed(r, sure) {
		view := cardsViewOf(r.URL.Query())
		a := &askFirst{Nav: "discovered", Title: "Mark " + c.Name + " discontinued?", Danger: true, Sure: sure,
			Text:   "Phones show it as discontinued after the next nightly run. This cannot be undone on this page.",
			Yes:    "Yes, discontinued",
			Action: "/discovered/products/" + c.ID + "/discontinue" + view.Query(), Back: view.at(c.IssuerID)}
		return "", a.repeat(r, "note")
	}
	if err := s.resolveConflicts(ctx, tx, open, "accept_new", note); err != nil {
		return "", err
	}
	if c.Status != "discontinued" {
		old := c.state()
		c.Status = "discontinued"
		if err := s.saveCard(ctx, tx, c); err != nil {
			return "", err
		}
		if err := s.cardLedger(ctx, tx, "owner_confirmed", c.ID, old, c.state(),
			ownerNote(r, "no longer on the issuer's listing page; discontinued on the review page")); err != nil {
			return "", err
		}
	}
	return "disc_discontinued", nil
}

// discoveredWaitingSQL selects (entity_type, entity_id) of what waits on
// /discovered: the banks and cards with an identity fact nobody decided, the
// candidates with no confirmed fact, and the listed cards a listing page no
// longer shows.
const discoveredWaitingSQL = `
    SELECT f.entity_type, f.entity_id FROM extracted_facts f
    WHERE f.field = 'identity' AND f.entity_type IN ('issuer', 'card_product')
      AND f.status IN ('staging', 'conflict') AND f.review_decision IS NULL
      AND NOT EXISTS (SELECT 1 FROM card_products p WHERE f.entity_type = 'card_product'
                      AND p.id = f.entity_id AND p.lifecycle = 'rejected')
    UNION
    SELECT 'card_product', p.id FROM card_products p
    WHERE p.lifecycle = 'candidate'
      AND NOT EXISTS (SELECT 1 FROM extracted_facts f WHERE f.entity_type = 'card_product'
                      AND f.entity_id = p.id AND f.field = 'identity'
                      AND f.status IN ('staging', 'conflict') AND f.review_decision = 'approved')
    UNION
    SELECT 'card_product', p.id FROM conflicts c JOIN extracted_facts f ON f.id = c.fact_id
    JOIN card_products p ON p.id = f.entity_id
    WHERE c.status = 'open' AND f.entity_type = 'card_product' AND p.lifecycle <> 'rejected'
      AND coalesce(c.detail, '') LIKE 'not_listed%'`

// countDiscoveredWaiting is the count "cards and banks waiting".
func countDiscoveredWaiting(ctx context.Context, q querier) (int, error) {
	var n int
	err := q.QueryRow(ctx, `SELECT count(*) FROM (`+discoveredWaitingSQL+`) waiting`).Scan(&n)
	return n, err
}
