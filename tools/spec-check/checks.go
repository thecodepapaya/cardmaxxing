package main

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"reflect"
	"regexp"
	"sort"
	"strings"
)

// Paths relative to the repository root.
const (
	templateSchemaPath = "docs/specs/template.schema.json"
	catalogSchemaPath  = "docs/specs/catalog.schema.json"
	templateFixtures   = "docs/specs/fixtures/templates"
	catalogFixtures    = "docs/specs/fixtures/catalog"
	benefitsFixtures   = "docs/specs/fixtures/benefits"
	seedsDir           = "db/seeds"
	migrationsDir      = "db/migrations"
	openapiPath        = "api/openapi.yaml"
)

func dirExists(p string) bool {
	st, err := os.Stat(p)
	return err == nil && st.IsDir()
}

func jsonFiles(dir string) []string {
	ents, err := os.ReadDir(dir)
	if err != nil {
		return nil
	}
	var out []string
	for _, e := range ents {
		if !e.IsDir() && strings.HasSuffix(e.Name(), ".json") {
			out = append(out, filepath.Join(dir, e.Name()))
		}
	}
	sort.Strings(out)
	return out
}

func walkFiles(dir, suffix string) []string {
	var out []string
	filepath.WalkDir(dir, func(p string, d os.DirEntry, err error) error {
		if err == nil && !d.IsDir() && strings.HasSuffix(p, suffix) {
			out = append(out, p)
		}
		return nil
	})
	sort.Strings(out)
	return out
}

func rel(root, p string) string {
	if r, err := filepath.Rel(root, p); err == nil {
		return r
	}
	return p
}

// loadSchemas loads a schema, reporting a failure when the file exists but is bad.
func loadSchemaOpt(rep *Report, root, relPath string) *Schema {
	p := filepath.Join(root, relPath)
	if _, err := os.Stat(p); err != nil {
		rep.Note("%s not found, dependent checks skipped", relPath)
		return nil
	}
	s, err := LoadSchema(p)
	if err != nil {
		rep.Fail("schema", relPath, "%v", err)
		return nil
	}
	rep.Pass()
	return s
}

// CheckTemplates covers fixtures/templates, fixtures/templates/invalid and db/seeds/templates.
func CheckTemplates(rep *Report, root string, ts *Schema) {
	if ts == nil {
		return
	}
	dir := filepath.Join(root, templateFixtures)
	if !dirExists(dir) {
		rep.Note("%s not found, skipped", templateFixtures)
	} else {
		for _, f := range jsonFiles(dir) {
			checkTemplateFixture(rep, root, ts, f)
		}
		inv := filepath.Join(dir, "invalid")
		if dirExists(inv) {
			for _, f := range jsonFiles(inv) {
				checkInvalidFixture(rep, root, ts, f)
			}
		}
	}
	sd := filepath.Join(root, seedsDir, "templates")
	if !dirExists(sd) {
		rep.Note("%s/templates not found, skipped", seedsDir)
		return
	}
	for _, f := range walkFiles(sd, ".json") {
		checkSeedTemplates(rep, root, ts, f)
	}
}

type fixtureAttempt struct {
	TemplateID string `json:"template_id"`
	Outcome    string `json:"outcome"`
}

type templateFixture struct {
	Name      string            `json:"name"`
	Templates []json.RawMessage `json:"templates"`
	Sender    string            `json:"sender"`
	SMS       string            `json:"sms"`
	Expected  struct {
		CanonicalText    string           `json:"canonical_text"`
		NormalizedSender *string          `json:"normalized_sender"`
		Attempts         []fixtureAttempt `json:"attempts"`
		Match            bool             `json:"match"`
		Result           *struct {
			TemplateID string         `json:"template_id"`
			Fields     map[string]any `json:"fields"`
		} `json:"result"`
	} `json:"expected"`
}

