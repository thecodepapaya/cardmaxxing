package templates

import "testing"

// A template with several faults gives the same report every time (the review
// page shows it): the checks go through the fields by name, not in map order.
func TestValidateReportsTheSameFault(t *testing.T) {
	rail := "card"
	base := Template{FormatVersion: 1, ID: "order-test-v1", Senders: []string{"FAKEBK"}, EventType: "spend", Rail: &rail,
		FundingSource: "credit_card", Priority: 1, Status: "candidate", Origin: "generated",
		Pattern: `^Rs (?<a>[0-9,.]+) card (?<b>[0-9]{4}) on (?<c>[0-9A-Za-z\-]+) limit (?<d>[0-9,.]+)$`,
		Fields:  []byte(`{"amount":{"group":"a"},"card_last4":{"group":"b"},"txn_date":{"group":"c","format":"dd-MMM-yy"},"available_limit":{"group":"d"}}`)}
	for _, c := range []struct{ name, fields, sample, want string }{
		{"T01 two unknown fields", `{"zz":{"group":"a"},"aa":{"group":"b"}}`, "", `T01: unknown field "aa"`},
		{"T04 two groups missing", `{"txn_date":{"group":"y","format":"dd"},"amount":{"group":"x"}}`, "", `T04: field "amount" uses group "x", which is not in the pattern`},
		{"T06 two fields not allowed", `{"voucher_code":{"group":"a"},"points":{"group":"b"},"due_date":{"group":"c","format":"dd-MMM-yy"},"total_due":{"group":"d"}}`, "",
			`T06: field "due_date" is not allowed for event type spend`},
		{"T08 two bad formats", `{"amount":{"group":"a"},"card_last4":{"group":"b"},"txn_time":{"group":"c","format":"::"},"txn_date":{"group":"d","format":"--"}}`, "", `T08: field "txn_date": `},
		{"T10 two values not from a placeholder", "", "Rs 12.50 card 123{NUM} on {DATE:dd-MMM-yy} limit 98.00", ""},
		{"T10 two swapped values", "", "Rs {BAL} card {CARD4} on {DATE:dd-MMM-yy} limit {AMT}", `T10: sample set A: field "amount" captured {BAL}, which does not fit it`},
	} {
		x := base
		if c.fields != "" {
			x.Fields = []byte(c.fields)
		}
		x.ScrubbedSample = c.sample
		first := Validate(x)
		if first == nil || len(first.Error()) < len(c.want) || first.Error()[:len(c.want)] != c.want {
			t.Errorf("%s: %v, want %s", c.name, first, c.want)
			continue
		}
		for range 100 {
			if again := Validate(x); again.Error() != first.Error() {
				t.Errorf("%s: %v, then %v", c.name, first, again)
				break
			}
		}
	}
}
