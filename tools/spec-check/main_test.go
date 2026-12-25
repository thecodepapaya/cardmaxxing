package main

import (
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"
)

func repoRoot(t *testing.T) string {
	t.Helper()
	root, _ := filepath.Abs("../..")
	if !dirExists(filepath.Join(root, "docs", "specs")) {
		t.Skip("repository specs not present")
	}
	return root
}

func write(t *testing.T, root, rp, content string) {
	t.Helper()
	p := filepath.Join(root, rp)
	if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(p, []byte(content), 0o644); err != nil {
		t.Fatal(err)
	}
}

// tempRoot returns a scratch repository holding copies of the real schemas.
func tempRoot(t *testing.T) string {
	t.Helper()
	real := repoRoot(t)
	root := t.TempDir()
	for _, p := range []string{templateSchemaPath, catalogSchemaPath} {
		b, err := os.ReadFile(filepath.Join(real, p))
		if err != nil {
			t.Skip("schema missing: " + p)
		}
		write(t, root, p, string(b))
	}
	return root
}

func TestDialect(t *testing.T) {
	good := []string{
		`^Spent Rs\.(?<amt>[0-9,]+(?:\.[0-9]{1,2})?) On Card (?<card>[0-9]{4})`,
		`^a(?:,[0-9]{2,3})*b$`,
		`^x|y`,
		`abc[A-Za-z0-9._\-]+`,
		`^₹(?<a>[0-9]+)`,
		`(?:ab){2,3}c`,
	}
	for _, p := range good {
		if err := CheckDialect(p); err != nil {
			t.Errorf("%q rejected: %v", p, err)
		}
	}
	bad := map[string]string{
		`^(?=a)b`:                "lookahead",
		`^(?<=a)b`:               "lookbehind",
		`^a(b)`:                  "unnamed group",
		`^\d+`:                   "shorthand class",
		`^(?i)abc`:               "inline flag",
		`^(?P<a>x)`:              "python group",
		`^a++`:                   "possessive",
		`^(?:[0-9,]+)+`:          "nested unbounded",
		`^a{,3}`:                 "{,m}",
		`^a{3`:                   "unterminated brace",
		`^a}`:                    "bare brace",
		`^[a&&b]`:                "class intersection",
		`^[z-a]`:                 "reversed range",
		`^(?<a>x)(?<a>y)`:        "duplicate name",
		`^(?<a_b>x)`:             "underscore in name",
		`a^b`:                    "caret in middle",
		`a$b`:                    "dollar in middle",
		`^a{101}`:                "bound too large",
		`^(?:(?:a{50}){50})`:     "product too large",
		`^\1`:                    "backreference",
		"^a\tb":                  "control char",
		`^a(?:b`:                 "unterminated group",
		`^[abc`:                  "unterminated class",
		`^a{01}`:                 "leading zero",
		`^(?:a|b){2,}(?:c+){2,}`: "unbounded inside repeated group",
		`^\x41`:                  "hex escape",
	}
	for p, why := range bad {
		if err := CheckDialect(p); err == nil {
			t.Errorf("%q (%s) accepted", p, why)
		}
	}
}

func TestConversions(t *testing.T) {
	cases := []struct {
		field, text, format string
		want                any
		fail                bool
	}{
		{"amount", "Rs.1,23,456.78 x", "", float64(12345678), false},
		{"amount", "Rs.500.5 x", "", float64(50050), false},
		{"amount", "Rs.1,500.75 x", "", nil, true}, // captured 500: not digit isolated
		{"card_last4", "4821 ", "", "4821", false},
		{"vpa", "Bob@Okbank ", "", "bob@okbank", false},
		{"txn_date", "21-Dec-26 ", "dd-MMM-yy", "2026-12-21", false},
		{"txn_date", "31-02-2026 ", "dd-MM-yyyy", nil, true},
		{"txn_time", "02:05 PM ", "hh:mm a", "14:05:00", false},
		{"txn_time", "12:05 AM ", "hh:mm a", "00:05:00", false},
		{"points", "1,250 ", "", float64(1250), false},
	}
	for _, c := range cases {
		raw := strings.Fields(c.text)
		start := 0
		cut := c.text
		var end int
		switch {
		case c.field == "amount" && strings.Contains(c.text, "1,500.75"):
			start = strings.Index(c.text, "500")
			end = start + 3
		case c.field == "amount":
			start = strings.Index(c.text, "Rs.") + 3
			end = start + len(strings.Fields(c.text[start:])[0])
		default:
			start = 0
			if strings.HasSuffix(c.format, " a") {
				end = len(strings.TrimSpace(cut))
			} else {
				end = len(raw[0])
			}
		}
		got, _, err := Convert(c.field, TemplateField{Group: "g", Format: c.format}, c.text, start, end, time.Date(2026, 12, 21, 10, 0, 0, 0, ist))
		if c.fail {
			if err == nil {
				t.Errorf("%v: expected failure, got %v", c, got)
			}
			continue
		}
		if err != nil || got != c.want {
			t.Errorf("%v: got %v, %v", c, got, err)
		}
	}
}

