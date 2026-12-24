package main

// A small, self-contained implementation of the matching and validation
// rules of docs/specs/template-format.md, used to check the seed library.
// It is checked against the spec's own conformance fixtures in engine_test.go.

import (
	"encoding/json"
	"fmt"
	"regexp"
	"sort"
	"strings"
	"time"
	"unicode/utf8"
)

type FieldSpec struct {
	Group  string `json:"group"`
	Format string `json:"format,omitempty"`
}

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

// ---------------------------------------------------------------------------
// Normalisation (section 5)

var (
	senderPrefixRe = regexp.MustCompile(`^[A-Z0-9]{2}-(.+)$`)
	senderSuffixRe = regexp.MustCompile(`^(.+)-[A-Z]$`)
	senderValidRe  = regexp.MustCompile(`^[A-Z0-9]{2,20}$`)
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
	if m := senderPrefixRe.FindStringSubmatch(s); m != nil {
		s = m[1]
	}
	if m := senderSuffixRe.FindStringSubmatch(s); m != nil {
		s = m[1]
	}
	s = strings.ReplaceAll(s, "-", "")
	if !senderValidRe.MatchString(s) {
		return "", false
	}
	return s, true
}

func Canonical(body string) string {
	var sb strings.Builder
	inW := false
	for _, r := range body {
		if isW(r) {
			inW = true
			continue
		}
		if inW && sb.Len() > 0 {
			sb.WriteByte(' ')
		}
		inW = false
		sb.WriteRune(r)
	}
	return sb.String()
}

// ---------------------------------------------------------------------------
// Field types and event rules (sections 3, 4, 7)

var fieldType = map[string]string{
	"amount": "amount", "currency": "currency", "card_last4": "last4", "account_suffix": "account_suffix",
	"upi_ref": "ref", "txn_ref": "ref", "vpa": "vpa", "merchant": "text", "txn_date": "date", "txn_time": "time",
	"available_balance": "amount", "available_limit": "amount", "total_outstanding": "amount",
	"total_due": "amount", "minimum_due": "amount", "due_date": "date", "statement_date": "date",
	"fee_description": "text", "emi_tenure_months": "integer", "emi_amount": "amount", "points": "integer",
	"points_balance": "integer", "voucher_code": "ref", "voucher_count": "integer", "valid_until": "date",
	"effective_date": "date", "product_name": "text",
}

type eventRule struct {
	required []string
	sets     [][]string
	optional []string
}

var instrument = []string{"card_last4", "account_suffix"}
var spendOptional = []string{"currency", "merchant", "vpa", "upi_ref", "txn_ref", "txn_date", "txn_time", "available_balance", "available_limit", "total_outstanding"}

var eventRules = map[string]eventRule{
	"spend":                  {[]string{"amount"}, [][]string{instrument}, spendOptional},
	"refund":                 {[]string{"amount"}, [][]string{instrument}, spendOptional},
	"payment_received":       {[]string{"amount"}, [][]string{instrument}, spendOptional},
	"statement_generated":    {[]string{"total_due"}, nil, []string{"card_last4", "account_suffix", "currency", "minimum_due", "due_date", "statement_date", "available_limit"}},
	"due_reminder":           {[]string{"due_date"}, nil, []string{"card_last4", "account_suffix", "currency", "total_due", "minimum_due"}},
	"balance_update":         {nil, [][]string{instrument, {"available_balance", "available_limit", "total_outstanding"}}, []string{"currency", "txn_date", "txn_time"}},
	"fee_charged":            {[]string{"amount"}, [][]string{instrument}, []string{"currency", "fee_description", "txn_ref", "txn_date", "txn_time", "available_balance", "available_limit"}},
	"emi_conversion":         {[]string{"amount"}, [][]string{instrument}, []string{"currency", "merchant", "emi_tenure_months", "emi_amount", "txn_ref", "txn_date"}},
	"reward_points_credited": {[]string{"points"}, nil, []string{"card_last4", "account_suffix", "points_balance", "txn_date"}},
	"lounge_voucher_issued":  {nil, nil, []string{"card_last4", "account_suffix", "voucher_code", "voucher_count", "valid_until", "txn_date"}},
	"terms_change":           {nil, nil, []string{"card_last4", "account_suffix", "effective_date", "product_name"}},
}

