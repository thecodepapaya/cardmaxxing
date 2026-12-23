package tpl

import (
	"bytes"
	"encoding/json"
	"fmt"
	"os"
	"regexp"
	"strings"
	"time"

	"github.com/santhosh-tekuri/jsonschema/v6"
)

// Violation is a validator finding with its rule code.
type Violation struct {
	Rule    string
	Message string
}

func (v *Violation) Error() string { return v.Rule + ": " + v.Message }

func violation(rule, format string, a ...any) *Violation {
	return &Violation{Rule: rule, Message: fmt.Sprintf(format, a...)}
}

// Validator checks templates against template.schema.json and rules T02 to T11.
type Validator struct {
	schema *jsonschema.Schema
}

// NewValidator loads the JSON schema from a file.
func NewValidator(schemaPath string) (*Validator, error) {
	raw, err := os.ReadFile(schemaPath)
	if err != nil {
		return nil, err
	}
	doc, err := jsonschema.UnmarshalJSON(bytes.NewReader(raw))
	if err != nil {
		return nil, err
	}
	c := jsonschema.NewCompiler()
	c.AssertFormat()
	if err := c.AddResource("template.schema.json", doc); err != nil {
		return nil, err
	}
	s, err := c.Compile("template.schema.json")
	if err != nil {
		return nil, err
	}
	return &Validator{schema: s}, nil
}

var placeholderNames = []string{"AMT", "BAL", "CARD4", "ACCT", "REF", "DATE", "TIME", "NAME", "VPA",
	"MERCHANT", "NUM", "PHONE", "EMAIL", "URL"}

// Validate checks one raw template JSON object. It returns the parsed
// template, or the lowest-numbered violation found.
func (v *Validator) Validate(raw json.RawMessage) (*Template, *Violation) {
	inst, err := jsonschema.UnmarshalJSON(bytes.NewReader(raw))
	if err != nil {
		return nil, violation("T01", "not JSON: %v", err)
	}
	if err := v.schema.Validate(inst); err != nil {
		return nil, violation("T01", "%v", oneLine(err.Error()))
	}
	var t Template
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&t); err != nil {
		return nil, violation("T01", "%v", err)
	}
	if vi := v.Rules(&t); vi != nil {
		return &t, vi
	}
	return &t, nil
}

func oneLine(s string) string {
	return strings.Join(strings.Fields(s), " ")
}

