// Package main is a small, independent checker for the card-issuer template
// library in db/seeds/templates-more/cards. It implements the parts of
// docs/specs/template-format.md (format version 1) needed to validate curated
// templates and run their samples: sender normalisation (5.1), canonical text
// (5.2), the regex dialect and validator rules T01 to T09 and T11, typed field
// conversion (7) and the order of trial (8). Rule T10 (rehydration) applies
// only to generated templates and is not implemented here.
package main

import (
	"encoding/json"
	"fmt"
	"regexp"
	"slices"
	"sort"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"
)

// Template is the template object of template-format.md section 2. Field
// order is the order used when templates are written into fixtures.
type Template struct {
	FormatVersion  int                  `json:"format_version"`
	ID             string               `json:"id"`
	Version        int64                `json:"version"`
	Senders        []string             `json:"senders"`
	EventType      string               `json:"event_type"`
	Rail           *string              `json:"rail"`
	FundingSource  string               `json:"funding_source"`
	Pattern        string               `json:"pattern"`
	Fields         map[string]FieldSpec `json:"fields"`
	Priority       int                  `json:"priority"`
	Status         string               `json:"status"`
	Origin         string               `json:"origin"`
	Description    string               `json:"description,omitempty"`
	ScrubbedSample string               `json:"scrubbed_sample,omitempty"`
}

// FieldSpec maps a canonical field to a named capture group.
type FieldSpec struct {
	Group  string `json:"group"`
	Format string `json:"format,omitempty"`
}

// Field types (template-format.md section 7).
const (
	tAmount   = "amount"
	tCurrency = "currency"
	tLast4    = "last4"
	tAcct     = "account_suffix"
	tRef      = "ref"
	tVPA      = "vpa"
	tText     = "text"
	tDate     = "date"
	tTime     = "time"
	tInteger  = "integer"
)

var fieldTypes = map[string]string{
	"amount": tAmount, "currency": tCurrency, "card_last4": tLast4, "account_suffix": tAcct,
	"upi_ref": tRef, "txn_ref": tRef, "vpa": tVPA, "merchant": tText,
	"txn_date": tDate, "txn_time": tTime, "available_balance": tAmount,
	"available_limit": tAmount, "total_outstanding": tAmount, "total_due": tAmount,
	"minimum_due": tAmount, "due_date": tDate, "statement_date": tDate,
	"fee_description": tText, "emi_tenure_months": tInteger, "emi_amount": tAmount,
	"points": tInteger, "points_balance": tInteger, "voucher_code": tRef,
	"voucher_count": tInteger, "valid_until": tDate, "effective_date": tDate,
	"product_name": tText,
}

// eventRule is one row of the table in template-format.md section 3.
type eventRule struct {
	required []string
	sets     [][]string
	optional []string
}

var instrument = []string{"card_last4", "account_suffix"}

var txnOptional = []string{"currency", "merchant", "vpa", "upi_ref", "txn_ref", "txn_date", "txn_time",
	"available_balance", "available_limit", "total_outstanding"}

var eventRules = map[string]eventRule{
	"spend":            {[]string{"amount"}, [][]string{instrument}, txnOptional},
	"refund":           {[]string{"amount"}, [][]string{instrument}, txnOptional},
	"payment_received": {[]string{"amount"}, [][]string{instrument}, txnOptional},
	"statement_generated": {[]string{"total_due"}, nil,
		[]string{"card_last4", "account_suffix", "currency", "minimum_due", "due_date", "statement_date", "available_limit"}},
	"due_reminder": {[]string{"due_date"}, nil,
		[]string{"card_last4", "account_suffix", "currency", "total_due", "minimum_due"}},
	"balance_update": {nil, [][]string{instrument, {"available_balance", "available_limit", "total_outstanding"}},
		[]string{"currency", "txn_date", "txn_time"}},
	"fee_charged": {[]string{"amount"}, [][]string{instrument},
		[]string{"currency", "fee_description", "txn_ref", "txn_date", "txn_time", "available_balance", "available_limit"}},
	"emi_conversion": {[]string{"amount"}, [][]string{instrument},
		[]string{"currency", "merchant", "emi_tenure_months", "emi_amount", "txn_ref", "txn_date"}},
	"reward_points_credited": {[]string{"points"}, nil,
		[]string{"card_last4", "account_suffix", "points_balance", "txn_date"}},
	"lounge_voucher_issued": {nil, nil,
		[]string{"card_last4", "account_suffix", "voucher_code", "voucher_count", "valid_until", "txn_date"}},
	"terms_change": {nil, nil, []string{"card_last4", "account_suffix", "effective_date", "product_name"}},
}

