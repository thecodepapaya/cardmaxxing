package review

// Several cards of one bank at once (server-interfaces.md 3.5, /selected; P48).

import (
	"context"
	"errors"
	"net/http"
	"net/url"
	"slices"
	"strconv"
	"strings"

	"github.com/jackc/pgx/v5"
)

// skipReasons are why a card of a bulk action is left as it is, by the key the
// redirect carries, in the order the page lists them.
var skipReasons = []option{
	{"dup", "possible duplicate: say whether it is the same card first"},
	{"gone", "no longer on the bank's page: keep it or mark it discontinued first"},
	{"terms", "no page with its terms or benefits was read yet"},
	{"network", "no network yet: set it first"},
	{"name", "name not settled: correct it or say it is right first"},
	{"sitemap", "known only from the bank's sitemap: confirm it on its own row if the bank still sells it"},
	{"blocked", "needs a decision of its own first"},
	{"late", "found or changed after you opened the page: look at it first"},
	{"rejected", "rejected: undo that first"},
	{"nofact", "not found on a page yet"},
	{"listed", "already in the catalog, with nothing to reject"},
	{"published", "already published"},
	{"hasnet", "has a network already: change it on the card"},
	{"taken", "the bank already has a card of that name on that network"},
	{"same", "nothing to change"},
	{"other", "could not be decided here: open the card"},
}

const maxSkipsShown = 12 // named in the address after a bulk action

// skipError is a refusal that a bulk action turns into a skipped card.
type skipError struct {
	why string
	err error
}

func (e *skipError) Error() string { return e.err.Error() }
func (e *skipError) Unwrap() error { return e.err }

func skipped(why string, err error) error { return &skipError{why, err} }

// blockKey is the skip reason for what inBulk refuses.
func blockKey(network *string, f cardFlags) string {
	switch {
	case inBulk(network, f):
		return ""
	case len(f.DupConflicts) > 0:
		return "dup"
	case len(f.NotListedConflicts) > 0:
		return "gone"
	case f.NameCheck != "":
		return "name"
	case f.NoTerms:
		return "terms"
	case network == nil:
		return "network"
	case f.SitemapOnly:
		return "sitemap"
	}
	return "blocked"
}

// skipLine is one reason and the cards it holds back.
type skipLine struct {
	Reason string
	What   string // what Names are, "cards" when empty
	Names  []string
}

type skippedCard struct{ why, id, name string }

func skipLines(cards []skippedCard) []skipLine {
	var out []skipLine
	for _, reason := range skipReasons {
		l := skipLine{Reason: reason.Label}
		for _, c := range cards {
			if c.why == reason.ID {
				l.Names = append(l.Names, c.name)
			}
		}
		if l.Names != nil {
			out = append(out, l)
		}
	}
	return out
}

// Pick reports whether the card can be ticked under the filter.
func (c *discCard) Pick(show string) bool {
	if show == showConfirmed || show == showRejected {
		return c.In(show)
	}
	return c.NeedsOwner()
}

// bulkDone says, per action, what the page reports: "3 cards" + this.
var bulkDone = map[string]string{"confirm": "confirmed", "reject": "rejected", "network": "given a network", "undo": "waiting again"}

