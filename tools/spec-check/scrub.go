package main

import (
	"bytes"
	"encoding/json"
	"os"
	"path/filepath"
)

// Checks for the shared scrubbed-text rules (docs/specs/scrub-check.md): the
// rule file and its fixtures follow scrub-check.schema.json, every pattern is in
// the template dialect (template-format.md 6) and does not match the empty
// string, the Go API's embedded copy is identical, and the fixtures name only
// rules that exist and cover every rule. The verdicts themselves are asserted
// by the Go and Kotlin tests, which both run every fixture.

const (
	scrubSchemaPath  = "docs/specs/scrub-check.schema.json"
	scrubRulesPath   = "docs/specs/scrub-check/scrub-check.json"
	scrubFixtures    = "docs/specs/fixtures/scrub"
	scrubAPICopyPath = "api/internal/scrubcheck/scrub-check.json"
)

// CheckScrub covers the scrub-check rule file, its copies and its fixtures.
func CheckScrub(rep *Report, root string) {
	rulesFile := filepath.Join(root, scrubRulesPath)
	raw, err := os.ReadFile(rulesFile)
	if err != nil {
		rep.Note("%s not found, scrub-check checks skipped", scrubRulesPath)
		return
	}
	var schema, fixtureSchema *Schema
	if s, err := LoadSchema(filepath.Join(root, scrubSchemaPath)); err != nil {
		rep.Fail("scrub-check", scrubSchemaPath, "%v", err)
	} else {
		schema = s
		if fixtureSchema, err = LoadSchemaRef(filepath.Join(root, scrubSchemaPath), "#/$defs/fixture_file"); err != nil {
			rep.Fail("scrub-check", scrubSchemaPath, "%v", err)
		}
	}
	if schema != nil {
		if err := schema.Validate(raw); err != nil {
			rep.Fail("scrub-check", scrubRulesPath, "%v", err)
		} else {
			rep.Pass()
		}
	}
	var rf struct {
		Rules []struct {
			ID      string `json:"id"`
			Pattern string `json:"pattern"`
		} `json:"rules"`
	}
	if err := json.Unmarshal(raw, &rf); err != nil {
		rep.Fail("scrub-check", scrubRulesPath, "invalid JSON: %v", err)
		return
	}
	ids := map[string]bool{}
	for _, r := range rf.Rules {
		if ids[r.ID] {
			rep.Fail("scrub-check", scrubRulesPath, "rule id %q is used twice", r.ID)
		}
		ids[r.ID] = true
		if r.Pattern == "" {
			continue
		}
		if err := CheckDialect(r.Pattern); err != nil {
			rep.Fail("scrub-check", scrubRulesPath, "rule %s: pattern outside the dialect: %v", r.ID, err)
			continue
		}
		re, err := regexpCompile(r.Pattern)
		if err != nil {
			rep.Fail("scrub-check", scrubRulesPath, "rule %s: %v", r.ID, err)
			continue
		}
		if re.MatchString("") {
			rep.Fail("scrub-check", scrubRulesPath, "rule %s: pattern matches the empty string", r.ID)
			continue
		}
		rep.Pass()
	}

	// The Go API embeds a copy (go:embed cannot leave its module).
	if cp, err := os.ReadFile(filepath.Join(root, scrubAPICopyPath)); err != nil {
		if dirExists(filepath.Join(root, "api")) {
			rep.Fail("scrub-check", scrubAPICopyPath, "missing: run `go generate ./internal/scrubcheck` in api/")
		}
	} else if !bytes.Equal(cp, raw) {
		rep.Fail("scrub-check", scrubAPICopyPath, "differs from %s: run `go generate ./internal/scrubcheck` in api/", scrubRulesPath)
	} else {
		rep.Pass()
	}

	dir := filepath.Join(root, scrubFixtures)
	files := jsonFiles(dir)
	if len(files) == 0 {
		rep.Fail("scrub-check", scrubFixtures, "no fixtures")
		return
	}
	refused := map[string]bool{}
	for _, f := range files {
		name := rel(root, f)
		b, err := os.ReadFile(f)
		if err != nil {
			rep.Fail("scrub-check", name, "%v", err)
			continue
		}
		if fixtureSchema != nil {
			if err := fixtureSchema.Validate(b); err != nil {
				rep.Fail("scrub-check", name, "%v", err)
				continue
			}
		}
		var fx struct {
			Cases []struct {
				Rule string `json:"rule"`
			} `json:"cases"`
		}
		if err := json.Unmarshal(b, &fx); err != nil {
			rep.Fail("scrub-check", name, "invalid JSON: %v", err)
			continue
		}
		good := true
		for i, c := range fx.Cases {
			if c.Rule == "" {
				continue
			}
			if !ids[c.Rule] {
				good = false
				rep.Fail("scrub-check", name, "cases[%d] names unknown rule %q", i, c.Rule)
			}
			refused[c.Rule] = true
		}
		if good {
			rep.Pass()
		}
	}
	for id := range ids {
		if !refused[id] {
			rep.Fail("scrub-check", scrubFixtures, "no fixture is refused by rule %q", id)
		}
	}
}