func (er eventRule) allowed(f string) bool {
	for _, l := range [][]string{er.required, er.optional} {
		for _, x := range l {
			if x == f {
				return true
			}
		}
	}
	for _, s := range er.sets {
		for _, x := range s {
			if x == f {
				return true
			}
		}
	}
	return false
}

// ---------------------------------------------------------------------------
// Validation (section 12). Returns "" when valid, else the lowest failing code.

type ruleErr struct {
	Code string
	Msg  string
}

func (e ruleErr) Error() string { return e.Code + ": " + e.Msg }

var idRe = regexp.MustCompile(`^[a-z0-9][a-z0-9-]{2,63}$`)
var dateFmtRe = regexp.MustCompile(`^[dMyONTHmon \-/.,']{1,24}$`)
var timeFmtRe = regexp.MustCompile(`^[Hhmsa:. ]{1,16}$`)

// structural performs the subset of template.schema.json that the typed struct
// does not already enforce. Full JSON Schema validation runs separately
// (tools/schema_check.py).
func structural(t *Template) error {
	bad := func(m string) error { return ruleErr{"T01", m} }
	if t.FormatVersion != 1 {
		return bad("format_version")
	}
	if !idRe.MatchString(t.ID) {
		return bad("id")
	}
	if t.Version < 1 {
		return bad("version")
	}
	if len(t.Senders) < 1 || len(t.Senders) > 50 {
		return bad("senders count")
	}
	seen := map[string]bool{}
	for _, s := range t.Senders {
		if !senderValidRe.MatchString(s) || seen[s] {
			return bad("sender " + s)
		}
		seen[s] = true
	}
	if _, ok := eventRules[t.EventType]; !ok {
		return bad("event_type")
	}
	if t.Rail != nil {
		switch *t.Rail {
		case "card", "upi", "bank_transfer", "atm", "other":
		default:
			return bad("rail")
		}
	}
	if t.FundingSource != "credit_card" && t.FundingSource != "bank_account" {
		return bad("funding_source")
	}
	if n := utf8.RuneCountInString(t.Pattern); n < 1 || n > 1000 {
		return bad("pattern length")
	}
	if len(t.Fields) == 0 {
		return bad("fields empty")
	}
	for name, f := range t.Fields {
		typ, ok := fieldType[name]
		if !ok {
			return bad("unknown field " + name)
		}
		if !groupNameRe.MatchString(f.Group) {
			return bad("group name " + f.Group)
		}
		switch typ {
		case "date":
			if !dateFmtRe.MatchString(f.Format) {
				return bad("date format for " + name)
			}
		case "time":
			if !timeFmtRe.MatchString(f.Format) {
				return bad("time format for " + name)
			}
		default:
			if f.Format != "" {
				return bad("format not allowed on " + name)
			}
		}
	}
	if t.Priority < 0 || t.Priority > 1000 {
		return bad("priority")
	}
	switch t.Status {
	case "candidate", "active", "withdrawn":
	default:
		return bad("status")
	}
	if t.Origin != "curated" && t.Origin != "generated" {
		return bad("origin")
	}
	if utf8.RuneCountInString(t.Description) > 500 {
		return bad("description length")
	}
	return nil
}

