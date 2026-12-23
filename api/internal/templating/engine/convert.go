package engine

import (
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"
)

// Typed conversion of captured values, template-format.md section 7.1.

var (
	reAmountRaw  = regexp.MustCompile(`^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)(?:\.[0-9]{1,2})?$`)
	reIntegerRaw = regexp.MustCompile(`^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)$`)
	reLast4Raw   = regexp.MustCompile(`^[0-9]{4}$`)
	reAcctRaw    = regexp.MustCompile(`^[0-9]{3,6}$`)
	reRefRaw     = regexp.MustCompile(`^[A-Za-z0-9]{4,40}$`)
	reVPARaw     = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]{0,255}@[A-Za-z][A-Za-z0-9.]{1,63}$`)
	reCurrency3  = regexp.MustCompile(`^[A-Za-z]{3}$`)
)

func isDigit(b byte) bool { return b >= '0' && b <= '9' }

// digitIsolated reports whether text[start:end] is digit-isolated (7.1).
// Offsets are byte offsets; every byte tested is ASCII or a non-digit.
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

func needsIsolation(typ string) bool {
	switch typ {
	case typeAmount, typeInteger, typeLast4, typeAccountSuffix:
		return true
	}
	return false
}

// convertAmount returns the amount in hundredths.
func convertAmount(raw string) (int64, bool) {
	if !reAmountRaw.MatchString(raw) {
		return 0, false
	}
	intPart, frac, _ := strings.Cut(raw, ".")
	intPart = strings.ReplaceAll(intPart, ",", "")
	if len(intPart) > 13 {
		return 0, false
	}
	n, err := strconv.ParseInt(intPart, 10, 64)
	if err != nil {
		return 0, false
	}
	v := n * 100
	switch len(frac) {
	case 1:
		v += int64(frac[0]-'0') * 10
	case 2:
		v += int64(frac[0]-'0')*10 + int64(frac[1]-'0')
	}
	return v, true
}

func convertInteger(raw string) (int64, bool) {
	if !reIntegerRaw.MatchString(raw) {
		return 0, false
	}
	s := strings.ReplaceAll(raw, ",", "")
	if len(s) > 15 {
		return 0, false
	}
	n, err := strconv.ParseInt(s, 10, 64)
	return n, err == nil
}

// convertValue converts raw for a field. present=false means the field is
// absent (text that is empty after trimming); ok=false is a conversion failure.
func convertValue(typ, format, raw string, received time.Time) (value any, present, ok bool) {
	switch typ {
	case typeAmount:
		v, ok := convertAmount(raw)
		return v, true, ok
	case typeInteger:
		v, ok := convertInteger(raw)
		return v, true, ok
	case typeLast4:
		return raw, true, reLast4Raw.MatchString(raw)
	case typeAccountSuffix:
		return raw, true, reAcctRaw.MatchString(raw)
	case typeRef:
		return raw, true, reRefRaw.MatchString(raw)
	case typeVPA:
		if !reVPARaw.MatchString(raw) {
			return nil, true, false
		}
		return strings.ToLower(raw), true, true // raw is ASCII here
	case typeText:
		s := strings.Trim(raw, " ")
		if s == "" {
			return nil, false, true
		}
		return s, true, utf8.RuneCountInString(s) <= 120
	case typeCurrency:
		switch asciiLower(raw) {
		case "rs", "rs.", "inr", "₹":
			return "INR", true, true
		}
		if !reCurrency3.MatchString(raw) {
			return nil, true, false
		}
		return strings.ToUpper(raw), true, true
	case typeDate:
		toks, err := parseDateFormat(format)
		if err != nil {
			return nil, true, false
		}
		v, ok := parseDate(raw, toks, received)
		return v, true, ok
	case typeTime:
		toks, err := parseTimeFormat(format)
		if err != nil {
			return nil, true, false
		}
		v, ok := parseTime(raw, toks)
		return v, true, ok
	}
	return nil, true, false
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
