package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"reflect"
	"sort"
	"strings"
	"time"
)

// Registry is senders.json, in the shape of db/seeds/templates/senders.json.
type Registry struct {
	RegistryFormat   int             `json:"registry_format"`
	Updated          string          `json:"updated"`
	HeaderConvention json.RawMessage `json:"header_convention"`
	Issuers          []struct {
		ID        string `json:"id"`
		Name      string `json:"name"`
		ShortName string `json:"short_name"`
		Website   string `json:"website,omitempty"`
	} `json:"issuers"`
	Senders []struct {
		Key         string   `json:"id"`
		IssuerID    string   `json:"issuer_id"`
		DisplayName string   `json:"display_name"`
		Kind        string   `json:"kind"`
		Confirmed   bool     `json:"confirmed"`
		SeenAs      []string `json:"seen_as"`
		Notes       string   `json:"notes"`
	} `json:"senders"`
}

// Sample is one entry of samples/<issuer>.json.
type Sample struct {
	Name           string         `json:"name"`
	Description    string         `json:"description"`
	TemplateID     *string        `json:"template_id"`
	Sender         string         `json:"sender"`
	ReceivedAt     string         `json:"received_at"`
	SMS            string         `json:"sms"`
	ExpectedFields map[string]any `json:"expected_fields,omitempty"`
	file           string
}

// Library is everything under db/seeds/templates-more/cards.
type Library struct {
	Root      string
	Registry  Registry
	Templates []Template
	RawByID   map[string]json.RawMessage
	FileByID  map[string]string
	Samples   []Sample
}

// LoadLibrary reads senders.json, templates/*.json and samples/*.json.
func LoadLibrary(root string) (*Library, error) {
	lib := &Library{Root: root, RawByID: map[string]json.RawMessage{}, FileByID: map[string]string{}}
	b, err := os.ReadFile(filepath.Join(root, "senders.json"))
	if err != nil {
		return nil, err
	}
	dec := json.NewDecoder(bytes.NewReader(b))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&lib.Registry); err != nil {
		return nil, fmt.Errorf("senders.json: %w", err)
	}
	files, _ := filepath.Glob(filepath.Join(root, "templates", "*.json"))
	sort.Strings(files)
	for _, f := range files {
		b, err := os.ReadFile(f)
		if err != nil {
			return nil, err
		}
		var raws []json.RawMessage
		if err := json.Unmarshal(b, &raws); err != nil {
			return nil, fmt.Errorf("%s: %w", f, err)
		}
		for _, raw := range raws {
			var t Template
			if err := json.Unmarshal(raw, &t); err != nil {
				return nil, fmt.Errorf("%s: %w", f, err)
			}
			if _, dup := lib.RawByID[t.ID]; dup {
				return nil, fmt.Errorf("duplicate template id %s", t.ID)
			}
			lib.RawByID[t.ID] = raw
			lib.FileByID[t.ID] = filepath.Base(f)
			lib.Templates = append(lib.Templates, t)
		}
	}
	files, _ = filepath.Glob(filepath.Join(root, "samples", "*.json"))
	sort.Strings(files)
	for _, f := range files {
		b, err := os.ReadFile(f)
		if err != nil {
			return nil, err
		}
		var doc struct {
			Samples []Sample `json:"samples"`
		}
		dec := json.NewDecoder(bytes.NewReader(b))
		dec.DisallowUnknownFields()
		if err := dec.Decode(&doc); err != nil {
			return nil, fmt.Errorf("%s: %w", f, err)
		}
		for i := range doc.Samples {
			doc.Samples[i].file = strings.TrimSuffix(filepath.Base(f), ".json")
		}
		lib.Samples = append(lib.Samples, doc.Samples...)
	}
	return lib, nil
}

