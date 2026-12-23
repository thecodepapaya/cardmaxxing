package main

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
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
	// The callback never returns an error (unreadable entries are skipped), so WalkDir cannot fail.
	_ = filepath.WalkDir(dir, func(p string, d os.DirEntry, err error) error {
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
	for _, sub := range []string{"templates", "templates-more"} {
		sd := filepath.Join(root, seedsDir, sub)
		if !dirExists(sd) {
			rep.Note("%s/%s not found, skipped", seedsDir, sub)
			continue
		}
		for _, f := range walkFiles(sd, ".json") {
			checkSeedTemplates(rep, root, ts, f)
		}
	}
}

// seedJSONKind tells template files apart from the other JSON files that live next
// to them in db/seeds (sample message sets and sender registries). It returns the
// template items, or skip with a reason. Anything it cannot place is treated as
// templates, so a malformed template file still fails instead of being skipped.
func seedJSONKind(raw []byte) (items []json.RawMessage, skip string, err error) {
	hasAny := func(m map[string]json.RawMessage, keys ...string) bool {
		for _, k := range keys {
			if _, ok := m[k]; ok {
				return true
			}
		}
		return false
	}
	var arr []json.RawMessage
	if json.Unmarshal(raw, &arr) == nil {
		templ, samples := 0, 0
		for _, it := range arr {
			var m map[string]json.RawMessage
			if json.Unmarshal(it, &m) != nil {
				continue
			}
			if hasAny(m, "pattern", "format_version") {
				templ++
			} else if hasAny(m, "sms") {
				samples++
			}
		}
		if templ == 0 && samples > 0 && samples == len(arr) {
			return nil, "sample messages", nil
		}
		return arr, "", nil
	}
	var obj map[string]json.RawMessage
	if err := json.Unmarshal(raw, &obj); err != nil {
		return nil, "", fmt.Errorf("not valid JSON")
	}
	switch {
	case hasAny(obj, "templates"):
		if err := json.Unmarshal(obj["templates"], &items); err != nil {
			return nil, "", fmt.Errorf("\"templates\" is not an array: %v", err)
		}
		return items, "", nil
	case hasAny(obj, "pattern", "format_version"):
		return []json.RawMessage{raw}, "", nil
	case hasAny(obj, "samples_format", "samples"):
		return nil, "sample messages", nil
	case hasAny(obj, "registry_format"):
		return nil, "sender registry", nil
	}
	return []json.RawMessage{raw}, "", nil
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
	if fx.Expected.Valid {
		rep.Fail("template-invalid", name, "invalid-template fixture must have expected.valid = false")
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
	items, skip, err := seedJSONKind(raw)
	if err != nil {
		rep.Fail("seed-template", name, "%v", err)
		return
	}
	if skip != "" {
		rep.Note("%s: %s, not templates, skipped", name, skip)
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
	if err := json.Unmarshal(raw, &t); err != nil {
		*good = false
		rep.Fail("seed-template", name, "item %d: %v", i, err)
		return
	}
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
			if _, ok := probe["public_key_base64"]; ok {
				rep.Note("%s: signing key file, not a snapshot, skipped", rel(root, f))
				continue
			}
			if _, hasSig := probe["signature"]; hasSig {
				if _, hasSum := probe["sha256"]; hasSum {
					rep.Note("%s: signature envelope, not a snapshot, skipped", rel(root, f))
					continue
				}
			}
			if d != catalogFixtures {
				// db/seeds/catalog also keeps the seed tool's input data; only a
				// file shaped like a snapshot is a snapshot seed.
				if _, ok := probe["snapshot_version"]; !ok {
					rep.Note("%s: not a catalog snapshot (no snapshot_version), skipped", rel(root, f))
					continue
				}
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
