package review

import (
	"crypto/sha256"
	"errors"
	"fmt"
	"net/http"
	"slices"
	"strings"
)

// askAbove is how many rows one click may change without a second look.
const askAbove = 5

// askFirst is returned instead of a redirect by an action that needs a yes: the
// transaction is rolled back and the page says what would happen. The yes is
// the same request with sure=<Sure>, which names the listed rows (sureOf).
type askFirst struct {
	Nav, Title, Text, Yes string
	Danger                bool
	Action, Back          string // addresses without base
	Fields                []formField
	Sure                  string
	Again                 bool     // the page, or an earlier yes, was about other rows
	Names                 []string // what would change, one line each
	Skips                 []skipLine
}

type formField struct{ Name, Value string }

func (a *askFirst) Error() string { return "needs a yes: " + a.Title }

// repeat carries the named fields of the form that is asked about.
func (a *askFirst) repeat(r *http.Request, names ...string) *askFirst {
	for _, n := range names {
		for _, v := range r.PostForm[n] {
			a.Fields = append(a.Fields, formField{n, v})
		}
	}
	return a
}

// sureOf is the yes to exactly these rows: their number and a digest of what the
// question lists. It proves nothing about who asks (the login and the same-origin
// check do); it makes a yes void when other rows, even as many, would be changed.
func sureOf(rows []string, what ...string) string {
	sum := sha256.Sum256([]byte(strings.Join(what, "\t") + "\n" + strings.Join(rows, "\n")))
	return fmt.Sprintf("%d-%x", len(rows), sum[:8])
}

// seenOf names the rows that a button of the page confirms; changedSince reports whether they
// are others by now. A few rows are confirmed without a question, but none that was not shown.
func seenOf(rows []string) string {
	rows = slices.Clone(rows)
	slices.Sort(rows)
	return sureOf(rows, "seen")
}

func changedSince(r *http.Request, rows []string) bool {
	seen := r.PostFormValue("seen")
	return seen != "" && seen != seenOf(rows)
}

func agreed(r *http.Request, sure string) bool { return r.PostFormValue("sure") == sure }

// ask renders the question err holds, if it is one.
func (s *server) ask(w http.ResponseWriter, r *http.Request, err error) bool {
	var a *askFirst
	if !errors.As(err, &a) {
		return false
	}
	a.Again = a.Again || r.PostFormValue("sure") != ""
	counts, err := s.waiting(r.Context())
	if err != nil {
		s.fail(w, r, err)
		return true
	}
	s.render(w, r, http.StatusOK, "ask", map[string]any{"Nav": a.Nav, "Counts": counts, "A": a})
	return true
}
