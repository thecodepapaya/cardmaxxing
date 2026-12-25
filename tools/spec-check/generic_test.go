package main

import (
	"encoding/json"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
)

// A small, valid fixture file: a spend from an unknown sender, the same text
// under another header variant, a promotional header and a statement.
const genericGood = `{
  "fixture_format": 1,
  "generator": {"seed": 20261225, "version": 1},
  "group": "sample",
  "cases": [
    {"id": "sample-001-spend", "header": "AD-NWBANK-S", "directory": "none",
     "received_at": "2026-11-05T09:06:00+05:30",
     "body": "Rs.1,234.56 spent on credit card XX65431 at ACME STORE on 05-Nov-26 09:05 AM. Avl limit Rs.98,765.43.",
     "expected": {"header": {"key": "NWBANK", "category": "S"}, "verdict": "unknown", "admitted": true,
       "likely_event": true, "stored": true,
       "structural": {"event_type": "spend", "rail": "card", "funding_source": "credit_card",
         "fields": {"amount": 123456, "card_last4": "5431", "merchant": "ACME STORE", "txn_date": "2026-11-05",
           "txn_time": "09:05:00", "available_limit": 9876543}}}},
    {"id": "sample-002-spend-variant", "header": "vm-nw-bank-x", "directory": "none",
     "received_at": "2026-11-05T09:06:00+05:30",
     "body": "Rs.1,234.56 spent on credit card XX65431 at ACME STORE on 05-Nov-26 09:05 AM. Avl limit Rs.98,765.43.",
     "expected": {"header": {"key": "NWBANK", "category": "X"}, "verdict": "unknown", "admitted": true,
       "likely_event": true, "stored": true,
       "structural": {"event_type": "spend", "rail": "card", "funding_source": "credit_card",
         "fields": {"amount": 123456, "card_last4": "5431", "merchant": "ACME STORE", "txn_date": "2026-11-05",
           "txn_time": "09:05:00", "available_limit": 9876543}}}},
    {"id": "sample-003-promotional", "header": "AD-NWBANK-P", "directory": "listed",
     "received_at": "2026-11-05T09:06:00+05:30", "body": "Rs.50 spent on credit card XX4321.",
     "expected": {"header": {"key": "NWBANK", "category": "P"}, "verdict": "rejected_promotional", "admitted": null,
       "likely_event": false, "stored": false, "structural": null}},
    {"id": "sample-004-statement", "header": "TDWTRB", "directory": "learned",
     "received_at": "2027-01-10T10:00:00+05:30",
     "body": "Statement generated for your credit card. Total due INR 2,400, due on 28 Jan.",
     "expected": {"header": {"key": "TDWTRB", "category": null}, "verdict": "known", "admitted": null,
       "likely_event": true, "stored": true,
       "structural": {"event_type": "statement_generated", "rail": null, "funding_source": "credit_card",
         "fields": {"total_due": 240000, "due_date": "2027-01-28"}}}},
    {"id": "sample-005-personal", "header": "+919000000001", "directory": "none",
     "received_at": "2026-11-05T09:06:00+05:30", "body": "Rs 500 sent from A/c XX5566",
     "expected": {"header": null, "verdict": "rejected_unregistered", "admitted": null,
       "likely_event": false, "stored": false, "structural": null}}
  ]
}
`

func genericRoot(t *testing.T, content string) string {
	t.Helper()
	root := t.TempDir()
	write(t, root, genericFixtures+"/sample.json", content)
	write(t, root, genericSenders, `{"issuers":[{"short_name":"Realname Bank"}],"senders":[{"id":"REALBK"}]}`)
	return root
}

func genericReport(t *testing.T, content string) *Report {
	t.Helper()
	rep := &Report{}
	checkGenericFiles(rep, genericRoot(t, content))
	return rep
}

func TestGenericGoodFilePasses(t *testing.T) {
	rep := genericReport(t, genericGood)
	if len(rep.Fails) > 0 {
		t.Fatalf("unexpected failures:\n%s", strings.Join(rep.Fails, "\n"))
	}
	if rep.Passed != 1 {
		t.Fatalf("passed = %d, want 1", rep.Passed)
	}
}