func TestCanonicalAndSender(t *testing.T) {
	if got := CanonicalText("  a\r\n b\u00a0\u00a0c  "); got != "a b c" {
		t.Errorf("canonical: %q", got)
	}
	for in, want := range map[string]string{"AD-HDFCBK-S": "HDFCBK", "VM-ICICIT": "ICICIT", "jd-axisbk-t": "AXISBK", "+919000000001": ""} {
		if got := NormalizeSender(in); got != want {
			t.Errorf("sender %q: got %q want %q", in, got, want)
		}
	}
}

func TestPII(t *testing.T) {
	pos := []string{
		"card 4111 1111 1111 1111 used",
		`"x": "4111111111111111"`,
		"call 9876543210 now",
		"call +91 9876543210",
		"mail jane.doe@gmail.com",
		"mail jane.doe@paytm.com",
	}
	for _, s := range pos {
		if len(ScanPII(s)) == 0 {
			t.Errorf("not flagged: %q", s)
		}
	}
	neg := []string{
		"card 4111 1111 1111 1112",                 // fails Luhn
		"Call 18000000000/SMS BLOCK to 9000000000", // reserved synthetic numbers
		"mail someone@example.com",
		"sha c9d123596de60a90b6386b20b6e7e765e7ec07ed9fb3b070dd6dc7bcdcc463c6",
		"Rs.12345678 on XX4821",
		"ts 2026-12-21T14:32:30+05:30",
		"debited via UPI to VPA merchant01@ybl.Ref No 600112347003",
	}
	for _, s := range neg {
		if f := ScanPII(s); len(f) != 0 {
			t.Errorf("wrongly flagged %q: %v", s, f)
		}
	}
}

func TestRepositoryPasses(t *testing.T) {
	root := repoRoot(t)
	rep := Run(root, "")
	if len(rep.Fails) > 0 {
		t.Fatalf("repository has contract drift:\n%s", strings.Join(rep.Fails, "\n"))
	}
}

func TestMissingDirectoriesAreSkipped(t *testing.T) {
	root := tempRoot(t)
	rep := Run(root, "")
	if len(rep.Fails) > 0 {
		t.Fatalf("unexpected failures: %v", rep.Fails)
	}
	if len(rep.Notes) == 0 {
		t.Fatal("expected notices for missing directories")
	}
	empty := t.TempDir()
	if rep := Run(empty, ""); len(rep.Fails) > 0 {
		t.Fatalf("empty repo should not fail: %v", rep.Fails)
	}
}

const goodTemplate = `{"format_version":1,"id":"demo-spend-v1","version":1,"senders":["DEMOBK"],"event_type":"spend","rail":"card","funding_source":"credit_card",
"pattern":"^Spent Rs\\.(?<amt>[0-9,]+(?:\\.[0-9]{1,2})?) on card (?<card>[0-9]{4}) at (?<m>.+?) on (?<d>[0-9]{2}-[0-9]{2}-[0-9]{4})",
"fields":{"amount":{"group":"amt"},"card_last4":{"group":"card"},"merchant":{"group":"m"},"txn_date":{"group":"d","format":"dd-MM-yyyy"}},
"priority":100,"status":"active","origin":"curated"}`

func fixtureJSON(sms, canon, outcome string, match bool, result string) string {
	res := ""
	if match {
		res = `, "result": ` + result
	}
	return `{"fixture_format":1,"name":"t","templates":[` + goodTemplate + `],"sender":"AD-DEMOBK-S","received_at":"2026-12-21T10:00:00+05:30",
"sms":"` + sms + `","expected":{"canonical_text":"` + canon + `","normalized_sender":"DEMOBK",
"attempts":[{"template_id":"demo-spend-v1","outcome":"` + outcome + `"}],"match":` + map[bool]string{true: "true", false: "false"}[match] + res + `}}`
}

const goodSMS = "Spent Rs.1,500.50 on card 4821 at SAMPLE SHOP on 21-12-2026 ok"
const goodResult = `{"template_id":"demo-spend-v1","template_version":1,"event_type":"spend","rail":"card","funding_source":"credit_card","fields":{"amount":150050,"card_last4":"4821","merchant":"SAMPLE SHOP","txn_date":"2026-12-21"}}`