func Validate(t *Template) error {
	if err := structural(t); err != nil {
		return err
	}
	names, err := validateDialect(t.Pattern)
	if err != nil {
		return ruleErr{"T02", err.Error()}
	}
	re, err := regexp.Compile(t.Pattern)
	if err != nil {
		return ruleErr{"T03", err.Error()}
	}
	used := map[string]int{}
	for name, f := range t.Fields {
		found := false
		for _, n := range names {
			if n == f.Group {
				found = true
			}
		}
		if !found {
			return ruleErr{"T04", fmt.Sprintf("field %s uses missing group %s", name, f.Group)}
		}
		used[f.Group]++
	}
	for _, n := range names {
		if used[n] != 1 {
			return ruleErr{"T05", "group " + n + " unused or used twice"}
		}
	}
	er := eventRules[t.EventType]
	for name := range t.Fields {
		if !er.allowed(name) {
			return ruleErr{"T06", "field " + name + " not allowed for " + t.EventType}
		}
	}
	for _, r := range er.required {
		if _, ok := t.Fields[r]; !ok {
			return ruleErr{"T06", "required field " + r + " not mapped"}
		}
	}
	for _, set := range er.sets {
		ok := false
		for _, f := range set {
			if _, m := t.Fields[f]; m {
				ok = true
			}
		}
		if !ok {
			return ruleErr{"T06", "no field of set " + strings.Join(set, ",") + " mapped"}
		}
	}
	railRequired := t.EventType == "spend" || t.EventType == "refund" || t.EventType == "payment_received"
	if railRequired != (t.Rail != nil) {
		return ruleErr{"T07", "rail must be set exactly for spend, refund, payment_received"}
	}
	if t.Rail != nil && *t.Rail == "atm" && (t.EventType != "spend" || t.FundingSource != "bank_account") {
		return ruleErr{"T07", "atm rail only for bank_account spend"}
	}
	if t.FundingSource == "credit_card" {
		for _, f := range []string{"account_suffix", "available_balance"} {
			if _, ok := t.Fields[f]; ok {
				return ruleErr{"T07", f + " not allowed on credit_card"}
			}
		}
	} else {
		for _, f := range []string{"available_limit", "total_outstanding", "total_due", "minimum_due", "statement_date", "due_date"} {
			if _, ok := t.Fields[f]; ok {
				return ruleErr{"T07", f + " not allowed on bank_account"}
			}
		}
	}
	for name, f := range t.Fields {
		switch fieldType[name] {
		case "date":
			if _, err := tokenizeDate(f.Format); err != nil {
				return ruleErr{"T08", err.Error()}
			}
		case "time":
			if _, err := tokenizeTime(f.Format); err != nil {
				return ruleErr{"T08", err.Error()}
			}
		}
	}
	if containsPlaceholder(t.Pattern) {
		return ruleErr{"T09", "pattern contains a placeholder"}
	}
	if t.ScrubbedSample != "" {
		if err := rehydrationCheck(t); err != nil {
			return ruleErr{"T10", err.Error()}
		}
	}
	if re.MatchString("") {
		return ruleErr{"T11", "pattern matches the empty string"}
	}
	return nil
}

// ---------------------------------------------------------------------------
// Date and time formats (7.2, 7.3)

var dateTokens = []string{"MONTH", "MMMM", "yyyy", "MMM", "MON", "mon", "dd", "MM", "yy", "d", "M"}
var timeTokens = []string{"HH", "hh", "mm", "ss", "H", "h", "a"}

func tokenize(f string, tokens []string, literals string) ([]string, error) {
	var out []string
	for i := 0; i < len(f); {
		matched := false
		for _, t := range tokens {
			if strings.HasPrefix(f[i:], t) {
				out = append(out, t)
				i += len(t)
				matched = true
				break
			}
		}
		if matched {
			continue
		}
		if strings.IndexByte(literals, f[i]) < 0 {
			return nil, fmt.Errorf("bad character %q in format %q", f[i], f)
		}
		out = append(out, "'"+string(f[i]))
		i++
	}
	return out, nil
}

func isNumericDateTok(t string) bool {
	return t == "d" || t == "dd" || t == "M" || t == "MM" || t == "yy" || t == "yyyy"
}

