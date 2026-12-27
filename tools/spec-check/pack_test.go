package main

import (
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
)

// packRoot copies what the pack checks read into a scratch repository.
func packRoot(t *testing.T) string {
	t.Helper()
	real := repoRoot(t)
	root := t.TempDir()
	for _, d := range []string{"docs/specs", "data"} {
		if err := os.CopyFS(filepath.Join(root, d), os.DirFS(filepath.Join(real, d))); err != nil {
			t.Fatal(err)
		}
	}
	gradle, err := os.ReadFile(filepath.Join(real, packGradlePath))
	if err != nil {
		t.Fatal(err)
	}
	write(t, root, packGradlePath, string(gradle))
	return root
}

func packFails(root string) string {
	rep := &Report{}
	CheckPack(rep, root)
	return strings.Join(rep.Fails, "\n")
}

func edit(t *testing.T, root, rp, old, replacement string) {
	t.Helper()
	b, err := os.ReadFile(filepath.Join(root, rp))
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(b), old) {
		t.Fatalf("%s does not contain %q", rp, old)
	}
	write(t, root, rp, strings.Replace(string(b), old, replacement, 1))
}

func TestPackOfTheRepositoryPasses(t *testing.T) {
	if got := packFails(repoRoot(t)); got != "" {
		t.Fatal(got)
	}
	if got := packFails(packRoot(t)); got != "" {
		t.Fatal(got)
	}
}

