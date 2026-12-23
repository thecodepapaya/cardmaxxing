package engine

import (
	"encoding/json"
	"errors"
	"testing"
	"time"
)

func TestDialect(t *testing.T) {
	ok := []string{
		`^Rs\.(?<amt>[0-9,]+(?:\.[0-9]{1,2})?) at (?<m>.+?)$`,
		`(?:,[0-9]{2,3})*x`,
		`[A-Za-z0-9._\-]+@[A-Za-z0-9.]+`,
		`₹ ?(?<amt>[0-9]+)`,
		`a{2}b{0,5}?c{3,}`,
		`\{x\}\/`,
		`(?:(?:a{10}){10}){10}`,
	}
	for _, p := range ok {
		if _, err := checkDialect(p); err != nil {
			t.Errorf("%q: unexpected error %v", p, err)
		}
	}
	bad := []string{
		`a\db`, `a\sb`, `(?=x)a`, `(?!x)a`, `(?<=x)a`, `(?<!x)a`, `(?>a)`, `a*+`, `a++`, `a?+`, `a{2}+`,
		`(a)`, `(?i)a`, `(?P<n>a)`, `(?#c)a`, `a{,3}`, `a{`, `a}`, `[a&&b]`, `[[a]]`, `[a-]`, `[^]`,
		`[z-a]`, `a{101}`, `a{1,101}`, `a{01}`, `a{3,2}`, `(?:a+)+`, `(?:a*){2}`, `(?:(?:a{11}){10}){10}`,
		`a^b`, `a$b`, `(?:a$)`, "a\tb", "a\u00a0b", `\1`, `\k<a>`, `(?<a>x)(?<a>y)`, `(?<A>x)`,
		`(?<a_b>x)`, `a)`, `(a`, `\p{L}`, `\x41`, `\Qa\E`,
	}
	for _, p := range bad {
		if _, err := checkDialect(p); err == nil {
			t.Errorf("%q: want dialect error", p)
		}
	}
	names, err := checkDialect(`(?<b>x)(?:(?<a>y))`)
	if err != nil || len(names) != 2 || names[0] != "b" || names[1] != "a" {
		t.Errorf("names = %v, %v", names, err)
	}
}

func TestConvertAmount(t *testing.T) {
	cases := map[string]int64{"1,23,456.78": 12345678, "500.5": 50050, "50": 5000, "123,456.78": 12345678, "0.05": 5}
	for raw, want := range cases {
		if got, ok := convertAmount(raw); !ok || got != want {
			t.Errorf("%s: got %d %v, want %d", raw, got, ok, want)
		}
	}
	for _, raw := range []string{"1,2", "1.234", ",100", "12345678901234", "1..2", ""} {
		if _, ok := convertAmount(raw); ok {
			t.Errorf("%s: want failure", raw)
		}
	}
}

func TestDigitIsolation(t *testing.T) {
	text := "Rs.1,500.75 and 5000 x"
	if digitIsolated(text, 3, 4) { // "1" out of "1,500.75"
		t.Error("1 of 1,500.75 should not be isolated")
	}
	if !digitIsolated(text, 3, 11) {
		t.Error("1,500.75 should be isolated")
	}
	if digitIsolated(text, 16, 19) {
		t.Error("500 of 5000 should not be isolated")
	}
	if !digitIsolated("end 42.", 4, 6) {
		t.Error("trailing period not followed by a digit should be fine")
	}
}

func TestDates(t *testing.T) {
	recv := time.Date(2026, 12, 28, 10, 0, 0, 0, ist)
	cases := []struct{ format, raw, want string }{
		{"dd-MMM", "05-Jan", "2027-01-05"},
		{"dd-MMM", "20-dec", "2026-12-20"},
		{"d/M/yy", "5/1/27", "2027-01-05"},
		{"d MONTH yyyy", "29 FEBRUARY 2028", "2028-02-29"},
		{"MMMM d, yyyy", "March 3, 2026", "2026-03-03"},
		{"dd.MM.yyyy", "31.12.2026", "2026-12-31"},
	}
	for _, c := range cases {
		toks, err := parseDateFormat(c.format)
		if err != nil {
			t.Fatalf("%s: %v", c.format, err)
		}
		if got, ok := parseDate(c.raw, toks, recv); !ok || got != c.want {
			t.Errorf("%s %s: got %q %v, want %s", c.format, c.raw, got, ok, c.want)
		}
	}
	toks, _ := parseDateFormat("dd-MM-yyyy")
	for _, raw := range []string{"31-04-2026", "29-02-2026", "1-02-2026", "01-02-2026x"} {
		if _, ok := parseDate(raw, toks, recv); ok {
			t.Errorf("%s: want failure", raw)
		}
	}
	for _, f := range []string{"dd-MM-yy-yy", "dMM", "MM-yyyy", "dd-dd-MM", "q-dd-MM", "dd-MM-y"} {
		if _, err := parseDateFormat(f); err == nil {
			t.Errorf("format %q: want error", f)
		}
	}
	// Year inference tie: equal distance picks the earlier date.
	toks, _ = parseDateFormat("dd-MM")
	tie := time.Date(2027, 7, 2, 12, 0, 0, 0, ist) // 2027-01-01 is 182 days back, 2028-01-01 is 183 ahead
	if got, _ := parseDate("01-01", toks, tie); got != "2027-01-01" {
		t.Errorf("tie inference got %s", got)
	}
}

