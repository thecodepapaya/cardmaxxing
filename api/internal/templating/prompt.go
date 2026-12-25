package templating

import (
	"bytes"
	"encoding/json"
	"fmt"
	"strings"
	"unicode/utf8"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
	"thecodepapaya.dev/cardmaxxing/api/internal/templates"
)

// The model is asked only for the parts of a template it can know; the
// server fills in the rest (server-interfaces.md section 3.4, steps 6 and 7).
// The field map is requested as an array because strict structured output
// does not allow an object with free-form keys.

const schemaName = "sms_template"

// modelOutput is the model's answer.
type modelOutput struct {
	EventType     string       `json:"event_type"`
	Rail          *string      `json:"rail"`
	FundingSource string       `json:"funding_source"`
	Pattern       string       `json:"pattern"`
	Fields        []modelField `json:"fields"`
	Description   string       `json:"description"`
}

type modelField struct {
	Field  string  `json:"field"`
	Group  string  `json:"group"`
	Format *string `json:"format"`
}

var fieldNames = []string{"amount", "currency", "card_last4", "account_suffix", "upi_ref", "txn_ref", "vpa",
	"merchant", "txn_date", "txn_time", "available_balance", "available_limit", "total_outstanding", "total_due",
	"minimum_due", "due_date", "statement_date", "fee_description", "emi_tenure_months", "emi_amount", "points",
	"points_balance", "voucher_code", "voucher_count", "valid_until", "effective_date", "product_name"}

// outputSchema is the strict JSON schema sent as response_format.
var outputSchema = mustJSON(map[string]any{
	"type":                 "object",
	"additionalProperties": false,
	"required":             []string{"event_type", "rail", "funding_source", "pattern", "fields", "description"},
	"properties": map[string]any{
		"event_type":     map[string]any{"type": "string", "enum": EventTypes},
		"rail":           map[string]any{"type": []string{"string", "null"}, "enum": append(anySlice(Rails), nil)},
		"funding_source": map[string]any{"type": "string", "enum": FundingSources},
		"pattern":        map[string]any{"type": "string"},
		"fields": map[string]any{
			"type": "array",
			"items": map[string]any{
				"type":                 "object",
				"additionalProperties": false,
				"required":             []string{"field", "group", "format"},
				"properties": map[string]any{
					"field":  map[string]any{"type": "string", "enum": fieldNames},
					"group":  map[string]any{"type": "string"},
					"format": map[string]any{"type": []string{"string", "null"}},
				},
			},
		},
		"description": map[string]any{"type": "string"},
	},
})

func anySlice(s []string) []any {
	out := make([]any, len(s))
	for i, v := range s {
		out[i] = v
	}
	return out
}

func mustJSON(v any) json.RawMessage {
	b, err := json.Marshal(v)
	if err != nil {
		panic(err)
	}
	return b
}

// systemPrompt is the fixed instruction text: the template-format rules, the
// placeholder vocabulary and the sub-patterns of template-format.md 9.2.
const systemPrompt = `You write SMS parsing templates for an Indian personal-finance app.
You receive one bank SMS whose sensitive values were replaced by placeholders, the sender id, and sometimes an event type hint.
Return a template that matches the ORIGINAL message (with real values in place of the placeholders) and every other message of the same format.

PLACEHOLDERS in the input:
{AMT} amount digits; {BAL} balance/limit/outstanding digits; {CARD4} last 4 card digits; {ACCT} 3 to 6 account digits;
{REF} reference number or code; {DATE:fmt} a date written in format fmt; {TIME:fmt} a time written in format fmt;
{NAME} a person's name; {VPA} a UPI id; {MERCHANT} merchant or payee; {NUM} any other number; {PHONE}; {EMAIL}; {URL}.
Never put placeholder text in the pattern. Replace each placeholder with a capture group or a general sub-pattern that accepts every value of its kind:
{AMT}, {BAL}: [0-9,]+(?:\.[0-9]{1,2})?   {CARD4}: [0-9]{4}   {ACCT}: [0-9]{3,6}   {REF}: [A-Za-z0-9]+
{MERCHANT}, {NAME}: .+? followed by the next literal text   {VPA}: [A-Za-z0-9._\-]+@[A-Za-z0-9.]+   {NUM}: [0-9,]+
{PHONE}: [0-9]+   {EMAIL}: [^ ]+   {URL}: [^ ]+
{DATE:fmt}, {TIME:fmt}: a sub-pattern for that exact shape, e.g. {DATE:dd-MMM-yy} -> [0-9]{2}-[A-Za-z]{3}-[0-9]{2}; {TIME:hh:mm a} -> [0-9]{2}:[0-9]{2} [AP]M.
Copy all text outside placeholders literally, escaping regex metacharacters with a backslash.

REGEX DIALECT (strict; anything else is rejected):
- Allowed: literals, escapes \. \^ \$ \| \? \* \+ \( \) \[ \] \{ \} \\ \- \/, the dot, classes like [0-9] [A-Za-z] [^ ], non-capturing groups (?:...), named groups (?<name>...), quantifiers * + ? {n} {n,} {n,m} and their lazy forms with a trailing ?.
- Group names match ^[a-z][a-zA-Z0-9]{0,31}$ (no underscore) and are unique.
- Forbidden: \d \w \s \b and other shorthand classes, \p{...}, lookahead and lookbehind, backreferences, atomic groups, possessive quantifiers, inline flags like (?i), unnamed capturing groups (...), {,m}.
- Always escape { and } as \{ \}. Inside a class escape [ ] \ - ^ & { } (except a leading ^ or a range dash).
- Counted quantifiers at most 100. No *, + or {n,} inside a group that is itself repeated with *, + or {n,}.
- Start with ^ (the text has single spaces only, no line breaks). The pattern must not match an empty string. Matching is case-sensitive.

FIELDS: map each named group to exactly one field; every named group must be used. Date fields need "format" (tokens dd d MM M MMM MON mon MMMM MONTH yy yyyy and literals space - / . , '); time fields need "format" (tokens HH H hh h mm ss a and literals : . space; use a with hh or h only). Use the format from the placeholder. All other fields have format null.
Field values: amounts are captured without the currency prefix; card_last4 is exactly 4 digits; account_suffix is 3 to 6 digits; currency is the currency code or symbol next to the amount (USD, $, US$, €, £), without the space.
Map currency whenever a currency other than INR (Rs, INR, ₹) stands next to the amount, before or after it: a foreign code or symbol left as literal text, or captured only in part, is rejected.

EVENT TYPES and their fields ("instrument" = at least one of card_last4, account_suffix):
- spend, refund, payment_received: required amount + instrument; optional currency, merchant, vpa, upi_ref, txn_ref, txn_date, txn_time, available_balance, available_limit, total_outstanding.
- statement_generated: required total_due; optional card_last4, account_suffix, currency, minimum_due, due_date, statement_date, available_limit.
- due_reminder: required due_date; optional card_last4, account_suffix, currency, total_due, minimum_due.
- balance_update: required instrument + one of available_balance, available_limit, total_outstanding; optional currency, txn_date, txn_time.
- fee_charged: required amount + instrument; optional currency, fee_description, txn_ref, txn_date, txn_time, available_balance, available_limit.
- emi_conversion: required amount + instrument; optional currency, merchant, emi_tenure_months, emi_amount, txn_ref, txn_date.
- reward_points_credited: required points; optional card_last4, account_suffix, points_balance, txn_date.
- lounge_voucher_issued: optional card_last4, account_suffix, voucher_code, voucher_count, valid_until, txn_date.
- terms_change: optional card_last4, account_suffix, effective_date, product_name.

RAIL AND FUNDING SOURCE:
- rail is card, upi, bank_transfer (NEFT/IMPS/RTGS), atm or other for spend, refund and payment_received, and null for every other event type. atm only for spend from a bank_account.
- funding_source is credit_card or bank_account (a debit card is bank_account with card_last4).
- credit_card templates must not use account_suffix or available_balance. bank_account templates must not use available_limit, total_outstanding, total_due, minimum_due, statement_date or due_date.
- Map upi_ref whenever a UPI message carries a reference.

DESCRIPTION: one short sentence for reviewers, e.g. "Credit card spend with available limit." No values from the message.`