// Check validates the library and runs every sample. It returns one line
// per problem; an empty slice means the library is clean.
func (lib *Library) Check() []string {
	var problems []string
	fail := func(f string, a ...any) { problems = append(problems, fmt.Sprintf(f, a...)) }

	// Registry.
	issuers := map[string]bool{}
	for _, is := range lib.Registry.Issuers {
		if !reIssuerID.MatchString(is.ID) || is.Name == "" || len(is.ShortName) < 1 || len(is.ShortName) > 24 {
			fail("registry: bad issuer %+v", is)
		}
		if issuers[is.ID] {
			fail("registry: duplicate issuer %s", is.ID)
		}
		issuers[is.ID] = true
	}
	senders := map[string]bool{}
	for _, s := range lib.Registry.Senders {
		if !reSenderID.MatchString(s.Key) {
			fail("registry: bad sender key %q", s.Key)
		}
		if n, ok := NormalizeSender(s.Key); !ok || n != s.Key {
			fail("registry: sender key %q is not in normalised form", s.Key)
		}
		if senders[s.Key] {
			fail("registry: duplicate sender %s", s.Key)
		}
		senders[s.Key] = true
		if !issuers[s.IssuerID] {
			fail("registry: sender %s names unknown issuer %s", s.Key, s.IssuerID)
		}
		if s.Kind != "transactional" && s.Kind != "service" && s.Kind != "promotional" {
			fail("registry: sender %s has bad kind %q", s.Key, s.Kind)
		}
		if strings.TrimSpace(s.DisplayName) == "" || strings.TrimSpace(s.Notes) == "" {
			fail("registry: sender %s needs display_name and notes", s.Key)
		}
		// An unconfirmed header (no captured message behind it) may be
		// registered, as in the sibling registries, but its notes must say so.
		if !s.Confirmed && !strings.Contains(strings.ToLower(s.Notes), "unconfirmed") {
			fail("registry: sender %s is unconfirmed; its notes must say so and GAPS.md must list it", s.Key)
		}
		if len(s.SeenAs) == 0 {
			fail("registry: sender %s needs seen_as", s.Key)
		}
		for _, h := range s.SeenAs {
			if n, ok := NormalizeSender(h); !ok || n != s.Key {
				fail("registry: sender %s lists seen_as %q, which normalises elsewhere", s.Key, h)
			}
		}
	}

	// Templates.
	patterns := map[string]string{}
	for _, t := range lib.Templates {
		raw := lib.RawByID[t.ID]
		vs, _ := Validate(raw)
		for _, v := range vs {
			fail("template %s: %s", t.ID, v)
		}
		for _, s := range t.Senders {
			if !senders[s] {
				fail("template %s: sender %s is not in senders.json", t.ID, s)
			}
		}
		// candidate is allowed for formats not confirmed by a captured
		// message: it is seeded but kept out of the shared feed until
		// reviewed (template-format.md section 10).
		if t.Origin != "curated" || (t.Status != "active" && t.Status != "candidate") || t.ScrubbedSample != "" {
			fail("template %s: seed templates must be curated, active or candidate, without scrubbed_sample", t.ID)
		}
		key := t.EventType + "\x00" + t.Pattern
		if other, dup := patterns[key]; dup {
			fail("template %s: same event type and pattern as %s", t.ID, other)
		}
		patterns[key] = t.ID
	}

	// Samples.
	positives := map[string]int{}
	names := map[string]bool{}
	for _, s := range lib.Samples {
		if names[s.Name] {
			fail("sample %s: duplicate name", s.Name)
		}
		names[s.Name] = true
		out, err := lib.RunSample(s)
		if err != nil {
			fail("sample %s: %v", s.Name, err)
			continue
		}
		if s.TemplateID == nil {
			if out.Result != nil {
				fail("sample %s: negative sample matched %s", s.Name, out.Result.TemplateID)
			}
			if len(s.ExpectedFields) != 0 {
				fail("sample %s: negative sample has expected_fields", s.Name)
			}
			continue
		}
		positives[*s.TemplateID]++
		if out.Result == nil {
			fail("sample %s: no template matched (attempts %v, reasons %v)", s.Name, out.Attempts, out.Reasons)
			continue
		}
		if out.Result.TemplateID != *s.TemplateID {
			fail("sample %s: matched %s, expected %s", s.Name, out.Result.TemplateID, *s.TemplateID)
			continue
		}
		got := jsonNormalize(out.Result.Fields)
		want := jsonNormalize(s.ExpectedFields)
		if !reflect.DeepEqual(got, want) {
			fail("sample %s: fields\n  got  %v\n  want %v", s.Name, got, want)
		}
	}
	for _, t := range lib.Templates {
		if positives[t.ID] == 0 {
			fail("template %s: no positive sample", t.ID)
		}
	}
	return problems
}