func TestTemplateFixtureDrift(t *testing.T) {
	root := tempRoot(t)
	dir := templateFixtures
	write(t, root, dir+"/01.json", fixtureJSON(goodSMS, goodSMS, "matched", true, goodResult))
	rep := Run(root, "")
	if len(rep.Fails) > 0 {
		t.Fatalf("good fixture failed: %v", rep.Fails)
	}

	// wrong extracted amount
	bad := strings.Replace(fixtureJSON(goodSMS, goodSMS, "matched", true, goodResult), "150050", "150051", 1)
	write(t, root, dir+"/01.json", bad)
	expectFail(t, Run(root, ""), "template-match", "amount")

	// sample no longer matches the pattern
	write(t, root, dir+"/01.json", fixtureJSON("Paid Rs.5", "Paid Rs.5", "matched", true, goodResult))
	expectFail(t, Run(root, ""), "template-match", "attempts differ")

	// fixture says no match but the pattern matches
	write(t, root, dir+"/01.json", fixtureJSON(goodSMS, goodSMS, "no_pattern_match", false, ""))
	expectFail(t, Run(root, ""), "template-match", "attempts differ")

	// template outside the dialect
	badTpl := strings.Replace(fixtureJSON(goodSMS, goodSMS, "matched", true, goodResult), `(?<card>[0-9]{4})`, `(?<card>\\d{4})`, 1)
	write(t, root, dir+"/01.json", badTpl)
	expectFail(t, Run(root, ""), "template-valid", "T02")

	// schema violation
	badTpl = strings.Replace(fixtureJSON(goodSMS, goodSMS, "matched", true, goodResult), `"priority":100`, `"priority":100,"extra":1`, 1)
	write(t, root, dir+"/01.json", badTpl)
	expectFail(t, Run(root, ""), "template-valid", "T01")

	// canonical text drift
	write(t, root, dir+"/01.json", fixtureJSON(goodSMS, "different", "matched", true, goodResult))
	expectFail(t, Run(root, ""), "template-match", "canonical text")
}

func TestInvalidFixtures(t *testing.T) {
	root := tempRoot(t)
	mk := func(pattern, rule string) string {
		tpl := strings.Replace(goodTemplate, `"pattern":"^Spent Rs\\.(?<amt>[0-9,]+(?:\\.[0-9]{1,2})?) on card (?<card>[0-9]{4}) at (?<m>.+?) on (?<d>[0-9]{2}-[0-9]{2}-[0-9]{4})"`, `"pattern":"`+pattern+`"`, 1)
		return `{"fixture_format":1,"name":"i","template":` + tpl + `,"expected":{"valid":false,"rule":"` + rule + `"}}`
	}
	write(t, root, templateFixtures+"/invalid/i.json", mk(`^Spent (?<amt>[0-9]+) (?<card>[0-9]{4}) (?<m>.+?) (?<d>[0-9]{2}-[0-9]{2}-[0-9]{4}) (?=x)`, "T02"))
	if rep := Run(root, ""); len(rep.Fails) > 0 {
		t.Fatalf("correct invalid fixture failed: %v", rep.Fails)
	}
	write(t, root, templateFixtures+"/invalid/i.json", mk(`^Spent (?<amt>[0-9]+) (?<card>[0-9]{4}) (?<m>.+?) (?<d>[0-9]{2}-[0-9]{2}-[0-9]{4}) (?=x)`, "T05"))
	expectFail(t, Run(root, ""), "template-invalid", "lowest violated rule")
	// a fixture that claims invalid but is accepted
	write(t, root, templateFixtures+"/invalid/i.json", mk(`^Spent (?<amt>[0-9]+) (?<card>[0-9]{4}) (?<m>.+?) (?<d>[0-9]{2}-[0-9]{2}-[0-9]{4})`, "T02"))
	expectFail(t, Run(root, ""), "template-invalid", "accepts")
}

func TestSeedTemplates(t *testing.T) {
	root := tempRoot(t)
	write(t, root, seedsDir+"/templates/a.json", goodTemplate)
	if rep := Run(root, ""); len(rep.Fails) > 0 {
		t.Fatalf("good seed failed: %v", rep.Fails)
	}
	write(t, root, seedsDir+"/templates/a.json", strings.Replace(goodTemplate, `"id":"demo-spend-v1"`, `"id":"X"`, 1))
	expectFail(t, Run(root, ""), "seed-template", "T01")
	write(t, root, seedsDir+"/templates/a.json", "["+goodTemplate+"]")
	if rep := Run(root, ""); len(rep.Fails) > 0 {
		t.Fatalf("array seed failed: %v", rep.Fails)
	}
}

func TestCatalogAndBenefits(t *testing.T) {
	root := tempRoot(t)
	write(t, root, catalogFixtures+"/s.json", `{"schema_version":1,"snapshot_version":1}`)
	expectFail(t, Run(root, ""), "catalog", "missing properties")
	write(t, root, catalogFixtures+"/s.json", `{"format":1,"algorithm":"ed25519","key_id":"k","snapshot_version":1,"size_bytes":1,"sha256":"x","signature":"x"}`) // envelope: ignored
	if rep := Run(root, ""); len(rep.Fails) > 0 {
		t.Fatalf("envelope should be ignored: %v", rep.Fails)
	}
	// a snapshot that lost snapshot_version must fail, not be skipped
	write(t, root, catalogFixtures+"/s.json", `{"schema_version":1}`)
	expectFail(t, Run(root, ""), "catalog", "snapshot_version")
	_ = os.Remove(filepath.Join(root, catalogFixtures, "s.json"))
	write(t, root, benefitsFixtures+"/01.json", `{"name":"x","as_of":"23/12/2026","events":{}}`)
	rep := Run(root, "")
	expectFail(t, rep, "benefits", "missing required key")
	expectFail(t, rep, "benefits", "as_of")
	expectFail(t, rep, "benefits", "must be an array")
}

