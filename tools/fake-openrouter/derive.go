package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"regexp"
	"strings"
)

// TemplateInput is what the fake reads out of a template-generation prompt.
type TemplateInput struct {
	Text          string
	SenderID      string
	EventTypeHint string
}

var placeholderRE = regexp.MustCompile(`\{(AMT|BAL|CARD4|ACCT|REF|DATE|TIME|NAME|VPA|MERCHANT|NUM|PHONE|EMAIL|URL)(?::([^{}]+))?\}`)

var labelRE = regexp.MustCompile(`(?i)^\s*(scrubbed[ _]?text|scrubbed sms|sms|message|text)\s*:\s*(.*)$`)

// findTemplateInput locates the scrubbed text in the user messages. It accepts,
// in order: a user message that is a JSON object with "scrubbed_text"; a line
// labelled "Scrubbed text:" (or scrubbed_text, SMS, Message, Text); a JSON
// string literal containing a placeholder; the longest line containing a
// placeholder.
func findTemplateInput(msgs []RecordedMessage) (TemplateInput, error) {
	var in TemplateInput
	var users []string
	for _, m := range msgs {
		if m.Role == "user" {
			users = append(users, m.Content)
		}
	}
	for _, u := range users {
		var obj map[string]any
		if json.Unmarshal([]byte(strings.TrimSpace(u)), &obj) == nil {
			if t, ok := obj["scrubbed_text"].(string); ok && t != "" {
				in.Text = t
				in.SenderID, _ = obj["sender_id"].(string)
				in.EventTypeHint, _ = obj["event_type_hint"].(string)
				return in, nil
			}
		}
	}
	best := ""
	for _, u := range users {
		for _, line := range strings.Split(u, "\n") {
			if m := labelRE.FindStringSubmatch(line); m != nil {
				val := strings.TrimSpace(m[2])
				if s, err := unquote(val); err == nil {
					val = s
				}
				if placeholderRE.MatchString(val) {
					in.Text = val
				}
			}
			lower := strings.ToLower(line)
			if strings.Contains(lower, "event type") || strings.Contains(lower, "event_type_hint") {
				for _, et := range []string{"spend", "refund", "payment_received"} {
					if strings.Contains(lower, et) {
						in.EventTypeHint = et
					}
				}
			}
			if placeholderRE.MatchString(line) && len(line) > len(best) {
				best = line
			}
		}
	}
	if in.Text != "" {
		return in, nil
	}
	if best != "" {
		in.Text = strings.TrimSpace(best)
		return in, nil
	}
	return in, errors.New("fake-openrouter: no scrubbed text with a placeholder found in the user message")
}

func unquote(s string) (string, error) {
	if len(s) >= 2 && s[0] == '"' && s[len(s)-1] == '"' {
		var out string
		err := json.Unmarshal([]byte(s), &out)
		return out, err
	}
	return "", errors.New("not quoted")
}