func TestPackDriftIsFound(t *testing.T) {
	const parts = packFixtureDir + "/parts/"
	const bundle = packBundleDir + "/"
	cases := []struct {
		name, file, old, new, want string
	}{
		{"a changed fixture part", parts + "templates.json", "nwb-cc-spend-old", "nwb-cc-spend-olx", "sizes or hashes"},
		{"a tampered golden pack", packFixtureDir + "/pack.json", `1798234805}`, `1798234806}`, "signature does not verify"},
		{"another example manifest", packExamplePath, `1798234805`, `1798234806`, "differs from the manifest string"},
		{"a stale manifest", bundle + "manifest.json", `"version":`, `"version":9`, "stale"},
		{"a changed bundle part", bundle + "mcc.json", "Supermarket", "Supermarkets", "stale"},
		{"codes out of order", bundle + "mcc.json", `"5411"`, `"5999"`, "not ascending"},
		{"two entries on a line", bundle + "mcc.json", "},\n    {", "}, {", "line of its own"},
		{"an unknown category", bundle + "mcc.json", `"groceries"`, `"yachts"`, "not a spend category"},
		{"an unknown core category", bundle + "mcc.json", `"core": {`, `"core": { "yachts": ["8211", "8220"],`, `category "yachts" is not a spend category`},
		{"an unknown property", bundle + "templates.json", `"withdrawn":`, `"more":1,"withdrawn":`, "templates.json"},
		{"not canonical", bundle + "templates.json", `{"active"`, `{ "active"`, "not canonical"},
		{"a list date that is no day", bundle + "bank_senders.json", `"as_on":"2026-12-25"`, `"as_on":"2026-02-30"`, "not a day"},
		{"a numeric header", bundle + "bank_senders.json", `{"headers":[`, `{"headers":["123456",`, "bank_senders"},
		{"a rate day out of order", packFixtureDir + "/parts/fx_rates.json", `"2026-12-23"`, `"2026-12-25"`, "not ascending"},
		{"a rate day that is no day", packFixtureDir + "/parts/fx_rates.json", `"2026-12-23"`, `"2026-11-31"`, "not a day"},
		{"a day short of a rate", packFixtureDir + "/parts/fx_rates.json", `[99000000,95000000]`, `[99000000]`, "1 rates for 2 currencies"},
		{"a header twice", bundle + "bank_senders.json", `{"headers":[`, `{"headers":["ZZZZZZ","ZZZZZZ",`, "bank_senders"},
		{"a zone nobody knows", parts + "lounges.json", `"zone":"domestic"`, `"zone":"abroad"`, "lounges.json"},
		{"an airport lounge without a zone", parts + "lounges.json", `"zone":"domestic"`, `"zone":null`, "lounges.json"},
		{"lounges out of order", parts + "lounges.json", `"id":"blr-t1-sky-lounge"`, `"id":"zzz"`, "lounges are not ascending"},
		{"access out of order", parts + "lounges.json", `"programme":"loungeclub"`, `"programme":"zzz"`, "access of blr-t1-sky-lounge are not ascending"},
		{"documents out of order", parts + "lounges.json", `{"id":"1"`, `{"id":"zzz"`, "documents are not ascending"},
		{"places out of order", parts + "lounges.json", `"code":"BLR"`, `"code":"ZZZ"`, "places are not ascending"},
		{"programmes out of order", parts + "lounges.json", `"id":"loungeclub","name"`, `"id":"zzz","name"`, "programmes are not ascending"},
		{"a document that is not there", parts + "lounges.json", `"document":"2"`, `"document":"other-list"`, "documents: other-list is named and not there"},
		{"a place that is not there", parts + "lounges.json", `"place":"BLR"`, `"place":"BOM"`, "places: airport BOM is named and not there"},
		{"a place no lounge names", parts + "lounges.json", `"place":"NDLS"`, `"place":"BCT"`, "places: nothing names railway NDLS"},
		{"a list a card names and the part lacks", parts + "lounges.json", `"id":"mastercard-lounges"`, `"id":"mastercard-loungez"`, "programmes: mastercard-lounges is named and not there"},
		{"a list nothing names", parts + "lounges.json", `"id":"mastercard-lounges"`, `"id":"mastercard-loungez"`, "programmes: nothing names mastercard-loungez"},
		{"a word for two ways the money went", parts + "parse_rules.json", `"spent",`, `"spent", "credited",`, `"credited" is in money_out and in money_in`},
		{"a word of a payment that also says it was not made", parts + "parse_rules.json", `"spent",`, `"spent", "failed",`, `"failed" is in money_out and in failed`},
		{"a parse rule that is a pattern", parts + "parse_rules.json", `"spent",`, `"spent.*",`, "parse_rules.json"},
		{"wallet providers out of order", parts + "wallets.json", `"id": "lantern-cash"`, `"id": "zzz"`, "provider ids are not ascending"},
		{"wallet phrases out of order", parts + "wallets.json", `"lantern cash"`, `"zz cash"`, "phrases of lantern-cash are not ascending"},
		{"a phrase within another wallet's", parts + "wallets.json", `"orchard money"`, `"lantern"`, `phrase "lantern" of orchard-money is in one of lantern-cash`},
		{"a phrase of general words", parts + "wallets.json", `"orchard money"`, `"your wallet balance"`, "wallets.json"},
		{"a part the release check does not know", packGradlePath, `, "wallets.json")`, `)`, "checkReleasePack does not list the pack's files"},
		{"a day that is none", parts + "lounges.json", `"read_on":"2026-12-23"`, `"read_on":"2026-02-30"`, "is not a day"},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			root := packRoot(t)
			edit(t, root, c.file, c.old, c.new)
			if got := packFails(root); !strings.Contains(got, c.want) {
				t.Fatalf("want a failure with %q, got:\n%s", c.want, got)
			}
		})
	}
}

