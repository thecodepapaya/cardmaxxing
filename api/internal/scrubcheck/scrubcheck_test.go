package scrubcheck

import (
	"bytes"
	"encoding/json"
	"math/rand"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
	"unicode"
)

const specDir = "../../../docs/specs"

// TestEmbeddedCopyMatchesSpec: the embedded file is the spec file, byte for byte.
func TestEmbeddedCopyMatchesSpec(t *testing.T) {
	spec, err := os.ReadFile(filepath.Join(specDir, "scrub-check", "scrub-check.json"))
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(spec, rulesJSON) {
		t.Fatal("internal/scrubcheck/scrub-check.json differs from docs/specs/scrub-check/scrub-check.json: run `go generate ./internal/scrubcheck`")
	}
}

type fixtureCase struct {
	Note   string `json:"note"`
	Text   string `json:"text"`
	Repeat int    `json:"repeat"`
	Expect string `json:"expect"`
	Rule   string `json:"rule"`
	Reason string `json:"reason"`
}

func loadFixtures(t *testing.T) map[string][]fixtureCase {
	t.Helper()
	files, _ := filepath.Glob(filepath.Join(specDir, "fixtures", "scrub", "*.json"))
	if len(files) < 3 {
		t.Fatalf("expected the scrub fixtures, found %v", files)
	}
	out := map[string][]fixtureCase{}
	for _, f := range files {
		b, err := os.ReadFile(f)
		if err != nil {
			t.Fatal(err)
		}
		var fx struct {
			Cases []fixtureCase `json:"cases"`
		}
		if err := json.Unmarshal(b, &fx); err != nil {
			t.Fatalf("%s: %v", f, err)
		}
		out[filepath.Base(f)] = fx.Cases
	}
	return out
}

// TestConformanceFixtures runs every shared fixture; the Kotlin guard runs the
// same files and must reach the same verdict, rule and reason.
func TestConformanceFixtures(t *testing.T) {
	n := 0
	seen := map[string]bool{}
	for name, cases := range loadFixtures(t) {
		for i, c := range cases {
			text := c.Text
			if c.Repeat > 0 {
				text = strings.Repeat(c.Text, c.Repeat)
			}
			v := Check(text)
			switch {
			case c.Expect == "accept" && v != nil:
				t.Errorf("%s[%d] %q: want accept, got %s (%s)", name, i, short(text), v.RuleID, v.Reason)
			case c.Expect == "reject" && v == nil:
				t.Errorf("%s[%d] %q: want reject by %s, got accept", name, i, short(text), c.Rule)
			case c.Expect == "reject" && (v.RuleID != c.Rule || v.Reason != c.Reason):
				t.Errorf("%s[%d] %q: want %s/%s, got %s/%s", name, i, short(text), c.Rule, c.Reason, v.RuleID, v.Reason)
			}
			if v != nil {
				seen[v.RuleID] = true
			}
			n++
		}
	}
	for _, r := range Rules.rules {
		if !seen[r.id] {
			t.Errorf("no fixture is refused by rule %s", r.id)
		}
	}
	t.Logf("%d fixture cases", n)
}

func short(s string) string {
	if len([]rune(s)) > 60 {
		return string([]rune(s)[:60]) + "..."
	}
	return s
}

// The two hand-written checks this file replaced (2026-12-23), kept here
// only as references: the shared rules must refuse everything either refused.
var (
	oldGo = []*regexp.Regexp{
		regexp.MustCompile(`\p{Nd}{4,}`),
		regexp.MustCompile(`(?i)(?:\brs\.?|\binr|₹) ?\p{Nd}`),
		regexp.MustCompile(`[A-Za-z0-9._-]@[A-Za-z]`),
		regexp.MustCompile(`(?i)\bhttps?://|\bwww\.`),
	}
	oldGoMax = 2000
)

