package templates

import (
	"strings"
	"testing"
	"time"
)

// Sender normalisation steps 3 to 5 and the endings of template-format.md 7.1
// as changed on 2026-12-25 (P35). Banks, headers and digits are invented.

func TestSplitSenderAnySuffixLetterAndInnerHyphens(t *testing.T) {
	cases := []struct{ raw, id, category string }{
		{"AD-NWBANK-S", "NWBANK", "S"},
		{"AD-NWBANK-X", "NWBANK", "X"}, // a letter outside S, T, P, G
		{"ad-nwbank-x", "NWBANK", "X"}, // lower case; the category comes back upper case
		{"vm-tdwtrb-q", "TDWTRB", "Q"},
		{" lkshor-g\t", "LKSHOR", "G"},
		{"NWBANK-T", "NWBANK", "T"}, // suffix only, no operator prefix
		{"MRDNBK", "MRDNBK", ""},
		{"VM-MRDNBK", "MRDNBK", ""},
		{"JM-NWB-ANK", "NWBANK", ""}, // inner hyphen
		{"JM-NWB-ANK-S", "NWBANK", "S"},
		{"NWB-ANK", "NWBANK", ""},
		{"AD-N-W-B-A-N-K-P", "NWBANK", "P"},
		{"AD-NWBANK-X-S", "NWBANKX", "S"}, // only one letter is the category
		{"AD-ZZTEST-9", "ZZTEST9", ""},    // a digit is not a category
		{"JD-" + strings.Repeat("A", 10) + "-" + strings.Repeat("B", 10) + "-T", strings.Repeat("A", 10) + strings.Repeat("B", 10), "T"},
	}
	for _, c := range cases {
		id, category, ok := SplitSender(c.raw)
		if !ok || id != c.id || category != c.category {
			t.Errorf("SplitSender(%q) = %q %q %v, want %q %q", c.raw, id, category, ok, c.id, c.category)
		}
		if got, ok := NormalizeSender(c.raw); !ok || got != c.id {
			t.Errorf("NormalizeSender(%q) = %q %v, want %q", c.raw, got, ok, c.id)
		}
	}
	invalid := []string{
		"", " ", "-", "--", "-S", "A", "A-S", "AB-S", "AD-S", "AD--S", "+919000000001", "+91-9000000001",
		"NW BANK", "NW_BANK-S", "AD-NWBÄNK-S",
		"JD-" + strings.Repeat("A", 10) + "-" + strings.Repeat("B", 11) + "-T", // 21 after the hyphen goes
	}
	for _, raw := range invalid {
		if id, category, ok := SplitSender(raw); ok || id != "" || category != "" {
			t.Errorf("SplitSender(%q) = %q %q %v, want invalid", raw, id, category, ok)
		}
	}
	// Step 4 removes every remaining hyphen, wherever it stands.
	for raw, want := range map[string]string{"AD-NWBANK-SS-": "NWBANKSS", "NWBANK-": "NWBANK", "AD-": "AD"} {
		if id, category, ok := SplitSender(raw); !ok || id != want || category != "" {
			t.Errorf("SplitSender(%q) = %q %q %v, want %q", raw, id, category, ok, want)
		}
	}
}

func endingTemplate(field, pattern string) Template {
	t := spend()
	t.Status = "active"
	t.Pattern = pattern
	t.Fields = []byte(`{"amount":{"group":"amt"},"` + field + `":{"group":"end"}}`)
	if field == "account_suffix" {
		t.FundingSource = "bank_account"
	}
	return t
}

func TestEndingsAreTheLastFourOfTheWholeIsolatedRun(t *testing.T) {
	recv := time.Date(2026, 12, 21, 10, 0, 0, 0, time.UTC)
	const amt = `^Rs\.(?<amt>[0-9]+) `
	cases := []struct {
		field, pattern, body string
		want                 string // "" = conversion_failed
	}{
		{"card_last4", amt + `card ending (?<end>[0-9]{4,8})`, "Rs.50 card ending 4321.", "4321"},
		{"card_last4", amt + `card ending (?<end>[0-9]{4,8})`, "Rs.50 card ending 54321.", "4321"},
		{"card_last4", amt + `card ending (?<end>[0-9]{4,8})`, "Rs.50 card ending 12345678 ok", "5678"},
		// Nine digits: the group takes eight and a digit follows, so the run is not isolated.
		{"card_last4", amt + `card ending (?<end>[0-9]{4,8})`, "Rs.50 card ending 123456789 ok", ""},
		// Digits cut from the end of a longer run are refused, even though they are its last four.
		{"card_last4", amt + `card ending [0-9]*?(?<end>[0-9]{4})\.`, "Rs.50 card ending 54321.", ""},
		{"card_last4", amt + `card ending (?<end>[0-9]+)`, "Rs.50 card ending 123456789 ok", ""}, // isolated, but 9 digits
		// An existing 4-digit pattern behaves as before.
		{"card_last4", amt + `card ending (?<end>[0-9]{4})`, "Rs.50 card ending 4321.", "4321"},
		{"card_last4", amt + `card ending (?<end>[0-9]{4})`, "Rs.50 card ending 54321.", ""},
		{"account_suffix", amt + `A/c X+(?<end>[0-9]{3,18})`, "Rs.50 A/c XX778 debited", "778"},
		{"account_suffix", amt + `A/c X+(?<end>[0-9]{3,18})`, "Rs.50 A/c XX556677 debited", "556677"},
		{"account_suffix", amt + `A/c X+(?<end>[0-9]{3,18})`, "Rs.50 A/c XX5566778 debited", "6778"},
		{"account_suffix", amt + `A/c X+(?<end>[0-9]{3,18})`, "Rs.50 A/c XXXXXXXX00015566 debited", "5566"},
		{"account_suffix", amt + `A/c X+(?<end>[0-9]{3,18})`, "Rs.50 A/c X123456789012345678 debited", "5678"},
		{"account_suffix", amt + `A/c X+(?<end>[0-9]{3,18})`, "Rs.50 A/c X1234567890123456789 debited", ""},
		{"account_suffix", amt + `A/c X+[0-9]*?(?<end>[0-9]{4}) `, "Rs.50 A/c XX00015566 debited", ""},
		{"account_suffix", amt + `A/c X+(?<end>[0-9]{3,6})`, "Rs.50 A/c XX00015566 debited", ""},
	}
	for _, c := range cases {
		out := Match(MatchInput{Templates: []Template{endingTemplate(c.field, c.pattern)}, Mode: ModeNew,
			Sender: "AD-UNITBK-X", Body: c.body, ReceivedAt: recv})
		if c.want == "" {
			if out.Matched || len(out.Attempts) != 1 || out.Attempts[0].Outcome != OutcomeConversionFailed {
				t.Errorf("%s %q on %q: %+v, want conversion_failed", c.field, c.pattern, c.body, out.Attempts)
			}
			continue
		}
		if !out.Matched || out.Result.Fields[c.field] != c.want {
			t.Errorf("%s %q on %q: attempts %+v result %+v, want %q", c.field, c.pattern, c.body, out.Attempts, out.Result, c.want)
		}
	}
}