func TestTimes(t *testing.T) {
	cases := []struct{ format, raw, want string }{
		{"HH:mm:ss", "14:32:05", "14:32:05"},
		{"hh:mm a", "12:05 AM", "00:05:00"},
		{"hh:mm a", "12:05 pm", "12:05:00"},
		{"h.mm a", "9.41 PM", "21:41:00"},
		{"H:mm", "7:03", "07:03:00"},
	}
	for _, c := range cases {
		toks, err := parseTimeFormat(c.format)
		if err != nil {
			t.Fatalf("%s: %v", c.format, err)
		}
		if got, ok := parseTime(c.raw, toks); !ok || got != c.want {
			t.Errorf("%s %s: got %q %v, want %s", c.format, c.raw, got, ok, c.want)
		}
	}
	for _, f := range []string{"hh:mm", "HH:mm a", "HH", "Hmm", "HH:mm:ss:ss"} {
		if _, err := parseTimeFormat(f); err == nil {
			t.Errorf("format %q: want error", f)
		}
	}
}

func TestNormalizeSender(t *testing.T) {
	cases := map[string]string{"AD-HDFCBK-S": "HDFCBK", "VM-ICICIT": "ICICIT", "jd-axisbk-t": "AXISBK", " HDFCBK ": "HDFCBK"}
	for in, want := range cases {
		if got, ok := NormalizeSender(in); !ok || got != want {
			t.Errorf("%q: got %q %v, want %q", in, got, ok, want)
		}
	}
	if _, ok := NormalizeSender("+919000000001"); ok {
		t.Error("phone number sender should be invalid")
	}
}

func TestCanonicalText(t *testing.T) {
	if got := CanonicalText("\r\n  Rs.5\u00a0\u00a0spent\t\non X  "); got != "Rs.5 spent on X" {
		t.Errorf("got %q", got)
	}
}

func TestRehydrate(t *testing.T) {
	got, err := Rehydrate("On {DATE:d MONTH yy} at {TIME:H.mm} paid {AMT} to {NAME} {UNKNOWN}", SampleSets[1])
	if err != nil {
		t.Fatal(err)
	}
	want := "On 28 JANUARY 27 at 21.47 paid 50 to Sample Person {UNKNOWN}"
	if got != want {
		t.Errorf("got %q, want %q", got, want)
	}
	if _, err := Rehydrate("on {DATE}", SampleSets[0]); err == nil {
		t.Error("DATE without format should fail")
	}
}

func TestValidateGeneratedCopiedLiteral(t *testing.T) {
	// The pattern copied set A's merchant as a literal around the capture, so
	// the captured span does not line up with the placeholder.
	rail := "card"
	tpl := Template{
		FormatVersion: 1, ID: "gen-0123456789abcdef", Version: 1, Senders: []string{"ABCBNK"},
		EventType: "spend", Rail: &rail, FundingSource: "credit_card",
		Pattern:        `^Rs\.(?<amt>[0-9,]+(?:\.[0-9]{1,2})?) at (?<m>.+?) STORE on card XX(?<card>[0-9]{4})`,
		Fields:         json.RawMessage(`{"amount":{"group":"amt"},"merchant":{"group":"m"},"card_last4":{"group":"card"}}`),
		Priority:       90, Status: "candidate", Origin: "generated",
		ScrubbedSample: "Rs.{AMT} at {MERCHANT} on card XX{CARD4}",
	}
	var re *RuleError
	if err := Validate(tpl); !errors.As(err, &re) || re.Code != "T10" {
		t.Fatalf("want T10, got %v", err)
	}
	tpl.Pattern = `^Rs\.(?<amt>[0-9,]+(?:\.[0-9]{1,2})?) at (?<m>.+?) on card XX(?<card>[0-9]{4})`
	if err := Validate(tpl); err != nil {
		t.Fatalf("want valid, got %v", err)
	}
	// A date captured with the wrong day/month order fails on the sample values.
	tpl.Pattern = `^Rs\.(?<amt>[0-9,]+(?:\.[0-9]{1,2})?) on (?<d>[0-9]{2}/[0-9]{2}) card XX(?<card>[0-9]{4})`
	tpl.Fields = json.RawMessage(`{"amount":{"group":"amt"},"txn_date":{"group":"d","format":"MM/dd"},"card_last4":{"group":"card"}}`)
	tpl.ScrubbedSample = "Rs.{AMT} on {DATE:dd/MM} card XX{CARD4}"
	if err := Validate(tpl); !errors.As(err, &re) || re.Code != "T10" {
		t.Fatalf("want T10 for swapped date format, got %v", err)
	}
}