func TestPIIInFixtures(t *testing.T) {
	root := tempRoot(t)
	write(t, root, seedsDir+"/notes.sql", "-- contact jane@gmail.com card 4111111111111111\n")
	rep := Run(root, "")
	expectFail(t, rep, "pii", "email")
	expectFail(t, rep, "pii", "Luhn")
	for _, f := range rep.Fails {
		if strings.Contains(f, "4111111111111111") {
			t.Errorf("report leaks the full card number: %s", f)
		}
	}
}

func TestOpenAPI(t *testing.T) {
	root := tempRoot(t)
	write(t, root, openapiPath, "openapi: 3.0.3\ninfo: {title: t, version: '1'}\npaths:\n  /x:\n    get:\n      responses:\n        '200': {description: ok}\n")
	if rep := Run(root, ""); len(rep.Fails) > 0 {
		t.Fatalf("valid openapi failed: %v", rep.Fails)
	}
	write(t, root, openapiPath, "openapi: 3.0.3\ninfo: {title: t}\npaths:\n  /x:\n    get: {}\n")
	expectFail(t, Run(root, ""), "openapi", "invalid")
	write(t, root, openapiPath, "paths: [unclosed")
	expectFail(t, Run(root, ""), "openapi", "parse")
}

// Needs a throwaway Postgres: SPEC_CHECK_TEST_DATABASE_URL=postgres://... go test
func TestDatabase(t *testing.T) {
	url := os.Getenv("SPEC_CHECK_TEST_DATABASE_URL")
	if url == "" {
		t.Skip("SPEC_CHECK_TEST_DATABASE_URL not set")
	}
	root := tempRoot(t)
	write(t, root, migrationsDir+"/0001_a.sql", "CREATE TABLE t (id int primary key, v text);")
	write(t, root, migrationsDir+"/0002_b.sql", "ALTER TABLE t ADD COLUMN w int;")
	write(t, root, seedsDir+"/t.sql", "INSERT INTO t (id, v, w) VALUES (1, 'a', 2);")
	if rep := Run(root, url); len(rep.Fails) > 0 {
		t.Fatalf("good migrations failed: %v", rep.Fails)
	}
	write(t, root, migrationsDir+"/0003_c.sql", "ALTER TABLE missing ADD COLUMN x int;")
	expectFail(t, Run(root, url), "database", "0003_c.sql")
	_ = os.Remove(filepath.Join(root, migrationsDir, "0003_c.sql"))
	write(t, root, seedsDir+"/t.sql", "INSERT INTO t (nope) VALUES (1);")
	expectFail(t, Run(root, url), "database", "seed")
}

func expectFail(t *testing.T, rep *Report, check, substr string) {
	t.Helper()
	for _, f := range rep.Fails {
		if strings.Contains(f, "["+check+"]") && strings.Contains(f, substr) {
			return
		}
	}
	t.Errorf("expected a [%s] failure containing %q, got:\n%s", check, substr, strings.Join(rep.Fails, "\n"))
}

func TestFormatRules(t *testing.T) {
	for _, f := range []string{"HH", "Hmm", "hh:mm", "HH:mm a", "Hh:mm", "hmm a", "HH:ss", "HH:mm:ss:ss"} {
		if checkTimeFormat(f) == nil {
			t.Errorf("time format %q should be rejected", f)
		}
	}
	for _, f := range []string{"HH:mm", "HH:mm:ss", "hh:mm a", "h:mm:ss a", "HHmm", "H.mm"} {
		if err := checkTimeFormat(f); err != nil {
			t.Errorf("time format %q should be accepted: %v", f, err)
		}
	}
	for _, f := range []string{"dMyyyy", "dMM", "dd-Myy", "dd", "dd-MM-yy-yy", "dd/MM/yyy"} {
		if checkDateFormat(f) == nil {
			t.Errorf("date format %q should be rejected", f)
		}
	}
	for _, f := range []string{"dd-MM-yyyy", "d MMM yy", "dd-MMM", "MMMM d, yyyy", "ddMMMyy", "dMMM"} {
		if err := checkDateFormat(f); err != nil {
			t.Errorf("date format %q should be accepted: %v", f, err)
		}
	}
}