// DeriveTemplate builds the model part of a template (event_type, rail,
// funding_source, pattern, fields, description) from scrubbed text, following
// template-format.md 9.2: literals copied and escaped, each placeholder
// replaced by a general sub-pattern, the first occurrence of a capturable
// placeholder captured into a named group.
func DeriveTemplate(text, eventTypeHint string) (map[string]any, error) {
	text = canonical(text)
	if text == "" {
		return nil, errors.New("fake-openrouter: empty scrubbed text")
	}
	locs := placeholderRE.FindAllStringSubmatchIndex(text, -1)
	if len(locs) == 0 {
		return nil, errors.New("fake-openrouter: scrubbed text has no placeholder")
	}
	has := map[string]bool{}
	for _, l := range locs {
		has[text[l[2]:l[3]]] = true
	}
	funding := "credit_card"
	if has["ACCT"] {
		funding = "bank_account"
	}
	rail := "card"
	if has["VPA"] || strings.Contains(strings.ToUpper(text), "UPI") {
		rail = "upi"
	}
	event := "spend"
	switch eventTypeHint {
	case "refund", "payment_received":
		event = eventTypeHint
	}

	var pat strings.Builder
	pat.WriteString("^")
	fields := map[string]any{}
	used := map[string]bool{}
	capture := func(field, group, sub string, extra map[string]any) {
		if used[field] {
			pat.WriteString("(?:" + sub + ")")
			return
		}
		used[field] = true
		pat.WriteString("(?<" + group + ">" + sub + ")")
		f := map[string]any{"group": group}
		for k, v := range extra {
			f[k] = v
		}
		fields[field] = f
	}
	prev := 0
	for _, l := range locs {
		pat.WriteString(escapeLiteral(text[prev:l[0]]))
		prev = l[1]
		name := text[l[2]:l[3]]
		format := ""
		if l[4] >= 0 {
			format = text[l[4]:l[5]]
		}
		switch name {
		case "AMT":
			capture("amount", "amt", amountSub, nil)
		case "BAL":
			if funding == "bank_account" {
				capture("available_balance", "bal", amountSub, nil)
			} else {
				capture("available_limit", "lim", amountSub, nil)
			}
		case "CARD4":
			capture("card_last4", "card", "[0-9]{4}", nil)
		case "ACCT":
			capture("account_suffix", "acct", "[0-9]{3,6}", nil)
		case "REF":
			if rail == "upi" {
				capture("upi_ref", "ref", "[A-Za-z0-9]+", nil)
			} else {
				capture("txn_ref", "ref", "[A-Za-z0-9]+", nil)
			}
		case "DATE":
			sub, err := dateSub(format)
			if err != nil {
				return nil, err
			}
			capture("txn_date", "date", sub, map[string]any{"format": format})
		case "TIME":
			sub, err := timeSub(format)
			if err != nil {
				return nil, err
			}
			capture("txn_time", "time", sub, map[string]any{"format": format})
		case "MERCHANT", "NAME":
			capture("merchant", "merchant", ".+?", nil)
		case "VPA":
			capture("vpa", "vpa", `[A-Za-z0-9._\-]+@[A-Za-z0-9.]+`, nil)
		case "NUM":
			pat.WriteString("[0-9,]+")
		case "PHONE":
			pat.WriteString(`\+?[0-9]+`)
		case "EMAIL":
			pat.WriteString("[^ @]+@[^ ]+")
		case "URL":
			pat.WriteString("[^ ]+")
		}
	}
	pat.WriteString(escapeLiteral(text[prev:]))
	pattern := pat.String()
	// A trailing lazy group would capture as little as possible; anchor the end.
	pattern += "$"
	return map[string]any{
		"event_type":     event,
		"rail":           rail,
		"funding_source": funding,
		"pattern":        pattern,
		"fields":         fields,
		"description":    "Derived by fake-openrouter from scrubbed text.",
	}, nil
}

const amountSub = `[0-9,]+(?:\.[0-9]{1,2})?`

// canonical applies template-format.md 5.2 for the common whitespace set.
func canonical(s string) string {
	return strings.Join(strings.FieldsFunc(s, func(r rune) bool {
		switch {
		case r >= 0x09 && r <= 0x0D, r == 0x20, r == 0x85, r == 0xA0, r == 0x1680,
			r >= 0x2000 && r <= 0x200A, r == 0x2028, r == 0x2029, r == 0x202F, r == 0x205F, r == 0x3000:
			return true
		}
		return false
	}), " ")
}

func escapeLiteral(s string) string {
	var b strings.Builder
	for _, r := range s {
		if strings.ContainsRune(`.^$|?*+()[]{}\`, r) {
			b.WriteByte('\\')
		}
		b.WriteRune(r)
	}
	return b.String()
}

var dateTokens = []struct{ tok, sub string }{
	{"MONTH", "[A-Za-z]{3,9}"}, {"MMMM", "[A-Za-z]{3,9}"}, {"yyyy", "[0-9]{4}"},
	{"MMM", "[A-Za-z]{3}"}, {"MON", "[A-Za-z]{3}"}, {"mon", "[A-Za-z]{3}"},
	{"dd", "[0-9]{2}"}, {"MM", "[0-9]{2}"}, {"yy", "[0-9]{2}"},
	{"d", "[0-9]{1,2}"}, {"M", "[0-9]{1,2}"},
}

func dateSub(format string) (string, error) {
	return tokenSub(format, dateTokens, " -/.,'")
}

var timeTokens = []struct{ tok, sub string }{
	{"HH", "[0-9]{2}"}, {"hh", "[0-9]{2}"}, {"mm", "[0-9]{2}"}, {"ss", "[0-9]{2}"},
	{"H", "[0-9]{1,2}"}, {"h", "[0-9]{1,2}"}, {"a", "[AaPp][Mm]"},
}

func timeSub(format string) (string, error) {
	return tokenSub(format, timeTokens, ":. ")
}

func tokenSub(format string, tokens []struct{ tok, sub string }, literals string) (string, error) {
	if format == "" {
		return "", errors.New("fake-openrouter: date or time placeholder without a format")
	}
	var b strings.Builder
	for i := 0; i < len(format); {
		matched := false
		for _, t := range tokens {
			if strings.HasPrefix(format[i:], t.tok) {
				b.WriteString(t.sub)
				i += len(t.tok)
				matched = true
				break
			}
		}
		if matched {
			continue
		}
		c := rune(format[i])
		if !strings.ContainsRune(literals, c) {
			return "", fmt.Errorf("fake-openrouter: unsupported character %q in format %q", c, format)
		}
		b.WriteString(escapeLiteral(string(c)))
		i++
	}
	return b.String(), nil
}
