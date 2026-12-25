package templates

import (
	"fmt"
	"math/rand"
	"strconv"
	"strings"
	"testing"
	"time"
)

// Money, date and time arithmetic of template-format.md sections 7.1 to 7.3.
// All values are synthetic.

var istZone = time.FixedZone("IST", 5*3600+1800)

// convertRaw runs convert on raw standing alone in the text.
func convertRaw(ft fieldType, f FieldSpec, raw string) (any, bool, bool) {
	return convert(ft, f, raw, 0, len(raw), time.Date(2026, 12, 15, 12, 0, 0, 0, istZone))
}

func TestAmountConversion(t *testing.T) {
	cases := []struct {
		raw  string
		want int64 // paise; -1 = conversion failure
	}{
		{"0", 0},
		{"5", 500},
		{"500", 50000},
		{"500.5", 50050}, // one fraction digit means tens
		{"500.50", 50050},
		{"500.05", 50005},
		{"0.5", 50},
		{"0.01", 1},
		{"1,234.56", 123456},
		{"1,23,456.78", 12345678}, // Indian grouping
		{"123,456.78", 12345678},  // western grouping
		{"7,00,000.00", 70000000}, // sample set B balance
		{"98,765.43", 9876543},    // sample set A balance
		{"12,34,56,789", 123456789 * 100},
		{"9999999999999", 999999999999900},    // 13 digits before the point: allowed
		{"9999999999999.99", 999999999999999}, // largest amount
		{"99,99,99,99,99,999.99", 999999999999999},
		{"10000000000000", -1}, // 14 digits
		{"1,00,00,00,00,00,000", -1},
		{"1.234", -1}, // three fraction digits
		{".5", -1},
		{"5.", -1},
		{"1,2", -1},      // group of one
		{"1,2345", -1},   // group of four
		{"1234,567", -1}, // leading group of four
		{",500", -1},
		{"500,", -1},
		{"5 00", -1},
		{"-500", -1},
		{"+500", -1},
		{"５００", -1}, // full-width digits are not ASCII
		{"१००", -1}, // Devanagari digits
		{"", -1},
	}
	for _, c := range cases {
		v, present, ok := convertRaw(tAmount, FieldSpec{}, c.raw)
		if c.want < 0 {
			if ok && present {
				t.Errorf("amount %q converted to %v, want failure", c.raw, v)
			}
			continue
		}
		if !ok || !present || v != c.want {
			t.Errorf("amount %q = %v (present %v ok %v), want %d", c.raw, v, present, ok, c.want)
		}
	}
}

// groupIndian writes n with Indian digit grouping (last three, then pairs).
func groupIndian(n int64) string {
	s := strconv.FormatInt(n, 10)
	if len(s) <= 3 {
		return s
	}
	head, tail := s[:len(s)-3], s[len(s)-3:]
	var parts []string
	for len(head) > 2 {
		parts = append([]string{head[len(head)-2:]}, parts...)
		head = head[:len(head)-2]
	}
	parts = append([]string{head}, parts...)
	return strings.Join(parts, ",") + "," + tail
}

// groupWestern writes n with groups of three.
func groupWestern(n int64) string {
	s := strconv.FormatInt(n, 10)
	var parts []string
	for len(s) > 3 {
		parts = append([]string{s[len(s)-3:]}, parts...)
		s = s[:len(s)-3]
	}
	return strings.Join(append([]string{s}, parts...), ",")
}

