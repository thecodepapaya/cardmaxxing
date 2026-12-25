package review

// The search box of /discovered, /banks and /senders (server-interfaces.md 3.5,
// Search). What is typed is only compared: in Go, or in SQL as a parameter.

import (
	"net/url"
	"slices"
	"strings"
	"unicode"
)

const maxSearch = 80 // characters

// searchText is a search as the page repeats it, and its words in lower case.
func searchText(raw string) (string, []string) {
	q := []rune(strings.Join(strings.Fields(strings.Map(func(r rune) rune {
		if !unicode.IsPrint(r) {
			return ' '
		}
		return r
	}, raw)), " "))
	if len(q) > maxSearch {
		q = q[:maxSearch]
	}
	s := strings.TrimSpace(string(q))
	return s, strings.Fields(strings.ToLower(s))
}

// matches reports whether every word is somewhere in the fields.
func matches(words []string, fields ...string) bool {
	hay := strings.ToLower(strings.Join(fields, "\n"))
	return !slices.ContainsFunc(words, func(w string) bool { return !strings.Contains(hay, w) })
}

// cardsView is which part of /discovered the owner is looking at.
type cardsView struct {
	Show, Q string
	words   []string
}

var cardFilters = []string{showReady, showTerms, showNetwork, showCheck, showConfirmed, showRejected}

// cardsViewOf rebuilds the view from an address; a filter that does not exist is dropped.
func cardsViewOf(q url.Values) cardsView {
	var v cardsView
	if show := q.Get("show"); slices.Contains(cardFilters, show) {
		v.Show = show
	}
	v.Q, v.words = searchText(q.Get("q"))
	return v
}

func (v cardsView) addTo(q url.Values) {
	if v.Show != "" {
		q.Set("show", v.Show)
	}
	if v.Q != "" {
		q.Set("q", v.Q)
	}
}

// Query is the view as the end of an address, "" for the plain page.
func (v cardsView) Query() string {
	q := url.Values{}
	v.addTo(q)
	return queryPart(q)
}

// With is the address part of the same search under another filter.
func (v cardsView) With(show string) string { return cardsView{Show: show, Q: v.Q}.Query() }

// at is the page address of one bank in this view.
func (v cardsView) at(issuer string) string {
	q := url.Values{"open": {issuer}}
	v.addTo(q)
	return "/discovered?" + q.Encode() + "#i-" + issuer
}

func queryPart(q url.Values) string {
	if len(q) == 0 {
		return ""
	}
	return "?" + q.Encode()
}
