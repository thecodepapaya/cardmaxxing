package templates

import (
	"bytes"
	"encoding/json"
	"fmt"
	"maps"
	"regexp"
	"slices"
	"strings"
	"unicode/utf8"
)

// RuleError is a validation failure. Code is "T01" to "T11".
type RuleError struct{ Code, Detail string }

func (e *RuleError) Error() string { return e.Code + ": " + e.Detail }

func fail(code, format string, a ...any) error {
	return &RuleError{Code: code, Detail: fmt.Sprintf(format, a...)}
}

// sortedKeys is the order fields are checked in: with several faults, the same
// one is reported every time.
func sortedKeys[V any](m map[string]V) []string { return slices.Sorted(maps.Keys(m)) }

// FieldSpec is one entry of a template's field map.
type FieldSpec struct {
	Group  string `json:"group"`
	Format string `json:"format,omitempty"`
}

type fieldType int

const (
	tText fieldType = iota
	tAmount
	tInteger
	tLast4
	tAccountSuffix
	tRef
	tVPA
	tCurrency
	tDate
	tTime
)

var fieldTypes = map[string]fieldType{
	"amount": tAmount, "currency": tCurrency, "card_last4": tLast4, "account_suffix": tAccountSuffix,
	"upi_ref": tRef, "txn_ref": tRef, "vpa": tVPA, "merchant": tText, "txn_date": tDate, "txn_time": tTime,
	"available_balance": tAmount, "available_limit": tAmount, "total_outstanding": tAmount,
	"total_due": tAmount, "minimum_due": tAmount, "due_date": tDate, "statement_date": tDate,
	"fee_description": tText, "emi_tenure_months": tInteger, "emi_amount": tAmount, "points": tInteger,
	"points_balance": tInteger, "voucher_code": tRef, "voucher_count": tInteger, "valid_until": tDate,
	"effective_date": tDate, "product_name": tText,
}

type eventRule struct {
	required []string
	sets     [][]string
	optional []string
}

var instrument = []string{"card_last4", "account_suffix"}

var txnOptional = []string{"currency", "merchant", "vpa", "upi_ref", "txn_ref", "txn_date", "txn_time",
	"available_balance", "available_limit", "total_outstanding"}

var eventRules = map[string]eventRule{
	"spend":               {required: []string{"amount"}, sets: [][]string{instrument}, optional: txnOptional},
	"refund":              {required: []string{"amount"}, sets: [][]string{instrument}, optional: txnOptional},
	"payment_received":    {required: []string{"amount"}, sets: [][]string{instrument}, optional: txnOptional},
	"statement_generated": {required: []string{"total_due"}, optional: []string{"card_last4", "account_suffix", "currency", "minimum_due", "due_date", "statement_date", "available_limit"}},
	"due_reminder":        {required: []string{"due_date"}, optional: []string{"card_last4", "account_suffix", "currency", "total_due", "minimum_due"}},
	"balance_update": {sets: [][]string{instrument, {"available_balance", "available_limit", "total_outstanding"}},
		optional: []string{"currency", "txn_date", "txn_time"}},
	"fee_charged":            {required: []string{"amount"}, sets: [][]string{instrument}, optional: []string{"currency", "fee_description", "txn_ref", "txn_date", "txn_time", "available_balance", "available_limit"}},
	"emi_conversion":         {required: []string{"amount"}, sets: [][]string{instrument}, optional: []string{"currency", "merchant", "emi_tenure_months", "emi_amount", "txn_ref", "txn_date"}},
	"reward_points_credited": {required: []string{"points"}, optional: []string{"card_last4", "account_suffix", "points_balance", "txn_date"}},
	"lounge_voucher_issued":  {optional: []string{"card_last4", "account_suffix", "voucher_code", "voucher_count", "valid_until", "txn_date"}},
	"terms_change":           {optional: []string{"card_last4", "account_suffix", "effective_date", "product_name"}},
}

var (
	idRe      = regexp.MustCompile(`^[a-z0-9][a-z0-9-]{2,63}$`)
	senderRe  = regexp.MustCompile(`^[A-Z0-9]{2,20}$`)
	dateFmtRe = regexp.MustCompile(`^[dMyONTHmon \-/.,']{1,24}$`)
	timeFmtRe = regexp.MustCompile(`^[Hhmsa:. ]{1,16}$`)
	rails     = map[string]bool{"card": true, "upi": true, "bank_transfer": true, "atm": true, "other": true}
	statuses  = map[string]bool{"candidate": true, "active": true, "withdrawn": true}
)

var placeholderNames = []string{"AMT", "BAL", "CARD4", "ACCT", "REF", "DATE", "TIME", "NAME", "VPA",
	"MERCHANT", "NUM", "PHONE", "EMAIL", "URL"}

