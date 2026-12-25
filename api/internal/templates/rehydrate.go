package templates

import (
	"fmt"
	"reflect"
	"regexp"
	"strings"
	"time"
	"unicode/utf8"
)

// Rehydration check of template-format.md section 9.3 (rule T10).

var placeholderRe = regexp.MustCompile(`\{([A-Z0-9]+)(?::([^{}]*))?\}`)

type sampleSet struct {
	simple map[string]string
	date   time.Time
	clock  time.Time
}

var sampleSets = []sampleSet{
	{
		simple: map[string]string{
			"AMT": "1,234.56", "BAL": "98,765.43", "CARD4": "4321", "ACCT": "5566", "REF": "600112345678",
			"NAME": "TEST USER", "VPA": "merchant01@ybl", "MERCHANT": "ACME STORE", "NUM": "125",
			"PHONE": "9000000001", "EMAIL": "user@example.com", "URL": "https://example.com/a1",
		},
		date:  time.Date(2026, 11, 5, 0, 0, 0, 0, time.UTC),
		clock: time.Date(2000, 1, 1, 9, 5, 7, 0, time.UTC),
	},
	{
		simple: map[string]string{
			"AMT": "50", "BAL": "7,00,000.00", "CARD4": "9087", "ACCT": "778", "REF": "700298765431",
			"NAME": "Sample Person", "VPA": "sample.payee-2@oksbi", "MERCHANT": "Blue Kettle Cafe Pvt Ltd",
			"NUM": "2,400", "PHONE": "18000000002", "EMAIL": "x.y@example.org", "URL": "https://example.org/b/2",
		},
		date:  time.Date(2027, 1, 28, 0, 0, 0, 0, time.UTC),
		clock: time.Date(2000, 1, 1, 21, 47, 30, 0, time.UTC),
	},
}

// phSpan is the byte span a placeholder occupies in a rehydrated text.
type phSpan struct {
	start, end int
	name       string
	format     string
	value      string
}

// Rehydrate replaces every placeholder of a scrubbed text with the value of
// sample set 0 (A) or 1 (B). Unknown names are left as they are. ok is false
// when a known name other than DATE or TIME carries a format, or
// when a DATE or TIME placeholder carries an invalid format.
func Rehydrate(scrubbed string, set int) (string, bool) {
	text, _, ok := rehydrateSpans(scrubbed, set)
	return text, ok
}

func rehydrateSpans(scrubbed string, set int) (string, []phSpan, bool) {
	s := sampleSets[set]
	ok := true
	var b strings.Builder
	var spans []phSpan
	last := 0
	for _, loc := range placeholderRe.FindAllStringSubmatchIndex(scrubbed, -1) {
		b.WriteString(scrubbed[last:loc[0]])
		last = loc[1]
		m := scrubbed[loc[0]:loc[1]]
		name := scrubbed[loc[2]:loc[3]]
		format := ""
		if loc[4] >= 0 {
			format = scrubbed[loc[4]:loc[5]]
		}
		v, known := "", false
		switch name {
		case "DATE":
			r, err := renderDate(format, s.date)
			if err != nil {
				ok = false
			} else {
				v, known = r, true
			}
		case "TIME":
			r, err := renderTime(format, s.clock)
			if err != nil {
				ok = false
			} else {
				v, known = r, true
			}
		default:
			v, known = s.simple[name]
			if known && loc[4] >= 0 {
				// Only DATE and TIME take a format (9.1); {AMT:x} is malformed.
				ok, known = false, false
			}
		}
		if !known {
			b.WriteString(m)
			continue
		}
		spans = append(spans, phSpan{start: b.Len(), end: b.Len() + len(v), name: name, format: format, value: v})
		b.WriteString(v)
	}
	b.WriteString(scrubbed[last:])
	return b.String(), spans, ok
}

// canonOffsets returns, for each byte index of body, the byte offset in
// CanonicalText(body) where that byte lands (section 5.2).
func canonOffsets(body string) []int {
	off := make([]int, len(body)+1)
	n := 0
	pending := false
	for i, r := range body {
		size := utf8.RuneLen(r)
		if r == utf8.RuneError {
			size = 1
		}
		if isW(r) {
			pending = true
			for k := 0; k < size; k++ {
				off[i+k] = n
			}
			continue
		}
		if pending && n > 0 {
			n++
		}
		pending = false
		for k := 0; k < size; k++ {
			off[i+k] = n + k
		}
		n += size
	}
	off[len(body)] = n
	return off
}

// placeholderFits reports whether a field of the given name may be captured
// where the placeholder stood.
func placeholderFits(field, ph string) bool {
	switch field {
	case "amount":
		return ph == "AMT"
	case "available_balance", "available_limit", "total_outstanding":
		return ph == "BAL"
	}
	switch fieldTypes[field] {
	case tAmount, tInteger:
		return ph == "AMT" || ph == "BAL" || ph == "NUM"
	case tLast4:
		return ph == "CARD4"
	case tAccountSuffix:
		return ph == "ACCT"
	case tRef:
		return ph == "REF"
	case tVPA:
		return ph == "VPA"
	case tDate:
		return ph == "DATE"
	case tTime:
		return ph == "TIME"
	}
	return true
}

// foreignCodes are the codes the phone's scrubber hides a number beside and its
// parser reads a foreign amount by (ForeignCurrency.CODES; a test compares them).
const foreignCodes = `usd|eur|gbp|aed|sgd|jpy|aud|cad|chf|cny|hkd|thb|myr|sar|qar|kwd|omr|bhd|jod|tnd|nzd|lkr|` +
	`npr|bdt|btn|mvr|mur|idr|vnd|php|krw|twd|zar|sek|nok|dkk|pln|czk|huf|rub|ils|egp|kes|mxn|` +
	`brl|isk|ars|clp|uah|kzt|uzs|azn|khr|mmk|pkr|ngn|ghs|tzs|ugx|etb|bnd|fjd|iqd|lyd`

