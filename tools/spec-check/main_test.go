package main

import (
	"os"
	"path/filepath"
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
const goodResult = `{"template_id":"demo-spend-v1","fields":{"amount":150050,"card_last4":"4821","merchant":"SAMPLE SHOP","txn_date":"2026-12-21"}}`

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
	expectFail(t, Run(root, ""), "template-match", "should match")

	// fixture says no match but the pattern matches
	write(t, root, dir+"/01.json", fixtureJSON(goodSMS, goodSMS, "no_pattern_match", false, ""))
	expectFail(t, Run(root, ""), "template-match", "should not match")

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
	write(t, root, catalogFixtures+"/s.json", `{"schema_version":1,"snapshot_version":1,"signature":"x"}`) // envelope: ignored
	if rep := Run(root, ""); len(rep.Fails) > 0 {
		t.Fatalf("envelope should be ignored: %v", rep.Fails)
	}
	os.Remove(filepath.Join(root, catalogFixtures, "s.json"))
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
	os.Remove(filepath.Join(root, migrationsDir, "0003_c.sql"))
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
