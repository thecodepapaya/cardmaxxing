package engine

import (
	"encoding/json"
	"fmt"
	"regexp"
)

// RuleError is a validator failure with a rule code T01..T11
// (template-format.md section 12).
type RuleError struct {
	Code   string
	Detail string
}

func (e *RuleError) Error() string { return e.Code + ": " + e.Detail }

// Validate applies rules T01 to T11 to a template and returns the lowest
// failing rule as a *RuleError, or nil.
func Validate(t Template) error {
	raw, err := json.Marshal(t)
	if err != nil {
		return &RuleError{Code: "T01", Detail: "cannot encode template"}
	}
	return ValidateJSON(raw)
}

// ValidateJSON applies rules T01 to T11 to raw template JSON.
func ValidateJSON(raw []byte) error {
	if e := validate(raw); e != nil {
		return e
	}
	return nil
}

// RehydrationMatches validates t and returns the rehydrated texts and the
// fields each produced. It is meant for tests and diagnostics.
func RehydrationMatches(t Template) ([]RehydratedMatch, error) {
	if err := Validate(t); err != nil {
		return nil, err
	}
	c, err := Compile(t)
	if err != nil {
		return nil, err
	}
	m, re := checkRehydration(c)
	if re != nil {
		return nil, re
	}
	return m, nil
}

func validate(raw []byte) *RuleError {
	if e := checkSchema(raw); e != nil {
		return e
	}
	var t Template
	if err := json.Unmarshal(raw, &t); err != nil {
		return &RuleError{Code: "T01", Detail: "cannot decode template"}
	}
	fields, err := parseFields(t.Fields)
	if err != nil {
		return &RuleError{Code: "T01", Detail: "cannot decode fields"}
	}

	// T02: dialect.
	groups, derr := checkDialect(t.Pattern)
	if derr != nil {
		return &RuleError{Code: "T02", Detail: derr.Error()}
	}
	// T03: compiles with Go regexp, as is and without flags.
	re, cerr := regexp.Compile(t.Pattern)
	if cerr != nil {
		return &RuleError{Code: "T03", Detail: cerr.Error()}
	}

	// T04: every field's group exists.
	inPattern := map[string]bool{}
	for _, g := range groups {
		inPattern[g] = true
	}
	for _, name := range sortedKeys(fields) {
		if !inPattern[fields[name].Group] {
			return &RuleError{Code: "T04", Detail: fmt.Sprintf("field %s: group %q is not in the pattern", name, fields[name].Group)}
		}
	}
	// T05: every named group used by exactly one field.
	uses := map[string]int{}
	for _, f := range fields {
		uses[f.Group]++
	}
	for _, g := range groups {
		if uses[g] != 1 {
			return &RuleError{Code: "T05", Detail: fmt.Sprintf("group %q is used by %d fields", g, uses[g])}
		}
	}

	// T06: fields allowed and required for the event type.
	rule := eventRules[t.EventType]
	for _, name := range sortedKeys(fields) {
		if !rule.allows(name) {
			return &RuleError{Code: "T06", Detail: fmt.Sprintf("field %s is not allowed for %s", name, t.EventType)}
		}
	}
	for _, req := range rule.required {
		if _, ok := fields[req]; !ok {
			return &RuleError{Code: "T06", Detail: fmt.Sprintf("%s requires field %s", t.EventType, req)}
		}
	}
	for _, set := range rule.sets {
		found := false
		for _, f := range set {
			if _, ok := fields[f]; ok {
				found = true
			}
		}
		if !found {
			return &RuleError{Code: "T06", Detail: fmt.Sprintf("%s requires one of %v", t.EventType, set)}
		}
	}

	// T07: rail and funding source.
	if e := checkRail(t, fields); e != nil {
		return e
	}

	// T08: date and time formats.
	for _, name := range sortedKeys(fields) {
		switch fieldTypes[name] {
		case typeDate:
			if _, err := parseDateFormat(fields[name].Format); err != nil {
				return &RuleError{Code: "T08", Detail: fmt.Sprintf("field %s: %v", name, err)}
			}
		case typeTime:
			if _, err := parseTimeFormat(fields[name].Format); err != nil {
				return &RuleError{Code: "T08", Detail: fmt.Sprintf("field %s: %v", name, err)}
			}
		}
	}

	// T09: no placeholder in the pattern.
	if containsPlaceholder(t.Pattern) {
		return &RuleError{Code: "T09", Detail: "pattern contains a placeholder"}
	}

	// T10: rehydration, only with a scrubbed sample.
	if t.ScrubbedSample != "" {
		c, err := Compile(t)
		if err != nil {
			return &RuleError{Code: "T03", Detail: err.Error()}
		}
		if _, e := checkRehydration(c); e != nil {
			return e
		}
	}

	// T11: must not match the empty string.
	if re.MatchString("") {
		return &RuleError{Code: "T11", Detail: "pattern matches the empty string"}
	}
	return nil
}

func checkRail(t Template, fields map[string]FieldSpec) *RuleError {
	needsRail := t.EventType == "spend" || t.EventType == "refund" || t.EventType == "payment_received"
	if needsRail && t.Rail == nil {
		return &RuleError{Code: "T07", Detail: "rail must be set for " + t.EventType}
	}
	if !needsRail && t.Rail != nil {
		return &RuleError{Code: "T07", Detail: "rail must be null for " + t.EventType}
	}
	if t.Rail != nil && *t.Rail == "atm" && (t.EventType != "spend" || t.FundingSource != "bank_account") {
		return &RuleError{Code: "T07", Detail: "rail atm needs event_type spend and funding_source bank_account"}
	}
	var banned []string
	switch t.FundingSource {
	case "credit_card":
		banned = []string{"account_suffix", "available_balance"}
	case "bank_account":
		banned = []string{"available_limit", "total_outstanding", "total_due", "minimum_due", "statement_date", "due_date"}
	}
	for _, f := range banned {
		if _, ok := fields[f]; ok {
			return &RuleError{Code: "T07", Detail: fmt.Sprintf("field %s is not allowed with funding_source %s", f, t.FundingSource)}
		}
	}
	return nil
}

func sortedKeys(m map[string]FieldSpec) []string {
	keys := make([]string, 0, len(m))
	for k := range m {
		keys = append(keys, k)
	}
	for i := 1; i < len(keys); i++ {
		for j := i; j > 0 && keys[j] < keys[j-1]; j-- {
			keys[j], keys[j-1] = keys[j-1], keys[j]
		}
	}
	return keys
}