// RunSample processes a sample against every template in the library.
func (lib *Library) RunSample(s Sample) (MatchOutput, error) {
	at, err := time.Parse(time.RFC3339, s.ReceivedAt)
	if err != nil {
		return MatchOutput{}, fmt.Errorf("received_at: %w", err)
	}
	return Process(lib.Templates, s.Sender, s.SMS, at)
}

// Fixture is the conformance fixture of template-format.md section 13.
type Fixture struct {
	FixtureFormat int        `json:"fixture_format"`
	Name          string     `json:"name"`
	Description   string     `json:"description"`
	Templates     []Template `json:"templates"`
	Sender        string     `json:"sender"`
	ReceivedAt    string     `json:"received_at"`
	SMS           string     `json:"sms"`
	Expected      Expected   `json:"expected"`
}

// Expected is the fixture's expected block.
type Expected struct {
	CanonicalText    string    `json:"canonical_text"`
	NormalizedSender *string   `json:"normalized_sender"`
	Attempts         []Attempt `json:"attempts"`
	Match            bool      `json:"match"`
	Result           *Result   `json:"result,omitempty"`
}

// Fixtures builds one fixture per sample. A positive fixture holds only the
// template under test; a negative one holds every library template for the
// sender, so it records that none of them matches.
func (lib *Library) Fixtures() (map[string][]byte, error) {
	out := map[string][]byte{}
	byID := map[string]Template{}
	for _, t := range lib.Templates {
		byID[t.ID] = t
	}
	for _, s := range lib.Samples {
		var tpls []Template
		if s.TemplateID != nil {
			t, ok := byID[*s.TemplateID]
			if !ok {
				return nil, fmt.Errorf("sample %s: unknown template %s", s.Name, *s.TemplateID)
			}
			tpls = []Template{t}
		} else {
			n, _ := NormalizeSender(s.Sender)
			tpls = Candidates(lib.Templates, n)
		}
		at, err := time.Parse(time.RFC3339, s.ReceivedAt)
		if err != nil {
			return nil, err
		}
		mo, err := Process(tpls, s.Sender, s.SMS, at)
		if err != nil {
			return nil, err
		}
		attempts := mo.Attempts
		if attempts == nil {
			attempts = []Attempt{}
		}
		f := Fixture{
			FixtureFormat: 1, Name: s.Name, Description: s.Description, Templates: tpls,
			Sender: s.Sender, ReceivedAt: s.ReceivedAt, SMS: s.SMS,
			Expected: Expected{CanonicalText: mo.Canonical, NormalizedSender: mo.NormalizedSender,
				Attempts: attempts, Match: mo.Result != nil, Result: mo.Result},
		}
		var buf bytes.Buffer
		enc := json.NewEncoder(&buf)
		enc.SetEscapeHTML(false)
		enc.SetIndent("", "  ")
		if err := enc.Encode(f); err != nil {
			return nil, err
		}
		out[filepath.Join("fixtures", s.Name+".json")] = buf.Bytes()
	}
	return out, nil
}

func sqlQuote(s string) string { return "'" + strings.ReplaceAll(s, "'", "''") + "'" }

