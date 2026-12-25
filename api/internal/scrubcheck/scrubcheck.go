// Package scrubcheck answers "is this text really scrubbed?" for the server.
//
// The rules are not written here. They are data: data/pack/scrub_rules.json,
// the scrub_rules part of the data pack, which the phone's last check before upload
// also applies, so the two checks cannot drift (D68, D107). This package is a generic
// interpreter of that file (semantics: docs/specs/scrub-check.md).
//
// scrub-check.json in this directory is a byte-for-byte copy, because go:embed
// cannot reach outside the module. Refresh it with `go generate ./internal/scrubcheck`;
// TestEmbeddedCopyMatchesPack and tools/spec-check fail while it differs.
package scrubcheck

//go:generate cp ../../../data/pack/scrub_rules.json scrub-check.json

import (
	"crypto/sha256"
	_ "embed"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"regexp"
	"strconv"
	"strings"
	"unicode"
	"unicode/utf8"
)

//go:embed scrub-check.json
var rulesJSON []byte

// SHA256 names the embedded rule set: the hash its scrub_rules part has in the
// data pack. A phone that checked with it sends the same value.
var SHA256 = func() string {
	sum := sha256.Sum256(rulesJSON)
	return hex.EncodeToString(sum[:])
}()

// Reason values of the rule file (scrub-check.schema.json $defs/reason).
const (
	ReasonEmpty        = "text_empty"
	ReasonTooLong      = "text_too_long"
	ReasonNotCanonical = "not_canonical"
	ReasonUnscrubbed   = "unscrubbed_text"
)

// Violation is the first rule a text breaks. Message never quotes the text.
type Violation struct {
	RuleID  string
	Reason  string
	Message string
}

type cpRange struct{ lo, hi rune }

type rule struct {
	id, kind, reason, message string
	re                        *regexp.Regexp
	max                       int
	ranges                    []cpRange
}

// RuleSet is a loaded rule file.
type RuleSet struct {
	foldDigits, pad bool
	rules           []rule
}

type fileJSON struct {
	FormatVersion int      `json:"format_version"`
	PatternInput  []string `json:"pattern_input"`
	Rules         []struct {
		ID         string   `json:"id"`
		Kind       string   `json:"kind"`
		Reason     string   `json:"reason"`
		Message    string   `json:"message"`
		Pattern    string   `json:"pattern"`
		Max        int      `json:"max"`
		CodePoints []string `json:"code_points"`
	} `json:"rules"`
}

// Parse loads a rule file. Unknown kinds, steps or versions are errors, so an
// old binary never silently skips a rule it does not understand.
func Parse(b []byte) (*RuleSet, error) {
	var f fileJSON
	if err := json.Unmarshal(b, &f); err != nil {
		return nil, err
	}
	if f.FormatVersion != 1 {
		return nil, fmt.Errorf("unsupported format_version %d", f.FormatVersion)
	}
	rs := &RuleSet{}
	for _, s := range f.PatternInput {
		switch s {
		case "fold_decimal_digits":
			rs.foldDigits = true
		case "pad_with_spaces":
			rs.pad = true
		default:
			return nil, fmt.Errorf("unknown pattern_input step %q", s)
		}
	}
	if len(f.Rules) == 0 {
		return nil, fmt.Errorf("no rules")
	}
	for _, r := range f.Rules {
		x := rule{id: r.ID, kind: r.Kind, reason: r.Reason, message: r.Message}
		switch r.Kind {
		case "require_match", "reject_match":
			re, err := regexp.Compile(r.Pattern)
			if err != nil {
				return nil, fmt.Errorf("rule %s: %w", r.ID, err)
			}
			x.re = re
		case "max_code_points":
			if r.Max < 1 {
				return nil, fmt.Errorf("rule %s: bad max", r.ID)
			}
			x.max = r.Max
		case "forbid_code_points":
			for _, s := range r.CodePoints {
				cr, err := parseRange(s)
				if err != nil {
					return nil, fmt.Errorf("rule %s: %w", r.ID, err)
				}
				x.ranges = append(x.ranges, cr)
			}
			if len(x.ranges) == 0 {
				return nil, fmt.Errorf("rule %s: no code points", r.ID)
			}
		default:
			return nil, fmt.Errorf("rule %s: unknown kind %q", r.ID, r.Kind)
		}
		rs.rules = append(rs.rules, x)
	}
	return rs, nil
}

func parseRange(s string) (cpRange, error) {
	lo, hi, isRange := strings.Cut(s, "-")
	a, err := parseCP(lo)
	if err != nil {
		return cpRange{}, err
	}
	if !isRange {
		return cpRange{a, a}, nil
	}
	b, err := parseCP(hi)
	if err != nil || b < a {
		return cpRange{}, fmt.Errorf("bad code point range %q", s)
	}
	return cpRange{a, b}, nil
}

func parseCP(s string) (rune, error) {
	if !strings.HasPrefix(s, "U+") {
		return 0, fmt.Errorf("bad code point %q", s)
	}
	n, err := strconv.ParseUint(s[2:], 16, 32)
	if err != nil || n > unicode.MaxRune {
		return 0, fmt.Errorf("bad code point %q", s)
	}
	return rune(n), nil
}

// patternInput applies the file's pattern_input steps in order.
func (rs *RuleSet) patternInput(text string) string {
	if rs.foldDigits {
		text = strings.Map(func(r rune) rune {
			if (r < '0' || r > '9') && unicode.Is(unicode.Nd, r) {
				return '0'
			}
			return r
		}, text)
	}
	if rs.pad {
		text = " " + text + " "
	}
	return text
}

// Check returns the first rule, in file order, that text breaks; nil means it
// may be accepted. keep, when non-nil, limits the check to the rules it keeps.
func (rs *RuleSet) Check(text string, keep func(reason string) bool) *Violation {
	var in string
	prepared := false
	for i := range rs.rules {
		r := &rs.rules[i]
		if keep != nil && !keep(r.reason) {
			continue
		}
		broken := false
		switch r.kind {
		case "require_match", "reject_match":
			if !prepared {
				in, prepared = rs.patternInput(text), true
			}
			broken = r.re.MatchString(in) == (r.kind == "reject_match")
		case "max_code_points":
			broken = utf8.RuneCountInString(text) > r.max
		case "forbid_code_points":
			for _, c := range text {
				if r.forbids(c) {
					broken = true
					break
				}
			}
		}
		if broken {
			return &Violation{RuleID: r.id, Reason: r.reason, Message: r.message}
		}
	}
	return nil
}

func (r *rule) forbids(c rune) bool {
	for _, x := range r.ranges {
		if c >= x.lo && c <= x.hi {
			return true
		}
	}
	return false
}

// Rules is the embedded rule set. It is parsed once at start-up; a bad file
// fails the build's tests and stops the server, never weakens the check.
var Rules = mustParse(rulesJSON)

func mustParse(b []byte) *RuleSet {
	rs, err := Parse(b)
	if err != nil {
		panic("scrubcheck: embedded scrub-check.json: " + err.Error())
	}
	return rs
}

// Check checks text against the embedded rule set with every rule.
func Check(text string) *Violation { return Rules.Check(text, nil) }