func tokenizeDate(f string) ([]string, error) {
	toks, err := tokenize(f, dateTokens, " -/.,'")
	if err != nil {
		return nil, err
	}
	day, month, year := 0, 0, 0
	for i, t := range toks {
		switch t {
		case "d", "dd":
			day++
		case "M", "MM", "MMM", "MON", "mon", "MMMM", "MONTH":
			month++
		case "yy", "yyyy":
			year++
		}
		if (t == "d" || t == "M") && i+1 < len(toks) && isNumericDateTok(toks[i+1]) {
			return nil, fmt.Errorf("%s followed by a numeric token in %q", t, f)
		}
	}
	if day != 1 || month != 1 || year > 1 {
		return nil, fmt.Errorf("date format %q needs one day, one month, at most one year", f)
	}
	return toks, nil
}

func tokenizeTime(f string) ([]string, error) {
	toks, err := tokenize(f, timeTokens, ":. ")
	if err != nil {
		return nil, err
	}
	hours, mins, secs, ampm := 0, 0, 0, 0
	twelve := false
	for i, t := range toks {
		switch t {
		case "HH", "H":
			hours++
		case "hh", "h":
			hours++
			twelve = true
		case "mm":
			mins++
		case "ss":
			secs++
		case "a":
			ampm++
		}
		if (t == "H" || t == "h") && i+1 < len(toks) {
			n := toks[i+1]
			if n == "HH" || n == "hh" || n == "H" || n == "h" || n == "mm" || n == "ss" {
				return nil, fmt.Errorf("%s followed by a numeric token in %q", t, f)
			}
		}
	}
	if hours != 1 || mins != 1 || secs > 1 || ampm > 1 || (ampm == 1) != twelve {
		return nil, fmt.Errorf("bad time format %q", f)
	}
	return toks, nil
}

var monthNames = []string{"january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december"}

func digits(s string, i, min, max int) (int, int, bool) {
	j := i
	for j < len(s) && j-i < max && s[j] >= '0' && s[j] <= '9' {
		j++
	}
	if j-i < min {
		return 0, i, false
	}
	n := 0
	for _, c := range s[i:j] {
		n = n*10 + int(c-'0')
	}
	return n, j, true
}

var ist = time.FixedZone("IST", 5*3600+1800)

func ParseDate(raw, format string, receivedAt time.Time) (string, error) {
	toks, err := tokenizeDate(format)
	if err != nil {
		return "", err
	}
	day, month, year := 0, 0, -1
	i := 0
	for _, t := range toks {
		var ok bool
		switch t {
		case "dd":
			day, i, ok = digits(raw, i, 2, 2)
		case "d":
			day, i, ok = digits(raw, i, 1, 2)
		case "MM":
			month, i, ok = digits(raw, i, 2, 2)
		case "M":
			month, i, ok = digits(raw, i, 1, 2)
		case "yy":
			year, i, ok = digits(raw, i, 2, 2)
			year += 2000
		case "yyyy":
			year, i, ok = digits(raw, i, 4, 4)
		case "MMM", "MON", "mon":
			if i+3 <= len(raw) {
				ab := strings.ToLower(raw[i : i+3])
				for k, m := range monthNames {
					if m[:3] == ab {
						month, ok = k+1, true
					}
				}
				i += 3
			}
		case "MMMM", "MONTH":
			low := strings.ToLower(raw[i:])
			for k, m := range monthNames {
				if strings.HasPrefix(low, m) {
					month, ok = k+1, true
					i += len(m)
					break
				}
			}
		default:
			lit := t[1:]
			ok = strings.HasPrefix(raw[i:], lit)
			i += len(lit)
		}
		if !ok {
			return "", fmt.Errorf("date %q does not fit %q", raw, format)
		}
	}
	if i != len(raw) {
		return "", fmt.Errorf("date %q has leftover characters", raw)
	}
	if day < 1 || day > 31 || month < 1 || month > 12 {
		return "", fmt.Errorf("date %q out of range", raw)
	}
	exists := func(y int) bool {
		d := time.Date(y, time.Month(month), day, 0, 0, 0, 0, time.UTC)
		return d.Day() == day && int(d.Month()) == month
	}
	if year >= 0 {
		if !exists(year) {
			return "", fmt.Errorf("date %q does not exist", raw)
		}
		return fmt.Sprintf("%04d-%02d-%02d", year, month, day), nil
	}
	r := receivedAt.In(ist)
	ref := time.Date(r.Year(), r.Month(), r.Day(), 0, 0, 0, 0, time.UTC)
	best, bestDist := -1, 0.0
	for _, y := range []int{r.Year() - 1, r.Year(), r.Year() + 1} {
		if !exists(y) {
			continue
		}
		d := time.Date(y, time.Month(month), day, 0, 0, 0, 0, time.UTC)
		dist := d.Sub(ref).Hours()
		if dist < 0 {
			dist = -dist
		}
		if best < 0 || dist < bestDist {
			best, bestDist = y, dist
		}
	}
	if best < 0 {
		return "", fmt.Errorf("date %q does not exist", raw)
	}
	return fmt.Sprintf("%04d-%02d-%02d", best, month, day), nil
}

