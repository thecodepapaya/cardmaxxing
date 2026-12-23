package main

import (
	"encoding/json"
	"fmt"
	"regexp"
	"sort"
	"strings"
)

// Template mirrors template.schema.json closely enough for the semantic rules.
type Template struct {
	ID             string                     `json:"id"`
	Version        int                        `json:"version"`
	Senders        []string                   `json:"senders"`
	EventType      string                     `json:"event_type"`
	Rail           *string                    `json:"rail"`
	FundingSource  string                     `json:"funding_source"`
	Pattern        string                     `json:"pattern"`
	Fields         map[string]TemplateField   `json:"fields"`
	Priority       int                        `json:"priority"`
	Status         string                     `json:"status"`
	Origin         string                     `json:"origin"`
	ScrubbedSample string                     `json:"scrubbed_sample"`
	Raw            map[string]json.RawMessage `json:"-"`
}

type TemplateField struct {
	Group  string `json:"group"`
	Format string `json:"format"`
}

// Violation is one failed validator rule (T01..T11).
type Violation struct{ Rule, Msg string }

func (v Violation) String() string { return v.Rule + ": " + v.Msg }

type eventSpec struct {
	required []string
	anyOf    [][]string
	optional []string
}

var instrument = []string{"card_last4", "account_suffix"}

var spendOpt = []string{"currency", "merchant", "vpa", "upi_ref", "txn_ref", "txn_date", "txn_time", "available_balance", "available_limit", "total_outstanding"}

var eventSpecs = map[string]eventSpec{
	"spend":                  {[]string{"amount"}, [][]string{instrument}, spendOpt},
	"refund":                 {[]string{"amount"}, [][]string{instrument}, spendOpt},
	"payment_received":       {[]string{"amount"}, [][]string{instrument}, spendOpt},
	"statement_generated":    {[]string{"total_due"}, nil, []string{"card_last4", "account_suffix", "currency", "minimum_due", "due_date", "statement_date", "available_limit"}},
	"due_reminder":           {[]string{"due_date"}, nil, []string{"card_last4", "account_suffix", "currency", "total_due", "minimum_due"}},
	"balance_update":         {nil, [][]string{instrument, {"available_balance", "available_limit", "total_outstanding"}}, []string{"currency", "txn_date", "txn_time"}},
	"fee_charged":            {[]string{"amount"}, [][]string{instrument}, []string{"currency", "fee_description", "txn_ref", "txn_date", "txn_time", "available_balance", "available_limit"}},
	"emi_conversion":         {[]string{"amount"}, [][]string{instrument}, []string{"currency", "merchant", "emi_tenure_months", "emi_amount", "txn_ref", "txn_date"}},
	"reward_points_credited": {[]string{"points"}, nil, []string{"card_last4", "account_suffix", "points_balance", "txn_date"}},
	"lounge_voucher_issued":  {nil, nil, []string{"card_last4", "account_suffix", "voucher_code", "voucher_count", "valid_until", "txn_date"}},
	"terms_change":           {nil, nil, []string{"card_last4", "account_suffix", "effective_date", "product_name"}},
}

var placeholderNames = []string{"AMT", "BAL", "CARD4", "ACCT", "REF", "DATE", "TIME", "NAME", "VPA", "MERCHANT", "NUM", "PHONE", "EMAIL", "URL"}

