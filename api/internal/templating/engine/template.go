// Package engine is the Go implementation of the SMS template contract in
// docs/specs/template-format.md: the validator (rules T01 to T11) and the
// matching engine (sender and text normalisation, order of trial, typed
// conversion, retirement). It has no dependencies outside the standard
// library and is shared by the templating handler and the conformance tests.
package engine

import "encoding/json"

// Template is the template object of template-format.md section 2. Its field
// set and order mirror templates.Template, so a value converts between the
// two types with a plain conversion.
type Template struct {
	FormatVersion  int             `json:"format_version"`
	ID             string          `json:"id"`
	Version        int64           `json:"version"`
	Senders        []string        `json:"senders"`
	EventType      string          `json:"event_type"`
	Rail           *string         `json:"rail"`
	FundingSource  string          `json:"funding_source"`
	Pattern        string          `json:"pattern"`
	Fields         json.RawMessage `json:"fields"`
	Priority       int             `json:"priority"`
	Status         string          `json:"status"`
	Origin         string          `json:"origin"`
	Description    string          `json:"description,omitempty"`
	ScrubbedSample string          `json:"scrubbed_sample,omitempty"`
}

// FieldSpec is one entry of a template's field map.
type FieldSpec struct {
	Group  string `json:"group"`
	Format string `json:"format,omitempty"`
}

// Value types of section 7.
const (
	typeAmount        = "amount"
	typeCurrency      = "currency"
	typeLast4         = "last4"
	typeAccountSuffix = "account_suffix"
	typeRef           = "ref"
	typeVPA           = "vpa"
	typeText          = "text"
	typeDate          = "date"
	typeTime          = "time"
	typeInteger       = "integer"
)

// fieldTypes maps every canonical field name to its type (section 7).
var fieldTypes = map[string]string{
	"amount":            typeAmount,
	"currency":          typeCurrency,
	"card_last4":        typeLast4,
	"account_suffix":    typeAccountSuffix,
	"upi_ref":           typeRef,
	"txn_ref":           typeRef,
	"vpa":               typeVPA,
	"merchant":          typeText,
	"txn_date":          typeDate,
	"txn_time":          typeTime,
	"available_balance": typeAmount,
	"available_limit":   typeAmount,
	"total_outstanding": typeAmount,
	"total_due":         typeAmount,
	"minimum_due":       typeAmount,
	"due_date":          typeDate,
	"statement_date":    typeDate,
	"fee_description":   typeText,
	"emi_tenure_months": typeInteger,
	"emi_amount":        typeAmount,
	"points":            typeInteger,
	"points_balance":    typeInteger,
	"voucher_code":      typeRef,
	"voucher_count":     typeInteger,
	"valid_until":       typeDate,
	"effective_date":    typeDate,
	"product_name":      typeText,
}

// eventRule is one row of the table in section 3.
type eventRule struct {
	required []string
	sets     [][]string
	optional []string
}

var instrument = []string{"card_last4", "account_suffix"}

var spendOptional = []string{"currency", "merchant", "vpa", "upi_ref", "txn_ref", "txn_date", "txn_time",
	"available_balance", "available_limit", "total_outstanding"}

var eventRules = map[string]eventRule{
	"spend":            {required: []string{"amount"}, sets: [][]string{instrument}, optional: spendOptional},
	"refund":           {required: []string{"amount"}, sets: [][]string{instrument}, optional: spendOptional},
	"payment_received": {required: []string{"amount"}, sets: [][]string{instrument}, optional: spendOptional},
	"statement_generated": {required: []string{"total_due"},
		optional: []string{"card_last4", "account_suffix", "currency", "minimum_due", "due_date", "statement_date", "available_limit"}},
	"due_reminder": {required: []string{"due_date"},
		optional: []string{"card_last4", "account_suffix", "currency", "total_due", "minimum_due"}},
	"balance_update": {sets: [][]string{instrument, {"available_balance", "available_limit", "total_outstanding"}},
		optional: []string{"currency", "txn_date", "txn_time"}},
	"fee_charged": {required: []string{"amount"}, sets: [][]string{instrument},
		optional: []string{"currency", "fee_description", "txn_ref", "txn_date", "txn_time", "available_balance", "available_limit"}},
	"emi_conversion": {required: []string{"amount"}, sets: [][]string{instrument},
		optional: []string{"currency", "merchant", "emi_tenure_months", "emi_amount", "txn_ref", "txn_date"}},
	"reward_points_credited": {required: []string{"points"},
		optional: []string{"card_last4", "account_suffix", "points_balance", "txn_date"}},
	"lounge_voucher_issued": {
		optional: []string{"card_last4", "account_suffix", "voucher_code", "voucher_count", "valid_until", "txn_date"}},
	"terms_change": {
		optional: []string{"card_last4", "account_suffix", "effective_date", "product_name"}},
}

// EventTypes lists the event type values of section 3 in spec order.
var EventTypes = []string{"spend", "refund", "payment_received", "statement_generated", "due_reminder",
	"balance_update", "fee_charged", "emi_conversion", "reward_points_credited", "lounge_voucher_issued", "terms_change"}

// Rails lists the non-null rail values of section 4.
var Rails = []string{"card", "upi", "bank_transfer", "atm", "other"}

// FundingSources lists the funding source values of section 4.
var FundingSources = []string{"credit_card", "bank_account"}

func (r eventRule) allows(field string) bool {
	for _, f := range r.required {
		if f == field {
			return true
		}
	}
	for _, s := range r.sets {
		for _, f := range s {
			if f == field {
				return true
			}
		}
	}
	for _, f := range r.optional {
		if f == field {
			return true
		}
	}
	return false
}

// parseFields decodes a template's field map.
func parseFields(raw json.RawMessage) (map[string]FieldSpec, error) {
	var m map[string]FieldSpec
	if err := json.Unmarshal(raw, &m); err != nil {
		return nil, err
	}
	return m, nil
}

func contains(list []string, s string) bool {
	for _, v := range list {
		if v == s {
			return true
		}
	}
	return false
}