// TestAmountConversionRoundTrip is a property test: any amount in paise up to
// 13 rupee digits, written plain, Indian-grouped or western-grouped, with
// zero, one or two fraction digits, converts back to the same paise.
func TestAmountConversionRoundTrip(t *testing.T) {
	rng := rand.New(rand.NewSource(20261223))
	for i := 0; i < 5000; i++ {
		digits := 1 + rng.Intn(13)
		rupees := rng.Int63n(pow10(digits))
		paise := int64(rng.Intn(100))
		var frac string
		switch rng.Intn(3) {
		case 0:
			paise = 0
		case 1:
			paise = paise / 10 * 10
			frac = "." + strconv.Itoa(int(paise/10))
		default:
			frac = fmt.Sprintf(".%02d", paise)
		}
		want := rupees*100 + paise
		for _, whole := range []string{strconv.FormatInt(rupees, 10), groupIndian(rupees), groupWestern(rupees)} {
			raw := whole + frac
			v, present, ok := convertRaw(tAmount, FieldSpec{}, raw)
			if !ok || !present || v != want {
				t.Fatalf("amount %q = %v (ok %v), want %d", raw, v, ok, want)
			}
		}
	}
}

func pow10(n int) int64 {
	p := int64(1)
	for i := 0; i < n; i++ {
		p *= 10
	}
	return p
}

func TestIntegerAndIdentifierConversion(t *testing.T) {
	cases := []struct {
		ft   fieldType
		raw  string
		want any // nil = failure
	}{
		{tInteger, "0", int64(0)},
		{tInteger, "2,400", int64(2400)},
		{tInteger, "1,00,000", int64(100000)},
		{tInteger, "999999999999999", int64(999999999999999)}, // 15 digits
		{tInteger, "1000000000000000", nil},                   // 16 digits
		{tInteger, "12.5", nil},
		{tInteger, "", nil},
		{tLast4, "4321", "4321"},
		{tLast4, "0007", "0007"}, // leading zeros are kept: it is a string
		{tLast4, "432", nil},
		{tLast4, "54321", "4321"},    // a longer printed ending gives its last 4
		{tLast4, "12345678", "5678"}, // 8 digits is the longest run read as a card ending
		{tLast4, "123456789", nil},
		{tLast4, "43a1", nil},
		{tAccountSuffix, "778", "778"},
		{tAccountSuffix, "556677", "556677"},
		{tAccountSuffix, "77", nil},
		{tAccountSuffix, "5566778", "6778"}, // 7 digits or more: the last 4
		{tAccountSuffix, "00015566", "5566"},
		{tAccountSuffix, "123456789012345678", "5678"}, // 18 digits
		{tAccountSuffix, "1234567890123456789", nil},
		{tAccountSuffix, "55a6", nil},
		{tRef, "AB12", "AB12"},
		{tRef, "abc", nil},
		{tRef, strings.Repeat("Z", 40), strings.Repeat("Z", 40)},
		{tRef, strings.Repeat("Z", 41), nil},
		{tRef, "AB-12", nil},
		{tVPA, "Sample.Payee-2@OkSbi", "sample.payee-2@oksbi"},
		{tVPA, "merchant01@ybl", "merchant01@ybl"},
		{tVPA, "@ybl", nil},
		{tVPA, "a@1bank", nil},
		{tVPA, "a@b", nil},
		{tCurrency, "Rs", "INR"},
		{tCurrency, "RS.", "INR"},
		{tCurrency, "inr", "INR"},
		{tCurrency, "₹", "INR"},
		{tCurrency, "usd", "USD"},
		{tCurrency, "$", "USD"},
		{tCurrency, "US$", "USD"},
		{tCurrency, "€", "EUR"},
		{tCurrency, "£", "GBP"},
		{tCurrency, "¥", nil}, // two currencies
		{tCurrency, "S$", nil},
		{tCurrency, "US", nil},
		{tCurrency, "Rs/", nil},
	}
	for _, c := range cases {
		v, present, ok := convertRaw(c.ft, FieldSpec{}, c.raw)
		if c.want == nil {
			if ok && present {
				t.Errorf("type %d %q converted to %v, want failure", c.ft, c.raw, v)
			}
			continue
		}
		if !ok || !present || v != c.want {
			t.Errorf("type %d %q = %v (present %v ok %v), want %v", c.ft, c.raw, v, present, ok, c.want)
		}
	}
}