func TestYearInference(t *testing.T) {
	at := func(y, m, d, h int) time.Time { return time.Date(y, time.Month(m), d, h, 0, 0, 0, ist) }
	cases := []struct {
		raw  string
		recv time.Time
		want string
		fail bool
	}{
		{"05-Jan", at(2026, 12, 28, 10), "2027-01-05", false},
		{"21-Dec", at(2026, 12, 21, 10), "2026-12-21", false},
		{"28-Dec", at(2027, 1, 3, 10), "2026-12-28", false},
		{"29-Feb", at(2027, 3, 1, 10), "2028-02-29", false}, // 2027 has no 29 Feb; 2028 is nearest that exists
		{"30-Feb", at(2026, 6, 1, 10), "", true},
		// 23:00 UTC on 31 Dec is already 1 Jan in IST
		{"01-Jan", time.Date(2026, 12, 31, 23, 0, 0, 0, time.UTC), "2027-01-01", false},
	}
	for _, c := range cases {
		got, _, err := convertDate(c.raw, "dd-MMM", c.recv)
		if c.fail {
			if err == nil {
				t.Errorf("%s: expected a conversion error, got %v", c.raw, got)
			}
			continue
		}
		if err != nil || got != c.want {
			t.Errorf("%s at %v: got %v, %v want %s", c.raw, c.recv, got, err, c.want)
		}
	}
}

func tplJSON(id string, prio int, status, pattern string) string {
	return `{"format_version":1,"id":"` + id + `","version":1,"senders":["DEMOBK"],"event_type":"spend","rail":"card","funding_source":"credit_card",
"pattern":"` + pattern + `","fields":{"amount":{"group":"amt"},"card_last4":{"group":"card"}},"priority":` + strconv.Itoa(prio) + `,"status":"` + status + `","origin":"curated"}`
}

const simplePat = `^Spent (?<amt>[0-9,]+(?:\\.[0-9]{1,2})?) card (?<card>[0-9]{4})`

func multiFixture(tpls []string, state, mode, attempts string, match bool) string {
	m := "false"
	if match {
		m = "true"
	}
	st := ""
	if state != "" {
		st = `"template_state":` + state + `,`
	}
	if mode != "" {
		mode = `"mode":"` + mode + `",`
	}
	sms := "Spent 10.50 card 1234"
	return `{"fixture_format":1,"name":"m","templates":[` + strings.Join(tpls, ",") + `],` + st + mode + `"sender":"AD-DEMOBK-S","received_at":"2026-12-21T10:00:00+05:30","sms":"` + sms + `",
"expected":{"canonical_text":"` + sms + `","normalized_sender":"DEMOBK","attempts":` + attempts + `,"match":` + m + `}}`
}

func TestAttemptsDerived(t *testing.T) {
	root := tempRoot(t)
	dir := templateFixtures
	a := tplJSON("a-v1", 100, "active", simplePat)
	z := tplJSON("z-v1", 100, "active", simplePat)
	w := tplJSON("w-v1", 900, "withdrawn", simplePat)
	run := func(content string) *Report {
		write(t, root, dir+"/01.json", content)
		return Run(root, "")
	}
	att := func(pairs ...string) string {
		var parts []string
		for i := 0; i < len(pairs); i += 2 {
			parts = append(parts, `{"template_id":"`+pairs[i]+`","outcome":"`+pairs[i+1]+`"}`)
		}
		return "[" + strings.Join(parts, ",") + "]"
	}
	// withdrawn skipped, id ascending on equal priority; the matching one has no result in this
	// fixture shape, so only the attempts comparison is of interest here.
	rep := run(multiFixture([]string{z, a, w}, "", "", att("w-v1", "skipped_withdrawn", "a-v1", "matched"), true))
	for _, f := range rep.Fails {
		if strings.Contains(f, "attempts differ") {
			t.Errorf("correct attempts rejected: %s", f)
		}
	}
	// wrong order
	expectFail(t, run(multiFixture([]string{z, a, w}, "", "", att("w-v1", "skipped_withdrawn", "z-v1", "matched"), true)), "template-match", "attempts differ")
	// made-up outcome
	expectFail(t, run(multiFixture([]string{a}, "", "", att("a-v1", "bogus"), true)), "template-match", "not one of")
	// retired for mode new (last matched 2026-05-01 is more than 183 days before 2026-12-21)
	state := `{"a-v1":{"first_seen_at":"2025-01-01T00:00:00+05:30","last_matched_at":"2026-05-01T00:00:00+05:30"}}`
	rep = run(multiFixture([]string{a, z}, state, "", att("a-v1", "skipped_retired", "z-v1", "matched"), true))
	for _, f := range rep.Fails {
		if strings.Contains(f, "attempts differ") {
			t.Errorf("retired template rejected: %s", f)
		}
	}
	expectFail(t, run(multiFixture([]string{a, z}, state, "", att("a-v1", "matched"), true)), "template-match", "attempts differ")
	// reparse tries retired templates
	rep = run(multiFixture([]string{a, z}, state, "reparse", att("a-v1", "matched"), true))
	for _, f := range rep.Fails {
		if strings.Contains(f, "attempts differ") {
			t.Errorf("reparse should use the retired template: %s", f)
		}
	}
	// required_missing: card group present in the pattern but optional and absent
	noCard := tplJSON("n-v1", 100, "active", `^Spent (?<amt>[0-9,]+(?:\\.[0-9]{1,2})?)(?: card (?<card>[0-9]{4}))?$`)
	sms := "Spent 10.50"
	f := `{"fixture_format":1,"name":"m","templates":[` + noCard + `],"sender":"AD-DEMOBK-S","received_at":"2026-12-21T10:00:00+05:30","sms":"` + sms + `",
"expected":{"canonical_text":"` + sms + `","normalized_sender":"DEMOBK","attempts":` + att("n-v1", "required_missing") + `,"match":false}}`
	if rep := run(f); len(rep.Fails) > 0 {
		t.Fatalf("required_missing fixture failed: %v", rep.Fails)
	}
	expectFail(t, run(strings.Replace(f, "required_missing", "matched", 1)), "template-match", "attempts differ")
}