// oldKotlinRefuses mirrors the text rules of the old ScrubbedPayloadGuard.problem
// that Go's regexp can express: blank, longer than 2000, any Java whitespace or
// U+0085/U+00A0/U+2007/U+202F other than U+0020, the dotless/dotted I in INR
// (Java UNICODE_CASE). Its other rules equal oldGo's or are weaker.
func oldKotlinRefuses(s string) bool {
	if strings.TrimFunc(s, func(r rune) bool { return r == ' ' || javaWhitespace(r) || unicode.IsSpace(r) }) == "" {
		return true
	}
	if len([]rune(s)) > oldGoMax {
		return true
	}
	for _, r := range s {
		if r != ' ' && (javaWhitespace(r) || r == 0x85 || r == 0xA0 || r == 0x2007 || r == 0x202F) {
			return true
		}
	}
	return regexp.MustCompile(`(?:^|[^A-Za-z0-9_])[İı][Nn][Rr] ?\p{Nd}`).MatchString(s)
}

// javaWhitespace is java.lang.Character.isWhitespace.
func javaWhitespace(r rune) bool {
	switch {
	case r >= 0x09 && r <= 0x0D, r >= 0x1C && r <= 0x20:
		return true
	case r == 0xA0 || r == 0x2007 || r == 0x202F:
		return false
	}
	return unicode.In(r, unicode.Zs, unicode.Zl, unicode.Zp)
}

func oldRefuses(s string) bool {
	if len([]rune(s)) > oldGoMax {
		return true
	}
	for _, re := range oldGo {
		if re.MatchString(s) {
			return true
		}
	}
	return oldKotlinRefuses(s)
}

// TestNeverWeakerThanTheOldChecks: on random texts over an alphabet rich in
// the characters the rules care about, every text either old check refused is
// still refused.
func TestNeverWeakerThanTheOldChecks(t *testing.T) {
	alphabet := []rune("0123456789 .,-_/:@XxRrSsIiNnHhTtPpWwac{}₹ſİıK\u212A\u00a0\u2009\n\t\u001c٣१１𝟎")
	rng := rand.New(rand.NewSource(20261223))
	refused, accepted := 0, 0
	for i := 0; i < 200000; i++ {
		r := make([]rune, 1+rng.Intn(16))
		for j := range r {
			r[j] = alphabet[rng.Intn(len(alphabet))]
		}
		s := string(r)
		v := Check(s)
		if oldRefuses(s) && v == nil {
			t.Fatalf("accepted %q, which an old check refused", s)
		}
		if v == nil {
			accepted++
		} else {
			refused++
		}
	}
	if accepted == 0 || refused == 0 {
		t.Fatalf("degenerate sample: %d refused, %d accepted", refused, accepted)
	}
	// The old checks' own regression lists, word for word.
	for _, s := range []string{"Rs.500 spent", "₹ 99 spent", "Rs.५ spent", "Sent to someone@okbank", "See www.example.com",
		"See HTTP://EXAMPLE.COM", "Card XX12３४", "a\nb", "   ", ""} {
		if Check(s) == nil {
			t.Errorf("accepted %q", s)
		}
	}
}

func TestParseRefusesWhatItDoesNotUnderstand(t *testing.T) {
	for _, bad := range []string{
		`{"format_version":2,"pattern_input":[],"rules":[{"id":"a","kind":"reject_match","pattern":"x","reason":"unscrubbed_text","message":"m"}]}`,
		`{"format_version":1,"pattern_input":["lowercase"],"rules":[{"id":"a","kind":"reject_match","pattern":"x","reason":"unscrubbed_text","message":"m"}]}`,
		`{"format_version":1,"pattern_input":[],"rules":[{"id":"a","kind":"fuzzy","reason":"unscrubbed_text","message":"m"}]}`,
		`{"format_version":1,"pattern_input":[],"rules":[{"id":"a","kind":"reject_match","pattern":"(","reason":"unscrubbed_text","message":"m"}]}`,
		`{"format_version":1,"pattern_input":[],"rules":[{"id":"a","kind":"forbid_code_points","code_points":["U+0020-U+0010"],"reason":"not_canonical","message":"m"}]}`,
		`{"format_version":1,"pattern_input":[],"rules":[]}`,
	} {
		if _, err := Parse([]byte(bad)); err == nil {
			t.Errorf("parsed %s", bad)
		}
	}
}
