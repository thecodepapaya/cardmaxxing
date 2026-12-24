package tpl

import (
	"errors"
	"fmt"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"
)

var (
	amountRe   = regexp.MustCompile(`^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)(?:\.[0-9]{1,2})?$`)
	integerRe  = regexp.MustCompile(`^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)$`)
	last4Re    = regexp.MustCompile(`^[0-9]{4,8}$`)
	acctRe     = regexp.MustCompile(`^[0-9]{3,18}$`)
	refRe      = regexp.MustCompile(`^[A-Za-z0-9]{4,40}$`)
	vpaRe      = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]{0,255}@[A-Za-z][A-Za-z0-9.]{1,63}$`)
	currencyRe = regexp.MustCompile(`^[A-Za-z]{3}$`)
)

// IST is India Standard Time, used for year inference.
var IST = time.FixedZone("IST", 5*3600+30*60)

func isDigit(b byte) bool { return b >= '0' && b <= '9' }

// DigitIsolated checks the span [start,end) of text per template-format.md 7.1.
func DigitIsolated(text string, start, end int) bool {
	if start > 0 {
		c := text[start-1]
		if isDigit(c) {
			return false
		}
		if (c == '.' || c == ',') && start >= 2 && isDigit(text[start-2]) {
			return false
		}
	}
	if end < len(text) {
		c := text[end]
		if isDigit(c) {
			return false
		}
		if (c == '.' || c == ',') && end+1 < len(text) && isDigit(text[end+1]) {
			return false
		}
	}
	return true
}

func needsIsolation(typ string) bool {
	return typ == TypeAmount || typ == TypeInteger || typ == TypeLast4 || typ == TypeAccountSuffix
}

// Convert converts a raw capture of the given field. The returned value is
// int64 or string. received is the message's received_at (for year inference).
func Convert(field string, spec FieldSpec, raw string, received time.Time) (any, error) {
	typ, ok := FieldTypes[field]
	if !ok {
		return nil, fmt.Errorf("unknown field %q", field)
	}
	switch typ {
	case TypeAmount:
		return ConvertAmount(raw)
	case TypeInteger:
		if !integerRe.MatchString(raw) {
			return nil, errors.New("not an integer")
		}
		digits := strings.ReplaceAll(raw, ",", "")
		if len(digits) > 15 {
			return nil, errors.New("integer too long")
		}
		return strconv.ParseInt(digits, 10, 64)
	case TypeLast4:
		if !last4Re.MatchString(raw) {
			return nil, errors.New("not 4 to 8 digits")
		}
		return raw[len(raw)-4:], nil // the last 4 of the printed run
	case TypeAccountSuffix:
		if !acctRe.MatchString(raw) {
			return nil, errors.New("not 3 to 18 digits")
		}
		if len(raw) > 6 {
			raw = raw[len(raw)-4:] // a longer run gives its last 4
		}
		return raw, nil
	case TypeRef:
		if !refRe.MatchString(raw) {
			return nil, errors.New("bad reference")
		}
		return raw, nil
	case TypeVPA:
		if !vpaRe.MatchString(raw) {
			return nil, errors.New("bad vpa")
		}
		return strings.ToLower(raw), nil // ASCII only by construction
	case TypeText:
		s := strings.Trim(raw, " ")
		if s == "" {
			return nil, errAbsent
		}
		if utf8.RuneCountInString(s) > 120 {
			return nil, errors.New("text longer than 120 code points")
		}
		return s, nil
	case TypeCurrency:
		l := strings.ToLower(raw)
		switch l {
		case "rs", "rs.", "inr", "₹":
			return "INR", nil
		}
		if !currencyRe.MatchString(raw) {
			return nil, errors.New("bad currency")
		}
		return strings.ToUpper(raw), nil
	case TypeDate:
		return ParseDate(spec.Format, raw, received)
	case TypeTime:
		return ParseTime(spec.Format, raw)
	}
	return nil, fmt.Errorf("unhandled type %s", typ)
}

// errAbsent marks a text field that is empty after trimming: absent, not a failure.
var errAbsent = errors.New("absent")

// ConvertAmount converts an amount to hundredths.
func ConvertAmount(raw string) (int64, error) {
	if !amountRe.MatchString(raw) {
		return 0, errors.New("not an amount")
	}
	s := strings.ReplaceAll(raw, ",", "")
	intPart, frac, _ := strings.Cut(s, ".")
	if len(intPart) > 13 {
		return 0, errors.New("amount too long")
	}
	n, err := strconv.ParseInt(intPart, 10, 64)
	if err != nil {
		return 0, err
	}
	v := n * 100
	switch len(frac) {
	case 1:
		v += int64(frac[0]-'0') * 10
	case 2:
		v += int64(frac[0]-'0')*10 + int64(frac[1]-'0')
	}
	return v, nil
}

// ---- date formats (7.2) ----

var dateTokens = []string{"MONTH", "MMMM", "yyyy", "MMM", "MON", "mon", "dd", "MM", "yy", "d", "M"}

const dateLiterals = " -/.,'"

type fmtToken struct {
	tok     string // token name, or "" for a literal
	literal rune
}

func tokeniseDate(format string) ([]fmtToken, error) {
	var out []fmtToken
	for i := 0; i < len(format); {
		matched := false
		for _, t := range dateTokens {
			if strings.HasPrefix(format[i:], t) {
				out = append(out, fmtToken{tok: t})
				i += len(t)
				matched = true
				break
			}
		}
		if matched {
			continue
		}
		r, size := utf8.DecodeRuneInString(format[i:])
		if !strings.ContainsRune(dateLiterals, r) {
			return nil, fmt.Errorf("bad character %q in date format", r)
		}
		out = append(out, fmtToken{literal: r})
		i += size
	}
	return out, nil
}

func dateKind(tok string) string {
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

func isNumericDateToken(tok string) bool {
	switch tok {
	case "d", "dd", "M", "MM", "yy", "yyyy":
		return true
	}
	return false
}

// ValidateDateFormat applies rule T08 to a date format.
func ValidateDateFormat(format string) error {
	toks, err := tokeniseDate(format)
	if err != nil {
		return err
	}
	counts := map[string]int{}
	for i, t := range toks {
		if t.tok == "" {
			continue
		}
		counts[dateKind(t.tok)]++
		if (t.tok == "d" || t.tok == "M") && i+1 < len(toks) && isNumericDateToken(toks[i+1].tok) {
			return fmt.Errorf("%s followed directly by a numeric token", t.tok)
		}
	}
	if counts["day"] != 1 || counts["month"] != 1 || counts["year"] > 1 {
		return errors.New("date format needs exactly one day, one month and at most one year token")
	}
	return nil
}

var monthNames = []string{"january", "february", "march", "april", "may", "june", "july",
	"august", "september", "october", "november", "december"}

func takeDigits(s string, i, min, max int) (int, int, bool) {
	j := i
	for j < len(s) && j-i < max && isDigit(s[j]) {
		j++
	}
	if j-i < min {
		return 0, i, false
	}
	n, _ := strconv.Atoi(s[i:j])
	return n, j, true
}

// ParseDate parses raw with format; returns YYYY-MM-DD.
func ParseDate(format, raw string, received time.Time) (string, error) {
	if err := ValidateDateFormat(format); err != nil {
		return "", err
	}
	toks, _ := tokeniseDate(format)
	day, month, year := 0, 0, -1
	i := 0
	for _, t := range toks {
		if t.tok == "" {
			r, size := utf8.DecodeRuneInString(raw[i:])
			if i >= len(raw) || r != t.literal {
				return "", errors.New("literal mismatch")
			}
			i += size
			continue
		}
		var ok bool
		var n int
		switch t.tok {
		case "dd":
			n, i, ok = takeDigits(raw, i, 2, 2)
			if !ok || n < 1 || n > 31 {
				return "", errors.New("bad dd")
			}
			day = n
		case "d":
			n, i, ok = takeDigits(raw, i, 1, 2)
			if !ok || n < 1 || n > 31 {
				return "", errors.New("bad d")
			}
			day = n
		case "MM":
			n, i, ok = takeDigits(raw, i, 2, 2)
			if !ok || n < 1 || n > 12 {
				return "", errors.New("bad MM")
			}
			month = n
		case "M":
			n, i, ok = takeDigits(raw, i, 1, 2)
			if !ok || n < 1 || n > 12 {
				return "", errors.New("bad M")
			}
			month = n
		case "yy":
			n, i, ok = takeDigits(raw, i, 2, 2)
			if !ok {
				return "", errors.New("bad yy")
			}
			year = 2000 + n
		case "yyyy":
			n, i, ok = takeDigits(raw, i, 4, 4)
			if !ok {
				return "", errors.New("bad yyyy")
			}
			year = n
		case "MMM", "MON", "mon":
			if i+3 > len(raw) {
				return "", errors.New("bad month abbreviation")
			}
			ab := strings.ToLower(raw[i : i+3])
			month = 0
			for k, name := range monthNames {
				if name[:3] == ab {
					month = k + 1
				}
			}
			if month == 0 {
				return "", errors.New("bad month abbreviation")
			}
			i += 3
		case "MMMM", "MONTH":
			month = 0
			for k, name := range monthNames {
				if i+len(name) <= len(raw) && strings.ToLower(raw[i:i+len(name)]) == name {
					month = k + 1
					i += len(name)
					break
				}
			}
			if month == 0 {
				return "", errors.New("bad month name")
			}
		}
	}
	if i != len(raw) {
		return "", errors.New("leftover characters")
	}
	if year >= 0 {
		if !validDate(year, month, day) {
			return "", errors.New("no such date")
		}
		return fmt.Sprintf("%04d-%02d-%02d", year, month, day), nil
	}
	r := received.In(IST)
	ref := time.Date(r.Year(), r.Month(), r.Day(), 0, 0, 0, 0, time.UTC)
	best := time.Time{}
	bestDist := int64(-1)
	for _, y := range []int{r.Year() - 1, r.Year(), r.Year() + 1} {
		if !validDate(y, month, day) {
			continue
		}
		c := time.Date(y, time.Month(month), day, 0, 0, 0, 0, time.UTC)
		d := int64(c.Sub(ref).Hours() / 24)
		if d < 0 {
			d = -d
		}
		if bestDist < 0 || d < bestDist || (d == bestDist && c.Before(best)) {
			best, bestDist = c, d
		}
	}
	if bestDist < 0 {
		return "", errors.New("no such date in any candidate year")
	}
	return best.Format("2006-01-02"), nil
}

func validDate(y, m, d int) bool {
	if m < 1 || m > 12 || d < 1 {
		return false
	}
	t := time.Date(y, time.Month(m), d, 0, 0, 0, 0, time.UTC)
	return t.Year() == y && int(t.Month()) == m && t.Day() == d
}

// ---- time formats (7.3) ----

var timeTokens = []string{"HH", "hh", "mm", "ss", "H", "h", "a"}

const timeLiterals = ":. "

func tokeniseTime(format string) ([]fmtToken, error) {
	var out []fmtToken
	for i := 0; i < len(format); {
		matched := false
		for _, t := range timeTokens {
			if strings.HasPrefix(format[i:], t) {
				out = append(out, fmtToken{tok: t})
				i += len(t)
				matched = true
				break
			}
		}
		if matched {
			continue
		}
		r, size := utf8.DecodeRuneInString(format[i:])
		if !strings.ContainsRune(timeLiterals, r) {
			return nil, fmt.Errorf("bad character %q in time format", r)
		}
		out = append(out, fmtToken{literal: r})
		i += size
	}
	return out, nil
}

// ValidateTimeFormat applies rule T08 to a time format.
func ValidateTimeFormat(format string) error {
	toks, err := tokeniseTime(format)
	if err != nil {
		return err
	}
	hours, mins, secs, ams := 0, 0, 0, 0
	twelve := false
	for i, t := range toks {
		switch t.tok {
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
			ams++
		}
		if (t.tok == "H" || t.tok == "h") && i+1 < len(toks) {
			switch toks[i+1].tok {
			case "HH", "hh", "mm", "ss", "H", "h":
				return errors.New("H or h followed directly by a numeric token")
			}
		}
	}
	if hours != 1 || mins != 1 || secs > 1 || ams > 1 {
		return errors.New("time format needs one hour token, one mm, at most one ss")
	}
	if (ams == 1) != twelve {
		return errors.New("a must be present exactly when the hour is h or hh")
	}
	return nil
}

// ParseTime parses raw with format; returns HH:MM:SS.
func ParseTime(format, raw string) (string, error) {
	if err := ValidateTimeFormat(format); err != nil {
		return "", err
	}
	toks, _ := tokeniseTime(format)
	hour, min, sec := 0, 0, 0
	pm, hasAmPm := false, false
	i := 0
	for _, t := range toks {
		var ok bool
		var n int
		switch t.tok {
		case "":
			r, size := utf8.DecodeRuneInString(raw[i:])
			if i >= len(raw) || r != t.literal {
				return "", errors.New("literal mismatch")
			}
			i += size
			continue
		case "HH":
			n, i, ok = takeDigits(raw, i, 2, 2)
			if !ok || n > 23 {
				return "", errors.New("bad HH")
			}
			hour = n
		case "H":
			n, i, ok = takeDigits(raw, i, 1, 2)
			if !ok || n > 23 {
				return "", errors.New("bad H")
			}
			hour = n
		case "hh":
			n, i, ok = takeDigits(raw, i, 2, 2)
			if !ok || n < 1 || n > 12 {
				return "", errors.New("bad hh")
			}
			hour = n
		case "h":
			n, i, ok = takeDigits(raw, i, 1, 2)
			if !ok || n < 1 || n > 12 {
				return "", errors.New("bad h")
			}
			hour = n
		case "mm":
			n, i, ok = takeDigits(raw, i, 2, 2)
			if !ok || n > 59 {
				return "", errors.New("bad mm")
			}
			min = n
		case "ss":
			n, i, ok = takeDigits(raw, i, 2, 2)
			if !ok || n > 59 {
				return "", errors.New("bad ss")
			}
			sec = n
		case "a":
			if i+2 > len(raw) {
				return "", errors.New("bad am/pm")
			}
			switch strings.ToUpper(raw[i : i+2]) {
			case "AM":
				pm = false
			case "PM":
				pm = true
			default:
				return "", errors.New("bad am/pm")
			}
			hasAmPm = true
			i += 2
		}
	}
	if i != len(raw) {
		return "", errors.New("leftover characters")
	}
	if hasAmPm {
		if hour == 12 {
			hour = 0
		}
		if pm {
			hour += 12
		}
	}
	return fmt.Sprintf("%02d:%02d:%02d", hour, min, sec), nil
}
