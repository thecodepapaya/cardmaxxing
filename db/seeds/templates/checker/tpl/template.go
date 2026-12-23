// Package tpl is an independent implementation of docs/specs/template-format.md
// (format version 1): sender normalisation, canonical text, the regex dialect,
// validator rules T01 to T11, typed field conversion and the order of trial.
// It exists so the seed template library can be checked without depending on
// the API's own implementation.
package tpl

// Template is the template object of template-format.md section 2. Field
// order here is the order used when templates are written out.
type Template struct {
	FormatVersion  int                  `json:"format_version"`
	ID             string               `json:"id"`
	Version        int64                `json:"version"`
	Senders        []string             `json:"senders"`
	EventType      string               `json:"event_type"`
	Rail           *string              `json:"rail"`
	FundingSource  string               `json:"funding_source"`
	Pattern        string               `json:"pattern"`
	Fields         map[string]FieldSpec `json:"fields"`
	Priority       int                  `json:"priority"`
	Status         string               `json:"status"`
	Origin         string               `json:"origin"`
	Description    string               `json:"description,omitempty"`
	ScrubbedSample string               `json:"scrubbed_sample,omitempty"`
}

// FieldSpec maps a canonical field to a named capture group.
type FieldSpec struct {
	Group  string `json:"group"`
	Format string `json:"format,omitempty"`
}

// RailString returns the rail or "" for null.
func (t *Template) RailString() string {
	if t.Rail == nil {
		return ""
	}
	return *t.Rail
}

// Field types (template-format.md 7).
const (
	TypeAmount        = "amount"
	TypeCurrency      = "currency"
	TypeLast4         = "last4"
	TypeAccountSuffix = "account_suffix"
	TypeRef           = "ref"
	TypeVPA           = "vpa"
	TypeText          = "text"
	TypeDate          = "date"
	TypeTime          = "time"
	TypeInteger       = "integer"
)

// FieldTypes is the type of every canonical field name.
var FieldTypes = map[string]string{
	"amount":            TypeAmount,
	"currency":          TypeCurrency,
	"card_last4":        TypeLast4,
	"account_suffix":    TypeAccountSuffix,
	"upi_ref":           TypeRef,
	"txn_ref":           TypeRef,
	"vpa":               TypeVPA,
	"merchant":          TypeText,
	"txn_date":          TypeDate,
	"txn_time":          TypeTime,
	"available_balance": TypeAmount,
	"available_limit":   TypeAmount,
	"total_outstanding": TypeAmount,
	"total_due":         TypeAmount,
	"minimum_due":       TypeAmount,
	"due_date":          TypeDate,
	"statement_date":    TypeDate,
	"fee_description":   TypeText,
	"emi_tenure_months": TypeInteger,
	"emi_amount":        TypeAmount,
	"points":            TypeInteger,
	"points_balance":    TypeInteger,
	"voucher_code":      TypeRef,
	"voucher_count":     TypeInteger,
	"valid_until":       TypeDate,
	"effective_date":    TypeDate,
	"product_name":      TypeText,
}

// EventRule is one row of the table in template-format.md section 3.
type EventRule struct {
	Required     []string
	RequiredSets [][]string
	Optional     []string
}

var instrument = []string{"card_last4", "account_suffix"}

var moneyOptional = []string{"currency", "merchant", "vpa", "upi_ref", "txn_ref", "txn_date", "txn_time",
	"available_balance", "available_limit", "total_outstanding"}

// EventRules holds the field rules for each event type.
var EventRules = map[string]EventRule{
	"spend":            {Required: []string{"amount"}, RequiredSets: [][]string{instrument}, Optional: moneyOptional},
	"refund":           {Required: []string{"amount"}, RequiredSets: [][]string{instrument}, Optional: moneyOptional},
	"payment_received": {Required: []string{"amount"}, RequiredSets: [][]string{instrument}, Optional: moneyOptional},
	"statement_generated": {Required: []string{"total_due"},
		Optional: []string{"card_last4", "account_suffix", "currency", "minimum_due", "due_date", "statement_date", "available_limit"}},
	"due_reminder": {Required: []string{"due_date"},
		Optional: []string{"card_last4", "account_suffix", "currency", "total_due", "minimum_due"}},
	"balance_update": {RequiredSets: [][]string{instrument, {"available_balance", "available_limit", "total_outstanding"}},
		Optional: []string{"currency", "txn_date", "txn_time"}},
	"fee_charged": {Required: []string{"amount"}, RequiredSets: [][]string{instrument},
		Optional: []string{"currency", "fee_description", "txn_ref", "txn_date", "txn_time", "available_balance", "available_limit"}},
	"emi_conversion": {Required: []string{"amount"}, RequiredSets: [][]string{instrument},
		Optional: []string{"currency", "merchant", "emi_tenure_months", "emi_amount", "txn_ref", "txn_date"}},
	"reward_points_credited": {Required: []string{"points"},
		Optional: []string{"card_last4", "account_suffix", "points_balance", "txn_date"}},
	"lounge_voucher_issued": {Optional: []string{"card_last4", "account_suffix", "voucher_code", "voucher_count", "valid_until", "txn_date"}},
	"terms_change":          {Optional: []string{"card_last4", "account_suffix", "effective_date", "product_name"}},
}

// Allowed reports whether field may be mapped for the event type.
func (r EventRule) Allowed(field string) bool {
	for _, f := range r.Required {
		if f == field {
			return true
		}
	}
	for _, set := range r.RequiredSets {
		for _, f := range set {
			if f == field {
				return true
			}
		}
	}
	for _, f := range r.Optional {
		if f == field {
			return true
		}
	}
	return false
}
