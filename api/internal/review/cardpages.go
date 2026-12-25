package review

// The pages and documents held for a card, and the hold on a card with none that says
// anything about it (server-interfaces.md 3.5; decisions.md P63).

import (
	"context"
	"regexp"
	"strings"
	"sync"
	"time"

	"github.com/jackc/pgx/v5"
)

// cardSourcesSQL lists the pages and documents of cards: those tied to the card, the
// page its row names, and, for a network variant, those of the card it was made from.
// read: the nightly run has stored text of it. again: that text is simply the bank's
// listing page (where a dead address often leads). $1 is an array of card ids, or NULL
// for every card.
const cardSourcesSQL = `
SELECT p.id, p.lifecycle, p.name, p.aliases, i.name, i.short_name,
       s.url, s.role, s.format, s.description, s.active, s.fetch_state, s.last_fetched_at, s.consecutive_errors,
       coalesce(s.last_sha256, ''),
       EXISTS (SELECT 1 FROM raw_document_pages rp WHERE rp.document_sha256 = s.last_sha256) AS read,
       EXISTS (SELECT 1 FROM sources x WHERE x.issuer_id = p.issuer_id AND x.role = 'index'
               AND x.last_text_sha256 = s.last_text_sha256) AS again
FROM card_products p
JOIN issuers i ON i.id = p.issuer_id
JOIN card_products b ON b.issuer_id = p.issuer_id
 AND b.id IN (p.id, regexp_replace(p.id, '-(visa|mastercard|rupay|amex|diners)$', ''))
JOIN sources s ON s.role IN ('product', 'document') AND (s.card_product_id = b.id OR s.url = b.product_url)
WHERE $1::text[] IS NULL OR p.id = ANY($1)
ORDER BY p.id, s.role DESC, s.id`

// cardSource is one page or document of a card.
type cardSource struct {
	URL, Label string
	PDF        bool
	// Held: it was read and says something about the card, so the card can be confirmed.
	Held bool
	// State is why it does not count yet, "" when it does.
	State string

	sha      string
	document bool
	names    []string // what the card may be called, folded (cardNames)
}

// Note is what stands beside the link: what it is, and why it does not count yet.
func (c cardSource) Note() string {
	var note []string
	switch {
	case c.PDF:
		note = append(note, "PDF")
	case c.document:
		note = append(note, "web page")
	}
	if c.State != "" {
		note = append(note, c.State)
	}
	return strings.Join(note, ", ")
}

func (s *server) cardSources(ctx context.Context, q querier, ids []string) (map[string][]cardSource, error) {
	rows, err := q.Query(ctx, cardSourcesSQL, ids)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string][]cardSource{}
	want := map[string][]string{}
	for rows.Next() {
		var c cardSource
		var card, lifecycle, name, issuer, issuerShort, role, format, fetchState string
		var aliases []string
		var description *string
		var active, read, again bool
		var fetched *time.Time
		var failures int
		if err := rows.Scan(&card, &lifecycle, &name, &aliases, &issuer, &issuerShort, &c.URL, &role, &format, &description,
			&active, &fetchState, &fetched, &failures, &c.sha, &read, &again); err != nil {
			return nil, err
		}
		c.PDF = format == "pdf"
		c.Label = "Card's own page"
		if c.document = role == "document"; c.document {
			c.Label = documentLabel(description, c.URL)
		}
		switch {
		case !read:
			c.State = pageStateLabels[listingState(active, fetchState, fetched, failures, false, false)]
		case again:
			c.State = "shows only the bank's listing page"
		default:
			c.Held = true
			if lifecycle == "candidate" { // the question is asked of no other card
				c.names = cardNames(append(aliases, name), issuer, issuerShort)
				want[c.sha] = append(want[c.sha], c.names...)
			}
		}
		out[card] = append(out[card], c)
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}
	said, err := s.pages.read(ctx, q, want)
	if err != nil {
		return nil, err
	}
	for _, sources := range out {
		judge(sources, said)
	}
	return out, nil
}

// judge takes Held from the sources of one card whose text is not about it. The own page
// must name the card. A document linked from such a page need not: a bank's terms are
// often one paper for all its cards.
func judge(sources []cardSource, said map[string]*pageText) {
	ownPage := false
	for _, document := range []bool{false, true} {
		for i := range sources {
			c := &sources[i]
			if c.document != document || !c.Held || c.names == nil {
				continue
			}
			t := said[c.sha]
			named := t != nil && t.namesAny(c.names)
			switch {
			case t == nil:
				c.State = pageStateLabels[pageUnread]
			case t.gone:
				c.State = "says the page is not there"
			case !named && (!document || !ownPage):
				c.State = "does not name this card"
			case t.short:
				c.State = "has too little text"
			case !t.terms:
				c.State = "states no fees, benefits or terms"
			}
			c.Held = c.State == ""
			ownPage = ownPage || (!document && named && !t.gone)
		}
	}
}

// What a page must say to count. Generic words; no bank's or card's name.
const (
	minPageLetters = 400 // letters and digits, folded: a card's page has thousands
	minTermWords   = 2   // different subjects of termWords
	goneWithin     = 600 // an error page says so at its top
)

