package review

// One example message per template, read by the matcher the server tests
// generated templates with (package templates), so that the page shows what a
// phone would read. No text here comes from a person's message as it was: a
// generated template keeps the scrubbed text, whose placeholders are filled with
// the format's sample values, and a seeded one has a synthetic message.

import (
	"cmp"
	_ "embed"
	"encoding/json"
	"errors"
	"fmt"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"

	"thecodepapaya.dev/cardmaxxing/api/internal/scrubcheck"
	"thecodepapaya.dev/cardmaxxing/api/internal/templates"
)

// template_examples.json is written by db/seeds/build.py from the seeds' samples.
//
//go:embed template_examples.json
var seedExamplesJSON []byte

type seedExample struct {
	ReceivedAt time.Time `json:"received_at"`
	SMS        string    `json:"sms"`
}

func loadSeedExamples() (map[string]seedExample, error) {
	var m map[string]seedExample
	if err := json.Unmarshal(seedExamplesJSON, &m); err != nil {
		return nil, fmt.Errorf("review: template_examples.json: %w", err)
	}
	return m, nil
}

// tplExample is a message with the captured parts marked, and what they give.
type tplExample struct {
	Parts     []tplPart  // the message; empty when there is none to show
	Hidden    bool       // the kept text does not pass the scrubbed-text rules
	Values    []tplValue // empty when the template does not read it
	FromPhone bool       // a phone sent it, scrubbed; else it was made up with the seed
	Problem   string     // why it may not be approved, "" when nothing is against it
	Detail    string     // the validator's words, for the fold
}

type tplPart struct{ Text, Label, Class string } // Label is "" outside a captured part

// tplValue is one value a phone would read. Inside is the label of the captured
// part that contains this one, which the message then marks as a whole.
type tplValue struct{ Label, Text, Class, Inside string }

// generatedAt is the arrival time the format's rehydration check uses (9.3).
var generatedAt = time.Date(2026, 12, 15, 12, 0, 0, 0, time.FixedZone("IST", 5*3600+1800))

func (s *server) exampleOf(t templates.Template) tplExample {
	if t.ScrubbedSample != "" && scrubcheck.Check(t.ScrubbedSample) != nil {
		return tplExample{Hidden: true, Problem: "Its kept text does not pass the check for personal details."}
	}
	return s.checkExample(t)
}

// problemOf is exampleOf's Problem. Every view counts the templates that fail, so
// it is kept: only another version of a template (its trigger gives each change
// one) can have another answer.
func (s *server) problemOf(t templates.Template) string {
	key := tplVersion{t.ID, t.Version}
	if p, ok := s.problems.Load(key); ok {
		return p.(string)
	}
	p := s.exampleOf(t).Problem
	s.problems.Store(key, p)
	return p
}

type tplVersion struct {
	id      string
	version int64
}

// withExamples fills in the examples of the rows a page shows.
func (s *server) withExamples(rows []tplRow) []tplRow {
	for i := range rows {
		rows[i].Example = s.exampleOf(rows[i].Template)
	}
	return rows
}

func (s *server) checkExample(t templates.Template) tplExample {
	var e tplExample
	text, other, at := "", "", generatedAt
	if t.ScrubbedSample != "" {
		e.FromPhone = true
		var filled bool
		if text, filled = templates.Rehydrate(t.ScrubbedSample, 0); !filled {
			e.Problem = "Its kept text has a damaged placeholder, so it cannot be tested."
			return e
		}
		other, _ = templates.Rehydrate(t.ScrubbedSample, 1)
	} else if x, ok := s.examples[t.ID]; ok {
		text, at = x.SMS, x.ReceivedAt
	}
	// What POST /v1/templates/generate asks of a template before storing it.
	invalid := templates.Validate(t)
	if invalid != nil {
		e.Detail = invalid.Error()
	}
	if text != "" {
		out := readBy(t, text, at)
		e.Parts = []tplPart{{Text: out.CanonicalText}}
		if !out.Matched {
			e.Problem = notReadText(out)
			return e
		}
		e.Parts, e.Values = markExample(t, out)
	}
	var rule *templates.RuleError
	switch {
	case invalid == nil:
	case !errors.As(invalid, &rule) || rule.Code != "T10":
		e.Problem = "The pattern breaks a rule of the format, so a phone may not be able to use it."
	case !readBy(t, other, at).Matched:
		e.Problem = "It reads this message, but not the same one with other values."
	default:
		e.Problem = "It takes the wrong part of the message for one of the values."
	}
	return e
}

// readBy runs the reference matcher with this template alone, whatever its status.
func readBy(t templates.Template, text string, at time.Time) templates.MatchOutput {
	t.Status = "active"
	return templates.Match(templates.MatchInput{Templates: []templates.Template{t}, Mode: templates.ModeReparse,
		Sender: t.Senders[0], Body: text, ReceivedAt: at})
}

func notReadText(out templates.MatchOutput) string {
	if len(out.Attempts) > 0 {
		switch out.Attempts[0].Outcome {
		case templates.OutcomeConversionFailed:
			return "It fits this message, but one of the values it takes is not a valid amount, number or date."
		case templates.OutcomeRequiredMissing:
			return "It fits this message, but misses a value this kind of message must have."
		}
	}
	return "It does not fit this message at all."
}