func TestTextConversion(t *testing.T) {
	if _, present, ok := convertRaw(tText, FieldSpec{}, "   "); !ok || present {
		t.Errorf("blank text must be absent, not a failure: present=%v ok=%v", present, ok)
	}
	if v, _, ok := convertRaw(tText, FieldSpec{}, "  ACME STORE "); !ok || v != "ACME STORE" {
		t.Errorf("trimmed text = %v", v)
	}
	// 120 code points pass, 121 fail; counted in code points, not bytes.
	if _, _, ok := convertRaw(tText, FieldSpec{}, strings.Repeat("é", 120)); !ok {
		t.Error("120 code points should pass")
	}
	if _, _, ok := convertRaw(tText, FieldSpec{}, strings.Repeat("é", 121)); ok {
		t.Error("121 code points should fail")
	}
	// Only U+0020 is trimmed.
	if v, _, _ := convertRaw(tText, FieldSpec{}, "\tACME"); v != "\tACME" {
		t.Errorf("tab trimmed: %q", v)
	}
}

// TestDigitIsolation checks the rule that keeps a value from being cut out of
// a longer number (the literal-presence rule of section 8.4 depends on it).
func TestDigitIsolationContexts(t *testing.T) {
	cases := []struct {
		text, span string
		at         int // byte offset of span in text
		want       bool
	}{
		{"Rs.500 spent", "500", 3, true},
		{"Rs.5000 spent", "500", 3, false},    // digit after
		{"Rs.5000 spent", "000", 4, false},    // digit before
		{"Rs.1,500.75 x", "500.75", 5, false}, // ',' preceded by a digit
		{"Rs.1,500.75 x", "1,500", 3, false},  // '.' followed by a digit
		{"Rs.1,500. x", "1,500", 3, true},     // '.' followed by a space
		{"x,500 y", "500", 2, true},           // ',' preceded by a letter
		{"₹500 spent", "500", len("₹"), true},
		{"500", "500", 0, true},
		{"१500", "500", len("१"), true}, // a non-ASCII digit does not count
		{"XX4321.", "4321", 2, true},
		{"XX43210", "4321", 2, false},
	}
	for _, c := range cases {
		if c.text[c.at:c.at+len(c.span)] != c.span {
			t.Fatalf("bad case %+v", c)
		}
		if got := digitIsolated(c.text, c.at, c.at+len(c.span)); got != c.want {
			t.Errorf("%q span %q: got %v, want %v", c.text, c.span, got, c.want)
		}
	}
}

// TestDigitIsolationProperty: for random digit strings of length >= 2, any
// proper sub-span that does not cover the whole run is never isolated, so a
// template can never take part of a number as the value.
func TestDigitIsolationProperty(t *testing.T) {
	rng := rand.New(rand.NewSource(7))
	for i := 0; i < 2000; i++ {
		n := 2 + rng.Intn(10)
		var b strings.Builder
		for j := 0; j < n; j++ {
			b.WriteByte(byte('0' + rng.Intn(10)))
		}
		num := b.String()
		text := "Rs." + num + " spent"
		start := 3 + rng.Intn(n)
		end := start + 1 + rng.Intn(3+n-start)
		if end > 3+n {
			end = 3 + n
		}
		whole := start == 3 && end == 3+n
		if got := digitIsolated(text, start, end); got != whole {
			t.Fatalf("%q span [%d,%d) isolated=%v, want %v", text, start, end, got, whole)
		}
	}
}