func (r eventRule) allowed(field string) bool {
	if slices.Contains(r.required, field) || slices.Contains(r.optional, field) {
		return true
	}
	for _, s := range r.sets {
		if slices.Contains(s, field) {
			return true
		}
	}
	return false
}

// ---------------------------------------------------------------- 5.1, 5.2

var (
	reOperatorPrefix = regexp.MustCompile(`^[A-Z0-9]{2}-(.+)$`)
	reCategory       = regexp.MustCompile(`^(.+)-[A-Z]$`)
	reSenderID       = regexp.MustCompile(`^[A-Z0-9]{2,20}$`)
)

// NormalizeSender implements template-format.md 5.1: any single suffix letter
// is the category and is dropped (step 3), inner hyphens are removed (step 4).
func NormalizeSender(raw string) (string, bool) {
	s := strings.Trim(raw, " \t")
	b := []byte(s)
	for i, c := range b {
		if c >= 'a' && c <= 'z' {
			b[i] = c - 32
		}
	}
	s = string(b)
	if m := reOperatorPrefix.FindStringSubmatch(s); m != nil {
		s = m[1]
	}
	if m := reCategory.FindStringSubmatch(s); m != nil {
		s = m[1]
	}
	s = strings.ReplaceAll(s, "-", "")
	if !reSenderID.MatchString(s) {
		return "", false
	}
	return s, true
}

func isW(r rune) bool {
	switch {
	case r >= 0x09 && r <= 0x0D, r == 0x20, r == 0x85, r == 0xA0, r == 0x1680,
		r >= 0x2000 && r <= 0x200A, r == 0x2028, r == 0x2029, r == 0x202F, r == 0x205F, r == 0x3000:
		return true
	}
	return false
}

// Canonical implements template-format.md 5.2.
func Canonical(body string) string {
	var sb strings.Builder
	inRun := false
	for _, r := range body {
		if isW(r) {
			if !inRun {
				sb.WriteByte(' ')
				inRun = true
			}
			continue
		}
		inRun = false
		sb.WriteRune(r)
	}
	s := sb.String()
	s = strings.TrimPrefix(s, " ")
	s = strings.TrimSuffix(s, " ")
	return s
}

// ---------------------------------------------------------------- 7.1