func ParseTime(raw, format string) (string, error) {
	toks, err := tokenizeTime(format)
	if err != nil {
		return "", err
	}
	h, m, s, ampm := 0, 0, 0, ""
	i := 0
	for _, t := range toks {
		ok := true
		switch t {
		case "HH", "hh":
			h, i, ok = digits(raw, i, 2, 2)
		case "H", "h":
			h, i, ok = digits(raw, i, 1, 2)
		case "mm":
			m, i, ok = digits(raw, i, 2, 2)
		case "ss":
			s, i, ok = digits(raw, i, 2, 2)
		case "a":
			if i+2 <= len(raw) {
				ampm = strings.ToUpper(raw[i : i+2])
				i += 2
			}
			ok = ampm == "AM" || ampm == "PM"
		default:
			lit := t[1:]
			ok = strings.HasPrefix(raw[i:], lit)
			i += len(lit)
		}
		if !ok {
			return "", fmt.Errorf("time %q does not fit %q", raw, format)
		}
	}
	if i != len(raw) || m > 59 || s > 59 {
		return "", fmt.Errorf("time %q invalid", raw)
	}
	if ampm != "" {
		if h < 1 || h > 12 {
			return "", fmt.Errorf("time %q hour out of range", raw)
		}
		if ampm == "AM" && h == 12 {
			h = 0
		} else if ampm == "PM" && h != 12 {
			h += 12
		}
	} else if h > 23 {
		return "", fmt.Errorf("time %q hour out of range", raw)
	}
	return fmt.Sprintf("%02d:%02d:%02d", h, m, s), nil
}

// ---------------------------------------------------------------------------
// Conversion (7.1)