// Rules checks T02 to T11 on a structurally valid template.
func (v *Validator) Rules(t *Template) *Violation {
	names, err := CheckDialect(t.Pattern)
	if err != nil {
		return violation("T02", "%v", err)
	}
	re, err := regexp.Compile(t.Pattern)
	if err != nil {
		return violation("T03", "%v", err)
	}
	nameSet := map[string]bool{}
	for _, n := range names {
		nameSet[n] = true
	}
	used := map[string]int{}
	for field, spec := range t.Fields {
		if !nameSet[spec.Group] {
			return violation("T04", "field %s uses group %q, which is not in the pattern", field, spec.Group)
		}
		used[spec.Group]++
	}
	for _, n := range names {
		if used[n] != 1 {
			return violation("T05", "group %q is used by %d fields", n, used[n])
		}
	}
	rule, ok := EventRules[t.EventType]
	if !ok {
		return violation("T06", "unknown event type %q", t.EventType)
	}
	for field := range t.Fields {
		if !rule.Allowed(field) {
			return violation("T06", "field %s not allowed for %s", field, t.EventType)
		}
	}
	for _, f := range rule.Required {
		if _, ok := t.Fields[f]; !ok {
			return violation("T06", "required field %s not mapped", f)
		}
	}
	for _, set := range rule.RequiredSets {
		found := false
		for _, f := range set {
			if _, ok := t.Fields[f]; ok {
				found = true
			}
		}
		if !found {
			return violation("T06", "none of %v mapped", set)
		}
	}
	rail := t.RailString()
	switch t.EventType {
	case "spend", "refund", "payment_received":
		if rail == "" {
			return violation("T07", "rail must be set for %s", t.EventType)
		}
	default:
		if rail != "" {
			return violation("T07", "rail must be null for %s", t.EventType)
		}
	}
	if rail == "atm" && (t.EventType != "spend" || t.FundingSource != "bank_account") {
		return violation("T07", "rail atm needs spend from a bank account")
	}
	if t.FundingSource == "credit_card" {
		for _, f := range []string{"account_suffix", "available_balance"} {
			if _, ok := t.Fields[f]; ok {
				return violation("T07", "%s not allowed for a credit card", f)
			}
		}
	}
	if t.FundingSource == "bank_account" {
		for _, f := range []string{"available_limit", "total_outstanding", "total_due", "minimum_due", "statement_date", "due_date"} {
			if _, ok := t.Fields[f]; ok {
				return violation("T07", "%s not allowed for a bank account", f)
			}
		}
	}
	for field, spec := range t.Fields {
		switch FieldTypes[field] {
		case TypeDate:
			if err := ValidateDateFormat(spec.Format); err != nil {
				return violation("T08", "%s: %v", field, err)
			}
		case TypeTime:
			if err := ValidateTimeFormat(spec.Format); err != nil {
				return violation("T08", "%s: %v", field, err)
			}
		default:
			if spec.Format != "" {
				return violation("T08", "%s must not have a format", field)
			}
		}
	}
	stripped := strings.ReplaceAll(t.Pattern, `\`, "")
	for _, n := range placeholderNames {
		if strings.Contains(stripped, "{"+n+"}") || strings.Contains(stripped, "{"+n+":") {
			return violation("T09", "pattern contains placeholder {%s}", n)
		}
	}
	if t.ScrubbedSample != "" {
		if err := CheckRehydration(t); err != nil {
			return violation("T10", "%v", err)
		}
	}
	if re.MatchString("") {
		return violation("T11", "pattern matches the empty string")
	}
	return nil
}

// ---- rehydration (9.3) ----

// RehydrationReceivedAt is the fixed received_at of the rehydration check.
var RehydrationReceivedAt = time.Date(2026, 12, 15, 12, 0, 0, 0, IST)

var sampleValues = map[string][2]string{
	"AMT":      {"1,234.56", "50"},
	"BAL":      {"98,765.43", "7,00,000.00"},
	"CARD4":    {"4321", "9087"},
	"ACCT":     {"5566", "778"},
	"REF":      {"600112345678", "700298765431"},
	"NAME":     {"TEST USER", "Sample Person"},
	"VPA":      {"merchant01@ybl", "sample.payee-2@oksbi"},
	"MERCHANT": {"ACME STORE", "Blue Kettle Cafe Pvt Ltd"},
	"NUM":      {"125", "2,400"},
	"PHONE":    {"9000000001", "18000000002"},
	"EMAIL":    {"user@example.com", "x.y@example.org"},
	"URL":      {"https://example.com/a1", "https://example.org/b/2"},
}

var sampleDates = [2]time.Time{
	time.Date(2026, 11, 5, 9, 5, 7, 0, time.UTC),
	time.Date(2027, 1, 28, 21, 47, 30, 0, time.UTC),
}

var placeholderRe = regexp.MustCompile(`\{([A-Z0-9]+)(?::([^}]*))?\}`)

// Rehydrated is one rehydrated text and the spans where values were inserted.
type Rehydrated struct {
	Set   string
	Text  string
	Spans [][2]int
}

// Rehydrate renders scrubbed text with sample set 0 (A) or 1 (B).
func Rehydrate(scrubbed string, set int) (Rehydrated, error) {
	src := CanonicalText(scrubbed)
	var sb strings.Builder
	var spans [][2]int
	last := 0
	for _, m := range placeholderRe.FindAllStringSubmatchIndex(src, -1) {
		name := src[m[2]:m[3]]
		format := ""
		if m[4] >= 0 {
			format = src[m[4]:m[5]]
		}
		var val string
		switch name {
		case "DATE":
			s, err := RenderDate(format, sampleDates[set])
			if err != nil {
				return Rehydrated{}, err
			}
			val = s
		case "TIME":
			s, err := RenderTime(format, sampleDates[set])
			if err != nil {
				return Rehydrated{}, err
			}
			val = s
		default:
			vals, ok := sampleValues[name]
			if !ok {
				return Rehydrated{}, fmt.Errorf("unknown placeholder {%s}", name)
			}
			val = vals[set]
		}
		sb.WriteString(src[last:m[0]])
		start := sb.Len()
		sb.WriteString(val)
		spans = append(spans, [2]int{start, sb.Len()})
		last = m[1]
	}
	sb.WriteString(src[last:])
	return Rehydrated{Set: []string{"A", "B"}[set], Text: sb.String(), Spans: spans}, nil
}

// RenderDate renders d with a date format (7.2, last column).
func RenderDate(format string, d time.Time) (string, error) {
	if err := ValidateDateFormat(format); err != nil {
		return "", err
	}
	toks, _ := tokeniseDate(format)
	var sb strings.Builder
	m := monthNames[d.Month()-1]
	for _, t := range toks {
		switch t.tok {
		case "":
			sb.WriteRune(t.literal)
		case "dd":
			fmt.Fprintf(&sb, "%02d", d.Day())
		case "d":
			fmt.Fprintf(&sb, "%d", d.Day())
		case "MM":
			fmt.Fprintf(&sb, "%02d", int(d.Month()))
		case "M":
			fmt.Fprintf(&sb, "%d", int(d.Month()))
		case "MMM":
			sb.WriteString(strings.ToUpper(m[:1]) + m[1:3])
		case "MON":
			sb.WriteString(strings.ToUpper(m[:3]))
		case "mon":
			sb.WriteString(m[:3])
		case "MMMM":
			sb.WriteString(strings.ToUpper(m[:1]) + m[1:])
		case "MONTH":
			sb.WriteString(strings.ToUpper(m))
		case "yy":
			fmt.Fprintf(&sb, "%02d", d.Year()%100)
		case "yyyy":
			fmt.Fprintf(&sb, "%04d", d.Year())
		}
	}
	return sb.String(), nil
}

// RenderTime renders d with a time format.
func RenderTime(format string, d time.Time) (string, error) {
	if err := ValidateTimeFormat(format); err != nil {
		return "", err
	}
	toks, _ := tokeniseTime(format)
	h12 := d.Hour() % 12
	if h12 == 0 {
		h12 = 12
	}
	var sb strings.Builder
	for _, t := range toks {
		switch t.tok {
		case "":
			sb.WriteRune(t.literal)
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
		}
	}
	return sb.String(), nil
}

// CheckRehydration runs rule T10: both rehydrated texts must match, and every
// captured field must cover exactly one inserted sample value.
func CheckRehydration(t *Template) error {
	e, err := NewEngine([]*Template{t})
	if err != nil {
		return err
	}
	for set := 0; set < 2; set++ {
		rh, err := Rehydrate(t.ScrubbedSample, set)
		if err != nil {
			return err
		}
		out := e.Process(Input{Sender: t.Senders[0], Body: rh.Text, ReceivedAt: RehydrationReceivedAt, Mode: ModeNew}, nil)
		if out.Result == nil {
			return fmt.Errorf("sample set %s does not match", rh.Set)
		}
		for field, span := range out.Spans {
			ok := false
			for _, s := range rh.Spans {
				if s == span {
					ok = true
				}
			}
			if !ok {
				return fmt.Errorf("sample set %s: field %s does not capture a placeholder value", rh.Set, field)
			}
		}
	}
	return nil
}