// The currency marks of rule T10 (template-format.md 7.1): rupees, those codes, and
// the symbols with the letters printed before them (US$, S$). At most one space
// stands between a mark and the amount.
const currencyMark = `(?i:rs\.?|inr|₹|` + foreignCodes + `|[A-Za-z]*[$€£¥])`

var (
	markBeforeRe = regexp.MustCompile(`(?:^|[^A-Za-z])(` + currencyMark + `) ?$`)
	markAfterRe  = regexp.MustCompile(`^ ?(` + currencyMark + `)(?:[^A-Za-z]|$)`)
	figureEndRe  = regexp.MustCompile(`[0-9] ?$`)
	rupeeRe      = regexp.MustCompile(`^(?i:rs\.?|inr|₹)$`)
)

// currencyProblem says why the amount at text[start:end] would be counted in the
// wrong currency; "" when it would not. The amount's own mark is the one before
// it, else the one after it: in "INR 2,104.55 USD 25.00" the USD belongs to the
// second figure. currency is the captured span, nil or negative when there is
// none, and value what it converted to.
func currencyProblem(text string, start, end int, currency []int, value any) string {
	before := markBeforeRe.FindStringSubmatchIndex(text[:start])
	after := markAfterRe.FindStringSubmatchIndex(text[end:])
	var s, e int
	switch {
	case before != nil && after != nil && figureEndRe.MatchString(text[:before[2]]):
		return "it cannot be told which of the two marks beside the amount is its own"
	case before != nil:
		s, e = before[2], before[3]
	case after != nil:
		s, e = end+after[2], end+after[3]
	default:
		return ""
	}
	mark := text[s:e]
	if rupeeRe.MatchString(mark) {
		if value != nil && value != "INR" {
			return fmt.Sprintf("the amount is in %q and currency gives %v", mark, value)
		}
		return ""
	}
	if len(currency) != 2 || currency[0] != s || currency[1] != e {
		return fmt.Sprintf("%q stands beside the amount and is not captured as currency", mark)
	}
	return ""
}

func checkRehydration(t Template) error {
	receivedAt := time.Date(2026, 12, 15, 12, 0, 0, 0, time.FixedZone("IST", 5*3600+1800))
	fields, err := ParseFields(t.Fields)
	if err != nil {
		return fail("T10", "fields: %v", err)
	}
	re, err := compilePattern(t.Pattern)
	if err != nil {
		return fail("T10", "pattern does not compile: %v", err)
	}
	for i, name := range []string{"A", "B"} {
		text, spans, ok := rehydrateSpans(t.ScrubbedSample, i)
		if !ok {
			return fail("T10", "sample set %s: a placeholder is malformed (DATE or TIME with a bad format, or a format on another name)", name)
		}
		probe := t
		probe.Status = "active"
		out := Match(MatchInput{
			Templates:  []Template{probe},
			Mode:       ModeNew,
			Sender:     t.Senders[0],
			Body:       text,
			ReceivedAt: receivedAt,
		})
		if !out.Matched {
			outcome := "no attempt"
			if len(out.Attempts) > 0 {
				outcome = out.Attempts[0].Outcome
			}
			return fail("T10", "sample set %s does not match the template (%s)", name, outcome)
		}
		// Value check: each captured field must sit where a fitting
		// placeholder stood and convert to that placeholder's sample value.
		offs := canonOffsets(text)
		idx := re.FindStringSubmatchIndex(out.CanonicalText)
		if idx == nil {
			return fail("T10", "sample set %s: pattern does not match the canonical text", name)
		}
		for _, field := range sortedKeys(fields) {
			f := fields[field]
			ft := fieldTypes[field]
			if ft == tText || ft == tCurrency {
				continue
			}
			gi := re.SubexpIndex(f.Group)
			if gi < 0 || idx[2*gi] < 0 || idx[2*gi] == idx[2*gi+1] {
				continue
			}
			gs, ge := idx[2*gi], idx[2*gi+1]
			var hit *phSpan
			for k := range spans {
				sp := &spans[k]
				if sp.end == sp.start {
					continue
				}
				cs, ce := offs[sp.start], offs[sp.end-1]+1
				if cs == gs && ce == ge {
					hit = sp
					break
				}
			}
			if hit == nil {
				return fail("T10", "sample set %s: field %q does not capture exactly one placeholder value", name, field)
			}
			if !placeholderFits(field, hit.name) {
				return fail("T10", "sample set %s: field %q captured {%s}, which does not fit it", name, field, hit.name)
			}
			want, present, cok := convert(ft, f, hit.value, 0, len(hit.value), receivedAt)
			got, has := out.Result.Fields[field]
			if !cok || !present || !has || !reflect.DeepEqual(want, got) {
				return fail("T10", "sample set %s: field %q gave %s, want %s", name, field,
					fmt.Sprint(got), fmt.Sprint(want))
			}
			if field == "amount" {
				var currency []int
				if c, ok := fields["currency"]; ok {
					ci := re.SubexpIndex(c.Group)
					currency = idx[2*ci : 2*ci+2]
				}
				// The phone reads a foreign amount's currency from the message itself
				// (phone-data-model.md 8.8); a template must not say otherwise.
				if why := currencyProblem(out.CanonicalText, gs, ge, currency, out.Result.Fields["currency"]); why != "" {
					return fail("T10", "sample set %s: %s", name, why)
				}
			}
		}
	}
	return nil
}