// buildRequest builds the chat request. Only the scrubbed text, the sender
// id, the hint and the fixed instructions are sent.
func buildRequest(senderID, text string, hint *string) platform.ChatRequest {
	var u strings.Builder
	fmt.Fprintf(&u, "Sender id: %s\n", senderID)
	if hint != nil {
		fmt.Fprintf(&u, "Event type hint: %s\n", *hint)
	}
	u.WriteString("Scrubbed SMS:\n")
	u.WriteString(text)
	return platform.ChatRequest{
		Messages: []platform.ChatMessage{
			{Role: "system", Content: systemPrompt},
			{Role: "user", Content: u.String()},
		},
		SchemaName:  schemaName,
		JSONSchema:  outputSchema,
		MaxTokens:   8000, // the model reasons by default and reasoning counts against this limit
		Temperature: 0,
	}
}

// decodeOutput parses the model's JSON answer strictly.
func decodeOutput(content string) (modelOutput, error) {
	dec := json.NewDecoder(bytes.NewReader([]byte(strings.TrimSpace(content))))
	dec.DisallowUnknownFields()
	var out modelOutput
	if err := dec.Decode(&out); err != nil {
		return modelOutput{}, fmt.Errorf("model output is not the requested JSON object")
	}
	if dec.More() {
		return modelOutput{}, fmt.Errorf("model output has trailing data")
	}
	return out, nil
}

// buildTemplate fills in the server-owned properties (step 7).
func buildTemplate(out modelOutput, senderID, scrubbed string) (templates.Template, error) {
	fields := map[string]templates.FieldSpec{}
	for _, f := range out.Fields {
		if _, dup := fields[f.Field]; dup {
			return templates.Template{}, fmt.Errorf("field %s appears twice", f.Field)
		}
		spec := templates.FieldSpec{Group: f.Group}
		if f.Format != nil {
			spec.Format = *f.Format
		}
		fields[f.Field] = spec
	}
	raw, err := json.Marshal(fields)
	if err != nil {
		return templates.Template{}, err
	}
	return templates.Template{
		FormatVersion:  1,
		ID:             TemplateID(out.EventType, out.Pattern),
		Version:        1, // assigned by the database on insert; 1 satisfies the schema check
		Senders:        []string{senderID},
		EventType:      out.EventType,
		Rail:           out.Rail,
		FundingSource:  out.FundingSource,
		Pattern:        out.Pattern,
		Fields:         raw,
		Priority:       GeneratedPriority,
		Status:         "candidate",
		Origin:         "generated",
		Description:    cleanDescription(out.Description),
		ScrubbedSample: scrubbed,
	}, nil
}

// cleanDescription keeps the reviewer note within the schema limit and drops
// it if it carries anything that looks like a value.
func cleanDescription(s string) string {
	s = strings.TrimSpace(s)
	if checkScrubbed(s) != textOK {
		return ""
	}
	if utf8.RuneCountInString(s) > 500 {
		r := []rune(s)
		s = strings.TrimSpace(string(r[:500]))
	}
	return s
}