func checkTemplateFixture(rep *Report, root string, ts *Schema, path string) {
	name := rel(root, path)
	raw, err := os.ReadFile(path)
	if err != nil {
		rep.Fail("template-fixture", name, "%v", err)
		return
	}
	var fx templateFixture
	if err := json.Unmarshal(raw, &fx); err != nil {
		rep.Fail("template-fixture", name, "invalid JSON: %v", err)
		return
	}
	tpls := map[string]Template{}
	valid := true
	for i, rt := range fx.Templates {
		if vs := ValidateTemplate(ts, rt); len(vs) > 0 {
			valid = false
			for _, v := range vs {
				rep.Fail("template-valid", name, "templates[%d]: %s", i, v)
			}
			continue
		}
		var t Template
		json.Unmarshal(rt, &t)
		tpls[t.ID] = t
	}
	if valid {
		rep.Pass()
	}
	if fx.SMS == "" {
		return
	}
	canon := CanonicalText(fx.SMS)
	if canon != fx.Expected.CanonicalText {
		rep.Fail("template-match", name, "canonical text is %q, fixture says %q", canon, fx.Expected.CanonicalText)
	}
	sender := NormalizeSender(fx.Sender)
	var wantSender string
	if fx.Expected.NormalizedSender != nil {
		wantSender = *fx.Expected.NormalizedSender
	}
	if sender != wantSender {
		rep.Fail("template-match", name, "normalised sender is %q, fixture says %q", sender, wantSender)
	}
	ok := true
	fail := func(f string, a ...any) { ok = false; rep.Fail("template-match", name, f, a...) }
	var matchedID string
	for _, at := range fx.Expected.Attempts {
		t, found := tpls[at.TemplateID]
		if !found {
			fail("attempt names unknown template %q", at.TemplateID)
			continue
		}
		if !containsStr(t.Senders, sender) {
			fail("attempt %s: sender %q is not in the template's senders", t.ID, sender)
		}
		re, err := regexpCompile(t.Pattern)
		if err != nil {
			fail("attempt %s: %v", t.ID, err)
			continue
		}
		loc := re.FindStringSubmatchIndex(canon)
		switch at.Outcome {
		case "no_pattern_match":
			if loc != nil {
				fail("template %s should not match the sample but does", t.ID)
			}
		case "conversion_failed", "matched":
			if loc == nil {
				fail("template %s should match the sample (%s) but does not", t.ID, at.Outcome)
				continue
			}
			fields, cerr := extract(t, re, loc, canon)
			if at.Outcome == "conversion_failed" {
				if cerr == nil {
					fail("template %s: conversion should fail but succeeded", t.ID)
				}
				continue
			}
			if cerr != nil {
				fail("template %s: conversion failed: %v", t.ID, cerr)
				continue
			}
			matchedID = t.ID
			if fx.Expected.Result != nil {
				for k, want := range fx.Expected.Result.Fields {
					got, present := fields[k]
					if !present {
						if _, skipped := skippedField(t, k); skipped {
							continue
						}
						fail("template %s: expected field %s missing from extraction", t.ID, k)
						continue
					}
					if !reflect.DeepEqual(got, want) {
						fail("template %s: field %s extracted as %v, fixture says %v", t.ID, k, got, want)
					}
				}
				for k := range fields {
					if _, present := fx.Expected.Result.Fields[k]; !present {
						fail("template %s: extracted unexpected field %s", t.ID, k)
					}
				}
			}
		}
	}
	if fx.Expected.Match && matchedID == "" {
		fail("fixture expects a match but no attempt has outcome matched")
	}
	if !fx.Expected.Match && matchedID != "" {
		fail("fixture expects no match but template %s matched", matchedID)
	}
	if fx.Expected.Match && fx.Expected.Result != nil && matchedID != "" && fx.Expected.Result.TemplateID != matchedID {
		fail("result template is %s, matched template is %s", fx.Expected.Result.TemplateID, matchedID)
	}
	if ok {
		rep.Pass()
	}
}