func TestYearlessFixtureValueChecked(t *testing.T) {
	root := tempRoot(t)
	tpl := `{"format_version":1,"id":"due-v1","version":1,"senders":["DEMOBK"],"event_type":"due_reminder","rail":null,"funding_source":"credit_card",
"pattern":"^Due on (?<d>[0-9]{2}-[A-Za-z]{3})$","fields":{"due_date":{"group":"d","format":"dd-MMM"}},"priority":100,"status":"active","origin":"curated"}`
	fx := func(date string) string {
		return `{"fixture_format":1,"name":"y","templates":[` + tpl + `],"sender":"AD-DEMOBK-S","received_at":"2026-12-28T10:00:00+05:30","sms":"Due on 05-Jan",
"expected":{"canonical_text":"Due on 05-Jan","normalized_sender":"DEMOBK","attempts":[{"template_id":"due-v1","outcome":"matched"}],"match":true,
"result":{"template_id":"due-v1","template_version":1,"event_type":"due_reminder","rail":null,"funding_source":"credit_card","fields":{"due_date":"` + date + `"}}}}`
	}
	write(t, root, templateFixtures+"/y.json", fx("2027-01-05"))
	if rep := Run(root, ""); len(rep.Fails) > 0 {
		t.Fatalf("good yearless fixture failed: %v", rep.Fails)
	}
	write(t, root, templateFixtures+"/y.json", fx("2031-01-05"))
	expectFail(t, Run(root, ""), "template-match", "due_date")
}

func TestRehydrationT10(t *testing.T) {
	root := tempRoot(t)
	mk := func(pattern, sample string) string {
		return `{"format_version":1,"id":"gen-v1","version":1,"senders":["DEMOBK"],"event_type":"spend","rail":"card","funding_source":"credit_card",
"pattern":"` + pattern + `","fields":{"amount":{"group":"amt"},"card_last4":{"group":"card"}},"priority":100,"status":"candidate","origin":"generated","scrubbed_sample":"` + sample + `"}`
	}
	good := mk(`^Spent Rs\\.(?<amt>[0-9,]+(?:\\.[0-9]{1,2})?) on card XX(?<card>[0-9]{4})`, `Spent Rs.{AMT} on card XX{CARD4}`)
	write(t, root, seedsDir+"/templates/g.json", good)
	if rep := Run(root, ""); len(rep.Fails) > 0 {
		t.Fatalf("good generated template failed: %v", rep.Fails)
	}
	strict := mk(`^Spent Rs\\.(?<amt>[0-9,]+\\.[0-9]{2}) on card XX(?<card>[0-9]{4})`, `Spent Rs.{AMT} on card XX{CARD4}`)
	write(t, root, seedsDir+"/templates/g.json", strict)
	expectFail(t, Run(root, ""), "seed-template", "T10")
	literal := mk(`^Spent Rs\\.(?<amt>[0-9,]+)(?:\\.[0-9]{2})? on card XX(?<card>4321)`, `Spent Rs.{AMT} on card XX{CARD4}`)
	write(t, root, seedsDir+"/templates/g.json", literal)
	expectFail(t, Run(root, ""), "seed-template", "T10")
}

func TestEscapedParenIsNotAGroup(t *testing.T) {
	schema, err := LoadSchema(filepath.Join(tempRoot(t), templateSchemaPath))
	if err != nil {
		t.Fatal(err)
	}
	tpl := strings.Replace(goodTemplate, `^Spent Rs\\.`, `^Spent x\\(?<abc>y Rs\\.`, 1)
	for _, v := range ValidateTemplate(schema, []byte(tpl)) {
		if v.Rule == "T05" || v.Rule == "T04" {
			t.Errorf("escaped paren read as a group: %s", v)
		}
	}
}