func TestCoreCodesOfACategory(t *testing.T) {
	education, tax := "education", "tax"
	table := func(core map[string][]string) mccTable {
		return mccTable{
			Codes: []mccEntry{
				{Code: "8211", Category: &education}, {Code: "8220", Category: &education},
				{Code: "8999"}, {Code: "9311", Category: &tax},
			},
			Core: core,
		}
	}
	for _, c := range []struct {
		name string
		core map[string][]string
		want string
	}{
		{"none", nil, ""},
		{"good", map[string][]string{"education": {"8211", "8220"}}, ""},
		{"out of order", map[string][]string{"education": {"8220", "8211"}}, "core codes of education are not ascending and unique at 8211"},
		{"twice", map[string][]string{"education": {"8211", "8211"}}, "core codes of education are not ascending and unique at 8211"},
		{"another category", map[string][]string{"education": {"8211", "9311"}}, "core code 9311 of education is not a code of that category"},
		{"no category", map[string][]string{"education": {"8211", "8999"}}, "core code 8999 of education is not a code of that category"},
		{"not in codes", map[string][]string{"education": {"8211", "8212"}}, "core code 8212 of education is not a code of that category"},
		{"categories in order", map[string][]string{"tax": {"8211"}, "education": {"9311"}},
			"core code 9311 of education is not a code of that category\ncore code 8211 of tax is not a code of that category"},
	} {
		if got := strings.Join(mccProblems(table(c.core)), "\n"); got != c.want {
			t.Errorf("%s: got %q, want %q", c.name, got, c.want)
		}
	}
}

func TestCanonicalJSON(t *testing.T) {
	got, err := canonicalJSON([]byte(`{"b": [1, true, null, "<\u2028>"], "a": "\"\\\b\t\n\f\r\u0001"}`))
	want := "{\"a\":\"\\\"\\\\\\b\\t\\n\\f\\r\\u0001\",\"b\":[1,true,null,\"<\u2028>\"]}"
	if err != nil || string(got) != want {
		t.Fatalf("%s %v", got, err)
	}
	if got, err := canonicalJSON([]byte(`[-0]`)); err != nil || string(got) != "[0]" {
		t.Errorf("-0 gives %s %v", got, err)
	}
	for _, bad := range []string{`1.5`, `1e3`, `9007199254740992`, `{"é":1}`} {
		if _, err := canonicalJSON([]byte(bad)); err == nil {
			t.Errorf("%s accepted", bad)
		}
	}
}

func TestProductionPackGivesTheBundleItsVersion(t *testing.T) {
	root := packRoot(t)
	b, err := os.ReadFile(filepath.Join(root, packFixtureDir, "pack.json"))
	if err != nil {
		t.Fatal(err)
	}
	write(t, root, productionPath, string(b))
	if got := packFails(root); !strings.Contains(got, "stale") {
		t.Fatalf("want a stale manifest, got:\n%s", got)
	}
	manifest := filepath.Join(packBundleDir, "manifest.json")
	if b, err = os.ReadFile(filepath.Join(root, manifest)); err != nil {
		t.Fatal(err)
	}
	b = regexp.MustCompile(`"created_at":"[^"]*"`).ReplaceAll(b, []byte(`"created_at":"2026-12-25T21:40:05Z"`))
	b = regexp.MustCompile(`"version":\d+`).ReplaceAll(b, []byte(`"version":1798234805`))
	write(t, root, manifest, string(b))
	if got := packFails(root); got != "" {
		t.Fatal(got)
	}
}

func TestHeaderKeys(t *testing.T) {
	const head = "CMSH\x01\x01\x35\x29\x69\x00\x00\x00"
	// The example of phone-data-model.md 8.5: the keys 0 and A.
	keys, err := headerKeys([]byte(head + "\x02\x01\x0a"))
	if err != nil || len(keys) != 2 || !keys[packKey("0")] || !keys[packKey("A")] {
		t.Fatal(keys, err)
	}
	for name, bad := range map[string]string{
		"count":          head + "\x02\x01",
		"twice":          head + "\x02\x01\x00",
		"needless byte":  head + "\x01\x85\x00",
		"cut short":      head + "\x01\x85",
		"too long a key": head + "\x01\xff\xff\xff\xff\xff\xff\xff\xff\x7f",
		"no date":        "CMSH\x01\x00\x00\x00\x00\x00\x00\x00\x01\x01",
	} {
		if _, err := headerKeys([]byte(bad)); err == nil {
			t.Errorf("%s: accepted", name)
		}
	}
}