// skippedField reports a field (year-less date) that is present in the match but not computable.
func skippedField(t Template, k string) (struct{}, bool) {
	f, ok := t.Fields[k]
	if ok && fieldType(k) == "date" && !strings.Contains(f.Format, "y") {
		return struct{}{}, true
	}
	return struct{}{}, false
}

var regexpCache = map[string]*regexpEntry{}

type regexpEntry struct {
	re  *regexp.Regexp
	err error
}

func regexpCompile(p string) (*regexp.Regexp, error) {
	if e, ok := regexpCache[p]; ok {
		return e.re, e.err
	}
	re, err := regexp.Compile(p)
	regexpCache[p] = &regexpEntry{re, err}
	return re, err
}

// extract converts every mapped group that took part in the match.
func extract(t Template, re *regexp.Regexp, loc []int, text string) (map[string]any, error) {
	out := map[string]any{}
	for name, f := range t.Fields {
		idx := re.SubexpIndex(f.Group)
		if idx < 0 || loc[2*idx] < 0 || loc[2*idx] == loc[2*idx+1] {
			continue
		}
		v, skip, err := Convert(name, f, text, loc[2*idx], loc[2*idx+1])
		if err != nil {
			return nil, fmt.Errorf("%s: %v", name, err)
		}
		if skip {
			continue
		}
		out[name] = v
	}
	return out, nil
}

func containsStr(xs []string, s string) bool {
	for _, x := range xs {
		if x == s {
			return true
		}
	}
	return false
}

func checkInvalidFixture(rep *Report, root string, ts *Schema, path string) {
	name := rel(root, path)
	raw, err := os.ReadFile(path)
	if err != nil {
		rep.Fail("template-invalid", name, "%v", err)
		return
	}
	var fx struct {
		Template json.RawMessage `json:"template"`
		Expected struct {
			Valid bool   `json:"valid"`
			Rule  string `json:"rule"`
		} `json:"expected"`
	}
	if err := json.Unmarshal(raw, &fx); err != nil {
		rep.Fail("template-invalid", name, "invalid JSON: %v", err)
		return
	}
	if fx.Expected.Rule == "T10" {
		rep.Note("%s: rule T10 (rehydration) is not checked by spec-check", name)
		return
	}
	vs := ValidateTemplate(ts, fx.Template)
	if len(vs) == 0 {
		rep.Fail("template-invalid", name, "validator accepts the template but the fixture expects rule %s", fx.Expected.Rule)
		return
	}
	if vs[0].Rule != fx.Expected.Rule {
		rep.Fail("template-invalid", name, "lowest violated rule is %s (%s), fixture expects %s", vs[0].Rule, vs[0].Msg, fx.Expected.Rule)
		return
	}
	rep.Pass()
}

// checkSeedTemplates accepts a template, an array of templates, or an object with a "templates" array.
func checkSeedTemplates(rep *Report, root string, ts *Schema, path string) {
	name := rel(root, path)
	raw, err := os.ReadFile(path)
	if err != nil {
		rep.Fail("seed-template", name, "%v", err)
		return
	}
	var items []json.RawMessage
	var arr []json.RawMessage
	var obj map[string]json.RawMessage
	switch {
	case json.Unmarshal(raw, &arr) == nil:
		items = arr
	case json.Unmarshal(raw, &obj) == nil:
		if t, ok := obj["templates"]; ok {
			if err := json.Unmarshal(t, &items); err != nil {
				rep.Fail("seed-template", name, "\"templates\" is not an array: %v", err)
				return
			}
		} else {
			items = []json.RawMessage{raw}
		}
	default:
		rep.Fail("seed-template", name, "not valid JSON")
		return
	}
	good := true
	for i, it := range items {
		for _, v := range ValidateTemplate(ts, it) {
			good = false
			rep.Fail("seed-template", name, "item %d: %s", i, v)
		}
		checkScrubbedSample(rep, name, i, it, &good)
	}
	if good {
		rep.Pass()
	}
}