// SQL renders the registry and templates as an idempotent seed file.
func (lib *Library) SQL() (string, error) {
	var b strings.Builder
	b.WriteString("-- Seed: sender registry and curated SMS templates for credit card issuers and card-first brands.\n")
	b.WriteString("-- Generated from db/seeds/templates-more/cards (senders.json, templates/*.json) by its checker:\n")
	b.WriteString("--   cd db/seeds/templates-more/cards/tools/check && go run . -write\n")
	b.WriteString("-- Do not edit by hand. Every insert is ON CONFLICT DO NOTHING, so the file can run after other\n")
	b.WriteString("-- seeds that register the same issuers or senders. sms_templates.version is assigned by trigger.\n\n")

	issuerName := map[string]string{}
	b.WriteString("INSERT INTO issuers (id, name, short_name, website) VALUES\n")
	for i, is := range lib.Registry.Issuers {
		issuerName[is.ID] = is.Name
		sep := ",\n"
		if i == len(lib.Registry.Issuers)-1 {
			sep = "\n"
		}
		website := "NULL"
		if is.Website != "" {
			website = sqlQuote(is.Website)
		}
		fmt.Fprintf(&b, "    (%s, %s, %s, %s)%s", sqlQuote(is.ID), sqlQuote(is.Name), sqlQuote(is.ShortName), website, sep)
	}
	b.WriteString("ON CONFLICT DO NOTHING;\n\n")

	b.WriteString("-- The issuer is looked up by id, then by name, in case another seed registered it under another id.\n")
	b.WriteString("INSERT INTO senders (id, issuer_id, display_name, kind)\n")
	b.WriteString("SELECT v.id,\n")
	b.WriteString("       COALESCE((SELECT i.id FROM issuers i WHERE i.id = v.issuer_id),\n")
	b.WriteString("                (SELECT i.id FROM issuers i WHERE i.name = v.issuer_name)),\n")
	b.WriteString("       v.display_name, v.kind\n")
	b.WriteString("FROM (VALUES\n")
	for i, s := range lib.Registry.Senders {
		sep := ",\n"
		if i == len(lib.Registry.Senders)-1 {
			sep = "\n"
		}
		fmt.Fprintf(&b, "    (%s, %s, %s, %s, %s)%s", sqlQuote(s.Key), sqlQuote(s.IssuerID),
			sqlQuote(issuerName[s.IssuerID]), sqlQuote(s.DisplayName), sqlQuote(s.Kind), sep)
	}
	b.WriteString(") AS v(id, issuer_id, issuer_name, display_name, kind)\n")
	b.WriteString("ON CONFLICT (id) DO NOTHING;\n\n")

	b.WriteString("INSERT INTO sms_templates\n")
	b.WriteString("    (id, format_version, senders, event_type, rail, funding_source, pattern, fields, priority, status, origin, description)\n")
	b.WriteString("VALUES\n")
	for i, t := range lib.Templates {
		fields, err := json.Marshal(t.Fields)
		if err != nil {
			return "", err
		}
		quoted := make([]string, len(t.Senders))
		for j, s := range t.Senders {
			quoted[j] = sqlQuote(s)
		}
		rail := "NULL"
		if t.Rail != nil {
			rail = sqlQuote(*t.Rail)
		}
		desc := "NULL"
		if t.Description != "" {
			desc = sqlQuote(t.Description)
		}
		sep := ",\n"
		if i == len(lib.Templates)-1 {
			sep = "\n"
		}
		fmt.Fprintf(&b, "    (%s, %d, ARRAY[%s]::text[], %s, %s, %s,\n     %s,\n     %s::jsonb, %d, %s, %s,\n     %s)%s",
			sqlQuote(t.ID), t.FormatVersion, strings.Join(quoted, ", "), sqlQuote(t.EventType), rail,
			sqlQuote(t.FundingSource), sqlQuote(t.Pattern), sqlQuote(string(fields)), t.Priority,
			sqlQuote(t.Status), sqlQuote(t.Origin), desc, sep)
	}
	b.WriteString("ON CONFLICT DO NOTHING;\n")
	return b.String(), nil
}
