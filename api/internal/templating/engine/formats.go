package engine

import (
	"fmt"
	"strings"
	"time"
)

// Date and time formats of template-format.md sections 7.2 and 7.3.

var dateTokens = []string{"MONTH", "MMMM", "yyyy", "MMM", "MON", "mon", "dd", "MM", "yy", "d", "M"}

const dateLiterals = " -/.,'"

var timeTokens = []string{"HH", "hh", "mm", "ss", "H", "h", "a"}

const timeLiterals = ":. "

type fmtToken struct {
	tok     string // token name, or "" for a literal
	literal rune
}

func tokenize(format string, tokens []string, literals string) ([]fmtToken, error) {
	var out []fmtToken
	for i := 0; i < len(format); {
		matched := false
		for _, t := range tokens {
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
		c := rune(format[i])
		if c >= 0x80 || !strings.ContainsRune(literals, c) {
			return nil, fmt.Errorf("unexpected character %q in format", c)
		}
		out = append(out, fmtToken{literal: c})
		i++
	}
	if len(out) == 0 {
		return nil, fmt.Errorf("empty format")
	}
	return out, nil
}

func isDateNumeric(t string) bool {
	switch t {
	case "d", "dd", "M", "MM", "yy", "yyyy":
		return true
	}
	return false
}

func isTimeNumeric(t string) bool {
	switch t {
	case "HH", "hh", "mm", "ss", "H", "h":
		return true
	}
	return false
}

// parseDateFormat tokenises a date format and checks the T08 rules.
func parseDateFormat(format string) ([]fmtToken, error) {
	toks, err := tokenize(format, dateTokens, dateLiterals)
	if err != nil {
		return nil, err
	}
	var days, months, years int
	for i, t := range toks {
		switch t.tok {
		case "d", "dd":
			days++
		case "M", "MM", "MMM", "MON", "mon", "MMMM", "MONTH":
			months++
		case "yy", "yyyy":
			years++
		}
		if (t.tok == "d" || t.tok == "M") && i+1 < len(toks) && isDateNumeric(toks[i+1].tok) {
			return nil, fmt.Errorf("%s must not be followed directly by a numeric token", t.tok)
		}
	}
	if days != 1 || months != 1 || years > 1 {
		return nil, fmt.Errorf("need exactly one day token, one month token and at most one year token")
	}
	return toks, nil
}

// parseTimeFormat tokenises a time format and checks the T08 rules.
func parseTimeFormat(format string) ([]fmtToken, error) {
	toks, err := tokenize(format, timeTokens, timeLiterals)
	if err != nil {
		return nil, err
	}
	var hours, minutes, seconds, ampm int
	twelve := false
	for i, t := range toks {
		switch t.tok {
		case "HH", "H":
			hours++
		case "hh", "h":
			hours++
			twelve = true
		case "mm":
			minutes++
		case "ss":
			seconds++
		case "a":
			ampm++
		}
		if (t.tok == "H" || t.tok == "h") && i+1 < len(toks) && isTimeNumeric(toks[i+1].tok) {
			return nil, fmt.Errorf("%s must not be followed directly by a numeric token", t.tok)
		}
	}
	if hours != 1 || minutes != 1 || seconds > 1 || ampm > 1 {
		return nil, fmt.Errorf("need exactly one hour token, one mm and at most one ss")
	}
	if twelve != (ampm == 1) {
		return nil, fmt.Errorf("a must be present if and only if the hour token is h or hh")
	}
	return toks, nil
}

var monthNames = []string{"January", "February", "March", "April", "May", "June", "July",
	"August", "September", "October", "November", "December"}

// digits reads exactly n ASCII digits (n = 2 or 4), or, with flexible, one or
// two digits (two when two follow).
func readDigits(s string, i int, n int, flexible bool) (val, next int, ok bool) {
	count := 0
	limit := n
	for count < limit && i+count < len(s) && s[i+count] >= '0' && s[i+count] <= '9' {
		count++
	}
	if flexible {
		if count == 0 {
			return 0, i, false
		}
	} else if count != n {
		return 0, i, false
	}
	for k := 0; k < count; k++ {
		val = val*10 + int(s[i+k]-'0')
	}
	return val, i + count, true
}

// parseDate converts raw with a tokenised date format. received is used for
// year inference when the format has no year token.
func parseDate(raw string, toks []fmtToken, received time.Time) (string, bool) {
	day, month, year := 0, 0, 0
	hasYear := false
	i := 0
	for _, t := range toks {
		var ok bool
		switch t.tok {
		case "":
			if i >= len(raw) || rune(raw[i]) != t.literal {
				return "", false
			}
			i++
			ok = true
		case "dd":
			day, i, ok = readDigits(raw, i, 2, false)
		case "d":
			day, i, ok = readDigits(raw, i, 2, true)
		case "MM":
			month, i, ok = readDigits(raw, i, 2, false)
		case "M":
			month, i, ok = readDigits(raw, i, 2, true)
		case "yy":
			year, i, ok = readDigits(raw, i, 2, false)
			year += 2000
			hasYear = true
		case "yyyy":
			year, i, ok = readDigits(raw, i, 4, false)
			hasYear = true
		case "MMM", "MON", "mon":
			if i+3 <= len(raw) {
				for m, name := range monthNames {
					if strings.EqualFold(raw[i:i+3], name[:3]) && isASCIILetters(raw[i:i+3]) {
						month, i, ok = m+1, i+3, true
						break
					}
				}
			}
		case "MMMM", "MONTH":
			for m, name := range monthNames {
				if len(raw)-i >= len(name) && strings.EqualFold(raw[i:i+len(name)], name) {
					month, i, ok = m+1, i+len(name), true
					break
				}
			}
		}
		if !ok {
			return "", false
		}
	}
	if i != len(raw) || day < 1 || day > 31 || month < 1 || month > 12 {
		return "", false
	}
	if hasYear {
		if !dateExists(year, month, day) {
			return "", false
		}
		return fmt.Sprintf("%04d-%02d-%02d", year, month, day), true
	}
	r := received.In(ist)
	ref := time.Date(r.Year(), r.Month(), r.Day(), 0, 0, 0, 0, time.UTC)
	best, found := time.Time{}, false
	var bestDist time.Duration
	for _, y := range []int{r.Year() - 1, r.Year(), r.Year() + 1} {
		if !dateExists(y, month, day) {
			continue
		}
		c := time.Date(y, time.Month(month), day, 0, 0, 0, 0, time.UTC)
		dist := c.Sub(ref)
		if dist < 0 {
			dist = -dist
		}
		if !found || dist < bestDist { // candidates ascend, so a tie keeps the earlier date
			best, bestDist, found = c, dist, true
		}
	}
	if !found {
		return "", false
	}
	return best.Format("2006-01-02"), true
}

func isASCIILetters(s string) bool {
	for i := 0; i < len(s); i++ {
		c := s[i]
		if !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z') {
			return false
		}
	}
	return true
}