var (
	amountRe  = regexp.MustCompile(`^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)(?:\.[0-9]{1,2})?$`)
	integerRe = regexp.MustCompile(`^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)$`)
	last4Re   = regexp.MustCompile(`^[0-9]{4,8}$`)
	acctRe    = regexp.MustCompile(`^[0-9]{3,18}$`)
	refRe     = regexp.MustCompile(`^[A-Za-z0-9]{4,40}$`)
	vpaRe     = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]{0,255}@[A-Za-z][A-Za-z0-9.]{1,63}$`)
	alpha3Re  = regexp.MustCompile(`^[A-Za-z]{3}$`)
)

func isDigit(r rune) bool { return r >= '0' && r <= '9' }

func digitIsolated(text string, start, end int) bool {
	if start > 0 {
		r, n := utf8.DecodeLastRuneInString(text[:start])
		if isDigit(r) {
			return false
		}
		if r == '.' || r == ',' {
			if p, _ := utf8.DecodeLastRuneInString(text[:start-n]); start-n > 0 && isDigit(p) {
				return false
			}
		}
	}
	if end < len(text) {
		r, n := utf8.DecodeRuneInString(text[end:])
		if isDigit(r) {
			return false
		}
		if r == '.' || r == ',' {
			if q, _ := utf8.DecodeRuneInString(text[end+n:]); end+n < len(text) && isDigit(q) {
				return false
			}
		}
	}
	return true
}

func convert(typ, raw, format string, text string, start, end int, receivedAt time.Time) (any, bool, error) {
	switch typ {
	case "amount", "integer", "last4", "account_suffix":
		if !digitIsolated(text, start, end) {
			return nil, false, fmt.Errorf("%q not digit-isolated", raw)
		}
	}
	switch typ {
	case "amount":
		if !amountRe.MatchString(raw) {
			return nil, false, fmt.Errorf("bad amount %q", raw)
		}
		s := strings.ReplaceAll(raw, ",", "")
		intPart, frac, _ := strings.Cut(s, ".")
		if len(intPart) > 13 {
			return nil, false, fmt.Errorf("amount too long")
		}
		var v int64
		for _, c := range intPart {
			v = v*10 + int64(c-'0')
		}
		v *= 100
		switch len(frac) {
		case 1:
			v += int64(frac[0]-'0') * 10
		case 2:
			v += int64(frac[0]-'0')*10 + int64(frac[1]-'0')
		}
		return v, true, nil
	case "integer":
		if !integerRe.MatchString(raw) {
			return nil, false, fmt.Errorf("bad integer %q", raw)
		}
		s := strings.ReplaceAll(raw, ",", "")
		if len(s) > 15 {
			return nil, false, fmt.Errorf("integer too long")
		}
		var v int64
		for _, c := range s {
			v = v*10 + int64(c-'0')
		}
		return v, true, nil
	case "last4":
		if !last4Re.MatchString(raw) {
			return nil, false, fmt.Errorf("bad last4 %q", raw)
		}
		// 7.1: a longer printed ending is read as its last 4 digits.
		return raw[len(raw)-4:], true, nil
	case "account_suffix":
		if !acctRe.MatchString(raw) {
			return nil, false, fmt.Errorf("bad account suffix %q", raw)
		}
		// 7.1: 3 to 6 digits as printed; a longer run gives its last 4.
		if len(raw) > 6 {
			raw = raw[len(raw)-4:]
		}
		return raw, true, nil
	case "ref":
		if !refRe.MatchString(raw) {
			return nil, false, fmt.Errorf("bad ref %q", raw)
		}
		return raw, true, nil
	case "vpa":
		if !vpaRe.MatchString(raw) {
			return nil, false, fmt.Errorf("bad vpa %q", raw)
		}
		b := []byte(raw)
		for i, c := range b {
			if c >= 'A' && c <= 'Z' {
				b[i] = c + 32
			}
		}
		return string(b), true, nil
	case "text":
		s := strings.Trim(raw, " ")
		if s == "" {
			return nil, false, nil
		}
		if utf8.RuneCountInString(s) > 120 {
			return nil, false, fmt.Errorf("text too long")
		}
		return s, true, nil
	case "currency":
		low := strings.ToLower(raw)
		if low == "rs" || low == "rs." || low == "inr" || raw == "₹" {
			return "INR", true, nil
		}
		if !alpha3Re.MatchString(raw) {
			return nil, false, fmt.Errorf("bad currency %q", raw)
		}
		return strings.ToUpper(raw), true, nil
	case "date":
		v, err := ParseDate(raw, format, receivedAt)
		if err != nil {
			return nil, false, err
		}
		return v, true, nil
	case "time":
		v, err := ParseTime(raw, format)
		if err != nil {
			return nil, false, err
		}
		return v, true, nil
	}
	return nil, false, fmt.Errorf("unknown type %s", typ)
}

// ---------------------------------------------------------------------------
// Matching (section 8)

type State struct {
	FirstSeenAt   time.Time
	LastMatchedAt *time.Time
}

type Attempt struct {
	TemplateID string `json:"template_id"`
	Outcome    string `json:"outcome"`
}

type Result struct {
	TemplateID      string         `json:"template_id"`
	TemplateVersion int64          `json:"template_version"`
	EventType       string         `json:"event_type"`
	Rail            *string        `json:"rail"`
	FundingSource   string         `json:"funding_source"`
	Fields          map[string]any `json:"fields"`
}

const retireAfter = 183 * 24 * time.Hour

func Apply(t *Template, text string, receivedAt time.Time) (string, map[string]any) {
	re, err := regexp.Compile(t.Pattern)
	if err != nil {
		return "no_pattern_match", nil
	}
	idx := re.FindStringSubmatchIndex(text)
	if idx == nil {
		return "no_pattern_match", nil
	}
	fields := map[string]any{}
	for name, f := range t.Fields {
		gi := re.SubexpIndex(f.Group)
		if gi < 0 {
			return "conversion_failed", nil
		}
		s, e := idx[2*gi], idx[2*gi+1]
		if s < 0 || s == e {
			continue
		}
		v, ok, err := convert(fieldType[name], text[s:e], f.Format, text, s, e, receivedAt)
		if err != nil {
			return "conversion_failed", nil
		}
		if ok {
			fields[name] = v
		}
	}
	er := eventRules[t.EventType]
	for _, r := range er.required {
		if _, ok := fields[r]; !ok {
			return "required_missing", nil
		}
	}
	for _, set := range er.sets {
		ok := false
		for _, f := range set {
			if _, m := fields[f]; m {
				ok = true
			}
		}
		if !ok {
			return "required_missing", nil
		}
	}
	return "matched", fields
}

// Match runs the order of trial of 8.2 and updates state on a match.
func Match(templates []*Template, state map[string]*State, sender, body string, receivedAt time.Time, mode string) (string, bool, []Attempt, *Result) {
	norm, ok := NormalizeSender(sender)
	if !ok {
		return "", false, []Attempt{}, nil
	}
	text := Canonical(body)
	if text == "" {
		return norm, true, []Attempt{}, nil
	}
	var cands []*Template
	for _, t := range templates {
		for _, s := range t.Senders {
			if s == norm {
				cands = append(cands, t)
				break
			}
		}
	}
	sort.SliceStable(cands, func(i, j int) bool {
		if cands[i].Priority != cands[j].Priority {
			return cands[i].Priority > cands[j].Priority
		}
		return cands[i].ID < cands[j].ID
	})
	attempts := []Attempt{}
	for _, t := range cands {
		st := state[t.ID]
		if t.Status == "withdrawn" {
			attempts = append(attempts, Attempt{t.ID, "skipped_withdrawn"})
			continue
		}
		if mode == "new" && st != nil {
			ref := st.FirstSeenAt
			if st.LastMatchedAt != nil {
				ref = *st.LastMatchedAt
			}
			if receivedAt.Sub(ref) > retireAfter {
				attempts = append(attempts, Attempt{t.ID, "skipped_retired"})
				continue
			}
		}
		outcome, fields := Apply(t, text, receivedAt)
		attempts = append(attempts, Attempt{t.ID, outcome})
		if outcome == "matched" {
			if st != nil && (st.LastMatchedAt == nil || receivedAt.After(*st.LastMatchedAt)) {
				ra := receivedAt
				st.LastMatchedAt = &ra
			}
			return norm, true, attempts, &Result{t.ID, t.Version, t.EventType, t.Rail, t.FundingSource, fields}
		}
	}
	return norm, true, attempts, nil
}

// ---------------------------------------------------------------------------
// Rehydration (9.3), used by T10 for templates that carry scrubbed_sample.

var placeholderRe = regexp.MustCompile(`\{(AMT|BAL|CARD4|ACCT|REF|DATE|TIME|NAME|VPA|MERCHANT|NUM|PHONE|EMAIL|URL)(?::([^}]*))?\}`)

var sampleSets = map[string]map[string]string{
	"A": {"AMT": "1,234.56", "BAL": "98,765.43", "CARD4": "4321", "ACCT": "5566", "REF": "600112345678", "NAME": "TEST USER", "VPA": "merchant01@ybl", "MERCHANT": "ACME STORE", "NUM": "125", "PHONE": "9000000001", "EMAIL": "user@example.com", "URL": "https://example.com/a1"},
	"B": {"AMT": "50", "BAL": "7,00,000.00", "CARD4": "9087", "ACCT": "778", "REF": "700298765431", "NAME": "Sample Person", "VPA": "sample.payee-2@oksbi", "MERCHANT": "Blue Kettle Cafe Pvt Ltd", "NUM": "2,400", "PHONE": "18000000002", "EMAIL": "x.y@example.org", "URL": "https://example.org/b/2"},
}
var sampleDates = map[string]time.Time{
	"A": time.Date(2026, 11, 5, 9, 5, 7, 0, time.UTC),
	"B": time.Date(2027, 1, 28, 21, 47, 30, 0, time.UTC),
}

func renderDate(format string, d time.Time) (string, error) {
	toks, err := tokenizeDate(format)
	if err != nil {
		return "", err
	}
	var sb strings.Builder
	mon := d.Month().String()
	for _, t := range toks {
		switch t {
		case "dd":
			fmt.Fprintf(&sb, "%02d", d.Day())
		case "d":
			fmt.Fprintf(&sb, "%d", d.Day())
		case "MM":
			fmt.Fprintf(&sb, "%02d", int(d.Month()))
		case "M":
			fmt.Fprintf(&sb, "%d", int(d.Month()))
		case "MMM":
			sb.WriteString(mon[:3])
		case "MON":
			sb.WriteString(strings.ToUpper(mon[:3]))
		case "mon":
			sb.WriteString(strings.ToLower(mon[:3]))
		case "MMMM":
			sb.WriteString(mon)
		case "MONTH":
			sb.WriteString(strings.ToUpper(mon))
		case "yy":
			fmt.Fprintf(&sb, "%02d", d.Year()%100)
		case "yyyy":
			fmt.Fprintf(&sb, "%04d", d.Year())
		default:
			sb.WriteString(t[1:])
		}
	}
	return sb.String(), nil
}

func renderTime(format string, d time.Time) (string, error) {
	toks, err := tokenizeTime(format)
	if err != nil {
		return "", err
	}
	var sb strings.Builder
	h12 := d.Hour() % 12
	if h12 == 0 {
		h12 = 12
	}
	for _, t := range toks {
		switch t {
		case "HH":
			fmt.Fprintf(&sb, "%02d", d.Hour())
		case "H":
			fmt.Fprintf(&sb, "%d", d.Hour())
		case "hh":
			fmt.Fprintf(&sb, "%02d", h12)
		case "h":
			fmt.Fprintf(&sb, "%d", h12)
		case "mm":
			fmt.Fprintf(&sb, "%02d", d.Minute())
		case "ss":
			fmt.Fprintf(&sb, "%02d", d.Second())
		case "a":
			if d.Hour() < 12 {
				sb.WriteString("AM")
			} else {
				sb.WriteString("PM")
			}
		default:
			sb.WriteString(t[1:])
		}
	}
	return sb.String(), nil
}

func Rehydrate(sample, set string) (string, error) {
	var outErr error
	s := placeholderRe.ReplaceAllStringFunc(sample, func(m string) string {
		sm := placeholderRe.FindStringSubmatch(m)
		switch sm[1] {
		case "DATE":
			v, err := renderDate(sm[2], sampleDates[set])
			if err != nil {
				outErr = err
			}
			return v
		case "TIME":
			v, err := renderTime(sm[2], sampleDates[set])
			if err != nil {
				outErr = err
			}
			return v
		}
		return sampleSets[set][sm[1]]
	})
	return s, outErr
}

func rehydrationCheck(t *Template) error {
	at := time.Date(2026, 12, 15, 12, 0, 0, 0, ist)
	for _, set := range []string{"A", "B"} {
		text, err := Rehydrate(t.ScrubbedSample, set)
		if err != nil {
			return err
		}
		outcome, _ := Apply(t, Canonical(text), at)
		if outcome != "matched" {
			return fmt.Errorf("set %s: %s", set, outcome)
		}
	}
	return nil
}

func mustJSON(v any) string {
	b, _ := json.Marshal(v)
	return string(b)
}