var (
	reAmountRaw  = regexp.MustCompile(`^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)(?:\.[0-9]{1,2})?$`)
	reIntegerRaw = regexp.MustCompile(`^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)$`)
	reLast4      = regexp.MustCompile(`^[0-9]{4,8}$`)
	reAcct       = regexp.MustCompile(`^[0-9]{3,18}$`)
	reRef        = regexp.MustCompile(`^[A-Za-z0-9]{4,40}$`)
	reVPA        = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]{0,255}@[A-Za-z][A-Za-z0-9.]{1,63}$`)
	reCurrency   = regexp.MustCompile(`^[A-Za-z]{3}$`)
)

func isDigit(c byte) bool { return c >= '0' && c <= '9' }

// digitIsolated checks the span [s, e) of text (byte offsets) per 7.1. The
// characters involved are all ASCII, so byte inspection is exact in UTF-8.
func digitIsolated(text string, s, e int) bool {
	if s > 0 {
		c := text[s-1]
		if isDigit(c) {
			return false
		}
		if (c == '.' || c == ',') && s-2 >= 0 && isDigit(text[s-2]) {
			return false
		}
	}
	if e < len(text) {
		c := text[e]
		if isDigit(c) {
			return false
		}
		if (c == '.' || c == ',') && e+1 < len(text) && isDigit(text[e+1]) {
			return false
		}
	}
	return true
}

// errAbsent marks a field that converts to "absent" (empty text).
var errAbsent = fmt.Errorf("absent")

func convert(typ, raw, format string, text string, s, e int, receivedAt time.Time) (any, error) {
	switch typ {
	case tAmount, tInteger, tLast4, tAcct:
		if !digitIsolated(text, s, e) {
			return nil, fmt.Errorf("not digit-isolated: %q", raw)
		}
	}
	switch typ {
	case tAmount:
		if !reAmountRaw.MatchString(raw) {
			return nil, fmt.Errorf("bad amount %q", raw)
		}
		intPart, frac, _ := strings.Cut(strings.ReplaceAll(raw, ",", ""), ".")
		if len(intPart) > 13 {
			return nil, fmt.Errorf("amount too long %q", raw)
		}
		v, err := strconv.ParseInt(intPart, 10, 64)
		if err != nil {
			return nil, err
		}
		v *= 100
		switch len(frac) {
		case 1:
			v += int64(frac[0]-'0') * 10
		case 2:
			v += int64(frac[0]-'0')*10 + int64(frac[1]-'0')
		}
		return v, nil
	case tInteger:
		if !reIntegerRaw.MatchString(raw) {
			return nil, fmt.Errorf("bad integer %q", raw)
		}
		d := strings.ReplaceAll(raw, ",", "")
		if len(d) > 15 {
			return nil, fmt.Errorf("integer too long %q", raw)
		}
		return strconv.ParseInt(d, 10, 64)
	case tLast4:
		if !reLast4.MatchString(raw) {
			return nil, fmt.Errorf("bad last4 %q", raw)
		}
		// 7.1: a longer printed ending is read as its last 4 digits.
		return raw[len(raw)-4:], nil
	case tAcct:
		if !reAcct.MatchString(raw) {
			return nil, fmt.Errorf("bad account suffix %q", raw)
		}
		// 7.1: 3 to 6 digits as printed; a longer run gives its last 4.
		if len(raw) > 6 {
			raw = raw[len(raw)-4:]
		}
		return raw, nil
	case tRef:
		if !reRef.MatchString(raw) {
			return nil, fmt.Errorf("bad ref %q", raw)
		}
		return raw, nil
	case tVPA:
		if !reVPA.MatchString(raw) {
			return nil, fmt.Errorf("bad vpa %q", raw)
		}
		return asciiLower(raw), nil
	case tText:
		t := strings.Trim(raw, " ")
		if t == "" {
			return nil, errAbsent
		}
		if utf8.RuneCountInString(t) > 120 {
			return nil, fmt.Errorf("text too long")
		}
		return t, nil
	case tCurrency:
		l := asciiLower(raw)
		if l == "rs" || l == "rs." || l == "inr" || l == "₹" {
			return "INR", nil
		}
		if !reCurrency.MatchString(raw) {
			return nil, fmt.Errorf("bad currency %q", raw)
		}
		return strings.ToUpper(raw), nil
	case tDate:
		return parseDate(raw, format, receivedAt)
	case tTime:
		return parseTime(raw, format)
	}
	return nil, fmt.Errorf("unknown type %s", typ)
}

func asciiLower(s string) string {
	b := []byte(s)
	for i, c := range b {
		if c >= 'A' && c <= 'Z' {
			b[i] = c + 32
		}
	}
	return string(b)
}

// ---------------------------------------------------------------- 7.2, 7.3

type fmtTok struct {
	tok string // token name, or "" for a literal
	lit byte
}

var dateTokens = []string{"MONTH", "MMMM", "yyyy", "MMM", "MON", "mon", "dd", "MM", "yy", "d", "M"}
var timeTokens = []string{"HH", "hh", "mm", "ss", "H", "h", "a"}

func tokenize(format string, tokens []string, literals string) ([]fmtTok, error) {
	var out []fmtTok
	for i := 0; i < len(format); {
		matched := false
		for _, t := range tokens {
			if strings.HasPrefix(format[i:], t) {
				out = append(out, fmtTok{tok: t})
				i += len(t)
				matched = true
				break
			}
		}
		if matched {
			continue
		}
		if strings.IndexByte(literals, format[i]) >= 0 {
			out = append(out, fmtTok{lit: format[i]})
			i++
			continue
		}
		return nil, fmt.Errorf("bad character %q in format %q", format[i], format)
	}
	return out, nil
}

func isNumericDateTok(t string) bool {
	switch t {
	case "d", "dd", "M", "MM", "yy", "yyyy":
		return true
	}
	return false
}

// ValidateDateFormat implements the T08 rules for dates.
func ValidateDateFormat(format string) error {
	toks, err := tokenize(format, dateTokens, " -/.,'")
	if err != nil {
		return err
	}
	var day, month, year int
	for i, t := range toks {
		switch t.tok {
		case "dd", "d":
			day++
		case "MM", "M", "MMM", "MON", "mon", "MMMM", "MONTH":
			month++
		case "yy", "yyyy":
			year++
		}
		if (t.tok == "d" || t.tok == "M") && i+1 < len(toks) && isNumericDateTok(toks[i+1].tok) {
			return fmt.Errorf("%s followed by a numeric token in %q", t.tok, format)
		}
	}
	if day != 1 || month != 1 || year > 1 {
		return fmt.Errorf("date format %q needs one day, one month, at most one year", format)
	}
	return nil
}

func isNumericTimeTok(t string) bool {
	switch t {
	case "HH", "hh", "mm", "ss", "H", "h":
		return true
	}
	return false
}

// ValidateTimeFormat implements the T08 rules for times.
func ValidateTimeFormat(format string) error {
	toks, err := tokenize(format, timeTokens, ":. ")
	if err != nil {
		return err
	}
	var hour, minute, second, ampm int
	twelve := false
	for i, t := range toks {
		switch t.tok {
		case "HH", "H":
			hour++
		case "hh", "h":
			hour++
			twelve = true
		case "mm":
			minute++
		case "ss":
			second++
		case "a":
			ampm++
		}
		if (t.tok == "H" || t.tok == "h") && i+1 < len(toks) && isNumericTimeTok(toks[i+1].tok) {
			return fmt.Errorf("%s followed by a numeric token in %q", t.tok, format)
		}
	}
	if hour != 1 || minute != 1 || second > 1 || ampm > 1 || (ampm == 1) != twelve {
		return fmt.Errorf("bad time format %q", format)
	}
	return nil
}

var monthAbbr = []string{"jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"}
var monthFull = []string{"january", "february", "march", "april", "may", "june", "july", "august",
	"september", "october", "november", "december"}

func readDigits(raw string, pos, min, max int) (int, int, bool) {
	n := 0
	for pos+n < len(raw) && n < max && isDigit(raw[pos+n]) {
		n++
	}
	if n < min {
		return 0, pos, false
	}
	v, _ := strconv.Atoi(raw[pos : pos+n])
	return v, pos + n, true
}

func readFixedDigits(raw string, pos, n int) (int, int, bool) {
	if pos+n > len(raw) {
		return 0, pos, false
	}
	for i := 0; i < n; i++ {
		if !isDigit(raw[pos+i]) {
			return 0, pos, false
		}
	}
	v, _ := strconv.Atoi(raw[pos : pos+n])
	return v, pos + n, true
}

var ist = time.FixedZone("IST", 5*3600+30*60)

func parseDate(raw, format string, receivedAt time.Time) (any, error) {
	toks, err := tokenize(format, dateTokens, " -/.,'")
	if err != nil {
		return nil, err
	}
	day, month, year := 0, 0, -1
	pos := 0
	var ok bool
	for _, t := range toks {
		switch t.tok {
		case "":
			if pos >= len(raw) || raw[pos] != t.lit {
				return nil, fmt.Errorf("date %q: expected %q", raw, t.lit)
			}
			pos++
			continue
		case "dd":
			day, pos, ok = readFixedDigits(raw, pos, 2)
		case "d":
			day, pos, ok = readDigits(raw, pos, 1, 2)
		case "MM":
			month, pos, ok = readFixedDigits(raw, pos, 2)
		case "M":
			month, pos, ok = readDigits(raw, pos, 1, 2)
		case "yy":
			year, pos, ok = readFixedDigits(raw, pos, 2)
			year += 2000
		case "yyyy":
			year, pos, ok = readFixedDigits(raw, pos, 4)
		case "MMM", "MON", "mon":
			ok = false
			if pos+3 <= len(raw) {
				w := asciiLower(raw[pos : pos+3])
				for i, m := range monthAbbr {
					if w == m && isLetters(raw[pos:pos+3]) {
						month, ok = i+1, true
					}
				}
				pos += 3
			}
		case "MMMM", "MONTH":
			n := 0
			for pos+n < len(raw) && isLetter(raw[pos+n]) {
				n++
			}
			w := asciiLower(raw[pos : pos+n])
			ok = false
			for i, m := range monthFull {
				if w == m {
					month, ok = i+1, true
				}
			}
			pos += n
		}
		if !ok {
			return nil, fmt.Errorf("date %q does not fit %q", raw, format)
		}
	}
	if pos != len(raw) {
		return nil, fmt.Errorf("date %q has trailing characters", raw)
	}
	if day < 1 || day > 31 || month < 1 || month > 12 {
		return nil, fmt.Errorf("date %q out of range", raw)
	}
	exists := func(y int) bool {
		d := time.Date(y, time.Month(month), day, 0, 0, 0, 0, time.UTC)
		return d.Year() == y && int(d.Month()) == month && d.Day() == day
	}
	if year >= 0 {
		if !exists(year) {
			return nil, fmt.Errorf("date %q does not exist", raw)
		}
		return fmt.Sprintf("%04d-%02d-%02d", year, month, day), nil
	}
	r := receivedAt.In(ist)
	ref := time.Date(r.Year(), r.Month(), r.Day(), 0, 0, 0, 0, time.UTC)
	best := time.Time{}
	bestDist := int64(-1)
	for _, y := range []int{r.Year() - 1, r.Year(), r.Year() + 1} {
		if !exists(y) {
			continue
		}
		c := time.Date(y, time.Month(month), day, 0, 0, 0, 0, time.UTC)
		dist := int64(c.Sub(ref).Hours() / 24)
		if dist < 0 {
			dist = -dist
		}
		if bestDist < 0 || dist < bestDist || (dist == bestDist && c.Before(best)) {
			best, bestDist = c, dist
		}
	}
	if bestDist < 0 {
		return nil, fmt.Errorf("date %q does not exist near %s", raw, ref.Format("2006-01-02"))
	}
	return best.Format("2006-01-02"), nil
}

func isLetter(c byte) bool { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') }

func isLetters(s string) bool {
	for i := 0; i < len(s); i++ {
		if !isLetter(s[i]) {
			return false
		}
	}
	return true
}

func parseTime(raw, format string) (any, error) {
	toks, err := tokenize(format, timeTokens, ":. ")
	if err != nil {
		return nil, err
	}
	hour, minute, second := 0, 0, 0
	ampm := ""
	twelve := false
	pos := 0
	ok := true
	for _, t := range toks {
		switch t.tok {
		case "":
			if pos >= len(raw) || raw[pos] != t.lit {
				return nil, fmt.Errorf("time %q: expected %q", raw, t.lit)
			}
			pos++
			continue
		case "HH":
			hour, pos, ok = readFixedDigits(raw, pos, 2)
			ok = ok && hour <= 23
		case "H":
			hour, pos, ok = readDigits(raw, pos, 1, 2)
			ok = ok && hour <= 23
		case "hh":
			hour, pos, ok = readFixedDigits(raw, pos, 2)
			ok = ok && hour >= 1 && hour <= 12
			twelve = true
		case "h":
			hour, pos, ok = readDigits(raw, pos, 1, 2)
			ok = ok && hour >= 1 && hour <= 12
			twelve = true
		case "mm":
			minute, pos, ok = readFixedDigits(raw, pos, 2)
			ok = ok && minute <= 59
		case "ss":
			second, pos, ok = readFixedDigits(raw, pos, 2)
			ok = ok && second <= 59
		case "a":
			ok = false
			if pos+2 <= len(raw) {
				ampm = strings.ToUpper(raw[pos : pos+2])
				ok = ampm == "AM" || ampm == "PM"
				pos += 2
			}
		}
		if !ok {
			return nil, fmt.Errorf("time %q does not fit %q", raw, format)
		}
	}
	if pos != len(raw) {
		return nil, fmt.Errorf("time %q has trailing characters", raw)
	}
	if twelve {
		if ampm == "AM" && hour == 12 {
			hour = 0
		} else if ampm == "PM" && hour != 12 {
			hour += 12
		}
	}
	return fmt.Sprintf("%02d:%02d:%02d", hour, minute, second), nil
}

// ---------------------------------------------------------------- 8

// Attempt is one entry of expected.attempts.
type Attempt struct {
	TemplateID string `json:"template_id"`
	Outcome    string `json:"outcome"`
}

// Result is the match result of template-format.md 8.3.
type Result struct {
	TemplateID      string         `json:"template_id"`
	TemplateVersion int64          `json:"template_version"`
	EventType       string         `json:"event_type"`
	Rail            *string        `json:"rail"`
	FundingSource   string         `json:"funding_source"`
	Fields          map[string]any `json:"fields"`
}

// Outcome of applying one template to one canonical text, with the reason
// when it did not match.
type applyResult struct {
	outcome string
	fields  map[string]any
	reason  string
}

func apply(t Template, re *regexp.Regexp, canonical string, receivedAt time.Time) applyResult {
	loc := re.FindStringSubmatchIndex(canonical)
	if loc == nil {
		return applyResult{outcome: "no_pattern_match"}
	}
	fields := map[string]any{}
	names := make([]string, 0, len(t.Fields))
	for n := range t.Fields {
		names = append(names, n)
	}
	sort.Strings(names)
	for _, name := range names {
		spec := t.Fields[name]
		idx := re.SubexpIndex(spec.Group)
		if idx < 0 {
			return applyResult{outcome: "conversion_failed", reason: "group missing: " + spec.Group}
		}
		s, e := loc[2*idx], loc[2*idx+1]
		if s < 0 || s == e {
			continue
		}
		v, err := convert(fieldTypes[name], canonical[s:e], spec.Format, canonical, s, e, receivedAt)
		if err == errAbsent {
			continue
		}
		if err != nil {
			return applyResult{outcome: "conversion_failed", reason: name + ": " + err.Error()}
		}
		fields[name] = v
	}
	rule := eventRules[t.EventType]
	for _, f := range rule.required {
		if _, ok := fields[f]; !ok {
			return applyResult{outcome: "required_missing", reason: f}
		}
	}
	for _, set := range rule.sets {
		found := false
		for _, f := range set {
			if _, ok := fields[f]; ok {
				found = true
			}
		}
		if !found {
			return applyResult{outcome: "required_missing", reason: strings.Join(set, "|")}
		}
	}
	return applyResult{outcome: "matched", fields: fields}
}

// MatchOutput is what processing one message produces (mode new, fresh
// local state, so no template is retired).
type MatchOutput struct {
	NormalizedSender *string
	Canonical        string
	Attempts         []Attempt
	Result           *Result
	Reasons          map[string]string
}

// Candidates returns the templates for a normalised sender in trial order.
func Candidates(tpls []Template, sender string) []Template {
	var out []Template
	for _, t := range tpls {
		if slices.Contains(t.Senders, sender) {
			out = append(out, t)
		}
	}
	sort.SliceStable(out, func(i, j int) bool {
		if out[i].Priority != out[j].Priority {
			return out[i].Priority > out[j].Priority
		}
		return out[i].ID < out[j].ID
	})
	return out
}

// LocalState is a template's phone-side state (template-format.md 10).
type LocalState struct {
	FirstSeenAt   time.Time
	LastMatchedAt *time.Time
}

const retireAfter = 183 * 24 * time.Hour

// Process runs the order of trial of template-format.md 8.2 in mode new
// with fresh local state, which is how every seed sample is run.
func Process(tpls []Template, rawSender, body string, receivedAt time.Time) (MatchOutput, error) {
	return ProcessWithState(tpls, rawSender, body, receivedAt, "new", nil)
}

// ProcessWithState runs the order of trial with a mode and local state; a
// template missing from state counts as first seen at receivedAt.
func ProcessWithState(tpls []Template, rawSender, body string, receivedAt time.Time,
	mode string, state map[string]LocalState) (MatchOutput, error) {
	out := MatchOutput{Canonical: Canonical(body), Reasons: map[string]string{}}
	sender, ok := NormalizeSender(rawSender)
	if !ok {
		return out, nil
	}
	out.NormalizedSender = &sender
	if out.Canonical == "" {
		return out, nil
	}
	for _, t := range Candidates(tpls, sender) {
		if t.Status == "withdrawn" {
			out.Attempts = append(out.Attempts, Attempt{t.ID, "skipped_withdrawn"})
			continue
		}
		if mode == "new" {
			if st, ok := state[t.ID]; ok {
				ref := st.FirstSeenAt
				if st.LastMatchedAt != nil {
					ref = *st.LastMatchedAt
				}
				if receivedAt.Sub(ref) > retireAfter {
					out.Attempts = append(out.Attempts, Attempt{t.ID, "skipped_retired"})
					continue
				}
			}
		}
		re, err := regexp.Compile(t.Pattern)
		if err != nil {
			return out, fmt.Errorf("%s: %w", t.ID, err)
		}
		r := apply(t, re, out.Canonical, receivedAt)
		out.Attempts = append(out.Attempts, Attempt{t.ID, r.outcome})
		if r.reason != "" {
			out.Reasons[t.ID] = r.reason
		}
		if r.outcome == "matched" {
			out.Result = &Result{
				TemplateID: t.ID, TemplateVersion: t.Version, EventType: t.EventType,
				Rail: t.Rail, FundingSource: t.FundingSource, Fields: r.fields,
			}
			break
		}
	}
	return out, nil
}

// jsonNormalize round-trips v through JSON so values compare like decoded
// fixture JSON (numbers become float64).
func jsonNormalize(v any) any {
	b, err := json.Marshal(v)
	if err != nil {
		return err.Error()
	}
	var out any
	if err := json.Unmarshal(b, &out); err != nil {
		return err.Error()
	}
	return out
}
