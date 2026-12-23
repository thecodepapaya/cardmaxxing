package templates

import (
	"fmt"
	"strings"
	"time"
)

// Date and time formats of template-format.md sections 7.2 and 7.3.

type fmtToken struct {
	tok     string // empty for a literal
	literal rune
}

var dateTokens = []string{"MONTH", "MMMM", "yyyy", "MMM", "MON", "mon", "dd", "MM", "yy", "d", "M"}
var timeTokens = []string{"HH", "hh", "mm", "ss", "H", "h", "a"}

func tokenize(format string, tokens []string, literals string) ([]fmtToken, error) {
	var out []fmtToken
	rest := format
	for rest != "" {
		matched := false
		for _, t := range tokens {
			if strings.HasPrefix(rest, t) {
				out = append(out, fmtToken{tok: t})
				rest = rest[len(t):]
				matched = true
				break
			}
		}
		if matched {
			continue
		}
		r := []rune(rest)[0]
		if !strings.ContainsRune(literals, r) {
			return nil, fmt.Errorf("character %q is not allowed in the format", r)
		}
		out = append(out, fmtToken{literal: r})
		rest = rest[len(string(r)):]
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

func isNumericTimeTok(t string) bool {
	switch t {
	case "H", "HH", "h", "hh", "mm", "ss":
		return true
	}
	return false
}

// parseDateFormat tokenises a date format and applies the T08 rules.
func parseDateFormat(format string) ([]fmtToken, error) {
	toks, err := tokenize(format, dateTokens, " -/.,'")
	if err != nil {
		return nil, err
	}
	var day, month, year int
	for i, t := range toks {
		switch t.tok {
		case "d", "dd":
			day++
		case "M", "MM", "MMM", "MON", "mon", "MMMM", "MONTH":
			month++
		case "yy", "yyyy":
			year++
		}
		if (t.tok == "d" || t.tok == "M") && i+1 < len(toks) && isNumericDateTok(toks[i+1].tok) {
			return nil, fmt.Errorf("%s must not be followed directly by a numeric token", t.tok)
		}
	}
	if day != 1 || month != 1 || year > 1 {
		return nil, fmt.Errorf("a date format needs exactly one day, exactly one month and at most one year token")
	}
	return toks, nil
}

// parseTimeFormat tokenises a time format and applies the T08 rules.
func parseTimeFormat(format string) ([]fmtToken, error) {
	toks, err := tokenize(format, timeTokens, ": .")
	if err != nil {
		return nil, err
	}
	var hour, mm, ss, ampm int
	twelve := false
	for i, t := range toks {
		switch t.tok {
		case "H", "HH":
			hour++
		case "h", "hh":
			hour++
			twelve = true
		case "mm":
			mm++
		case "ss":
			ss++
		case "a":
			ampm++
		}
		if (t.tok == "H" || t.tok == "h") && i+1 < len(toks) && isNumericTimeTok(toks[i+1].tok) {
			return nil, fmt.Errorf("%s must not be followed directly by a numeric token", t.tok)
		}
	}
	if hour != 1 || mm != 1 || ss > 1 {
		return nil, fmt.Errorf("a time format needs exactly one hour, exactly one mm and at most one ss")
	}
	if twelve != (ampm == 1) || ampm > 1 {
		return nil, fmt.Errorf("a is required exactly when the hour token is h or hh")
	}
	return toks, nil
}

var monthNames = []string{"January", "February", "March", "April", "May", "June", "July",
	"August", "September", "October", "November", "December"}

// takeDigits reads between lo and hi ASCII digits (greedy) and returns the value.
func takeDigits(s string, lo, hi int) (val int, rest string, ok bool) {
	n := 0
	for n < len(s) && n < hi && s[n] >= '0' && s[n] <= '9' {
		val = val*10 + int(s[n]-'0')
		n++
	}
	if n < lo {
		return 0, s, false
	}
	return val, s[n:], true
}

type ymd struct{ y, m, d int }

// parseDate parses raw with format; receivedAt is used to infer a missing year.
func parseDate(format, raw string, receivedAt time.Time) (string, bool) {
	toks, err := parseDateFormat(format)
	if err != nil {
		return "", false
	}
	var v ymd
	haveYear := false
	rest := raw
	for _, t := range toks {
		var ok bool
		var n int
		switch t.tok {
		case "":
			if rest == "" || []rune(rest)[0] != t.literal {
				return "", false
			}
			rest = rest[len(string(t.literal)):]
		case "dd":
			n, rest, ok = takeDigits(rest, 2, 2)
			if !ok || n < 1 || n > 31 {
				return "", false
			}
			v.d = n
		case "d":
			n, rest, ok = takeDigits(rest, 1, 2)
			if !ok || n < 1 || n > 31 {
				return "", false
			}
			v.d = n
		case "MM":
			n, rest, ok = takeDigits(rest, 2, 2)
			if !ok || n < 1 || n > 12 {
				return "", false
			}
			v.m = n
		case "M":
			n, rest, ok = takeDigits(rest, 1, 2)
			if !ok || n < 1 || n > 12 {
				return "", false
			}
			v.m = n
		case "yy":
			n, rest, ok = takeDigits(rest, 2, 2)
			if !ok {
				return "", false
			}
			v.y, haveYear = 2000+n, true
		case "yyyy":
			n, rest, ok = takeDigits(rest, 4, 4)
			if !ok {
				return "", false
			}
			v.y, haveYear = n, true
		case "MMM", "MON", "mon":
			if len(rest) < 3 {
				return "", false
			}
			found := 0
			for i, name := range monthNames {
				if strings.EqualFold(rest[:3], name[:3]) {
					found = i + 1
				}
			}
			if found == 0 {
				return "", false
			}
			v.m, rest = found, rest[3:]
		case "MMMM", "MONTH":
			found := 0
			for i, name := range monthNames {
				if len(rest) >= len(name) && strings.EqualFold(rest[:len(name)], name) {
					found = i + 1
					rest = rest[len(name):]
					break
				}
			}
			if found == 0 {
				return "", false
			}
			v.m = found
		}
	}
	if rest != "" {
		return "", false
	}
	if haveYear {
		if !dateExists(v.y, v.m, v.d) {
			return "", false
		}
		return fmt.Sprintf("%04d-%02d-%02d", v.y, v.m, v.d), true
	}
	ist := receivedAt.In(time.FixedZone("IST", 5*3600+1800))
	ref := time.Date(ist.Year(), ist.Month(), ist.Day(), 0, 0, 0, 0, time.UTC)
	best := time.Time{}
	var bestDist time.Duration
	for _, y := range []int{ist.Year() - 1, ist.Year(), ist.Year() + 1} {
		if !dateExists(y, v.m, v.d) {
			continue
		}
		c := time.Date(y, time.Month(v.m), v.d, 0, 0, 0, 0, time.UTC)
		dist := c.Sub(ref)
		if dist < 0 {
			dist = -dist
		}
		if best.IsZero() || dist < bestDist || (dist == bestDist && c.Before(best)) {
			best, bestDist = c, dist
		}
	}
	if best.IsZero() {
		return "", false
	}
	return best.Format("2006-01-02"), true
}

func dateExists(y, m, d int) bool {
	// Year 0000 is a valid proleptic Gregorian (ISO 8601) year, as in Java's LocalDate.
	if y < 0 || m < 1 || m > 12 || d < 1 {
		return false
	}
	t := time.Date(y, time.Month(m), d, 0, 0, 0, 0, time.UTC)
	return t.Year() == y && int(t.Month()) == m && t.Day() == d
}

// parseTime parses raw with format into HH:MM:SS.
func parseTime(format, raw string) (string, bool) {
	toks, err := parseTimeFormat(format)
	if err != nil {
		return "", false
	}
	hour, minute, second := 0, 0, 0
	pm, haveAP := false, false
	rest := raw
	for _, t := range toks {
		var ok bool
		var n int
		switch t.tok {
		case "":
			if rest == "" || []rune(rest)[0] != t.literal {
				return "", false
			}
			rest = rest[len(string(t.literal)):]
		case "HH":
			n, rest, ok = takeDigits(rest, 2, 2)
			if !ok || n > 23 {
				return "", false
			}
			hour = n
		case "H":
			n, rest, ok = takeDigits(rest, 1, 2)
			if !ok || n > 23 {
				return "", false
			}
			hour = n
		case "hh":
			n, rest, ok = takeDigits(rest, 2, 2)
			if !ok || n < 1 || n > 12 {
				return "", false
			}
			hour = n
		case "h":
			n, rest, ok = takeDigits(rest, 1, 2)
			if !ok || n < 1 || n > 12 {
				return "", false
			}
			hour = n
		case "mm":
			n, rest, ok = takeDigits(rest, 2, 2)
			if !ok || n > 59 {
				return "", false
			}
			minute = n
		case "ss":
			n, rest, ok = takeDigits(rest, 2, 2)
			if !ok || n > 59 {
				return "", false
			}
			second = n
		case "a":
			if len(rest) < 2 {
				return "", false
			}
			switch strings.ToUpper(rest[:2]) {
			case "AM":
			case "PM":
				pm = true
			default:
				return "", false
			}
			haveAP = true
			rest = rest[2:]
		}
	}
	if rest != "" {
		return "", false
	}
	if haveAP {
		hour %= 12
		if pm {
			hour += 12
		}
	}
	return fmt.Sprintf("%02d:%02d:%02d", hour, minute, second), true
}

// renderDate formats a date with a (valid) date format, for rehydration.
func renderDate(format string, t time.Time) (string, error) {
	toks, err := parseDateFormat(format)
	if err != nil {
		return "", err
	}
	var b strings.Builder
	for _, tk := range toks {
		switch tk.tok {
		case "":
			b.WriteRune(tk.literal)
		case "dd":
			fmt.Fprintf(&b, "%02d", t.Day())
		case "d":
			fmt.Fprintf(&b, "%d", t.Day())
		case "MM":
			fmt.Fprintf(&b, "%02d", int(t.Month()))
		case "M":
			fmt.Fprintf(&b, "%d", int(t.Month()))
		case "MMM":
			b.WriteString(monthNames[t.Month()-1][:3])
		case "MON":
			b.WriteString(strings.ToUpper(monthNames[t.Month()-1][:3]))
		case "mon":
			b.WriteString(strings.ToLower(monthNames[t.Month()-1][:3]))
		case "MMMM":
			b.WriteString(monthNames[t.Month()-1])
		case "MONTH":
			b.WriteString(strings.ToUpper(monthNames[t.Month()-1]))
		case "yy":
			fmt.Fprintf(&b, "%02d", t.Year()%100)
		case "yyyy":
			fmt.Fprintf(&b, "%04d", t.Year())
		}
	}
	return b.String(), nil
}

// renderTime formats a time with a (valid) time format, for rehydration.
func renderTime(format string, t time.Time) (string, error) {
	toks, err := parseTimeFormat(format)
	if err != nil {
		return "", err
	}
	h12 := t.Hour() % 12
	if h12 == 0 {
		h12 = 12
	}
	var b strings.Builder
	for _, tk := range toks {
		switch tk.tok {
		case "":
			b.WriteRune(tk.literal)
		case "HH":
			fmt.Fprintf(&b, "%02d", t.Hour())
		case "H":
			fmt.Fprintf(&b, "%d", t.Hour())
		case "hh":
			fmt.Fprintf(&b, "%02d", h12)
		case "h":
			fmt.Fprintf(&b, "%d", h12)
		case "mm":
			fmt.Fprintf(&b, "%02d", t.Minute())
		case "ss":
			fmt.Fprintf(&b, "%02d", t.Second())
		case "a":
			if t.Hour() >= 12 {
				b.WriteString("PM")
			} else {
				b.WriteString("AM")
			}
		}
	}
	return b.String(), nil
}