// ParseFields decodes a template's field map strictly. It is exported for the
// matcher and for callers that need the group-to-field mapping.
func ParseFields(raw json.RawMessage) (map[string]FieldSpec, error) {
	var generic map[string]json.RawMessage
	dec := json.NewDecoder(bytes.NewReader(raw))
	if err := dec.Decode(&generic); err != nil {
		return nil, fmt.Errorf("fields is not an object: %w", err)
	}
	if len(generic) == 0 {
		return nil, fmt.Errorf("fields is empty")
	}
	out := make(map[string]FieldSpec, len(generic))
	for _, name := range sortedKeys(generic) {
		v := generic[name]
		ft, ok := fieldTypes[name]
		if !ok {
			return nil, fmt.Errorf("unknown field %q", name)
		}
		var fs FieldSpec
		d := json.NewDecoder(bytes.NewReader(v))
		d.DisallowUnknownFields()
		if err := d.Decode(&fs); err != nil {
			return nil, fmt.Errorf("field %q: %w", name, err)
		}
		if !groupNameRe.MatchString(fs.Group) {
			return nil, fmt.Errorf("field %q: bad group name", name)
		}
		switch ft {
		case tDate:
			if !dateFmtRe.MatchString(fs.Format) {
				return nil, fmt.Errorf("field %q: bad format characters", name)
			}
		case tTime:
			if !timeFmtRe.MatchString(fs.Format) {
				return nil, fmt.Errorf("field %q: bad format characters", name)
			}
		default:
			if fs.Format != "" || bytes.Contains(v, []byte(`"format"`)) {
				return nil, fmt.Errorf("field %q: format is only for dates and times", name)
			}
		}
		out[name] = fs
	}
	return out, nil
}

func checkSchema(t Template) (map[string]FieldSpec, error) {
	if t.FormatVersion != 1 {
		return nil, fail("T01", "format_version must be 1")
	}
	if !idRe.MatchString(t.ID) {
		return nil, fail("T01", "id %q does not match the id pattern", t.ID)
	}
	// Version 0 means "not assigned yet" (a template about to be inserted).
	if t.Version < 0 || t.Version > 9007199254740991 {
		return nil, fail("T01", "version out of range")
	}
	if n := len(t.Senders); n < 1 || n > 50 {
		return nil, fail("T01", "senders must have 1 to 50 items")
	}
	seen := map[string]bool{}
	for _, s := range t.Senders {
		if !senderRe.MatchString(s) {
			return nil, fail("T01", "sender %q is not a normalised sender id", s)
		}
		if seen[s] {
			return nil, fail("T01", "sender %q is repeated", s)
		}
		seen[s] = true
	}
	if _, ok := eventRules[t.EventType]; !ok {
		return nil, fail("T01", "unknown event_type %q", t.EventType)
	}
	if t.Rail != nil && !rails[*t.Rail] {
		return nil, fail("T01", "unknown rail %q", *t.Rail)
	}
	if t.FundingSource != "credit_card" && t.FundingSource != "bank_account" {
		return nil, fail("T01", "unknown funding_source %q", t.FundingSource)
	}
	if n := utf8.RuneCountInString(t.Pattern); n < 1 || n > 1000 {
		return nil, fail("T01", "pattern must have 1 to 1000 characters")
	}
	if t.Priority < 0 || t.Priority > 1000 {
		return nil, fail("T01", "priority must be 0 to 1000")
	}
	if !statuses[t.Status] {
		return nil, fail("T01", "unknown status %q", t.Status)
	}
	if t.Origin != "curated" && t.Origin != "generated" {
		return nil, fail("T01", "unknown origin %q", t.Origin)
	}
	if utf8.RuneCountInString(t.Description) > 500 {
		return nil, fail("T01", "description is longer than 500 characters")
	}
	if utf8.RuneCountInString(t.ScrubbedSample) > 2000 {
		return nil, fail("T01", "scrubbed_sample is longer than 2000 characters")
	}
	fields, err := ParseFields(t.Fields)
	if err != nil {
		return nil, fail("T01", "%v", err)
	}
	return fields, nil
}

func contains(list []string, s string) bool {
	for _, x := range list {
		if x == s {
			return true
		}
	}
	return false
}

func checkFieldsForEvent(t Template, fields map[string]FieldSpec) error {
	er := eventRules[t.EventType]
	for _, name := range sortedKeys(fields) {
		if !contains(er.required, name) && !contains(er.optional, name) {
			inSet := false
			for _, set := range er.sets {
				if contains(set, name) {
					inSet = true
				}
			}
			if !inSet {
				return fail("T06", "field %q is not allowed for event type %s", name, t.EventType)
			}
		}
	}
	for _, name := range er.required {
		if _, ok := fields[name]; !ok {
			return fail("T06", "required field %q is not mapped", name)
		}
	}
	for _, set := range er.sets {
		ok := false
		for _, name := range set {
			if _, mapped := fields[name]; mapped {
				ok = true
			}
		}
		if !ok {
			return fail("T06", "none of %s is mapped", strings.Join(set, ", "))
		}
	}
	return nil
}