// checkScrubbedSample: a scrubbed_sample must contain no run of 4 or more digits.
var digitRun = regexp.MustCompile(`[0-9]{4,}`)

func checkScrubbedSample(rep *Report, name string, i int, raw json.RawMessage, good *bool) {
	var t struct {
		Sample string `json:"scrubbed_sample"`
	}
	json.Unmarshal(raw, &t)
	if digitRun.MatchString(t.Sample) {
		*good = false
		rep.Fail("seed-template", name, "item %d: scrubbed_sample contains a run of 4 or more digits", i)
	}
}

// CheckCatalog validates catalog fixtures and snapshot seeds against catalog.schema.json.
func CheckCatalog(rep *Report, root string, cs *Schema) {
	for _, d := range []string{catalogFixtures, filepath.Join(seedsDir, "catalog")} {
		dir := filepath.Join(root, d)
		if !dirExists(dir) {
			rep.Note("%s not found, skipped", d)
			continue
		}
		for _, f := range walkFiles(dir, ".json") {
			raw, err := os.ReadFile(f)
			if err != nil {
				rep.Fail("catalog", rel(root, f), "%v", err)
				continue
			}
			var probe map[string]json.RawMessage
			if json.Unmarshal(raw, &probe) != nil {
				rep.Fail("catalog", rel(root, f), "not a JSON object")
				continue
			}
			if _, ok := probe["snapshot_version"]; !ok {
				continue // key file or other non-snapshot
			}
			if _, ok := probe["signature"]; ok {
				continue // detached signature envelope
			}
			if cs == nil {
				continue
			}
			if err := cs.Validate(raw); err != nil {
				rep.Fail("catalog", rel(root, f), "%v", err)
				continue
			}
			rep.Pass()
		}
	}
}

// CheckBenefits checks that benefits fixtures are well formed.
func CheckBenefits(rep *Report, root string, cs *Schema) {
	dir := filepath.Join(root, benefitsFixtures)
	if !dirExists(dir) {
		rep.Note("%s not found, skipped", benefitsFixtures)
		return
	}
	asOf := regexp.MustCompile(`^\d{4}-\d{2}-\d{2}$`)
	for _, f := range jsonFiles(dir) {
		name := rel(root, f)
		raw, err := os.ReadFile(f)
		if err != nil {
			rep.Fail("benefits", name, "%v", err)
			continue
		}
		var fx map[string]json.RawMessage
		if err := json.Unmarshal(raw, &fx); err != nil {
			rep.Fail("benefits", name, "invalid JSON: %v", err)
			continue
		}
		good := true
		bad := func(f string, a ...any) { good = false; rep.Fail("benefits", name, f, a...) }
		for _, k := range []string{"name", "description", "as_of", "catalog", "instruments", "events", "expected"} {
			if _, ok := fx[k]; !ok {
				bad("missing required key %q", k)
			}
		}
		var s string
		if json.Unmarshal(fx["as_of"], &s) != nil || !asOf.MatchString(s) {
			bad("as_of must be a YYYY-MM-DD string")
		}
		for _, k := range []string{"instruments", "events"} {
			var a []json.RawMessage
			if json.Unmarshal(fx[k], &a) != nil {
				bad("%q must be an array", k)
			}
		}
		var ev []struct {
			Type string `json:"type"`
		}
		if json.Unmarshal(fx["events"], &ev) == nil {
			for i, e := range ev {
				if e.Type == "" {
					bad("events[%d] has no type discriminator", i)
				}
			}
		}
		var ex map[string]json.RawMessage
		if json.Unmarshal(fx["expected"], &ex) != nil {
			bad("expected must be an object")
		}
		if cs != nil && fx["catalog"] != nil {
			if err := cs.Validate(fx["catalog"]); err != nil {
				bad("catalog is not a valid snapshot: %v", err)
			}
		}
		if good {
			rep.Pass()
		}
	}
}
