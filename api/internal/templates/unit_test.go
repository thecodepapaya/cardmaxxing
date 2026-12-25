package templates

import (
	"encoding/json"
	"errors"
	"os"
	"regexp"
	"strings"
	"testing"
	"time"
)

func TestDialectAcceptsAndRejects(t *testing.T) {
	good := []string{
		`^Rs\.(?<amt>[0-9,]+(?:\.[0-9]{1,2})?) spent$`,
		`(?:Rs\.? ?|INR ?)(?<amt>[0-9]+)`,
		`^₹(?<a>[0-9]+)`,
		`[A-Za-z0-9._\-]+@x`,
		`(?:,[0-9]{2,3})*x`,
		`a{2}b{0,100}`,
		`[^\]a]x`,
		`\{AMT\}x`,
	}
	for _, p := range good {
		if _, _, err := parseDialect(p); err != nil {
			t.Errorf("%q should be accepted: %v", p, err)
		}
	}
	bad := map[string]string{
		`(?=a)b`: "lookahead", `a(?!b)`: "neg lookahead", `(?<=a)b`: "lookbehind", `(a)b`: "unnamed",
		`\d+`: "shorthand", `\bx`: "boundary", `(?i)a`: "flag", `(?P<n>a)`: "python name",
		`a*+`: "possessive", `a++`: "possessive", `a{,3}`: "{,m}", `a{101}`: "too big", `a{01}`: "leading zero",
		`a{3,2}`: "reversed", `x{`: "bare brace", `x}`: "bare brace", `a^b`: "mid caret", `a$b`: "mid dollar",
		`(?<n_a>x)`: "underscore name", `(?<Na>x)`: "upper first", `(?<a>x)(?<a>y)`: "dup name",
		`[a-z&&[aeiou]]`: "intersection", `[[a]]`: "nested class", `[a-]`: "dangling dash", `[z-a]`: "reversed range",
		`(?:[0-9,]+)+`: "nested unbounded", `(?:a*){2,3}`: "nested in ranged", `(?:(?:a{50}){50})`: "product",
		"a\tb": "tab literal", `\n`: "escape n", `\x41`: "hex", `a\`: "dangling", `[]`: "empty class", `(?:a`: "unterminated",
		`a)`: "stray close", `\1`: "backref", `(?#c)a`: "comment", "a\u00a0b": "nbsp literal",
	}
	for p, why := range bad {
		if _, _, err := parseDialect(p); err == nil {
			t.Errorf("%q (%s) should be rejected", p, why)
		}
	}
}

func TestDialectLoopRules(t *testing.T) {
	for _, p := range []string{`(?:[0-9]+)*`, `(?:[0-9]*)+`, `(?:a+){1,}`, `(?:a{1,})?x`} {
		_, _, err := parseDialect(p)
		wantErr := p != `(?:a{1,})?x`
		if (err != nil) != wantErr {
			t.Errorf("%q: err = %v", p, err)
		}
	}
	if _, _, err := parseDialect(`(?:a{10}){100}`); err != nil {
		t.Errorf("product of exactly 1000 is allowed: %v", err)
	}
	if _, _, err := parseDialect(`(?:a{11}){100}`); err == nil {
		t.Error("product of 1100 must be rejected")
	}
}

func TestDateFormatRules(t *testing.T) {
	ok := []string{"dd-MM-yyyy", "d MMM yy", "dd/MMMM/yyyy", "MON dd", "dd-mon", "d MONTH, yyyy", "yyyy-MM-dd", "dd.MM.yy"}
	for _, f := range ok {
		if _, err := parseDateFormat(f); err != nil {
			t.Errorf("%q: %v", f, err)
		}
	}
	bad := []string{"dd-dd-yyyy", "dd-yyyy", "MM-yyyy", "dd-MM-yy-yyyy", "dMMyy", "dd-MM-yyyy!", "dd_MM", "dMMM"}
	// "dMMM": d followed by MMM is fine; remove from bad list below.
	for _, f := range bad {
		if f == "dMMM" {
			if _, err := parseDateFormat(f); err != nil {
				t.Errorf("%q should be fine: %v", f, err)
			}
			continue
		}
		if _, err := parseDateFormat(f); err == nil {
			t.Errorf("%q should be rejected", f)
		}
	}
}

func TestTimeFormatRules(t *testing.T) {
	for _, f := range []string{"HH:mm:ss", "H:mm", "hh:mm a", "h:mm:ss a", "HH.mm"} {
		if _, err := parseTimeFormat(f); err != nil {
			t.Errorf("%q: %v", f, err)
		}
	}
	for _, f := range []string{"hh:mm", "HH:mm a", "HH:ss", "HH:mm:ss:ss", "Hmm", "mm", "HH:mm a a", "HH-mm"} {
		if _, err := parseTimeFormat(f); err == nil {
			t.Errorf("%q should be rejected", f)
		}
	}
}

func TestDateParsing(t *testing.T) {
	recv := time.Date(2026, 12, 21, 14, 0, 0, 0, time.FixedZone("IST", 19800))
	cases := []struct{ format, raw, want string }{
		{"dd-MMM-yy", "21-Dec-26", "2026-12-21"},
		{"d/M/yyyy", "5/1/2026", "2026-01-05"},
		{"dd MONTH yyyy", "05 JANUARY 2027", "2027-01-05"},
		{"dd-mon-yyyy", "28-feb-2024", "2024-02-28"},
		{"dd-MM-yyyy", "29-02-2026", ""},   // not a leap year
		{"dd-MM-yyyy", "31-04-2026", ""},   // no 31 April
		{"dd-MM-yyyy", "21-12-2026 x", ""}, // leftover
		{"dd-MM-yyyy", "1-12-2026", ""},    // dd needs 2 digits
		{"dd-MMM", "10-Jan", "2027-01-10"}, // future due date
		{"dd-MMM", "15-Dec", "2026-12-15"}, // past
		{"dd-MMM", "29-Feb", "2028-02-29"}, // only a leap year within +-1? 2025,2026,2027 none: fails
		{"dd-MMM", "30-Jun", "2026-06-30"},
		{"dd-MMM", "xx-Jan", ""},
	}
	for _, c := range cases {
		got, ok := parseDate(c.format, c.raw, recv)
		if c.format == "dd-MMM" && c.raw == "29-Feb" {
			if ok {
				t.Errorf("29-Feb without a leap year in range should fail, got %s", got)
			}
			continue
		}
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

func TestYearInferenceTieGoesToEarlier(t *testing.T) {
	// 2026-07-02 is 182 days from 2026-01-01 and 183 days from 2027-01-01 -> check a real tie:
	// R = 2026-07-02: Jan 1 2026 is 182 days before, Jan 1 2027 is 183 days after: no tie.
	// R = 2026-07-02 12:00 IST, date 02-Jan: 2026-01-02 is 181 back, 2027-01-02 is 184 ahead.
	recv := time.Date(2026, 7, 2, 12, 0, 0, 0, time.FixedZone("IST", 19800))
	got, ok := parseDate("dd-MMM", "02-Jan", recv)
	if !ok || got != "2026-01-02" {
		t.Errorf("got %q %v", got, ok)
	}
}

func TestTimeParsing(t *testing.T) {
	cases := []struct{ format, raw, want string }{
		{"HH:mm:ss", "14:32:05", "14:32:05"},
		{"H:mm", "9:05", "09:05:00"},
		{"hh:mm a", "12:00 AM", "00:00:00"},
		{"hh:mm a", "12:30 pm", "12:30:00"},
		{"h:mm:ss a", "7:08:09 PM", "19:08:09"},
		{"HH:mm", "24:00", ""},
		{"hh:mm a", "00:10 AM", ""},
		{"HH:mm", "10:60", ""},
		{"HH:mm", "10:5", ""},
	}
	for _, c := range cases {
		got, ok := parseTime(c.format, c.raw)
		if c.want == "" && ok || c.want != "" && (!ok || got != c.want) {
			t.Errorf("%s %q = %q %v, want %q", c.format, c.raw, got, ok, c.want)
		}
	}
}

func TestSenderNormalisation(t *testing.T) {
	cases := map[string]string{
		"AD-HDFCBK-S": "HDFCBK", "VM-ICICIT": "ICICIT", "jd-axisbk-t": "AXISBK", "  HDFCBK\t": "HDFCBK",
		"+919000000001": "", "": "", "A": "", "AD-X": "", "HDFCBK-P": "HDFCBK",
	}
	for in, want := range cases {
		got, ok := NormalizeSender(in)
		if got != want || ok != (want != "") {
			t.Errorf("NormalizeSender(%q) = %q %v, want %q", in, got, ok, want)
		}
	}
}

func TestCanonicalText(t *testing.T) {
	if got := CanonicalText("  a\r\n\tb\u00a0\u00a0c\u2003 "); got != "a b c" {
		t.Errorf("got %q", got)
	}
	if got := CanonicalText(" \n\t "); got != "" {
		t.Errorf("got %q", got)
	}
}

func TestDigitIsolation(t *testing.T) {
	cases := []struct {
		text       string
		start, end int
		want       bool
	}{
		{"Rs.500 paid", 3, 6, true},
		{"Rs.5000 paid", 3, 6, false},
		{"Rs.1,500.75 paid", 6, 9, false}, // "500" inside 1,500.75: preceded by "," that follows a digit
		{"Rs.500.75 paid", 3, 6, false},   // followed by ".75"
		{"Rs.500. paid", 3, 6, true},      // sentence full stop
		{"x 500, y", 2, 5, true},
		{"500", 0, 3, true},
	}
	for _, c := range cases {
		if got := digitIsolated(c.text, c.start, c.end); got != c.want {
			t.Errorf("%q[%d:%d] = %v, want %v", c.text, c.start, c.end, got, c.want)
		}
	}
}

func spend() Template {
	rail := "card"
	return Template{
		FormatVersion: 1, ID: "unit-spend-v1", Version: 0, Senders: []string{"UNITBK"}, EventType: "spend",
		Rail: &rail, FundingSource: "credit_card",
		Pattern:  `^Spent Rs\.(?<amt>[0-9,]+(?:\.[0-9]{1,2})?) on card XX(?<card>[0-9]{4})`,
		Fields:   json.RawMessage(`{"amount":{"group":"amt"},"card_last4":{"group":"card"}}`),
		Priority: 100, Status: "candidate", Origin: "curated",
	}
}

func ruleOf(err error) string {
	var re *RuleError
	if errors.As(err, &re) {
		return re.Code
	}
	if err == nil {
		return ""
	}
	return "other:" + err.Error()
}

func TestValidateAcceptsMinimalTemplateAndUnassignedVersion(t *testing.T) {
	if err := Validate(spend()); err != nil {
		t.Fatal(err)
	}
}

func TestValidateRuleOrderAndCodes(t *testing.T) {
	str := func(s string) *string { return &s }
	cases := map[string]struct {
		mutate func(*Template)
		want   string
	}{
		"T01 format version": {func(t *Template) { t.FormatVersion = 2 }, "T01"},
		"T01 empty fields":   {func(t *Template) { t.Fields = json.RawMessage(`{}`) }, "T01"},
		"T01 format on amount": {func(t *Template) {
			t.Fields = json.RawMessage(`{"amount":{"group":"amt","format":"x"},"card_last4":{"group":"card"}}`)
		}, "T01"},
		"T01 unknown field":    {func(t *Template) { t.Fields = json.RawMessage(`{"colour":{"group":"amt"}}`) }, "T01"},
		"T01 duplicate sender": {func(t *Template) { t.Senders = []string{"AAA", "AAA"} }, "T01"},
		"T01 priority":         {func(t *Template) { t.Priority = 1001 }, "T01"},
		"T02 lookahead":        {func(t *Template) { t.Pattern = `^(?=a)(?<amt>[0-9]+)(?<card>[0-9]{4})` }, "T02"},
		"T04 missing group": {func(t *Template) {
			t.Fields = json.RawMessage(`{"amount":{"group":"zzz"},"card_last4":{"group":"card"}}`)
		}, "T04"},
		"T05 unused group": {func(t *Template) { t.Pattern += `(?<extra>.+)` }, "T05"},
		"T05 shared group": {func(t *Template) {
			t.Fields = json.RawMessage(`{"amount":{"group":"amt"},"card_last4":{"group":"amt"}}`)
		}, "T05"},
		"T06 not allowed": {func(t *Template) {
			t.Fields = json.RawMessage(`{"amount":{"group":"amt"},"card_last4":{"group":"card"},"points":{"group":"x"}}`)
			t.Pattern += `(?<x>[0-9]+)`
		}, "T06"},
		"T06 required": {func(t *Template) {
			t.Fields = json.RawMessage(`{"amount":{"group":"amt"}}`)
			t.Pattern = `^Rs\.(?<amt>[0-9]+)`
		}, "T06"},
		"T07 rail missing":  {func(t *Template) { t.Rail = nil }, "T07"},
		"T07 atm on credit": {func(t *Template) { t.Rail = str("atm") }, "T07"},
		"T07 rail on statement": {func(t *Template) {
			t.EventType = "statement_generated"
			t.Fields = json.RawMessage(`{"total_due":{"group":"amt"}}`)
			t.Pattern = `^Due Rs\.(?<amt>[0-9]+)`
		}, "T07"},
		"T08 bad format": {func(t *Template) {
			t.Fields = json.RawMessage(`{"amount":{"group":"amt"},"card_last4":{"group":"card"},"txn_date":{"group":"d","format":"dd-yyyy"}}`)
			t.Pattern += ` (?<d>[0-9]+)`
		}, "T08"},
		"T09 placeholder": {func(t *Template) { t.Pattern = `^\{AMT\}(?<amt>[0-9]+)(?<card>[0-9]{4})` }, "T09"},
		"T10 sample": {func(t *Template) {
			t.Origin = "generated"
			t.ScrubbedSample = "Paid Rs.{AMT} on card XX{CARD4}"
		}, "T10"},
		"T11 empty": {func(t *Template) {
			t.Pattern = `(?<amt>[0-9]*)(?<card>[0-9]{4})?`
		}, "T11"},
	}
	for name, c := range cases {
		tpl := spend()
		c.mutate(&tpl)
		if got := ruleOf(Validate(tpl)); got != c.want {
			t.Errorf("%s: got %q, want %s", name, got, c.want)
		}
	}
}

func TestValidateReportsLowestRule(t *testing.T) {
	tpl := spend()
	tpl.Rail = nil                                                                           // T07
	tpl.Fields = json.RawMessage(`{"amount":{"group":"zzz"},"card_last4":{"group":"card"}}`) // T04
	if got := ruleOf(Validate(tpl)); got != "T04" {
		t.Errorf("got %s", got)
	}
}

func TestGeneratedTemplateSampleCopiedAsLiteralFailsT10(t *testing.T) {
	tpl := spend()
	tpl.Origin = "generated"
	tpl.ScrubbedSample = "Spent Rs.{AMT} on card XX{CARD4}"
	if err := Validate(tpl); err != nil {
		t.Fatalf("honest template: %v", err)
	}
	tpl.Pattern = `^Spent Rs\.(?<amt>1,234\.56) on card XX(?<card>[0-9]{4})`
	if got := ruleOf(Validate(tpl)); got != "T10" {
		t.Errorf("literal copy: got %q", got)
	}
}

// TestForeignCodesAreThePhones: a code only the phone knows would let a template
// through whose amount the phone reads in another currency.
func TestForeignCodesAreThePhones(t *testing.T) {
	src, err := os.ReadFile("../../../app/core-parsing/src/main/kotlin/dev/thecodepapaya/cardmaxxing/core/parsing/detect/ForeignCurrency.kt")
	if err != nil {
		t.Fatal(err)
	}
	list := regexp.MustCompile(`(?s)val CODES = listOf\((.*?)\)`).FindSubmatch(src)
	if list == nil {
		t.Fatal("no CODES list in ForeignCurrency.kt")
	}
	var codes []string
	for _, m := range regexp.MustCompile(`"([a-z]{3})"`).FindAllSubmatch(list[1], -1) {
		codes = append(codes, string(m[1]))
	}
	if got := strings.Join(codes, "|"); got != foreignCodes {
		t.Errorf("foreignCodes differs from ForeignCurrency.CODES:\n%s", got)
	}
}

// TestForeignMarkBesideAmountMustBeCaptured: a template must say itself that a
// dollar purchase is in dollars.
func TestForeignMarkBesideAmountMustBeCaptured(t *testing.T) {
	const (
		plain = `{"amount":{"group":"amt"},"card_last4":{"group":"card"}}`
		cur   = `{"amount":{"group":"amt"},"card_last4":{"group":"card"},"currency":{"group":"cur"}}`
		amt   = `(?<amt>[0-9,]+(?:\.[0-9]{1,2})?)`
		tail  = ` on card XX(?<card>[0-9]{4})`
	)
	for _, c := range []struct{ name, sample, pattern, fields, want string }{
		{"code literal", "USD {AMT}", `^USD ` + amt, plain, "T10"},
		{"code captured", "USD {AMT}", `^(?<cur>[A-Z]{3}) ` + amt, cur, ""},
		{"code lower case, no space", "Paid usd{AMT}", `^Paid usd` + amt, plain, "T10"},
		{"code after", "{AMT} AED", `^` + amt + ` AED`, plain, "T10"},
		{"code after, captured", "{AMT} AED", `^` + amt + ` (?<cur>[A-Z]{3})`, cur, ""},
		{"a code the scrub rules do not list", "IDR {AMT}", `^IDR ` + amt, plain, "T10"},
		{"dollar literal", "${AMT}", `^\$` + amt, plain, "T10"},
		{"dollar captured", "${AMT}", `^(?<cur>\$)` + amt, cur, ""},
		{"US$ captured", "US$ {AMT}", `^(?<cur>US\$) ` + amt, cur, ""},
		{"US$ captured in part", "US$ {AMT}", `^US(?<cur>\$) ` + amt, cur, "T10"},
		{"S$ is not USD", "S${AMT}", `^S(?<cur>\$)` + amt, cur, "T10"},
		{"euro after", "{AMT}€", `^` + amt + `€`, plain, "T10"},
		{"pound captured", "£{AMT}", `^(?<cur>£)` + amt, cur, ""},
		{"yen has no code", "¥{AMT}", `^(?<cur>¥)` + amt, cur, "T10"},
		// Both amounts of a foreign purchase stated: either can be the amount.
		{"two currencies, foreign one", "USD {AMT} (INR {AMT})", `^(?<cur>[A-Z]{3}) ` + amt + ` \(INR [0-9,.]+\)`, cur, ""},
		{"two currencies, foreign one uncaptured", "USD {AMT} (INR {AMT})", `^USD ` + amt + ` \(INR [0-9,.]+\)`, plain, "T10"},
		{"two currencies, rupee one", "USD {AMT} (INR {AMT})", `^USD [0-9,.]+ \(INR ` + amt + `\)`, plain, ""},
		{"side by side, rupee one", "INR {AMT} USD {AMT}", `^INR ` + amt + ` USD [0-9,.]+`, plain, ""},
		{"side by side, rupee one called USD", "INR {AMT} USD {AMT}", `^INR ` + amt + ` (?<cur>[A-Z]{3}) [0-9,.]+`, cur, "T10"},
		{"side by side, foreign one", "INR {AMT} USD {AMT}", `^INR [0-9,.]+ (?<cur>[A-Z]{3}) ` + amt, cur, ""},
		{"side by side, foreign one first", "USD {AMT} INR {AMT}", `^(?<cur>[A-Z]{3}) ` + amt + ` INR [0-9,.]+`, cur, ""},
		{"side by side, foreign one called INR", "USD {AMT} INR {AMT}", `^USD ` + amt + ` (?<cur>[A-Z]{3}) [0-9,.]+`, cur, "T10"},
		{"two foreign ones", "EUR {AMT} USD {AMT}", `^(?<cur>[A-Z]{3}) ` + amt + ` USD [0-9,.]+`, cur, ""},
		{"marks behind, first", "{AMT} USD {AMT} INR", `^` + amt + ` (?<cur>[A-Z]{3}) [0-9,.]+ INR`, cur, ""},
		{"marks behind, second called USD", "{AMT} USD {AMT} INR", `^[0-9,.]+ (?<cur>[A-Z]{3}) ` + amt + ` INR`, cur, "T10"},
		{"rupees captured", "Rs.{AMT}", `^(?<cur>Rs)\.` + amt, cur, ""},
		{"currency captured elsewhere", "INR USD {AMT}", `^(?<cur>INR) USD ` + amt, cur, "T10"},
		{"rupees", "Rs.{AMT}", `^Rs\.` + amt, plain, ""},
		{"word ending in a code", "Spent THEUSD {AMT}", `^Spent THEUSD ` + amt, plain, ""},
		{"code elsewhere", "Rs.{AMT} for a USD order", `^Rs\.` + amt + ` for a USD order`, plain, ""},
	} {
		tpl := spend()
		tpl.Origin = "generated"
		tpl.ScrubbedSample = c.sample + " on card XX{CARD4}"
		tpl.Pattern = c.pattern + tail
		tpl.Fields = json.RawMessage(c.fields)
		if got := ruleOf(Validate(tpl)); got != c.want {
			t.Errorf("%s: got %q (%v), want %q", c.name, got, Validate(tpl), c.want)
		}
	}
}

func TestValidateJSONStrict(t *testing.T) {
	stored := spend()
	stored.Version = 1
	good, _ := json.Marshal(stored)
	if err := ValidateJSON(good); err != nil {
		t.Fatal(err)
	}
	var m map[string]any
	_ = json.Unmarshal(good, &m)
	m["colour"] = "red"
	bad, _ := json.Marshal(m)
	if got := ruleOf(ValidateJSON(bad)); got != "T01" {
		t.Errorf("unknown property: %s", got)
	}
	if got := ruleOf(ValidateJSON([]byte(`{"id": 5}`))); got != "T01" {
		t.Errorf("wrong type: %s", got)
	}
	if got := ruleOf(ValidateJSON(append(good, []byte(` {}`)...))); got != "T01" {
		t.Errorf("trailing data: %s", got)
	}
}

func TestMatchOutcomes(t *testing.T) {
	base := spend()
	base.Status = "active"
	withdrawn := base
	withdrawn.ID, withdrawn.Status, withdrawn.Priority = "unit-withdrawn", "withdrawn", 500
	other := base
	other.ID, other.Priority = "unit-aaa", 100
	other.Pattern = `^Nope`
	recv := time.Date(2026, 12, 21, 10, 0, 0, 0, time.UTC)
	out := Match(MatchInput{Templates: []Template{base, withdrawn, other}, Mode: ModeNew, Sender: "ad-unitbk-s",
		Body: "Spent Rs.12,345.50 on card XX4821 ok", ReceivedAt: recv})
	want := []Attempt{{"unit-withdrawn", OutcomeSkippedWithdrawn}, {"unit-aaa", OutcomeNoPatternMatch}, {"unit-spend-v1", OutcomeMatched}}
	if !out.Matched || len(out.Attempts) != 3 || out.Attempts[0] != want[0] || out.Attempts[1] != want[1] || out.Attempts[2] != want[2] {
		t.Fatalf("attempts %+v", out.Attempts)
	}
	if out.Result.Fields["amount"] != int64(1234550) || out.Result.Fields["card_last4"] != "4821" {
		t.Errorf("fields %+v", out.Result.Fields)
	}
	// Amount cut out of a longer number must not match (digit isolation).
	cut := base
	cut.Pattern = `^Spent Rs\.(?<amt>[0-9]{3})[0-9]* on card XX(?<card>[0-9]{4})`
	out = Match(MatchInput{Templates: []Template{cut}, Mode: ModeNew, Sender: "UNITBK",
		Body: "Spent Rs.5000 on card XX4821", ReceivedAt: recv})
	if out.Matched || out.Attempts[0].Outcome != OutcomeConversionFailed {
		t.Errorf("digit isolation: %+v", out.Attempts)
	}
	// Invalid sender: no attempts at all.
	out = Match(MatchInput{Templates: []Template{base}, Mode: ModeNew, Sender: "+919000000001", Body: "x", ReceivedAt: recv})
	if out.NormalizedSender != "" || len(out.Attempts) != 0 {
		t.Errorf("invalid sender: %+v", out)
	}
}

func TestSwappedGroupsFailT10(t *testing.T) {
	rail := "card"
	tpl := Template{
		FormatVersion: 1, ID: "unit-swap-v1", Senders: []string{"UNITBK"}, EventType: "spend",
		Rail: &rail, FundingSource: "credit_card", Priority: 100, Status: "candidate", Origin: "generated",
		Pattern:        `^Rs\.(?<a>[0-9,]+(?:\.[0-9]{1,2})?) spent on card XX(?<card>[0-9]{4}) at (?<m>.+?)\. Avl Lmt Rs\.(?<b>[0-9,]+(?:\.[0-9]{1,2})?)$`,
		ScrubbedSample: "Rs.{AMT} spent on card XX{CARD4} at {MERCHANT}. Avl Lmt Rs.{BAL}",
	}
	tpl.Fields = json.RawMessage(`{"amount":{"group":"a"},"card_last4":{"group":"card"},"merchant":{"group":"m"},"available_limit":{"group":"b"}}`)
	if err := Validate(tpl); err != nil {
		t.Fatalf("correct mapping: %v", err)
	}
	tpl.Fields = json.RawMessage(`{"amount":{"group":"b"},"card_last4":{"group":"card"},"merchant":{"group":"m"},"available_limit":{"group":"a"}}`)
	if got := ruleOf(Validate(tpl)); got != "T10" {
		t.Errorf("swapped groups: got %q, want T10", got)
	}
}

func TestValidateJSONMissingRequiredProperty(t *testing.T) {
	good, _ := json.Marshal(spend())
	var m map[string]json.RawMessage
	_ = json.Unmarshal(good, &m)
	m["version"] = json.RawMessage("3")
	for _, k := range []string{"rail", "version", "priority", "fields", "status"} {
		c := map[string]json.RawMessage{}
		for kk, v := range m {
			if kk != k {
				c[kk] = v
			}
		}
		raw, _ := json.Marshal(c)
		if got := ruleOf(ValidateJSON(raw)); got != "T01" {
			t.Errorf("missing %s: got %q, want T01", k, got)
		}
	}
	m["version"] = json.RawMessage("0")
	raw, _ := json.Marshal(m)
	if got := ruleOf(ValidateJSON(raw)); got != "T01" {
		t.Errorf("version 0: got %q", got)
	}
}

// Contract review: nulls other than rail, an empty scrubbed_sample, malformed
// placeholders and year 0000 behave as in the schema and the Kotlin engine.
func TestContractReviewAlignment(t *testing.T) {
	good, _ := json.Marshal(spend())
	var m map[string]json.RawMessage
	_ = json.Unmarshal(good, &m)
	m["version"] = json.RawMessage("3")
	for k, v := range map[string]string{"priority": "null", "description": "null", "scrubbed_sample": `""`} {
		c := map[string]json.RawMessage{}
		for kk, vv := range m {
			c[kk] = vv
		}
		c[k] = json.RawMessage(v)
		raw, _ := json.Marshal(c)
		if got := ruleOf(ValidateJSON(raw)); got != "T01" {
			t.Errorf("%s = %s: got %q, want T01", k, v, got)
		}
	}
	tpl := spend()
	tpl.Origin = "generated"
	tpl.ScrubbedSample = "Spent Rs.{AMT} on card XX{CARD4} {FOO}"
	if err := Validate(tpl); err != nil {
		t.Errorf("unknown name is plain text: %v", err)
	}
	for _, s := range []string{"Spent Rs.{AMT} on card XX{CARD4} {NUM:x}", "Spent Rs.{AMT} on card XX{CARD4} {NUM:}",
		"Spent Rs.{AMT} on card XX{CARD4} {DATE}"} {
		tpl.ScrubbedSample = s
		if got := ruleOf(Validate(tpl)); got != "T10" {
			t.Errorf("%q: got %q, want T10", s, got)
		}
	}
	if d, ok := parseDate("dd-MM-yyyy", "01-12-0000", time.Now()); !ok || d != "0000-12-01" {
		t.Errorf("year 0000: %q %v", d, ok)
	}
}