var (
	termWords = regexp.MustCompile(`\b(fee|charge|reward|cashback|cash back|benefit|feature|lounge|terms and condition|interest|` +
		`insurance|offer|discount|milestone|eligibility|limit|waiver|voucher|point)s?\b`)
	goneWords = regexp.MustCompile(` (404 error|error 404|404 not found|(page|url|file) (was |is |could |can )?(not|cannot) (be )?found|` +
		`page (you \w+ \w+ \w+ )?(does not|doesn t|no longer) exists?|page (is )?(no longer available|unavailable|not available)|(cannot|can t|could not|couldn t) find (the|that|this|your) page|` +
		`access denied|request rejected|just a moment|attention required|session (has )?expired|under maintenance) `)
)

// pageText is what is remembered of a stored text. The text of a hash never changes, so
// neither does this.
type pageText struct {
	short, gone, terms bool
	names              map[string]bool // whether it prints a name, for each asked so far
}

func (t *pageText) namesAny(names []string) bool {
	for _, n := range names {
		if t.names[n] {
			return true
		}
	}
	return false
}

// pageTexts remembers what stored texts say, so a page view reads only new ones.
type pageTexts struct {
	mu   sync.Mutex
	seen map[string]*pageText
}

// read answers for the texts in want, by hash, each with the names to look for.
func (p *pageTexts) read(ctx context.Context, q querier, want map[string][]string) (map[string]*pageText, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	out := map[string]*pageText{}
	var missing []string
	for sha, names := range want {
		t := p.seen[sha]
		known := t != nil
		for _, n := range names {
			if known {
				_, known = t.names[n]
			}
		}
		if known {
			out[sha] = t
		} else {
			missing = append(missing, sha)
		}
	}
	if len(missing) == 0 {
		return out, nil
	}
	rows, err := q.Query(ctx, `SELECT document_sha256, string_agg(text, ' ' ORDER BY page_no)
FROM raw_document_pages WHERE document_sha256 = ANY($1) GROUP BY document_sha256`, missing)
	if err != nil {
		return nil, err
	}
	var sha, text string
	_, err = pgx.ForEachRow(rows, []any{&sha, &text}, func() error {
		words := foldText(text)
		// Published anew and never changed: another page view may be reading the old one.
		t := &pageText{names: map[string]bool{}}
		if old := p.seen[sha]; old != nil {
			for n, v := range old.names {
				t.names[n] = v
			}
		}
		subjects := map[string]bool{}
		for _, m := range termWords.FindAllStringSubmatch(words, -1) {
			subjects[m[1]] = true
		}
		t.short = len(strings.ReplaceAll(words, " ", "")) < minPageLetters
		t.terms = len(subjects) >= minTermWords
		t.gone = goneWords.MatchString(words[:min(len(words), goneWithin)] + " ")
		for _, n := range want[sha] {
			t.names[n] = prints(words, n)
		}
		if p.seen == nil {
			p.seen = map[string]*pageText{}
		}
		p.seen[sha], out[sha] = t, t
		return nil
	})
	return out, err
}

func foldText(text string) string {
	return foldWords(strings.ReplaceAll(text, "\u2019", "'"))
}

// cardNames are the words that tell a card from its bank's others, folded, for each name
// it goes by: without the bank, the networks and "credit card"; without the bank
// alone when nothing else is left.
func cardNames(names []string, issuerNames ...string) []string {
	out := make([]string, 0, len(names))
	for _, n := range names {
		key := variantKey(strings.ReplaceAll(n, "\u2019", "'"), issuerNames...)
		if key == "" { // "RuPay Debit Card"
			key = foldText(n)
			for _, issuer := range issuerNames {
				key = removePhrase(key, foldText(issuer))
			}
			key = strings.TrimSpace(key)
		}
		if key != "" {
			out = append(out, key)
		}
	}
	return out
}

// prints reports whether every word of name is a word of words (folded), or the name
// stands there written as one ("MakeMyTrip" for "Make My Trip", and the reverse).
func prints(words, name string) bool {
	all := true
	for _, w := range strings.Fields(name) {
		all = all && strings.Contains(words, " "+w+" ")
	}
	joined := strings.ReplaceAll(name, " ", "")
	return all || (len(joined) >= 6 && strings.Contains(strings.ReplaceAll(words, " ", ""), joined))
}

// documentLabel is the text of the link the document was found by: discover writes
// "<card>: <link text>".
func documentLabel(description *string, url string) string {
	if description != nil {
		if _, text, ok := strings.Cut(*description, ": "); ok && text != "" {
			return clip(text, 80)
		}
	}
	return shortURL(url)
}

// noTerms reports whether a card is on hold because nothing of its own was read: no
// page, no terms, no benefits. A listed card is past this question.
func noTerms(lifecycle string, sources []cardSource) bool {
	if lifecycle != "candidate" {
		return false
	}
	for _, s := range sources {
		if s.Held {
			return false
		}
	}
	return true
}