// TestMatchNeverInventsAmounts is a property test of the literal-presence
// rule for template matches: every matched amount re-rendered as text with
// the same fraction digits occurs in the SMS, digit-isolated.
func TestMatchNeverInventsAmounts(t *testing.T) {
	tpl := spend()
	tpl.Status = "active"
	rng := rand.New(rand.NewSource(99))
	recv := time.Date(2026, 12, 21, 10, 0, 0, 0, istZone)
	for i := 0; i < 1000; i++ {
		rupees := rng.Int63n(10_000_000)
		amt := groupIndian(rupees)
		if rng.Intn(2) == 0 {
			amt += fmt.Sprintf(".%02d", rng.Intn(100))
		}
		card := fmt.Sprintf("%04d", rng.Intn(10000))
		body := "Spent Rs." + amt + " on card XX" + card + " ok"
		out := Match(MatchInput{Templates: []Template{tpl}, Mode: ModeNew, Sender: "UNITBK", Body: body, ReceivedAt: recv})
		if !out.Matched {
			t.Fatalf("%q did not match: %+v", body, out.Attempts)
		}
		got := out.Result.Fields["amount"].(int64)
		v, _, _ := convertRaw(tAmount, FieldSpec{}, amt)
		if got != v {
			t.Fatalf("%q amount %d, want %d", body, got, v)
		}
		if out.Result.Fields["card_last4"] != card || !strings.Contains(body, "XX"+card+" ") {
			t.Fatalf("%q card %v", body, out.Result.Fields["card_last4"])
		}
	}
}

func TestDateExistsLeapYears(t *testing.T) {
	cases := []struct {
		y, m, d int
		want    bool
	}{
		{2024, 2, 29, true},
		{2025, 2, 29, false},
		{2026, 2, 29, false},
		{2028, 2, 29, true},
		{2000, 2, 29, true},  // divisible by 400
		{2100, 2, 29, false}, // divisible by 100, not 400
		{1900, 2, 29, false},
		{2026, 2, 28, true},
		{2026, 4, 30, true},
		{2026, 4, 31, false},
		{2026, 6, 31, false},
		{2026, 9, 31, false},
		{2026, 11, 31, false},
		{2026, 1, 31, true},
		{2026, 12, 31, true},
		{2026, 13, 1, false},
		{2026, 0, 1, false},
		{2026, 1, 0, false},
		{2026, 1, 32, false},
	}
	for _, c := range cases {
		if got := dateExists(c.y, c.m, c.d); got != c.want {
			t.Errorf("%04d-%02d-%02d exists = %v, want %v", c.y, c.m, c.d, got, c.want)
		}
	}
}

func TestDateParsingMonthEndsAndLeapDays(t *testing.T) {
	recv := time.Date(2026, 12, 21, 14, 0, 0, 0, istZone)
	cases := []struct{ format, raw, want string }{
		{"dd-MM-yyyy", "29-02-2024", "2024-02-29"},
		{"dd-MM-yyyy", "29-02-2100", ""},
		{"dd-MM-yyyy", "29-02-2000", "2000-02-29"},
		{"dd-MM-yy", "29-02-28", "2028-02-29"},
		{"dd-MM-yy", "29-02-27", ""},
		{"dd-MM-yy", "31-12-99", "2099-12-31"},
		{"dd-MM-yy", "01-01-00", "2000-01-01"},
		{"d/M/yyyy", "31/1/2026", "2026-01-31"},
		{"d/M/yyyy", "30/11/2026", "2026-11-30"},
		{"d/M/yyyy", "31/11/2026", ""},
		{"d/M/yyyy", "1/12/2026", "2026-12-01"},
		{"dd MMM yyyy", "28 FEB 2026", "2026-02-28"},
		{"dd MMMM yyyy", "30 september 2026", "2026-09-30"},
		{"dd MMMM yyyy", "31 September 2026", ""},
		{"dd-MM-yyyy", "00-01-2026", ""},
		{"dd-MM-yyyy", "01-00-2026", ""},
		{"dd-MM-yyyy", "32-01-2026", ""},
		{"dd-MM-yyyy", "01-13-2026", ""},
		{"dd-MM-yyyy", "01-01-26", ""}, // yyyy needs four digits
		{"dd-MM-yyyy", "", ""},
		{"dd/MM/yyyy", "01-01-2026", ""}, // wrong literal
		{"dd-MMM-yy", "01-Foo-26", ""},
	}
	for _, c := range cases {
		got, ok := parseDate(c.format, c.raw, recv)
		if c.want == "" {
			if ok {
				t.Errorf("%s %q should fail, got %s", c.format, c.raw, got)
			}
			continue
		}
		if !ok || got != c.want {
			t.Errorf("%s %q = %q (%v), want %s", c.format, c.raw, got, ok, c.want)
		}
	}
}