func TestPIIFormats(t *testing.T) {
	for _, s := range []string{"98765 43210", "98765-43210", "+91-98765-43210", "+1 415 555 0100", "5500.0000.0000.0004", "card.5500000000000004 end", "call 9876543210."} {
		if len(ScanPII(s)) == 0 {
			t.Errorf("no finding for %q", s)
		}
	}
	for _, s := range []string{"9000000000", "Ref 600112340001. Call 18000000000", "5500 0000 0000 0005", "Rs.1,234.56 on 21-12-2026 19:45:10", "+91 90000 12345"} {
		if f := ScanPII(s); len(f) != 0 {
			t.Errorf("false positive for %q: %v", s, f)
		}
	}
}

func TestDatabaseFilesSelection(t *testing.T) {
	root := tempRoot(t)
	write(t, root, seedsDir+"/a.sql", "select 1;")
	write(t, root, seedsDir+"/lounges/b.sql", "select 1;")
	write(t, root, migrationsDir+"/0001_x.sql", "select 1;")
	write(t, root, migrationsDir+"/0002_x.down.sql", "select 1;")
	if got := topLevelSQL(filepath.Join(root, seedsDir)); len(got) != 1 {
		t.Errorf("seeds: top level only, got %v", got)
	}
	if got := topLevelSQL(filepath.Join(root, migrationsDir)); len(got) != 2 {
		t.Errorf("migrations: no down filter, got %v", got)
	}
	if got := subdirSQL(filepath.Join(root, seedsDir)); len(got) != 1 {
		t.Errorf("subdir sql: %v", got)
	}
}

func TestInvalidFixtureMustSayInvalid(t *testing.T) {
	root := tempRoot(t)
	write(t, root, templateFixtures+"/invalid/i.json", `{"fixture_format":1,"name":"i","template":`+goodTemplate+`,"expected":{"valid":true,"rule":"T02"}}`)
	expectFail(t, Run(root, ""), "template-invalid", "expected.valid")
}

func TestSeedJSONKind(t *testing.T) {
	cases := map[string]string{
		`{"samples_format":1,"samples":[]}`:                   "sample messages",
		`{"registry_format":1,"senders":[]}`:                  "sender registry",
		`[{"template_id":"x","sms":"hi"}]`:                    "sample messages",
		`[{"format_version":1,"pattern":"^x"}]`:               "",
		`{"library_format":1,"templates":[{"pattern":"^x"}]}`: "",
		`{"id":"broken-template-without-pattern"}`:            "",
	}
	for in, want := range cases {
		_, skip, err := seedJSONKind([]byte(in))
		if err != nil || skip != want {
			t.Errorf("%s: skip %q err %v, want %q", in, skip, err, want)
		}
	}
}

// Contract review: behaviours aligned with the Go validator and the Kotlin engine.
func TestContractReviewAlignment(t *testing.T) {
	if err := CheckDialect(`^a(?:[0-9]+){2}b`); err != nil {
		t.Errorf("fixed count {n} does not make a group repeated: %v", err)
	}
	if err := CheckDialect(`^a(?:[0-9]+){2,2}b`); err == nil {
		t.Errorf("{2,2} makes a group repeated")
	}
	if err := CheckDialect(`^a(?:(?:b{100}){0}){20}`); err == nil {
		t.Errorf("an upper bound of 0 counts as 1 in the product")
	}
	for _, in := range []string{"AD-hdfcbk\u0131-S", "hdfcb\u017f"} {
		if got := NormalizeSender(in); got != "" {
			t.Errorf("sender %q: only ASCII letters are upper-cased, got %q", in, got)
		}
	}
	schema, err := LoadSchema(filepath.Join(findRoot(), templateSchemaPath))
	if err != nil {
		t.Skip("template schema not found")
	}
	mk := func(pattern, fields, sample string) []byte {
		return []byte(`{"format_version":1,"id":"gen-v1","version":1,"senders":["DEMOBK"],"event_type":"spend","rail":"card","funding_source":"credit_card",
"pattern":"` + pattern + `","fields":` + fields + `,"priority":100,"status":"candidate","origin":"generated","scrubbed_sample":"` + sample + `"}`)
	}
	pat := `^Spent Rs\\.(?<amt>[0-9,]+(?:\\.[0-9]{1,2})?) on card XX(?<card>[0-9]{4}) at (?<m>.+?)\\.`
	fl := `{"amount":{"group":"amt"},"card_last4":{"group":"card"},"merchant":{"group":"m"}}`
	cases := map[string]string{
		"Spent Rs.{AMT} on card XX{CARD4} at {MERCHANT}. {FOO}":   "",
		"Spent Rs.{AMT} on card XX{CARD4} at AMAZON.":             "",
		"Spent Rs.{AMT} on card XX{CARD4} at {MERCHANT}. {NUM:x}": "T10",
		"Spent Rs.{AMT} on card XX{CARD4} at {MERCHANT}. {DATE}":  "T10",
		"Spent Rs.{NUM} on card XX{CARD4} at {MERCHANT}.":         "T10",
		"Spent Rs.{BAL} on card XX{CARD4} at {MERCHANT}.":         "T10",
	}
	for sample, want := range cases {
		vs := ValidateTemplate(schema, mk(pat, fl, sample))
		got := ""
		if len(vs) > 0 {
			got = vs[0].Rule
		}
		if got != want {
			t.Errorf("%q: got %q %v, want %q", sample, got, vs, want)
		}
	}
}