func TestGenericMutations(t *testing.T) {
	spend := `"fields": {"amount": 123456, "card_last4": "5431", "merchant": "ACME STORE", "txn_date": "2026-11-05",
           "txn_time": "09:05:00", "available_limit": 9876543}`
	promo := `"verdict": "rejected_promotional", "admitted": null,
       "likely_event": false, "stored": false, "structural": null`
	cases := []struct {
		name, old, new, want string
		all                  bool
	}{
		{"wrong key", `{"key": "NWBANK", "category": "S"}`, `{"key": "NWBANQ", "category": "S"}`, "expected.header says", false},
		{"wrong category", `{"key": "NWBANK", "category": "X"}`, `{"key": "NWBANK", "category": null}`, "expected.header says", false},
		{"header should be null", `"header": null, "verdict"`, `"header": {"key": "X1", "category": null}, "verdict"`, "must be null", false},
		{"promotional stored", promo, strings.Replace(promo, `"stored": false`, `"stored": true`, 1), "stored must equal likely_event", false},
		{"promotional read", promo, strings.Replace(strings.Replace(promo, `"stored": false`, `"stored": true`, 1), `"likely_event": false`, `"likely_event": true`, 1), "never read", false},
		{"promotional verdict", `"verdict": "rejected_promotional"`, `"verdict": "known"`, `give "rejected_promotional"`, false},
		{"gate not asked", `"verdict": "known", "admitted": null`, `"verdict": "known", "admitted": true`, "admitted must be null", false},
		{"gate answer missing", `"verdict": "unknown", "admitted": true`, `"verdict": "unknown", "admitted": null`, "admitted must be true or false", true},
		{"amount cut from a longer number", `"amount": 123456`, `"amount": 23456`, "field amount", true},
		{"tail cut from the middle of a run", `"card_last4": "5431"`, `"card_last4": "6543"`, "field card_last4", true},
		{"merchant not in the text", `"merchant": "ACME STORE"`, `"merchant": "ACME SHOP"`, "field merchant", true},
		{"wrong date", `"txn_date": "2026-11-05"`, `"txn_date": "2026-11-06"`, "field txn_date", true},
		{"wrong time", `"txn_time": "09:05:00"`, `"txn_time": "21:05:00"`, "field txn_time", true},
		{"wrong inferred year", `"due_date": "2027-01-28"`, `"due_date": "2026-01-28"`, "field due_date", false},
		{"field of another type", spend, strings.Replace(spend, `"merchant": "ACME STORE"`, `"total_due": 123456`, 1), "does not take field total_due", true},
		{"currency of a rupee amount", spend, strings.Replace(spend, `"merchant": "ACME STORE"`, `"currency": "INR"`, 1), "not one figure in another currency", true},
		{"currency that is not in the text", spend, strings.Replace(spend, `"merchant": "ACME STORE"`, `"currency": "USD"`, 1), "not one figure in another currency", true},
		{"credit card with a bank balance", `"available_limit": 9876543`, `"available_balance": 9876543`, "credit_card must not carry available_balance", true},
		{"spend without a tail", `"card_last4": "5431", `, ``, "exactly one of card_last4", true},
		{"rail on a bill", `"statement_generated", "rail": null`, `"statement_generated", "rail": "card"`, "rail must be null", false},
		{"atm on a credit card", `"rail": "card", "funding_source": "credit_card"`, `"rail": "atm", "funding_source": "credit_card"`, "rail atm", true},
		{"declined type", `"event_type": "statement_generated"`, `"event_type": "fee_charged"`, "not one the structural extractor handles", false},
		{"required field", `"total_due": 240000, `, ``, "needs field total_due", false},
		{"duplicate id", `"sample-002-spend-variant"`, `"sample-001-spend"`, "id is also used", false},
		{"id outside the group", `"sample-004-statement"`, `"other-004-statement"`, "start with the group name", false},
		{"unknown directory", `"directory": "learned"`, `"directory": "catalog"`, "directory", false},
		{"body not canonical", `Statement generated for your`, `Statement generated  for your`, "canonical text", false},
		{"extra key", `"directory": "learned",`, `"directory": "learned", "note": "x",`, `unknown key "note"`, false},
		{"missing key", `"admitted": null,
       "likely_event": true`, `"likely_event": true`, `missing "admitted"`, false},
		{"other seed", `"seed": 20261225`, `"seed": 1`, "generator is seed 1", false},
		{"digits outside the samples", `Total due INR 2,400, due`, `Total due INR 2,400 Ref 77123, due`, "not one of the sample values", false},
		{"real sender id", `"header": "TDWTRB"`, `"header": "REALBK"`, "real sender id", false},
		{"real bank name", `for your credit card. Total`, `for your Realname Bank credit card. Total`, "names a real bank", false},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			if !strings.Contains(genericGood, c.old) {
				t.Fatalf("mutation target not found: %s", c.old)
			}
			n := 1
			if c.all {
				n = -1
			}
			expectFail(t, genericReport(t, strings.Replace(genericGood, c.old, c.new, n)), "generic", c.want)
		})
	}
}

