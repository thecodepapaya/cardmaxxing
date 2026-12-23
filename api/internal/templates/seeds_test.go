package templates

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
)

const seedsDir = "../../../db/seeds"

// TestSeedTemplatesPassValidator runs the API's own validator (rules T01 to T11,
// the same ValidateJSON the review and generation paths use) over every seed
// template input: the curated library and the templates-more banks and cards.
// tools/spec-check checks the same files with its independent implementation of
// the rules; this test is the one that exercises the code the API actually runs.
// The generated 0300_sms_senders_templates.sql is built from these inputs.
func TestSeedTemplatesPassValidator(t *testing.T) {
	var files []string
	for _, pattern := range []string{
		"templates/library/*.json",
		"templates-more/*/templates/*.json",
	} {
		m, err := filepath.Glob(filepath.Join(seedsDir, pattern))
		if err != nil {
			t.Fatal(err)
		}
		files = append(files, m...)
	}
	if len(files) < 15 {
		t.Fatalf("found only %d seed template files under %s; layout changed?", len(files), seedsDir)
	}
	total := 0
	for _, f := range files {
		raw, err := os.ReadFile(f)
		if err != nil {
			t.Fatal(err)
		}
		var items []json.RawMessage
		var wrapped struct {
			Templates []json.RawMessage `json:"templates"`
		}
		if json.Unmarshal(raw, &items) != nil {
			if err := json.Unmarshal(raw, &wrapped); err != nil {
				t.Fatalf("%s: %v", f, err)
			}
			items = wrapped.Templates
		}
		if len(items) == 0 {
			t.Errorf("%s: no templates found", f)
		}
		for i, it := range items {
			total++
			if err := ValidateJSON(it); err != nil {
				t.Errorf("%s item %d: %v", filepath.Base(f), i, err)
			}
		}
	}
	t.Logf("validated %d seed templates from %d files", total, len(files))
}
