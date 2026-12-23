package templating

// The enum values of template-format.md sections 3 and 4 that the model may
// choose from. templates.Validate (rule T03) remains the authority; these
// only shape the structured-output schema sent to the model.

// EventTypes lists the event type values of section 3 in spec order.
var EventTypes = []string{"spend", "refund", "payment_received", "statement_generated", "due_reminder",
	"balance_update", "fee_charged", "emi_conversion", "reward_points_credited", "lounge_voucher_issued", "terms_change"}

// Rails lists the non-null rail values of section 4.
var Rails = []string{"card", "upi", "bank_transfer", "atm", "other"}

// FundingSources lists the funding source values of section 4.
var FundingSources = []string{"credit_card", "bank_account"}
