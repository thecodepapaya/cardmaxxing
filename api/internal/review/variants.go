package review

import (
	"slices"
	"strings"
)

// Grouping of a card's network variants on /discovered. Display only: which
// cards exist is decided by the scraper's discover stage, whose variant_key
// (scraper/scraper/discover/names.py) this mirrors; variants_test.go holds the
// same cases as its test.

// genericCardWords tell two cards apart from nothing.
var genericCardWords = []string{"card", "cards", "credit", "debit"}

// networkPhrases are the ways a page spells the networks, folded.
var networkPhrases = []string{"visa", "mastercard", "master card", "rupay", "amex", "american express", "diners"}

// foldWords is text as lower-case ASCII words with one space on each side.
func foldWords(text string) string {
	mapped := strings.Map(func(r rune) rune {
		switch {
		case r >= 'a' && r <= 'z', r >= '0' && r <= '9':
			return r
		case r > 127 && r != '\u00a0' && r != '\u2013' && r != '\u2014':
			return -1
		}
		return ' '
	}, strings.ReplaceAll(strings.ToLower(text), "&", " and "))
	return " " + strings.Join(strings.Fields(mapped), " ") + " "
}

func removePhrase(words, phrase string) string {
	if strings.TrimSpace(phrase) == "" {
		return words
	}
	for strings.Contains(words, phrase) {
		words = strings.Replace(words, phrase, " ", 1)
	}
	return words
}

// variantKey is what is left of a card's name without its bank, the networks
// and the generic words: equal for one card on several networks.
func variantKey(name string, issuerNames ...string) string {
	words := foldWords(name)
	issuers := slices.Clone(issuerNames)
	slices.SortFunc(issuers, func(a, b string) int { return len(b) - len(a) })
	for _, n := range issuers {
		words = removePhrase(words, foldWords(n))
	}
	for _, p := range networkPhrases {
		words = removePhrase(words, " "+p+" ")
	}
	for _, g := range genericCardWords {
		words = removePhrase(words, " "+g+" ")
	}
	return strings.TrimSpace(words)
}

// namesNetwork reports whether a card's name says the network.
func namesNetwork(name, network string) bool {
	words := foldWords(name)
	phrases := map[string][]string{"mastercard": {" mastercard ", " master card "}, "amex": {" amex ", " american express "}}[network]
	if phrases == nil {
		phrases = []string{" " + network + " "}
	}
	return slices.ContainsFunc(phrases, func(p string) bool { return strings.Contains(words, p) })
}

// variantBase is the id a variant's id was made from (<base>-<network>), or "".
func variantBase(id string) string {
	for _, n := range cardNetworks {
		if base, ok := strings.CutSuffix(id, "-"+n); ok {
			return base
		}
	}
	return ""
}

// groupVariants orders an issuer's shown cards so that the variants of one card
// stand together, in the place of the first, and names each group of two or
// more on its first card. listed are the issuer's cards already in the catalog.
func groupVariants(issuerNames []string, cards, listed []*discCard) []*discCard {
	byID := map[string]*discCard{}
	for _, c := range slices.Concat(listed, cards) {
		byID[c.ID] = c
	}
	keyOf := func(c *discCard) string {
		if base := byID[variantBase(c.ID)]; base != nil {
			c = base // a variant stays with its base when one of them is renamed
		}
		return c.Kind + "|" + variantKey(c.Name, issuerNames...)
	}
	shown := map[string]bool{}
	groups := map[string][]*discCard{}
	var order []string
	for _, c := range cards {
		k := keyOf(c)
		if groups[k] == nil {
			order = append(order, k)
		}
		groups[k] = append(groups[k], c)
		shown[c.ID] = true
	}
	listedOn := map[string][]*discCard{}
	for _, c := range listed {
		if !shown[c.ID] {
			k := keyOf(c)
			listedOn[k] = append(listedOn[k], c)
		}
	}
	out := make([]*discCard, 0, len(cards))
	for _, k := range order {
		g := groups[k]
		if len(g)+len(listedOn[k]) > 1 {
			head := &variantGroup{Name: g[0].Name, Rows: len(g), Listed: listedOn[k]}
			for _, c := range slices.Concat(g, listedOn[k]) {
				if len(c.Name) < len(head.Name) {
					head.Name = c.Name
				}
			}
			g[0].Group = head
			for _, c := range g {
				c.Grouped = true
			}
		}
		out = append(out, g...)
	}
	return out
}

// variantGroup heads the rows of one card on several networks.
type variantGroup struct {
	Name   string
	Rows   int
	Listed []*discCard // its variants already in the catalog
}