// ValidateTemplate applies rules T01..T09 and T11 to one template object.
// T10 runs the rehydration check of engine.go.
func ValidateTemplate(schema *Schema, raw []byte) []Violation {
	if err := schema.Validate(raw); err != nil {
		return []Violation{{"T01", err.Error()}}
	}
	var t Template
	if err := json.Unmarshal(raw, &t); err != nil {
		return []Violation{{"T01", err.Error()}}
	}
	var vs []Violation
	add := func(rule, f string, a ...any) { vs = append(vs, Violation{rule, fmt.Sprintf(f, a...)}) }

	if err := CheckDialect(t.Pattern); err != nil {
		add("T02", "%v", err)
	}
	re, cerr := regexp.Compile(t.Pattern)
	if cerr != nil {
		add("T03", "does not compile in Go: %v", cerr)
	}
	names := map[string]bool{}
	if re != nil {
		for _, n := range re.SubexpNames() {
			if n != "" {
				names[n] = true
			}
		}
	}
	used := map[string]int{}
	for f, fld := range t.Fields {
		if !names[fld.Group] {
			add("T04", "field %s refers to group %q which is not a named group in the pattern", f, fld.Group)
		}
		used[fld.Group]++
	}
	for n := range names {
		if used[n] == 0 {
			add("T05", "named group %q is not used by any field", n)
		}
	}
	for g, c := range used {
		if c > 1 {
			add("T05", "group %q is used by %d fields", g, c)
		}
	}

	spec, ok := eventSpecs[t.EventType]
	if ok {
		allowed := map[string]bool{}
		for _, f := range spec.required {
			allowed[f] = true
		}
		for _, f := range spec.optional {
			allowed[f] = true
		}
		for _, set := range spec.anyOf {
			for _, f := range set {
				allowed[f] = true
			}
		}
		for f := range t.Fields {
			if !allowed[f] {
				add("T06", "field %s is not allowed for event type %s", f, t.EventType)
			}
		}
		for _, f := range spec.required {
			if _, ok := t.Fields[f]; !ok {
				add("T06", "required field %s is not mapped", f)
			}
		}
		for _, set := range spec.anyOf {
			any := false
			for _, f := range set {
				if _, ok := t.Fields[f]; ok {
					any = true
				}
			}
			if !any {
				add("T06", "none of %v is mapped", set)
			}
		}
	}

	// T07
	switch t.EventType {
	case "spend", "refund", "payment_received":
		if t.Rail == nil {
			add("T07", "rail must be non-null for %s", t.EventType)
		}
	default:
		if t.Rail != nil {
			add("T07", "rail must be null for %s", t.EventType)
		}
	}
	if t.Rail != nil && *t.Rail == "atm" && (t.EventType != "spend" || t.FundingSource != "bank_account") {
		add("T07", "rail atm requires event_type spend and funding_source bank_account")
	}
	has := func(f string) bool { _, ok := t.Fields[f]; return ok }
	if t.FundingSource == "credit_card" {
		for _, f := range []string{"account_suffix", "available_balance"} {
			if has(f) {
				add("T07", "credit_card template must not map %s", f)
			}
		}
	} else {
		for _, f := range []string{"available_limit", "total_outstanding", "total_due", "minimum_due", "statement_date", "due_date"} {
			if has(f) {
				add("T07", "bank_account template must not map %s", f)
			}
		}
	}

	// T08
	for f, fld := range t.Fields {
		switch fieldType(f) {
		case "date":
			if err := checkDateFormat(fld.Format); err != nil {
				add("T08", "field %s: %v", f, err)
			}
		case "time":
			if err := checkTimeFormat(fld.Format); err != nil {
				add("T08", "field %s: %v", f, err)
			}
		}
	}

	// T09
	stripped := strings.ReplaceAll(t.Pattern, `\`, "")
	for _, n := range placeholderNames {
		if strings.Contains(stripped, "{"+n+"}") || strings.Contains(stripped, "{"+n+":") {
			add("T09", "pattern contains placeholder {%s}", n)
		}
	}
	// T11
	if re != nil && re.MatchString("") {
		add("T11", "pattern matches the empty string")
	}
	// T10: a generated template must rehydrate from its scrubbed sample (9.3).
	if len(vs) == 0 && re != nil && t.ScrubbedSample != "" {
		if err := checkRehydration(t, re); err != nil {
			add("T10", "%v", err)
		}
	}
	sort.SliceStable(vs, func(i, j int) bool { return vs[i].Rule < vs[j].Rule })
	return vs
}

func fieldType(name string) string {
	switch name {
	case "amount", "available_balance", "available_limit", "total_outstanding", "total_due", "minimum_due", "emi_amount":
		return "amount"
	case "currency":
		return "currency"
	case "card_last4":
		return "last4"
	case "account_suffix":
		return "account_suffix"
	case "upi_ref", "txn_ref", "voucher_code":
		return "ref"
	case "vpa":
		return "vpa"
	case "merchant", "fee_description", "product_name":
		return "text"
	case "txn_date", "due_date", "statement_date", "valid_until", "effective_date":
		return "date"
	case "txn_time":
		return "time"
	case "emi_tenure_months", "points", "points_balance", "voucher_count":
		return "integer"
	}
	return ""
}