func checkRail(t Template, fields map[string]FieldSpec) error {
	needsRail := t.EventType == "spend" || t.EventType == "refund" || t.EventType == "payment_received"
	if needsRail && t.Rail == nil {
		return fail("T07", "rail is required for %s", t.EventType)
	}
	if !needsRail && t.Rail != nil {
		return fail("T07", "rail must be null for %s", t.EventType)
	}
	if t.Rail != nil && *t.Rail == "atm" && (t.EventType != "spend" || t.FundingSource != "bank_account") {
		return fail("T07", "rail atm is only for bank-account spend")
	}
	deny := []string{}
	switch t.FundingSource {
	case "credit_card":
		deny = []string{"account_suffix", "available_balance"}
	case "bank_account":
		deny = []string{"available_limit", "total_outstanding", "total_due", "minimum_due", "statement_date", "due_date"}
	}
	for _, name := range deny {
		if _, ok := fields[name]; ok {
			return fail("T07", "%s must not be mapped for funding source %s", name, t.FundingSource)
		}
	}
	return nil
}

func containsPlaceholder(pattern string) bool {
	s := strings.ReplaceAll(pattern, `\`, "")
	for _, n := range placeholderNames {
		if strings.Contains(s, "{"+n+"}") || strings.Contains(s, "{"+n+":") {
			return true
		}
	}
	return false
}

// Validate applies rules T01 to T11 of template-format.md section 12 and
// returns a *RuleError for the lowest failing rule. T10 runs only when the
// template has a scrubbed sample. A Version of 0 (not yet assigned) is accepted.
func Validate(t Template) error {
	fields, err := checkSchema(t)
	if err != nil {
		return err
	}
	groups, _, derr := parseDialect(t.Pattern)
	if derr != nil {
		return fail("T02", "%v", derr)
	}
	re, cerr := compilePattern(t.Pattern)
	if cerr != nil {
		return fail("T03", "pattern does not compile: %v", cerr)
	}
	used := map[string]int{}
	for _, name := range sortedKeys(fields) {
		f := fields[name]
		if !contains(groups, f.Group) {
			return fail("T04", "field %q uses group %q, which is not in the pattern", name, f.Group)
		}
		used[f.Group]++
	}
	for _, g := range groups {
		if used[g] != 1 {
			return fail("T05", "group %q is used by %d fields", g, used[g])
		}
	}
	if err := checkFieldsForEvent(t, fields); err != nil {
		return err
	}
	if err := checkRail(t, fields); err != nil {
		return err
	}
	for _, name := range sortedKeys(fields) {
		f := fields[name]
		switch fieldTypes[name] {
		case tDate:
			if _, err := parseDateFormat(f.Format); err != nil {
				return fail("T08", "field %q: %v", name, err)
			}
		case tTime:
			if _, err := parseTimeFormat(f.Format); err != nil {
				return fail("T08", "field %q: %v", name, err)
			}
		}
	}
	if containsPlaceholder(t.Pattern) {
		return fail("T09", "pattern contains a placeholder")
	}
	if t.ScrubbedSample != "" {
		if err := checkRehydration(t); err != nil {
			return err
		}
	}
	if re.MatchString("") {
		return fail("T11", "pattern matches the empty string")
	}
	return nil
}

// compilePattern compiles with Go's engine, no flags (section 6).
func compilePattern(p string) (*regexp.Regexp, error) { return regexp.Compile(p) }

// ValidateJSON decodes one template object strictly (unknown properties and
// wrong types are rule T01) and then applies Validate.
func ValidateJSON(raw []byte) error {
	var keys map[string]json.RawMessage
	if err := json.Unmarshal(raw, &keys); err != nil {
		return fail("T01", "%v", err)
	}
	for _, k := range requiredKeys {
		if _, ok := keys[k]; !ok {
			return fail("T01", "required property %q is missing", k)
		}
	}
	// Only rail may be null (template.schema.json); Go would decode any other
	// null as the zero value and let it through.
	for k, v := range keys {
		if k != "rail" && bytes.Equal(bytes.TrimSpace(v), []byte("null")) {
			return fail("T01", "property %q must not be null", k)
		}
	}
	if v, ok := keys["scrubbed_sample"]; ok && bytes.Equal(bytes.TrimSpace(v), []byte(`""`)) {
		return fail("T01", "scrubbed_sample must not be empty")
	}
	var t Template
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&t); err != nil {
		return fail("T01", "%v", err)
	}
	if dec.More() {
		return fail("T01", "trailing data after the template object")
	}
	if t.Version < 1 {
		return fail("T01", "version must be at least 1")
	}
	return Validate(t)
}

// requiredKeys are the properties template.schema.json requires.
var requiredKeys = []string{"format_version", "id", "version", "senders", "event_type", "rail",
	"funding_source", "pattern", "fields", "priority", "status", "origin"}