func TestGenericRealLookingPhoneNumberFails(t *testing.T) {
	bad := strings.Replace(genericGood, `Rs 500 sent from A/c XX5566`, `Rs 500 sent from A/c XX5566, call 9876543210`, 1)
	rep := genericReport(t, bad)
	expectFail(t, rep, "pii", "phone number")
	expectFail(t, rep, "generic", "not one of the sample values")
}

func TestGenericHeaderVariantsMustAgree(t *testing.T) {
	// Only the second copy of the message loses its time: same sender key, directory and text, another answer.
	i := strings.LastIndex(genericGood, `"txn_time": "09:05:00", `)
	bad := genericGood[:i] + genericGood[i+len(`"txn_time": "09:05:00", `):]
	expectFail(t, genericReport(t, bad), "generic", "under another header variant")
}

func TestGenericNegativesStoreNothing(t *testing.T) {
	bad := strings.ReplaceAll(strings.ReplaceAll(genericGood, `"group": "sample"`, `"group": "negatives"`), `"sample-`, `"negatives-`)
	root := t.TempDir()
	write(t, root, genericFixtures+"/negatives.json", bad)
	rep := &Report{}
	checkGenericFiles(rep, root)
	expectFail(t, rep, "generic", "a negative must store nothing")
}

func TestGenericGroupMatchesFileName(t *testing.T) {
	expectFail(t, genericReport(t, strings.Replace(genericGood, `"group": "sample"`, `"group": "other"`, 1)), "generic", "the file name says")
}

func TestGenericVerdictTable(t *testing.T) {
	for _, c := range []struct{ key, category, directory, want string }{
		{"", "", "none", "rejected_unregistered"},
		{"9000000001", "", "listed", "rejected_unregistered"},
		{"NWBANK", "P", "listed", "rejected_promotional"},
		{"NWBANK", "G", "learned", "known"},
		{"NWBANK", "G", "none", "rejected_unregistered"},
		{"NWBANK", "X", "template", "known"},
		{"NWBANK", "X", "none", "unknown"},
		{"NWBANK", "", "none", "unknown"},
	} {
		if got := genericVerdict(c.key, c.category, c.directory); got != c.want {
			t.Errorf("verdict(%q, %q, %s) = %s, want %s", c.key, c.category, c.directory, got, c.want)
		}
	}
	for header, want := range map[string]string{"AD-NWBANK-S": "S", "nwbank-x": "X", "VM-NWBANK": "", "JM-NW-BANK": "", "AD-5566-T": "T"} {
		if got := genericCategory(header); got != want {
			t.Errorf("category(%q) = %q, want %q", header, got, want)
		}
	}
}

func TestGenericMissingDirectoryIsANote(t *testing.T) {
	rep := &Report{}
	CheckGeneric(rep, t.TempDir())
	if len(rep.Fails) != 0 || len(rep.Notes) != 1 {
		t.Fatalf("fails %v notes %v", rep.Fails, rep.Notes)
	}
}

func TestGenericMissingGeneratorFails(t *testing.T) {
	rep := &Report{}
	CheckGeneric(rep, genericRoot(t, genericGood))
	expectFail(t, rep, "generic-current", "generator is missing")
}