func dateExists(y, m, d int) bool {
	if m < 1 || m > 12 || d < 1 {
		return false
	}
	t := time.Date(y, time.Month(m), d, 0, 0, 0, 0, time.UTC)
	return t.Year() == y && int(t.Month()) == m && t.Day() == d
}

// parseTime converts raw with a tokenised time format to HH:MM:SS.
func parseTime(raw string, toks []fmtToken) (string, bool) {
	hour, minute, second := -1, 0, 0
	twelve := false
	pm, hasAMPM := false, false
	i := 0
	for _, t := range toks {
		ok := false
		switch t.tok {
		case "":
			if i < len(raw) && rune(raw[i]) == t.literal {
				i++
				ok = true
			}
		case "HH":
			hour, i, ok = readDigits(raw, i, 2, false)
			ok = ok && hour <= 23
		case "H":
			hour, i, ok = readDigits(raw, i, 2, true)
			ok = ok && hour <= 23
		case "hh":
			hour, i, ok = readDigits(raw, i, 2, false)
			ok = ok && hour >= 1 && hour <= 12
			twelve = true
		case "h":
			hour, i, ok = readDigits(raw, i, 2, true)
			ok = ok && hour >= 1 && hour <= 12
			twelve = true
		case "mm":
			minute, i, ok = readDigits(raw, i, 2, false)
			ok = ok && minute <= 59
		case "ss":
			second, i, ok = readDigits(raw, i, 2, false)
			ok = ok && second <= 59
		case "a":
			if i+2 <= len(raw) {
				switch strings.ToUpper(raw[i : i+2]) {
				case "AM":
					ok, hasAMPM = true, true
				case "PM":
					ok, hasAMPM, pm = true, true, true
				}
				i += 2
			}
		}
		if !ok {
			return "", false
		}
	}
	if i != len(raw) || hour < 0 {
		return "", false
	}
	if twelve {
		if !hasAMPM {
			return "", false
		}
		hour %= 12
		if pm {
			hour += 12
		}
	}
	return fmt.Sprintf("%02d:%02d:%02d", hour, minute, second), true
}

// renderDate renders a calendar date with a date format (section 9.3).
func renderDate(t time.Time, toks []fmtToken) string {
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
	return b.String()
}

// renderTime renders a clock time with a time format (section 9.3).
func renderTime(hour, minute, second int, toks []fmtToken) string {
	h12 := hour % 12
	if h12 == 0 {
		h12 = 12
	}
	var b strings.Builder
	for _, tk := range toks {
		switch tk.tok {
		case "":
			b.WriteRune(tk.literal)
		case "HH":
			fmt.Fprintf(&b, "%02d", hour)
		case "H":
			fmt.Fprintf(&b, "%d", hour)
		case "hh":
			fmt.Fprintf(&b, "%02d", h12)
		case "h":
			fmt.Fprintf(&b, "%d", h12)
		case "mm":
			fmt.Fprintf(&b, "%02d", minute)
		case "ss":
			fmt.Fprintf(&b, "%02d", second)
		case "a":
			if hour < 12 {
				b.WriteString("AM")
			} else {
				b.WriteString("PM")
			}
		}
	}
	return b.String()
}