// TestYearInferenceUsesIndiaDate: the reference date is the calendar date of
// received_at in India Standard Time, whatever offset received_at carries.
// 2026-07-02T19:00:00Z is 2026-07-03 00:30 IST. From 3 July, 1 January 2027 is
// 182 days ahead and 1 January 2026 is 183 days back, so the answer is 2027;
// a UTC reference (2 July: 182 back, 183 ahead) would give 2026.
func TestYearInferenceUsesIndiaDate(t *testing.T) {
	instant := time.Date(2026, 7, 2, 19, 0, 0, 0, time.UTC)
	for _, loc := range []*time.Location{time.UTC, istZone, time.FixedZone("PST", -8*3600), time.FixedZone("NPT", 5*3600+45*60)} {
		got, ok := parseDate("dd-MMM", "01-Jan", instant.In(loc))
		if !ok || got != "2027-01-01" {
			t.Errorf("received_at in %s: got %q (%v), want 2027-01-01", loc, got, ok)
		}
	}
	// One minute before IST midnight the reference is 2 July: 2026 wins.
	before := time.Date(2026, 7, 2, 18, 29, 0, 0, time.UTC)
	if got, ok := parseDate("dd-MMM", "01-Jan", before); !ok || got != "2026-01-01" {
		t.Errorf("before IST midnight: got %q (%v), want 2026-01-01", got, ok)
	}
}

// TestYearInferenceAcrossNewYear: a statement on 31 Dec read on 1 Jan IST is
// last year's, a due date of 5 Jan read on 30 Dec is next year's, and 29 Feb
// resolves to the nearest leap year within one year.
func TestYearInferenceAcrossNewYear(t *testing.T) {
	cases := []struct {
		recv      time.Time
		raw, want string
	}{
		{time.Date(2026, 12, 31, 18, 45, 0, 0, time.UTC), "31-Dec", "2026-12-31"}, // 1 Jan 2027 00:15 IST
		{time.Date(2026, 12, 31, 18, 45, 0, 0, time.UTC), "01-Jan", "2027-01-01"},
		{time.Date(2026, 12, 30, 10, 0, 0, 0, istZone), "05-Jan", "2027-01-05"},
		{time.Date(2027, 1, 2, 10, 0, 0, 0, istZone), "28-Dec", "2026-12-28"},
		{time.Date(2027, 6, 1, 10, 0, 0, 0, istZone), "29-Feb", "2028-02-29"},
		{time.Date(2029, 1, 10, 10, 0, 0, 0, istZone), "29-Feb", "2028-02-29"},
		{time.Date(2028, 2, 28, 19, 0, 0, 0, time.UTC), "29-Feb", "2028-02-29"}, // 29 Feb 00:30 IST
		{time.Date(2030, 6, 1, 10, 0, 0, 0, istZone), "29-Feb", ""},             // 2029..2031 none leap
	}
	for _, c := range cases {
		got, ok := parseDate("dd-MMM", c.raw, c.recv)
		if c.want == "" {
			if ok {
				t.Errorf("%s at %s: got %s, want failure", c.raw, c.recv, got)
			}
			continue
		}
		if !ok || got != c.want {
			t.Errorf("%s at %s: got %q (%v), want %s", c.raw, c.recv, got, ok, c.want)
		}
	}
}