// selectedCards runs one action on the ticked cards of a bank, or on all that
// the page listed. Each card goes through the single action; one that it
// refuses is skipped.
func (s *server) selectedCards(r *http.Request) (string, error) {
	ctx := r.Context()
	issuer, do := r.PathValue("id"), r.PostFormValue("do")
	view := cardsViewOf(r.URL.Query())
	if bulkDone[do] == "" {
		return "", badRequest("unknown action")
	}
	network := r.PostFormValue("set_network")
	if do == "network" && !slices.Contains(cardNetworks, network) {
		return "", badRequest("choose the network to set on the ticked cards")
	}
	if show := r.URL.Query().Get("show"); show != view.Show {
		return "", badRequest("unknown filter") // "all" must not grow to every card of the bank
	}
	seen, err := strconv.ParseInt(r.PostFormValue("seen"), 10, 64)
	if err != nil || seen < 0 {
		return "", badRequest("the form does not say what the page showed; reload the page")
	}
	ids := slices.Clone(r.PostForm["card"])
	if r.PostFormValue("all") != "" {
		page, err := s.loadCards(ctx, view, issuer)
		if err != nil {
			return "", err
		}
		ids = nil
		if i := page.byID[issuer]; i != nil {
			for _, c := range i.Cards {
				if c.Pick(view.Show) {
					ids = append(ids, c.ID)
				}
			}
		}
		if len(ids) == 0 {
			return discoveredRedirect("unchanged", issuer), nil
		}
	}
	if len(ids) == 0 {
		return "", badRequest("tick at least one card")
	}
	slices.Sort(ids) // one lock order
	ids = slices.Compact(ids)

	tx, err := s.begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var bank string
	err = tx.QueryRow(ctx, `SELECT name FROM issuers WHERE id = $1`, issuer).Scan(&bank)
	if noRows(err) {
		return "", notFound("issuer")
	}
	if err != nil {
		return "", err
	}
	// Only this bank's cards: any other id is no card of the page and is ignored.
	rows, err := tx.Query(ctx, `SELECT id FROM card_products WHERE issuer_id = $1 AND id = ANY($2) ORDER BY id FOR UPDATE`, issuer, ids)
	if err != nil {
		return "", err
	}
	if ids, err = pgx.CollectRows(rows, pgx.RowTo[string]); err != nil {
		return "", err
	}
	flags, err := s.cardOpenFlags(ctx, tx, ids)
	if err != nil {
		return "", err
	}
	rows, err = tx.Query(ctx, `SELECT DISTINCT entity_id FROM extracted_facts WHERE entity_type = 'card_product' AND field = 'identity'
AND status IN ('staging', 'conflict') AND review_decision IS NULL AND id > $1 AND entity_id = ANY($2)`, seen, ids)
	if err != nil {
		return "", err
	}
	late, err := pgx.CollectRows(rows, pgx.RowTo[string])
	if err != nil {
		return "", err
	}

	// The single actions read the network and the note from their form.
	one := &http.Request{PostForm: url.Values{"note": r.PostForm["note"]}}
	if do == "network" {
		one.PostForm.Set("network", network)
	}
	var done, changed []string
	var left []skippedCard
	for _, id := range ids {
		c, err := lockCard(ctx, tx, id)
		if err != nil {
			return "", err
		}
		why := ""
		if do != "undo" && slices.Contains(late, id) {
			why = "late"
		}
		if why == "" {
			if why, err = s.oneOfSeveral(ctx, tx, one, do, c, *flags[id]); err != nil {
				return "", err
			}
		}
		if why != "" {
			left = append(left, skippedCard{why, id, c.Name})
			continue
		}
		done = append(done, cardLine(c.Name, c.Network))
		changed = append(changed, id+"\t"+cardLine(c.Name, c.Network))
	}
	if sure := sureOf(changed, do, network); len(done) > askAbove && !agreed(r, sure) {
		return "", askCards(do, bank, network, len(done), sure).at(view, issuer, "/selected").
			list(done, left).repeat(r, "do", "card", "all", "seen", "set_network", "note")
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	extra := []string{"do", do, "n", strconv.Itoa(len(done)), "left", strconv.Itoa(len(left))}
	to := discoveredRedirect("bulk_cards", issuer, extra...)
	return withSkips(to, left)
}

// oneOfSeveral runs the single action on one card in a savepoint. It returns
// why the card is left as it is, "" when it was changed.
func (s *server) oneOfSeveral(ctx context.Context, tx pgx.Tx, r *http.Request, do string, c *cardRow, f cardFlags) (string, error) {
	switch {
	case do == "confirm" && c.Lifecycle != "rejected":
		// Whatever keeps a card out of bulk confirm is said by inBulk.
		if why := blockKey(c.Network, f); why != "" {
			return why, nil
		}
	case do == "network" && c.Network != nil:
		return "hasnet", nil // the bank's own words, or the owner's: changed one by one
	}
	sp, err := tx.Begin(ctx)
	if err != nil {
		return "", err
	}
	defer func() { _ = sp.Rollback(ctx) }()
	var msg string
	switch do {
	case "confirm":
		msg, err = s.confirmCard(ctx, sp, r, c)
	case "reject":
		msg, err = s.rejectCard(ctx, sp, r, c)
	case "network":
		msg, err = s.editCard(ctx, sp, r, c)
	case "undo":
		msg, err = s.undoCard(ctx, sp, c)
	}
	var se *skipError
	var he *httpError
	switch {
	case errors.As(err, &se):
		return se.why, nil
	case errors.As(err, &he):
		return "other", nil
	case err != nil:
		return "", err
	case msg == "unchanged":
		return "same", nil
	}
	return "", sp.Commit(ctx)
}

func cardLine(name string, network *string) string {
	if network == nil {
		return name
	}
	return name + ", " + networkLabel(*network)
}

// askCards is the question before a bulk action on n cards.
func askCards(do, bank, network string, n int, sure string) *askFirst {
	count := strconv.Itoa(n) + " cards"
	a := &askFirst{Nav: "discovered", Sure: sure, Yes: "Yes, " + do + " " + count}
	switch do {
	case "confirm":
		a.Title = "Confirm " + count + " of " + bank + "?"
		a.Text = "The next nightly run lists them and phones get them after it. Until then you can undo it under Confirmed."
	case "reject":
		a.Title, a.Danger = "Reject "+count+" of "+bank+"?", true
		a.Text = "They stay out of the catalog and are not proposed again. You can undo it under Rejected."
	case "network":
		a.Title = "Set " + networkLabel(network) + " on " + count + " of " + bank + "?"
		a.Text = "They still wait for your confirmation after that."
		a.Yes = "Yes, set " + networkLabel(network) + " on " + count
	case "undo":
		a.Title = "Bring " + count + " of " + bank + " back?"
		a.Text = "Your decisions on them are taken back and they wait again."
		a.Yes = "Yes, bring " + count + " back"
	}
	return a
}

// at sets where the answer goes, on the page of one bank in the owner's view.
func (a *askFirst) at(v cardsView, issuer, action string) *askFirst {
	a.Action, a.Back = "/discovered/issuers/"+issuer+action+v.Query(), v.at(issuer)
	return a
}

func (a *askFirst) list(names []string, left []skippedCard) *askFirst {
	a.Names, a.Skips = names, skipLines(left)
	return a
}

// withSkips adds the skipped cards to a redirect, as reason:id.
func withSkips(to string, left []skippedCard) (string, error) {
	u, err := url.Parse(to)
	if err != nil {
		return "", err
	}
	q := u.Query()
	for _, c := range left[:min(len(left), maxSkipsShown)] {
		q.Add("skip", c.why+":"+c.id)
	}
	u.RawQuery = q.Encode()
	return u.String(), nil
}

// bulkResult is what the page says after a bulk action.
type bulkResult struct {
	Done       int
	Verb       string
	Left, More int // skipped, and how many of them are not named
	Skips      []skipLine
}

// bulkResultOf reads the redirect's values: numbers, reasons that exist and the
// ids of cards the page has loaded. Anything else is dropped.
func bulkResultOf(q url.Values, cards map[string]*discCard) *bulkResult {
	verb := bulkDone[q.Get("do")]
	done, _ := strconv.Atoi(q.Get("n"))
	left, _ := strconv.Atoi(q.Get("left"))
	if verb == "" || done < 0 || left < 0 {
		return nil
	}
	var named []skippedCard
	for _, v := range q["skip"] {
		why, id, _ := strings.Cut(v, ":")
		known := slices.ContainsFunc(skipReasons, func(o option) bool { return o.ID == why })
		if c := cards[id]; c != nil && known && len(named) < maxSkipsShown {
			named = append(named, skippedCard{why, id, c.Name})
		}
	}
	return &bulkResult{Done: done, Verb: verb, Left: left, More: max(0, left-len(named)), Skips: skipLines(named)}
}
