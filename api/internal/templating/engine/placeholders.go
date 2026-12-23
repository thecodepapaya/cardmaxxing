package engine

import (
	"fmt"
	"regexp"
	"strings"
	"time"
)

// Placeholders of scrubbed text (template-format.md section 9) and the
// server-side rehydration check (9.3, rule T10).

// PlaceholderNames is the vocabulary of section 9.1.
var PlaceholderNames = []string{"AMT", "BAL", "CARD4", "ACCT", "REF", "DATE", "TIME", "NAME", "VPA",
	"MERCHANT", "NUM", "PHONE", "EMAIL", "URL"}

var rePlaceholder = regexp.MustCompile(`\{([A-Z0-9]+)(?::([^{}]*))?\}`)

// containsPlaceholder implements the T09 test: remove every backslash, then
// look for "{" + name + "}" or "{" + name + ":".
func containsPlaceholder(pattern string) bool {
	s := strings.ReplaceAll(pattern, `\`, "")
	for _, n := range PlaceholderNames {
		if strings.Contains(s, "{"+n+"}") || strings.Contains(s, "{"+n+":") {
			return true
		}
	}
	return false
}

// SampleSet is one column of the table in section 9.3.
type SampleSet struct {
	Name   string
	Values map[string]string // placeholder name -> literal value (not DATE or TIME)
	Date   time.Time         // calendar date for {DATE:fmt}
	Hour   int               // clock time for {TIME:fmt}
	Minute int
	Second int
}

// SampleSets are sets A and B of section 9.3.
var SampleSets = []SampleSet{
	{
		Name: "A",
		Values: map[string]string{
			"AMT": "1,234.56", "BAL": "98,765.43", "CARD4": "4321", "ACCT": "5566", "REF": "600112345678",
			"NAME": "TEST USER", "VPA": "merchant01@ybl", "MERCHANT": "ACME STORE", "NUM": "125",
			"PHONE": "9000000001", "EMAIL": "user@example.com", "URL": "https://example.com/a1",
		},
		Date: time.Date(2026, 11, 5, 0, 0, 0, 0, time.UTC),
		Hour: 9, Minute: 5, Second: 7,
	},
	{
		Name: "B",
		Values: map[string]string{
			"AMT": "50", "BAL": "7,00,000.00", "CARD4": "9087", "ACCT": "778", "REF": "700298765431",
			"NAME": "Sample Person", "VPA": "sample.payee-2@oksbi", "MERCHANT": "Blue Kettle Cafe Pvt Ltd",
			"NUM": "2,400", "PHONE": "18000000002", "EMAIL": "x.y@example.org", "URL": "https://example.org/b/2",
		},
		Date: time.Date(2027, 1, 28, 0, 0, 0, 0, time.UTC),
		Hour: 21, Minute: 47, Second: 30,
	},
}

// RehydrationReceivedAt is the received_at used by the rehydration check.
var RehydrationReceivedAt = time.Date(2026, 12, 15, 12, 0, 0, 0, ist)

// inserted records where a placeholder value landed in a rehydrated text.
type inserted struct {
	name   string
	start  int
	end    int
	expect string // expected converted value for DATE and TIME placeholders
}

// Rehydrate replaces every recognised placeholder of a scrubbed text with the
// values of a sample set. Unrecognised brace text is left as it is.
func Rehydrate(scrubbed string, set SampleSet) (string, error) {
	text, _, err := rehydrate(scrubbed, set)
	return text, err
}

func rehydrate(scrubbed string, set SampleSet) (string, []inserted, error) {
	src := CanonicalText(scrubbed)
	var b strings.Builder
	var marks []inserted
	last := 0
	for _, m := range rePlaceholder.FindAllStringSubmatchIndex(src, -1) {
		name := src[m[2]:m[3]]
		hasFormat := m[4] >= 0
		format := ""
		if hasFormat {
			format = src[m[4]:m[5]]
		}
		var value, expect string
		switch {
		case name == "DATE" && hasFormat:
			toks, err := parseDateFormat(format)
			if err != nil {
				return "", nil, fmt.Errorf("placeholder {DATE:%s}: %v", format, err)
			}
			value = renderDate(set.Date, toks)
			expect = set.Date.Format("2006-01-02")
		case name == "TIME" && hasFormat:
			toks, err := parseTimeFormat(format)
			if err != nil {
				return "", nil, fmt.Errorf("placeholder {TIME:%s}: %v", format, err)
			}
			value = renderTime(set.Hour, set.Minute, set.Second, toks)
			// Without ss the parsed time has seconds 00.
			sec := set.Second
			hasSS := false
			for _, t := range toks {
				if t.tok == "ss" {
					hasSS = true
				}
			}
			if !hasSS {
				sec = 0
			}
			expect = fmt.Sprintf("%02d:%02d:%02d", set.Hour, set.Minute, sec)
		case name == "DATE" || name == "TIME":
			return "", nil, fmt.Errorf("placeholder {%s} needs a format", name)
		case !hasFormat && set.Values[name] != "":
			value = set.Values[name]
		default:
			continue // not a placeholder of the vocabulary
		}
		b.WriteString(src[last:m[0]])
		start := b.Len()
		b.WriteString(value)
		marks = append(marks, inserted{name: name, start: start, end: b.Len(), expect: expect})
		last = m[1]
	}
	b.WriteString(src[last:])
	return b.String(), marks, nil
}

// RehydratedMatch is the outcome of one rehydration run, for tests and
// diagnostics.
type RehydratedMatch struct {
	SampleSet string
	Text      string
	Fields    map[string]any
}

// checkRehydration runs rule T10 on a compiled template.
func checkRehydration(c *Compiled) ([]RehydratedMatch, *RuleError) {
	var out []RehydratedMatch
	for _, set := range SampleSets {
		text, marks, err := rehydrate(c.T.ScrubbedSample, set)
		if err != nil {
			return nil, &RuleError{Code: "T10", Detail: err.Error()}
		}
		outcome, values, spans := c.apply(text, RehydrationReceivedAt)
		if outcome != OutcomeMatched {
			return nil, &RuleError{Code: "T10", Detail: fmt.Sprintf("sample set %s: outcome %s", set.Name, outcome)}
		}
		for field, sp := range spans {
			for _, mk := range marks {
				if sp.end <= mk.start || sp.start >= mk.end {
					continue // no overlap
				}
				if sp.start != mk.start || sp.end != mk.end {
					return nil, &RuleError{Code: "T10", Detail: fmt.Sprintf(
						"sample set %s: field %s does not capture exactly the {%s} value", set.Name, field, mk.name)}
				}
				if mk.expect != "" && values[field] != mk.expect {
					return nil, &RuleError{Code: "T10", Detail: fmt.Sprintf(
						"sample set %s: field %s gives %v, want %s", set.Name, field, values[field], mk.expect)}
				}
			}
		}
		out = append(out, RehydratedMatch{SampleSet: set.Name, Text: text, Fields: values})
	}
	return out, nil
}
