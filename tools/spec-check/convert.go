package main

import (
	"fmt"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// Canonical text and sender normalisation (template-format.md section 5).

func CanonicalText(s string) string {
	var sb strings.Builder
	inW := false
	for _, r := range s {
		if isW(r) {
			if !inW {
				sb.WriteRune(' ')
			}
			inW = true
			continue
		}
		inW = false
		sb.WriteRune(r)
	}
	return strings.Trim(sb.String(), " ")
}

var (
	senderPrefixRe = regexp.MustCompile(`^[A-Z0-9]{2}-(.+)$`)
	senderSuffixRe = regexp.MustCompile(`^(.+)-[A-Z]$`)
	senderOKRe     = regexp.MustCompile(`^[A-Z0-9]{2,20}$`)
)

// NormalizeSender returns "" for an invalid sender.
func NormalizeSender(raw string) string {
	// ASCII letters only (5.1): strings.ToUpper would also map 'ı' to 'I' and 'ſ' to 'S'.
	s := strings.Map(func(r rune) rune {
		if r >= 'a' && r <= 'z' {
			return r - ('a' - 'A')
		}
		return r
	}, strings.Trim(raw, " \t"))
	if m := senderPrefixRe.FindStringSubmatch(s); m != nil {
		s = m[1]
	}
	// Step 3 drops any single category letter; step 4 removes inner hyphens.
	if m := senderSuffixRe.FindStringSubmatch(s); m != nil {
		s = m[1]
	}
	s = strings.ReplaceAll(s, "-", "")
	if !senderOKRe.MatchString(s) {
		return ""
	}
	return s
}

var (
	amountRe  = regexp.MustCompile(`^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)(?:\.[0-9]{1,2})?$`)
	integerRe = regexp.MustCompile(`^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)$`)
	last4Re   = regexp.MustCompile(`^[0-9]{4,8}$`)
	acctRe    = regexp.MustCompile(`^[0-9]{3,18}$`)
	refRe     = regexp.MustCompile(`^[A-Za-z0-9]{4,40}$`)
	vpaRe     = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]{0,255}@[A-Za-z][A-Za-z0-9.]{1,63}$`)
	alpha3Re  = regexp.MustCompile(`^[A-Za-z]{3}$`)
)

func isDigit(b byte) bool { return b >= '0' && b <= '9' }

// digitIsolated implements the digit isolation rule on byte offsets.
func digitIsolated(text string, start, end int) bool {
	if start > 0 {
		b := text[start-1]
		if isDigit(b) {
			return false
		}
		if (b == '.' || b == ',') && start >= 2 && isDigit(text[start-2]) {
			return false
		}
	}
	if end < len(text) {
		b := text[end]
		if isDigit(b) {
			return false
		}
		if (b == '.' || b == ',') && end+1 < len(text) && isDigit(text[end+1]) {
			return false
		}
	}
	return true
}

// ist is India Standard Time (UTC+05:30, no daylight saving), used for year inference.
var ist = time.FixedZone("IST", 5*3600+30*60)

// Convert converts a captured span. skip is true when the field is absent (an
// all-blank text capture). recv is the message's received_at, used to infer a
// missing year (section 7.2).
func Convert(field string, f TemplateField, text string, start, end int, recv time.Time) (val any, skip bool, err error) {
	raw := text[start:end]
	typ := fieldType(field)
	switch typ {
	case "amount", "integer", "last4", "account_suffix":
		if !digitIsolated(text, start, end) {
			return nil, false, fmt.Errorf("digit isolation failed")
		}
	}
	switch typ {
	case "amount":
		if !amountRe.MatchString(raw) {
			return nil, false, fmt.Errorf("bad amount %q", raw)
		}
		clean := strings.ReplaceAll(raw, ",", "")
		ip, fp, _ := strings.Cut(clean, ".")
		if len(ip) > 13 {
			return nil, false, fmt.Errorf("amount has more than 13 integer digits")
		}
		i, _ := strconv.ParseInt(ip, 10, 64)
		var frac int64
		if fp != "" {
			if len(fp) == 1 {
				fp += "0"
			}
			frac, _ = strconv.ParseInt(fp, 10, 64)
		}
		return float64(i*100 + frac), false, nil
	case "integer":
		if !integerRe.MatchString(raw) {
			return nil, false, fmt.Errorf("bad integer %q", raw)
		}
		clean := strings.ReplaceAll(raw, ",", "")
		if len(clean) > 15 {
			return nil, false, fmt.Errorf("integer too long")
		}
		i, _ := strconv.ParseInt(clean, 10, 64)
		return float64(i), false, nil
	case "last4":
		if !last4Re.MatchString(raw) {
			return nil, false, fmt.Errorf("bad last4")
		}
		// The last 4 of the printed run (7.1); isolation covered the whole run.
		return raw[len(raw)-4:], false, nil
	case "account_suffix":
		if !acctRe.MatchString(raw) {
			return nil, false, fmt.Errorf("bad account suffix")
		}
		// 3 to 6 digits as printed, else the last 4 of the run (7.1).
		if len(raw) > 6 {
			raw = raw[len(raw)-4:]
		}
		return raw, false, nil
	case "ref":
		if !refRe.MatchString(raw) {
			return nil, false, fmt.Errorf("bad reference")
		}
		return raw, false, nil
	case "vpa":
		if !vpaRe.MatchString(raw) {
			return nil, false, fmt.Errorf("bad vpa")
		}
		return strings.ToLower(raw), false, nil
	case "text":
		v := strings.Trim(raw, " ")
		if v == "" {
			return nil, true, nil
		}
		if len([]rune(v)) > 120 {
			return nil, false, fmt.Errorf("text longer than 120 code points")
		}
		return v, false, nil
	case "currency":
		switch strings.ToLower(raw) {
		case "rs", "rs.", "inr", "₹":
			return "INR", false, nil
		}
		if !alpha3Re.MatchString(raw) {
			return nil, false, fmt.Errorf("bad currency")
		}
		return strings.ToUpper(raw), false, nil
	case "date":
		return convertDate(raw, f.Format, recv)
	case "time":
		return convertTime(raw, f.Format)
	}
	return nil, true, nil
}

var months = []string{"jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"}
var monthFull = []string{"january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december"}

var dateTokens = []string{"MONTH", "MMMM", "yyyy", "MMM", "MON", "mon", "dd", "MM", "yy", "d", "M"}

const dateLiterals = " -/.,'"

type fmtTok struct {
	tok string // token, or "" for literal
	lit rune
}

func tokenize(format string, tokens []string, literals string) ([]fmtTok, error) {
	var out []fmtTok
	rs := string(format)
	for i := 0; i < len(rs); {
		matched := false
		for _, t := range tokens {
			if strings.HasPrefix(rs[i:], t) {
				out = append(out, fmtTok{tok: t})
				i += len(t)
				matched = true
				break
			}
		}
		if matched {
			continue
		}
		if strings.IndexByte(literals, rs[i]) < 0 {
			return nil, fmt.Errorf("unexpected character %q in format %q", rs[i], format)
		}
		out = append(out, fmtTok{lit: rune(rs[i])})
		i++
	}
	return out, nil
}

func dateComponent(tok string) string {
	switch tok {
	case "dd", "d":
		return "day"
	case "MM", "M", "MMM", "MON", "mon", "MMMM", "MONTH":
		return "month"
	case "yy", "yyyy":
		return "year"
	}
	return ""
}

func isNumericDateTok(t string) bool {
	switch t {
	case "d", "dd", "M", "MM", "yy", "yyyy":
		return true
	}
	return false
}

func checkDateFormat(format string) error {
	toks, err := tokenize(format, dateTokens, dateLiterals)
	if err != nil {
		return err
	}
	for i := 0; i+1 < len(toks); i++ {
		if (toks[i].tok == "d" || toks[i].tok == "M") && isNumericDateTok(toks[i+1].tok) {
			return fmt.Errorf("format %q: %s must not be followed directly by %s", format, toks[i].tok, toks[i+1].tok)
		}
	}
	seen := map[string]bool{}
	for _, t := range toks {
		if t.tok == "" {
			continue
		}
		c := dateComponent(t.tok)
		if seen[c] {
			return fmt.Errorf("format %q has two %s tokens", format, c)
		}
		seen[c] = true
	}
	if !seen["day"] || !seen["month"] {
		return fmt.Errorf("format %q needs a day and a month token", format)
	}
	return nil
}

var timeTokens = []string{"HH", "hh", "mm", "ss", "H", "h", "a"}

func isNumericTimeTok(t string) bool {
	switch t {
	case "HH", "hh", "H", "h", "mm", "ss":
		return true
	}
	return false
}

func checkTimeFormat(format string) error {
	toks, err := tokenize(format, timeTokens, ": .")
	if err != nil {
		return err
	}
	for i := 0; i+1 < len(toks); i++ {
		if (toks[i].tok == "H" || toks[i].tok == "h") && isNumericTimeTok(toks[i+1].tok) {
			return fmt.Errorf("format %q: %s must not be followed directly by %s", format, toks[i].tok, toks[i+1].tok)
		}
	}
	seen := map[string]bool{}
	for _, t := range toks {
		if t.tok == "" {
			continue
		}
		c := t.tok
		switch t.tok {
		case "HH", "H":
			c = "H24"
		case "hh", "h":
			c = "H12"
		}
		if seen[c] {
			return fmt.Errorf("format %q repeats a token", format)
		}
		seen[c] = true
	}
	if seen["H12"] && !seen["a"] {
		return fmt.Errorf("12-hour format %q needs the a token", format)
	}
	if seen["a"] && !seen["H12"] {
		return fmt.Errorf("a token needs hh or h in %q", format)
	}
	if seen["H12"] && seen["H24"] {
		return fmt.Errorf("format %q mixes 12 and 24 hour tokens", format)
	}
	if !seen["H12"] && !seen["H24"] {
		return fmt.Errorf("format %q has no hour token", format)
	}
	if !seen["mm"] {
		return fmt.Errorf("format %q needs a mm token", format)
	}
	return nil
}

type scanner struct {
	s string
	i int
}

func (sc *scanner) digits(min, max int) (int, bool) {
	j := sc.i
	for j < len(sc.s) && j-sc.i < max && isDigit(sc.s[j]) {
		j++
	}
	if j-sc.i < min {
		return 0, false
	}
	v, _ := strconv.Atoi(sc.s[sc.i:j])
	sc.i = j
	return v, true
}

func (sc *scanner) word(n int) (string, bool) {
	if sc.i+n > len(sc.s) {
		return "", false
	}
	w := sc.s[sc.i : sc.i+n]
	for _, c := range []byte(w) {
		if (c < 'a' || c > 'z') && (c < 'A' || c > 'Z') {
			return "", false
		}
	}
	sc.i += n
	return strings.ToLower(w), true
}

func convertDate(raw, format string, recv time.Time) (any, bool, error) {
	toks, err := tokenize(format, dateTokens, dateLiterals)
	if err != nil {
		return nil, false, err
	}
	sc := &scanner{s: raw}
	day, month, year := 0, 0, 0
	hasYear := false
	ok := true
	for _, t := range toks {
		if !ok {
			break
		}
		if t.tok == "yy" || t.tok == "yyyy" {
			hasYear = true
		}
		switch t.tok {
		case "":
			if sc.i < len(raw) && rune(raw[sc.i]) == t.lit {
				sc.i++
			} else {
				ok = false
			}
		case "dd":
			day, ok = sc.digits(2, 2)
		case "d":
			day, ok = sc.digits(1, 2)
		case "MM":
			month, ok = sc.digits(2, 2)
		case "M":
			month, ok = sc.digits(1, 2)
		case "yy":
			year, ok = sc.digits(2, 2)
			year += 2000
		case "yyyy":
			year, ok = sc.digits(4, 4)
		case "MMM", "MON", "mon":
			var w string
			if w, ok = sc.word(3); ok {
				month = indexOf(months, w) + 1
				ok = month > 0
			}
		case "MMMM", "MONTH":
			ok = false
			for i, m := range monthFull {
				if len(raw)-sc.i >= len(m) && strings.EqualFold(raw[sc.i:sc.i+len(m)], m) {
					sc.i += len(m)
					month, ok = i+1, true
					break
				}
			}
		}
	}
	if !ok || sc.i != len(raw) {
		return nil, false, fmt.Errorf("date %q does not parse with format %q", raw, format)
	}
	if day < 1 || day > 31 || month < 1 || month > 12 {
		return nil, false, fmt.Errorf("date %q out of range", raw)
	}
	if !hasYear {
		y, ok := inferYear(day, month, recv)
		if !ok {
			return nil, false, fmt.Errorf("date %q does not exist in any candidate year", raw)
		}
		year = y
	}
	if day > daysIn(year, month) {
		return nil, false, fmt.Errorf("date %q does not exist", raw)
	}
	return fmt.Sprintf("%04d-%02d-%02d", year, month, day), false, nil
}

// inferYear implements the year inference of section 7.2: try R.year-1, R.year and
// R.year+1 (R is received_at's calendar date in IST), drop non-existent dates, take
// the nearest to R, the earlier on a tie.
func inferYear(day, month int, recv time.Time) (int, bool) {
	r := recv.In(ist)
	rd := time.Date(r.Year(), r.Month(), r.Day(), 0, 0, 0, 0, time.UTC)
	best, found := 0, false
	var bestDist time.Duration
	for y := r.Year() - 1; y <= r.Year()+1; y++ {
		if day > daysIn(y, month) {
			continue
		}
		d := time.Date(y, time.Month(month), day, 0, 0, 0, 0, time.UTC)
		dist := d.Sub(rd)
		if dist < 0 {
			dist = -dist
		}
		if !found || dist < bestDist {
			best, bestDist, found = y, dist, true
		}
		// equal distance: y ascending, so the earlier date is kept
	}
	return best, found
}

func daysIn(y, m int) int {
	switch m {
	case 2:
		if y%4 == 0 && (y%100 != 0 || y%400 == 0) {
			return 29
		}
		return 28
	case 4, 6, 9, 11:
		return 30
	}
	return 31
}

func indexOf(xs []string, s string) int {
	for i, x := range xs {
		if x == s {
			return i
		}
	}
	return -1
}

func convertTime(raw, format string) (any, bool, error) {
	toks, err := tokenize(format, timeTokens, ": .")
	if err != nil {
		return nil, false, err
	}
	sc := &scanner{s: raw}
	h, m, s := 0, 0, 0
	pm, hasAP, twelve := false, false, false
	ok := true
	for _, t := range toks {
		if !ok {
			break
		}
		switch t.tok {
		case "":
			if sc.i < len(raw) && rune(raw[sc.i]) == t.lit {
				sc.i++
			} else {
				ok = false
			}
		case "HH":
			h, ok = sc.digits(2, 2)
		case "H":
			h, ok = sc.digits(1, 2)
		case "hh":
			h, ok = sc.digits(2, 2)
			twelve = true
		case "h":
			h, ok = sc.digits(1, 2)
			twelve = true
		case "mm":
			m, ok = sc.digits(2, 2)
		case "ss":
			s, ok = sc.digits(2, 2)
		case "a":
			var w string
			if w, ok = sc.word(2); ok {
				ok = w == "am" || w == "pm"
				pm, hasAP = w == "pm", true
			}
		}
	}
	if !ok || sc.i != len(raw) || m > 59 || s > 59 {
		return nil, false, fmt.Errorf("time %q does not parse with format %q", raw, format)
	}
	if twelve {
		if h < 1 || h > 12 || !hasAP {
			return nil, false, fmt.Errorf("time %q hour out of range", raw)
		}
		h %= 12
		if pm {
			h += 12
		}
	} else if h > 23 {
		return nil, false, fmt.Errorf("time %q hour out of range", raw)
	}
	return fmt.Sprintf("%02d:%02d:%02d", h, m, s), false, nil
}