// The checked-in matrix: well-formed, synthetic, about 600 cases, and what the generator writes.
func TestGenericRepositoryFixtures(t *testing.T) {
	root := repoRoot(t)
	if !dirExists(filepath.Join(root, genericFixtures)) {
		t.Skip("generic fixtures not present")
	}
	rep := &Report{}
	CheckGeneric(rep, root)
	if len(rep.Fails) > 0 {
		t.Fatalf("failures:\n%s", strings.Join(rep.Fails, "\n"))
	}
	total, stored, structural := 0, 0, 0
	verdicts := map[string]int{}
	for _, p := range jsonFiles(filepath.Join(root, genericFixtures)) {
		raw, err := os.ReadFile(p)
		if err != nil {
			t.Fatal(err)
		}
		var gf genericFile
		if err := json.Unmarshal(raw, &gf); err != nil {
			t.Fatal(err)
		}
		for _, c := range gf.Cases {
			total++
			verdicts[c.Expected.Verdict]++
			if c.Expected.Stored {
				stored++
			}
			if c.Expected.Structural != nil {
				structural++
			}
		}
	}
	if total < 550 {
		t.Errorf("%d cases, want at least 550", total)
	}
	for _, v := range []string{"known", "unknown", "rejected_unregistered", "rejected_promotional"} {
		if verdicts[v] == 0 {
			t.Errorf("no case with verdict %s", v)
		}
	}
	if structural == 0 || structural >= stored || stored >= total {
		t.Errorf("total %d, stored %d, structural %d: each must be a strict part of the one before", total, stored, structural)
	}
}

// A hand edit that keeps a file well-formed is still caught, because the generator is run again.
func TestGenericStaleFileFails(t *testing.T) {
	real := repoRoot(t)
	if _, err := exec.LookPath("python3"); err != nil {
		t.Skip("python3 not found")
	}
	src := filepath.Join(real, genericFixtures)
	if !dirExists(src) {
		t.Skip("generic fixtures not present")
	}
	root := t.TempDir()
	gen, err := os.ReadFile(filepath.Join(real, genericGenerator))
	if err != nil {
		t.Skip("generator not present")
	}
	write(t, root, genericGenerator, string(gen))
	for _, p := range jsonFiles(src) {
		b, err := os.ReadFile(p)
		if err != nil {
			t.Fatal(err)
		}
		write(t, root, genericFixtures+"/"+filepath.Base(p), string(b))
	}
	rep := &Report{}
	checkGenericCurrent(rep, root)
	if len(rep.Fails) > 0 || rep.Passed != 1 {
		t.Fatalf("a faithful copy must be current: %v", rep.Fails)
	}
	p := filepath.Join(root, genericFixtures, "negatives.json")
	b, _ := os.ReadFile(p)
	edited := strings.Replace(string(b), "ACME STORE", "Blue Kettle Cafe", 1)
	if edited == string(b) {
		t.Fatal("nothing to edit")
	}
	write(t, root, genericFixtures+"/negatives.json", edited)
	rep = &Report{}
	checkGenericCurrent(rep, root)
	expectFail(t, rep, "generic-current", "differs from a fresh run")
}

func TestGenericForeign(t *testing.T) {
	for _, c := range []struct {
		body, currency string
		amount         int
		want           bool
	}{
		{"USD 25.00 spent", "USD", 2500, true}, {"25 USD spent", "USD", 2500, true}, {"US$ 25 spent", "USD", 2500, true},
		{"spent $12.99 at", "USD", 1299, true}, {"EUR 14,50 at", "EUR", 1450, true}, {"EUR 1.234,56 at", "EUR", 123456, true},
		{"USD 25.00 spent", "EUR", 2500, false}, {"USD 25.00 spent", "USD", 500, false}, {"INR 25.00 spent", "INR", 2500, false},
	} {
		if got := genericForeign(c.body, float64(c.amount), c.currency); got != c.want {
			t.Errorf("%q %s %d: got %v", c.body, c.currency, c.amount, got)
		}
	}
}
