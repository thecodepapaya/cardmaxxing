package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"cccompare.app/db/seeds/templates/checker/tpl"
)

const (
	root  = ".."
	specs = "../../../../docs/specs"
)

func validator(t *testing.T) *tpl.Validator {
	v, err := tpl.NewValidator(filepath.Join(specs, "template.schema.json"))
	if err != nil {
		t.Fatal(err)
	}
	return v
}

// TestLibrary is the same check "go run . check" performs.
func TestLibrary(t *testing.T) {
	if code := runCheck(root, specs, validator(t)); code != 0 {
		t.Fatalf("check failed with code %d (see output)", code)
	}
}

// copyTree copies the JSON sources into a temp dir so a test can break them.
func copyTree(t *testing.T) string {
	dst := t.TempDir()
	for _, sub := range []string{"library", "samples"} {
		if err := os.MkdirAll(filepath.Join(dst, sub), 0o755); err != nil {
			t.Fatal(err)
		}
		files, _ := filepath.Glob(filepath.Join(root, sub, "*.json"))
		for _, f := range files {
			b, _ := os.ReadFile(f)
			_ = os.WriteFile(filepath.Join(dst, sub, filepath.Base(f)), b, 0o644)
		}
	}
	b, _ := os.ReadFile(filepath.Join(root, "senders.json"))
	_ = os.WriteFile(filepath.Join(dst, "senders.json"), b, 0o644)
	return dst
}

func edit(t *testing.T, path, old, new string) {
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(b), old) {
		t.Fatalf("%s does not contain %q", path, old)
	}
	_ = os.WriteFile(path, []byte(strings.Replace(string(b), old, new, 1)), 0o644)
}

func problemsFor(t *testing.T, dir string) []string {
	lib, errs := LoadLibrary(dir, validator(t))
	_, serrs := RunSamples(lib)
	return append(errs, serrs...)
}

func wantProblem(t *testing.T, errs []string, fragment string) {
	t.Helper()
	for _, e := range errs {
		if strings.Contains(e, fragment) {
			return
		}
	}
	t.Errorf("no problem mentioning %q; got %v", fragment, errs)
}

func TestDetectsWrongExpectedField(t *testing.T) {
	dir := copyTree(t)
	edit(t, filepath.Join(dir, "samples", "kotak.json"), `"amount": 1500,`, `"amount": 1501,`)
	wantProblem(t, problemsFor(t, dir), "kotak-upi-debit-v1-s1: fields")
}

func TestDetectsTemplateStealingAnotherSample(t *testing.T) {
	dir := copyTree(t)
	// Raising the generic deposit template above the NEFT one makes it win.
	edit(t, filepath.Join(dir, "library", "hdfc.json"), `"priority": 110,`, `"priority": 90,`)
	wantProblem(t, problemsFor(t, dir), "matched hdfc-acct-deposit-v1 instead of hdfc-acct-neft-credit-v1")
}

func TestDetectsDialectViolation(t *testing.T) {
	dir := copyTree(t)
	edit(t, filepath.Join(dir, "library", "au.json"), `(?<card>[0-9]{4})`, `(?<card>\\d{4})`)
	wantProblem(t, problemsFor(t, dir), "T02")
}

func TestDetectsUnknownSender(t *testing.T) {
	dir := copyTree(t)
	edit(t, filepath.Join(dir, "library", "au.json"), `"AUBANK"`, `"AUBNKX"`)
	wantProblem(t, problemsFor(t, dir), "sender AUBNKX is not in senders.json")
}

func TestDetectsRealLookingNumber(t *testing.T) {
	dir := copyTree(t)
	edit(t, filepath.Join(dir, "samples", "hdfc.json"), "SMS BLOCK CC 4821 to 9000000000", "SMS BLOCK CC 4821 to 9876543210")
	wantProblem(t, problemsFor(t, dir), "does not look synthetic")
}

func TestDetectsRealLookingReference(t *testing.T) {
	// A 12-digit number that merely starts with 6, like a real UPI RRN.
	dir := copyTree(t)
	edit(t, filepath.Join(dir, "samples", "kotak.json"), "612345678911", "638903921672")
	wantProblem(t, problemsFor(t, dir), "number 638903921672 does not look synthetic")
}

func TestDetectsUnapprovedCardDigits(t *testing.T) {
	dir := copyTree(t)
	path := filepath.Join(dir, "samples", "kotak.json")
	edit(t, path, "Kotak Credit Card x7788 on 23-DEC-2026 at UPI", "Kotak Credit Card x5236 on 23-DEC-2026 at UPI")
	errs := problemsFor(t, dir)
	wantProblem(t, errs, "masked digits x5236 are not on the approved fake list")
}

func TestDetectsUnapprovedFieldDigits(t *testing.T) {
	dir := copyTree(t)
	edit(t, filepath.Join(dir, "samples", "sbi.json"), "SBI Debit Card 4321", "SBI Debit Card 6021")
	edit(t, filepath.Join(dir, "samples", "sbi.json"), `"card_last4": "4321"`, `"card_last4": "6021"`)
	wantProblem(t, problemsFor(t, dir), `card_last4 "6021" is not on the approved fake list`)
}

func TestIssuersMatchCatalog(t *testing.T) {
	lib, errs := LoadLibrary(root, validator(t))
	if len(errs) > 0 {
		t.Fatal(errs)
	}
	found, cerrs := CheckCatalogIssuers(&lib.Registry, filepath.Join(root, "..", "catalog", "catalog_seed.json"))
	if !found {
		t.Skip("catalog seed not present")
	}
	if len(cerrs) > 0 {
		t.Fatal(cerrs)
	}
	// The pre-fix registry used its own ids for catalog banks; that must fail.
	lib.Registry.Issuers[0].ID = "hdfc-bank"
	lib.Registry.Issuers[0].Name = "HDFC Bank"
	_, cerrs = CheckCatalogIssuers(&lib.Registry, filepath.Join(root, "..", "catalog", "catalog_seed.json"))
	wantProblem(t, cerrs, `"HDFC Bank" is the catalog issuer "hdfc"`)
}

func TestDetectsTemplateWithoutSample(t *testing.T) {
	dir := copyTree(t)
	path := filepath.Join(dir, "samples", "au.json")
	var file struct {
		SamplesFormat int               `json:"samples_format"`
		Samples       []json.RawMessage `json:"samples"`
	}
	b, _ := os.ReadFile(path)
	_ = json.Unmarshal(b, &file)
	file.Samples = file.Samples[1:] // drop the au-cc-spend-v1 sample
	b, _ = json.Marshal(file)
	_ = os.WriteFile(path, b, 0o644)
	wantProblem(t, problemsFor(t, dir), "au-cc-spend-v1: no positive sample")
}

func TestSQLQuotesPatterns(t *testing.T) {
	lib, errs := LoadLibrary(root, validator(t))
	if len(errs) > 0 {
		t.Fatal(errs)
	}
	sql := string(BuildSQL(lib))
	if !strings.Contains(sql, `'^Spent Rs\.(?<amt>`) {
		t.Error("pattern not written verbatim with standard_conforming_strings")
	}
	if strings.Count(sql, "INSERT INTO sms_templates") != len(lib.Templates) {
		t.Error("one insert per template expected")
	}
}
