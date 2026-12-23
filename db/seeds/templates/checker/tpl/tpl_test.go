package tpl

import (
	"path/filepath"
	"runtime"
	"testing"
	"time"
)

func specsDir(t *testing.T) string {
	_, file, _, _ := runtime.Caller(0)
	// checker/tpl -> db/seeds/templates/checker/tpl; repo root is five levels up.
	return filepath.Join(filepath.Dir(file), "..", "..", "..", "..", "..", "docs", "specs")
}

func newValidator(t *testing.T) *Validator {
	v, err := NewValidator(filepath.Join(specsDir(t), "template.schema.json"))
	if err != nil {
		t.Fatalf("load schema: %v", err)
	}
	return v
}

// TestConformance runs the shared fixtures of docs/specs/fixtures/templates,
// so this independent engine is known to agree with the spec.
func TestConformance(t *testing.T) {
	v := newValidator(t)
	n, failures := RunConformanceDir(v, filepath.Join(specsDir(t), "fixtures", "templates"))
	if n == 0 {
		t.Fatal("no conformance fixtures found")
	}
	for _, f := range failures {
		t.Error(f)
	}
}

func TestNormaliseSender(t *testing.T) {
	cases := map[string]string{
		"AD-HDFCBK-S": "HDFCBK", "VM-ICICIT": "ICICIT", "jd-axisbk-t": "AXISBK", " HDFCBK ": "HDFCBK",
		"+919000000001": "", "JM-HDFC-BK": "",
	}
	for in, want := range cases {
		got, ok := NormaliseSender(in)
		if want == "" && ok {
			t.Errorf("%q: got %q, want invalid", in, got)
		}
		if want != "" && got != want {
			t.Errorf("%q: got %q want %q", in, got, want)
		}
	}
}

func TestCanonicalText(t *testing.T) {
	got := CanonicalText("\r\n Spent\u00a0Rs.10 \t\non  card \u2028")
	if got != "Spent Rs.10 on card" {
		t.Errorf("got %q", got)
	}
}

func TestAmountAndIsolation(t *testing.T) {
	for raw, want := range map[string]int64{"1,23,456.78": 12345678, "500.5": 50050, "50": 5000, "123,456.78": 12345678} {
		got, err := ConvertAmount(raw)
		if err != nil || got != want {
			t.Errorf("%s: got %d %v want %d", raw, got, err, want)
		}
	}
	for _, raw := range []string{"1,2", "12345678901234", ".5", "1.234"} {
		if _, err := ConvertAmount(raw); err == nil {
			t.Errorf("%s accepted", raw)
		}
	}
	text := "Rs.1,500.75 and 5000"
	if DigitIsolated(text, 5, 8) { // "500" inside 1,500.75
		t.Error("500 out of 1,500.75 accepted")
	}
	if !DigitIsolated(text, 3, 11) {
		t.Error("whole amount rejected")
	}
}

func TestDates(t *testing.T) {
	recv := time.Date(2026, 12, 30, 10, 0, 0, 0, IST)
	cases := []struct{ format, raw, want string }{
		{"dd-MMM-yy", "05-JAN-27", "2027-01-05"},
		{"ddMMMyy", "13Sep25", "2025-09-13"},
		{"ddMMM", "02JAN", "2027-01-02"},
		{"ddMMM", "27NOV", "2026-11-27"},
		{"dd/MM/yy", "12/12/26", "2026-12-12"},
		{"d MMMM yyyy", "5 December 2026", "2026-12-05"},
	}
	for _, c := range cases {
		got, err := ParseDate(c.format, c.raw, recv)
		if err != nil || got != c.want {
			t.Errorf("%s %s: got %q %v want %q", c.format, c.raw, got, err, c.want)
		}
	}
	if _, err := ParseDate("dd-MM-yyyy", "31-04-2026", recv); err == nil {
		t.Error("31 April accepted")
	}
	if err := ValidateDateFormat("dM-yy"); err == nil {
		t.Error("d followed by M accepted")
	}
}

func TestTimes(t *testing.T) {
	cases := []struct{ format, raw, want string }{
		{"hh:mm:ss a", "05:49:40 PM", "17:49:40"},
		{"hh:mm a", "12:10 am", "00:10:00"},
		{"HH.mm.ss", "06.33.02", "06:33:02"},
		{"HH:mm", "21:37", "21:37:00"},
	}
	for _, c := range cases {
		got, err := ParseTime(c.format, c.raw)
		if err != nil || got != c.want {
			t.Errorf("%s %s: got %q %v want %q", c.format, c.raw, got, err, c.want)
		}
	}
	if err := ValidateTimeFormat("hh:mm"); err == nil {
		t.Error("12-hour without a accepted")
	}
}

func TestDialect(t *testing.T) {
	good := []string{
		`^Spent Rs\.(?<amt>[0-9,]+(?:\.[0-9]{1,2})?) at (?<m>.+?)$`,
		`(?:,[0-9]{2,3})*`,
		`[A-Za-z0-9._\-]+@[A-Za-z]+`,
		`₹ ?(?<a>[0-9]+)`,
	}
	for _, p := range good {
		if _, err := CheckDialect(p); err != nil {
			t.Errorf("%s: %v", p, err)
		}
	}
	bad := []string{
		`\d+`, `(a)`, `(?=a)`, `a{,3}`, `a{`, `(?:[0-9,]+)+`, `[a-]`, `a*+`, `(?i)a`, `a^b`, `(a$)`,
		`(?:(?:a{1,50}){1,50})`, `[a&&b]`, `(?<a_b>x)`, `(?<a>x)(?<a>y)`, `a{01}`,
	}
	for _, p := range bad {
		if _, err := CheckDialect(p); err == nil {
			t.Errorf("%s accepted", p)
		}
	}
}