// tplFields are the names and colours of the fields, in the order they are listed.
var tplFields = []struct{ name, label, class string }{
	{"amount", "Amount", "money"}, {"currency", "Currency", "money"},
	{"total_due", "Total due", "money"}, {"minimum_due", "Minimum due", "money"}, {"due_date", "Pay by", "when"},
	{"points", "Points", "money"}, {"voucher_code", "Voucher", "ref"}, {"voucher_count", "Vouchers", "ref"},
	{"card_last4", "Card ending", "cardno"}, {"account_suffix", "Account ending", "cardno"},
	{"merchant", "Merchant", "who"}, {"vpa", "UPI id", "who"}, {"product_name", "Card name", "who"},
	{"fee_description", "Fee for", "who"}, {"emi_amount", "Each instalment", "money"}, {"emi_tenure_months", "Months", "ref"},
	{"txn_date", "Date", "when"}, {"txn_time", "Time", "when"}, {"statement_date", "Bill date", "when"},
	{"valid_until", "Valid until", "when"}, {"effective_date", "In force from", "when"},
	{"available_balance", "Balance left", "money"}, {"available_limit", "Limit left", "money"},
	{"total_outstanding", "Outstanding", "money"}, {"points_balance", "Points in total", "money"},
	{"upi_ref", "UPI reference", "ref"}, {"txn_ref", "Reference", "ref"},
}

// markExample cuts the message at the captured parts. The positions come from the
// same pattern on the same canonical text the matcher used.
func markExample(t templates.Template, out templates.MatchOutput) ([]tplPart, []tplValue) {
	type span struct {
		start, end   int
		label, class string
	}
	text := out.CanonicalText
	fields, err := templates.ParseFields(t.Fields)
	re, reErr := regexp.Compile(t.Pattern)
	if err != nil || reErr != nil {
		return []tplPart{{Text: text}}, nil // cannot happen: the matcher read them
	}
	idx := re.FindStringSubmatchIndex(text)
	var spans []span
	var values []tplValue
	for _, f := range tplFields {
		v, has := out.Result.Fields[f.name]
		g := re.SubexpIndex(fields[f.name].Group)
		if !has || g < 0 {
			continue
		}
		label := f.label
		if f.name == "merchant" {
			label = counterparty(t)
		}
		spans = append(spans, span{idx[2*g], idx[2*g+1], label, f.class})
		values = append(values, tplValue{Label: label, Text: valueText(f.name, v, out.Result.Fields["currency"]), Class: f.class})
	}
	// Named groups may nest (template-format.md 6.1) but never cross: the outer
	// one is marked in the message, and the inner value says where it is.
	for i, a := range spans {
		for j, b := range spans {
			if i != j && b.start <= a.start && a.end <= b.end && (b.end-b.start > a.end-a.start || j < i) {
				values[i].Inside = b.label
				break
			}
		}
	}
	slices.SortStableFunc(spans, func(a, b span) int { return cmp.Or(a.start-b.start, b.end-a.end) })
	var parts []tplPart
	last := 0
	for _, x := range spans {
		if x.start < last { // inside another captured part
			continue
		}
		if x.start > last {
			parts = append(parts, tplPart{Text: text[last:x.start]})
		}
		parts = append(parts, tplPart{text[x.start:x.end], x.label, x.class})
		last = x.end
	}
	if last < len(text) {
		parts = append(parts, tplPart{Text: text[last:]})
	}
	return parts, values
}

// counterparty is what the merchant field holds for this kind of message.
func counterparty(t templates.Template) string {
	switch {
	case t.EventType == "payment_received":
		return "From"
	case t.EventType == "spend" && t.Rail != nil && *t.Rail != "card":
		return "Paid to"
	}
	return "Merchant"
}

// valueText shows a converted value (template-format.md 7.1).
func valueText(field string, v, currency any) string {
	switch x := v.(type) {
	case int64:
		switch field {
		case "points", "points_balance", "voucher_count", "emi_tenure_months":
			return grouped(x)
		}
		money := fmt.Sprintf("%s.%02d", grouped(x/100), x%100)
		if c, ok := currency.(string); ok && c != "INR" && field == "amount" {
			return c + " " + money
		}
		return "₹" + money
	case string:
		if strings.HasSuffix(field, "_date") || field == "valid_until" {
			if d, err := time.Parse("2006-01-02", x); err == nil {
				return d.Format("2 Jan 2006")
			}
		}
		return x
	}
	return fmt.Sprint(v)
}

// grouped writes a whole number the Indian way: 12,34,567.
func grouped(n int64) string {
	s := strconv.FormatInt(n, 10)
	if len(s) <= 3 {
		return s
	}
	tail, s := s[len(s)-3:], s[:len(s)-3]
	var head []string
	for len(s) > 2 {
		head = append([]string{s[len(s)-2:]}, head...)
		s = s[:len(s)-2]
	}
	return strings.Join(append(append([]string{s}, head...), tail), ",")
}