// template-format.md 6.2 rule 2: only *, +, {n,} and {n,m} with m > 1 make a group
// "repeated"; a fixed count {n} (and ?) does not, but its n still counts for rule 3.
func TestDialectRepeatedGroupRule(t *testing.T) {
	for _, ok := range []string{`^(?:[0-9]+){3}$`, `^(?:[0-9]+)?$`, `^(?:[0-9]+){1,1}$`, `^(?:,[0-9]{2,3})*$`} {
		if err := CheckDialect(ok); err != nil {
			t.Errorf("%s: want allowed, got %v", ok, err)
		}
	}
	for _, bad := range []string{`^(?:[0-9]+){1,3}$`, `^(?:[0-9]+){3,3}$`, `^(?:[0-9]+){3,}$`, `^(?:[0-9]+)*$`, `^(?:[0-9]+)+$`, `^(?:(?:[0-9]+){3})+$`} {
		if err := CheckDialect(bad); err == nil {
			t.Errorf("%s: want rejected (unbounded quantifier inside a repeated group)", bad)
		}
	}
	if err := CheckDialect(`^(?:[0-9]{100}){11}$`); err == nil {
		t.Errorf("a fixed count still counts towards the rule 3 product (100*11 > 1000)")
	}
}

// TestScrubCheckDrift: the scrub-check checks catch a stale API copy, a pattern
// outside the dialect, a fixture naming an unknown rule and a rule no fixture covers.
func TestScrubCheckDrift(t *testing.T) {
	real := repoRoot(t)
	read := func(p string) string {
		b, err := os.ReadFile(filepath.Join(real, p))
		if err != nil {
			t.Fatal(err)
		}
		return string(b)
	}
	rules := read(scrubRulesPath)
	setup := func(rulesText, copyText, fixture string) *Report {
		root := t.TempDir()
		write(t, root, scrubSchemaPath, read(scrubSchemaPath))
		write(t, root, scrubRulesPath, rulesText)
		write(t, root, "api/go.mod", "module x\n")
		write(t, root, scrubAPICopyPath, copyText)
		write(t, root, scrubFixtures+"/a.json", fixture)
		rep := &Report{}
		CheckScrub(rep, root)
		return rep
	}
	if rep := setup(rules, rules, read(scrubFixtures+"/reject.json")); len(rep.Fails) != 0 {
		t.Fatalf("real files fail: %v", rep.Fails)
	}
	expect := func(rep *Report, want string) {
		t.Helper()
		if !strings.Contains(strings.Join(rep.Fails, "\n"), want) {
			t.Errorf("want a failure containing %q, got %v", want, rep.Fails)
		}
	}
	expect(setup(rules, rules+" ", read(scrubFixtures+"/reject.json")), "go generate")
	bad := strings.Replace(rules, `"pattern": "[0-9]{4}"`, `"pattern": "\\d{4}"`, 1)
	expect(setup(bad, bad, read(scrubFixtures+"/reject.json")), "outside the dialect")
	fx := `{"fixture_format":1,"name":"a","description":"d","cases":[{"text":"x","expect":"reject","rule":"nope","reason":"unscrubbed_text"}]}`
	rep := setup(rules, rules, fx)
	expect(rep, `unknown rule "nope"`)
	expect(rep, `no fixture is refused by rule "digit_run"`)
}

func TestSenderHeadersGeneratorMissing(t *testing.T) {
	rep := &Report{}
	CheckSenderHeaders(rep, t.TempDir())
	if len(rep.Fails) != 0 || len(rep.Notes) != 1 {
		t.Fatalf("nothing there is a note: fails %v notes %v", rep.Fails, rep.Notes)
	}
	root := t.TempDir()
	asset := filepath.Join(root, senderHeadersAsset)
	if err := os.MkdirAll(filepath.Dir(asset), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(asset, []byte("CMSH\x01"), 0o644); err != nil {
		t.Fatal(err)
	}
	rep = &Report{}
	CheckSenderHeaders(rep, root)
	expectFail(t, rep, "sender-headers-current", "generator is missing")
}

func TestSenderHeadersRepositoryFilesAreCurrent(t *testing.T) {
	root := repoRoot(t)
	if _, err := os.Stat(filepath.Join(root, senderHeadersGenerator)); err != nil {
		t.Skip("generator not present")
	}
	rep := &Report{}
	CheckSenderHeaders(rep, root)
	if len(rep.Fails) > 0 {
		t.Fatalf("failures:\n%s", strings.Join(rep.Fails, "\n"))
	}
}
