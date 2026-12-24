package main

import (
	"strings"
	"testing"
	"time"
)

// Sender normalisation steps 3 to 5 and the endings of template-format.md 7.1
// as changed on 2026-12-25 (P35). Banks, headers and digits are invented.

func TestSenderAnySuffixLetterAndInnerHyphens(t *testing.T) {
	cases := []struct{ raw, want string }{
		{"AD-NWBANK-S", "NWBANK"},
		{"AD-NWBANK-X", "NWBANK"}, // a letter outside S, T, P, G
		{"ad-nwbank-x", "NWBANK"},
		{"vm-tdwtrb-q", "TDWTRB"},
		{" lkshor-g\t", "LKSHOR"},
		{"NWBANK-T", "NWBANK"}, // suffix only, no operator prefix
		{"MRDNBK", "MRDNBK"},
		{"JM-NWB-ANK", "NWBANK"}, // inner hyphen
		{"JM-NWB-ANK-S", "NWBANK"},
		{"NWB-ANK", "NWBANK"},
		{"AD-NWBANK-X-S", "NWBANKX"}, // only one letter is the category
		{"AD-ZZTEST-9", "ZZTEST9"},   // a digit is not a category
		{"NWBANK-", "NWBANK"},        // step 4 removes every remaining hyphen
		{"AD-", "AD"},
		{"", ""}, {"-", ""}, {"-S", ""}, {"A-S", ""}, {"AB-S", ""}, {"AD-S", ""}, {"AD--S", ""},
		{"+919000000001", ""}, {"+91-9000000001", ""}, {"NW BANK", ""}, {"NW_BANK-S", ""},
		{"JD-AAAAAAAAAA-BBBBBBBBBBB-T", ""}, // 21 characters after the hyphen goes
	}
	for _, c := range cases {
		if got := NormalizeSender(c.raw); got != c.want {
			t.Errorf("NormalizeSender(%q) = %q, want %q", c.raw, got, c.want)
		}
	}
}

func TestEndingsAreTheLastFourOfTheWholeIsolatedRun(t *testing.T) {
	cases := []struct{ field, text, raw, want string }{ // want "" = conversion failure
		{"card_last4", "ending 4321.", "4321", "4321"},
		{"card_last4", "ending 54321.", "54321", "4321"},
		{"card_last4", "ending 12345678 ok", "12345678", "5678"},
		{"card_last4", "ending 123456789 ok", "123456789", ""}, // 9 digits
		{"card_last4", "ending 123456789 ok", "12345678", ""},  // a digit follows
		{"card_last4", "ending 54321.", "4321", ""},            // cut from a longer run
		{"card_last4", "ending 432.", "432", ""},
		{"account_suffix", "A/c XX778 debited", "778", "778"},
		{"account_suffix", "A/c XX556677 debited", "556677", "556677"},
		{"account_suffix", "A/c XX5566778 debited", "5566778", "6778"},
		{"account_suffix", "A/c XXXXXXXX00015566 debited", "00015566", "5566"},
		{"account_suffix", "A/c X123456789012345678 debited", "123456789012345678", "5678"},
		{"account_suffix", "A/c X1234567890123456789 debited", "1234567890123456789", ""},
		{"account_suffix", "A/c XX00015566 debited", "5566", ""}, // cut from a longer run
		{"account_suffix", "A/c XX77 debited", "77", ""},
	}
	recv := time.Date(2026, 12, 21, 10, 0, 0, 0, ist)
	for _, c := range cases {
		start := strings.Index(c.text, c.raw)
		if c.raw == "4321" || c.raw == "5566" {
			start = strings.LastIndex(c.text, c.raw)
		}
		got, _, err := Convert(c.field, TemplateField{Group: "g"}, c.text, start, start+len(c.raw), recv)
		if c.want == "" {
			if err == nil {
				t.Errorf("%s %q in %q: got %v, want failure", c.field, c.raw, c.text, got)
			}
			continue
		}
		if err != nil || got != c.want {
			t.Errorf("%s %q in %q: got %v, %v, want %q", c.field, c.raw, c.text, got, err, c.want)
		}
	}
}