// TestRenderParseDateRoundTrip: every day of a leap and a common year,
// rendered with each format and parsed back, gives the same date.
func TestRenderParseDateRoundTrip(t *testing.T) {
	formats := []string{"dd-MM-yyyy", "d/M/yyyy", "dd-MMM-yy", "dd MON yyyy", "dd-mon-yy", "d MMMM yyyy",
		"MONTH d, yyyy", "yyyy-MM-dd", "MM/dd/yy", "dd.MM.yyyy", "d MMM'yy"}
	for _, f := range formats {
		for d := time.Date(2027, 1, 1, 0, 0, 0, 0, time.UTC); d.Year() <= 2028; d = d.AddDate(0, 0, 1) {
			s, err := renderDate(f, d)
			if err != nil {
				t.Fatalf("render %s: %v", f, err)
			}
			got, ok := parseDate(f, s, time.Date(2027, 6, 1, 0, 0, 0, 0, istZone))
			if want := d.Format("2006-01-02"); !ok || got != want {
				t.Fatalf("format %s: %q parsed to %q (%v), want %s", f, s, got, ok, want)
			}
		}
	}
	if _, err := renderDate("dd-dd", time.Now()); err == nil {
		t.Error("renderDate accepted an invalid format")
	}
}

func TestTimeParsingBoundaries(t *testing.T) {
	cases := []struct{ format, raw, want string }{
		{"HH:mm", "00:00", "00:00:00"},
		{"HH:mm:ss", "23:59:59", "23:59:59"},
		{"HH:mm:ss", "24:00:00", ""},
		{"HH:mm:ss", "23:60:00", ""},
		{"HH:mm:ss", "23:59:60", ""},
		{"H:mm", "7:05", "07:05:00"},
		{"H:mm", "17:05", "17:05:00"},
		{"hh:mm a", "12:00 AM", "00:00:00"}, // midnight
		{"hh:mm a", "12:00 PM", "12:00:00"}, // noon
		{"hh:mm a", "12:30 am", "00:30:00"},
		{"hh:mm a", "01:15 pm", "13:15:00"},
		{"hh:mm a", "11:59 PM", "23:59:00"},
		{"hh:mm a", "00:30 AM", ""},
		{"hh:mm a", "13:00 PM", ""},
		{"hh:mm a", "10:00 XM", ""},
		{"h:mm a", "9:05 AM", "09:05:00"},
		{"h.mm a", "9.05 PM", "21:05:00"},
		{"HH:mm", "1:05", ""},
		{"HH:mm", "10:05 ", ""},
		{"HH:mm", "", ""},
	}
	for _, c := range cases {
		got, ok := parseTime(c.format, c.raw)
		if c.want == "" {
			if ok {
				t.Errorf("%s %q should fail, got %s", c.format, c.raw, got)
			}
			continue
		}
		if !ok || got != c.want {
			t.Errorf("%s %q = %q (%v), want %s", c.format, c.raw, got, ok, c.want)
		}
	}
}

// TestRenderParseTimeRoundTrip: every minute of a day survives render then
// parse with 12- and 24-hour formats.
func TestRenderParseTimeRoundTrip(t *testing.T) {
	formats := []string{"HH:mm:ss", "H:mm", "hh:mm a", "h:mm:ss a", "HH.mm", "hh.mm.ss a"}
	base := time.Date(2026, 12, 15, 0, 0, 0, 0, istZone)
	for _, f := range formats {
		hasSec := strings.Contains(f, "ss")
		for m := 0; m < 24*60; m++ {
			at := base.Add(time.Duration(m)*time.Minute + 7*time.Second)
			s, err := renderTime(f, at)
			if err != nil {
				t.Fatal(err)
			}
			got, ok := parseTime(f, s)
			want := at.Format("15:04:05")
			if !hasSec {
				want = at.Format("15:04") + ":00"
			}
			if !ok || got != want {
				t.Fatalf("format %s: %q parsed to %q (%v), want %s", f, s, got, ok, want)
			}
		}
	}
}
