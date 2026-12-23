// Command check validates the bank seed library in db/seeds/templates-more/banks
// against docs/specs/template-format.md, runs every sample through the same
// order of trial a phone uses, and (with -write) regenerates the conformance
// fixtures and the SQL seed from the JSON sources.
//
//	cd db/seeds/templates-more/banks/tools/check
//	go test ./...            # engine against the spec's conformance fixtures
//	go run . -root ../..     # check library, samples, fixtures and SQL are current
//	go run . -root ../.. -write
package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"os"
	"path/filepath"
	"reflect"
	"sort"
	"strings"
	"time"
)

type Sample struct {
	TemplateID     *string        `json:"template_id"`
	Sender         string         `json:"sender"`
	ReceivedAt     string         `json:"received_at"`
	SMS            string         `json:"sms"`
	ExpectedFields map[string]any `json:"expected_fields"`
	Description    string         `json:"description"`
}

type Registry struct {
	RegistryFormat   int             `json:"registry_format"`
	Updated          string          `json:"updated"`
	HeaderConvention json.RawMessage `json:"header_convention"`
	Issuers          []struct {
		ID        string `json:"id"`
		Name      string `json:"name"`
		ShortName string `json:"short_name"`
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

var requiredKeys = []string{"format_version", "id", "version", "senders", "event_type", "rail", "funding_source", "pattern", "fields", "priority", "status", "origin"}

func decodeTemplateStrict(raw []byte) (*Template, error) {
	var keys map[string]json.RawMessage
	if err := json.Unmarshal(raw, &keys); err != nil {
		return nil, err
	}
	for _, k := range requiredKeys {
		if _, ok := keys[k]; !ok {
			return nil, fmt.Errorf("missing %s", k)
		}
	}
	if fr, ok := keys["fields"]; ok {
		var fm map[string]json.RawMessage
		if err := json.Unmarshal(fr, &fm); err != nil {
			return nil, err
		}
		for name, f := range fm {
			d := json.NewDecoder(bytes.NewReader(f))
			d.DisallowUnknownFields()
			var fs FieldSpec
			if err := d.Decode(&fs); err != nil {
				return nil, fmt.Errorf("field %s: %w", name, err)
			}
		}
	}
	d := json.NewDecoder(bytes.NewReader(raw))
	d.DisallowUnknownFields()
	var t Template
	if err := d.Decode(&t); err != nil {
		return nil, err
	}
	if err := structural(&t); err != nil {
		return nil, err
	}
	return &t, nil
}

type library struct {
	root      string
	registry  Registry
	templates []*Template
	byFile    map[string][]*Template
	samples   map[string][]Sample
}

func load(root string) (*library, error) {
	lib := &library{root: root, byFile: map[string][]*Template{}, samples: map[string][]Sample{}}
	b, err := os.ReadFile(filepath.Join(root, "senders.json"))
	if err != nil {
		return nil, err
	}
	d := json.NewDecoder(bytes.NewReader(b))
	d.DisallowUnknownFields()
	if err := d.Decode(&lib.registry); err != nil {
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
		for i, r := range raws {
			t, err := decodeTemplateStrict(r)
			if err != nil {
				return nil, fmt.Errorf("%s[%d]: T01 %w", f, i, err)
			}
			lib.templates = append(lib.templates, t)
			lib.byFile[filepath.Base(f)] = append(lib.byFile[filepath.Base(f)], t)
		}
	}
	sfiles, _ := filepath.Glob(filepath.Join(root, "samples", "*.json"))
	sort.Strings(sfiles)
	for _, f := range sfiles {
		b, err := os.ReadFile(f)
		if err != nil {
			return nil, err
		}
		d := json.NewDecoder(bytes.NewReader(b))
		d.DisallowUnknownFields()
		var ss []Sample
		if err := d.Decode(&ss); err != nil {
			return nil, fmt.Errorf("%s: %w", f, err)
		}
		lib.samples[filepath.Base(f)] = ss
	}
	return lib, nil
}

type fixture struct {
	FixtureFormat int         `json:"fixture_format"`
	Name          string      `json:"name"`
	Description   string      `json:"description"`
	Templates     []*Template `json:"templates"`
	Mode          string      `json:"mode"`
	Sender        string      `json:"sender"`
	ReceivedAt    string      `json:"received_at"`
	SMS           string      `json:"sms"`
	Expected      fixtureExp  `json:"expected"`
}

type fixtureExp struct {
	CanonicalText    string    `json:"canonical_text"`
	NormalizedSender *string   `json:"normalized_sender"`
	Attempts         []Attempt `json:"attempts"`
	Match            bool      `json:"match"`
	Result           *Result   `json:"result,omitempty"`
}

func (lib *library) check() (map[string][]byte, []error) {
	var errs []error
	fail := func(format string, a ...any) { errs = append(errs, fmt.Errorf(format, a...)) }
	out := map[string][]byte{}

	issuers := map[string]bool{}
	for _, i := range lib.registry.Issuers {
		if issuers[i.ID] {
			fail("duplicate issuer %s", i.ID)
		}
		issuers[i.ID] = true
	}
	senders := map[string]bool{}
	for _, s := range lib.registry.Senders {
		if !senderValidRe.MatchString(s.Key) || senders[s.Key] {
			fail("bad or duplicate sender key %s", s.Key)
		}
		if !issuers[s.IssuerID] {
			fail("sender %s names unknown issuer %s", s.Key, s.IssuerID)
		}
		switch s.Kind {
		case "transactional", "service", "promotional":
		default:
			fail("sender %s kind %s", s.Key, s.Kind)
		}
		for _, raw := range s.SeenAs {
			if n, ok := NormalizeSender(raw); !ok || n != s.Key {
				fail("sender %s: seen_as %q does not normalise to it", s.Key, raw)
			}
		}
		if s.Confirmed != (len(s.SeenAs) > 0) {
			fail("sender %s: confirmed must be true exactly when seen_as is non-empty", s.Key)
		}
		senders[s.Key] = true
	}

	ids := map[string]*Template{}
	patterns := map[string]string{}
	for _, t := range lib.templates {
		if ids[t.ID] != nil {
			fail("duplicate template id %s", t.ID)
		}
		ids[t.ID] = t
		if err := Validate(t); err != nil {
			fail("template %s: %v", t.ID, err)
		}
		if t.Origin != "curated" || t.Status != "active" || t.ScrubbedSample != "" {
			fail("template %s: seed templates must be curated, active, without scrubbed_sample", t.ID)
		}
		for _, s := range t.Senders {
			if !senders[s] {
				fail("template %s: sender %s not in senders.json", t.ID, s)
			}
		}
		key := t.EventType + "\x00" + t.Pattern
		if other, ok := patterns[key]; ok {
			fail("templates %s and %s share event type and pattern", other, t.ID)
		}
		patterns[key] = t.ID
	}

	positives := map[string]int{}
	sampleFiles := make([]string, 0, len(lib.samples))
	for f := range lib.samples {
		sampleFiles = append(sampleFiles, f)
	}
	sort.Strings(sampleFiles)
	for _, f := range sampleFiles {
		for i, s := range lib.samples[f] {
			label := fmt.Sprintf("%s[%d]", f, i)
			at, err := time.Parse(time.RFC3339, s.ReceivedAt)
			if err != nil {
				fail("%s: received_at: %v", label, err)
				continue
			}
			// Library-wide trial: the intended template must win against every
			// template of the library for this sender, with fresh state.
			state := map[string]*State{}
			for _, t := range lib.templates {
				state[t.ID] = &State{FirstSeenAt: at}
			}
			norm, valid, attempts, res := Match(lib.templates, state, s.Sender, s.SMS, at, "new")
			if !valid {
				fail("%s: sender %q is invalid", label, s.Sender)
				continue
			}
			if !senders[norm] {
				fail("%s: sender %s not in registry", label, norm)
			}
			if s.TemplateID == nil {
				if res != nil {
					fail("%s: negative sample matched %s", label, res.TemplateID)
				}
				continue
			}
			want := ids[*s.TemplateID]
			if want == nil {
				fail("%s: unknown template %s", label, *s.TemplateID)
				continue
			}
			if res == nil {
				fail("%s: no match; attempts %v", label, attempts)
				continue
			}
			if res.TemplateID != want.ID {
				fail("%s: matched %s, want %s", label, res.TemplateID, want.ID)
				continue
			}
			var got, exp any
			_ = json.Unmarshal([]byte(mustJSON(res.Fields)), &got)
			_ = json.Unmarshal([]byte(mustJSON(s.ExpectedFields)), &exp)
			if !reflect.DeepEqual(got, exp) {
				fail("%s: fields\n  got  %s\n  want %s", label, mustJSON(got), mustJSON(exp))
				continue
			}
			positives[want.ID]++

			// Conformance fixture in the spec's format: this one template alone.
			st := map[string]*State{want.ID: {FirstSeenAt: at}}
			n2, _, att2, res2 := Match([]*Template{want}, st, s.Sender, s.SMS, at, "new")
			name := fmt.Sprintf("%s-%d", want.ID, positives[want.ID])
			fx := fixture{
				FixtureFormat: 1,
				Name:          name,
				Description:   s.Description + " Synthetic sample; all digits, names and merchants are invented.",
				Templates:     []*Template{want},
				Mode:          "new",
				Sender:        s.Sender,
				ReceivedAt:    s.ReceivedAt,
				SMS:           s.SMS,
				Expected: fixtureExp{
					CanonicalText:    Canonical(s.SMS),
					NormalizedSender: &n2,
					Attempts:         att2,
					Match:            res2 != nil,
					Result:           res2,
				},
			}
			b, _ := marshalIndent(fx)
			out[filepath.Join("fixtures", name+".json")] = b
		}
	}
	for _, t := range lib.templates {
		if positives[t.ID] == 0 {
			fail("template %s has no positive sample", t.ID)
		}
	}
	out["banks.sql"] = lib.sql()
	return out, errs
}

func marshalIndent(v any) ([]byte, error) {
	var buf bytes.Buffer
	enc := json.NewEncoder(&buf)
	enc.SetEscapeHTML(false)
	enc.SetIndent("", "  ")
	if err := enc.Encode(v); err != nil {
		return nil, err
	}
	return buf.Bytes(), nil
}

func sqlString(s string) string { return "'" + strings.ReplaceAll(s, "'", "''") + "'" }

func (lib *library) sql() []byte {
	var b strings.Builder
	b.WriteString(`-- Generated by db/seeds/templates-more/banks/tools/check (go run . -root ../.. -write).
-- Do not edit by hand: edit senders.json and templates/*.json, then regenerate.
--
-- Issuers, sender registry and curated SMS templates for additional bank-account,
-- UPI and partner-bank senders. Idempotent: every insert skips rows that already
-- exist, so it is safe next to db/seeds/templates and the catalog seeds.
-- sms_templates.version is assigned by the sms_templates_versioning trigger.

`)
	b.WriteString(`-- Issuers are inserted only when no issuer with the same id exists and none
-- carries this name as its name or short name, so an issuer seeded earlier
-- (catalog or db/seeds/templates) under another id wins. Names use the short
-- form of db/seeds/templates/senders.json ("Federal Bank", not the legal name).
INSERT INTO issuers (id, name, short_name)
SELECT v.id, v.name, v.short_name
  FROM (VALUES
`)
	for i, is := range lib.registry.Issuers {
		sep := ","
		if i == len(lib.registry.Issuers)-1 {
			sep = ""
		}
		fmt.Fprintf(&b, "    (%s, %s, %s)%s\n", sqlString(is.ID), sqlString(is.Name), sqlString(is.ShortName), sep)
	}
	b.WriteString(`  ) AS v(id, name, short_name)
 WHERE NOT EXISTS (SELECT 1 FROM issuers i
                    WHERE i.id = v.id OR lower(i.name) = lower(v.name) OR lower(i.short_name) = lower(v.name))
ON CONFLICT DO NOTHING;

`)

	names := map[string]string{}
	for _, is := range lib.registry.Issuers {
		names[is.ID] = is.Name
	}
	b.WriteString(`-- A sender's issuer resolves by id first, then by name, then by short name.
INSERT INTO senders (id, issuer_id, display_name, kind)
SELECT v.id,
       (SELECT i.id FROM issuers i
         WHERE i.id = v.issuer_id OR lower(i.name) = lower(v.issuer_name) OR lower(i.short_name) = lower(v.issuer_name)
         ORDER BY (i.id = v.issuer_id) DESC, (lower(i.name) = lower(v.issuer_name)) DESC, i.id LIMIT 1),
       v.display_name, v.kind
  FROM (VALUES
`)
	for i, s := range lib.registry.Senders {
		sep := ","
		if i == len(lib.registry.Senders)-1 {
			sep = ""
		}
		fmt.Fprintf(&b, "    (%s, %s, %s, %s, %s)%s\n", sqlString(s.Key), sqlString(s.IssuerID), sqlString(names[s.IssuerID]), sqlString(s.DisplayName), sqlString(s.Kind), sep)
	}
	b.WriteString("  ) AS v(id, issuer_id, issuer_name, display_name, kind)\nON CONFLICT DO NOTHING;\n\n")

	files := make([]string, 0, len(lib.byFile))
	for f := range lib.byFile {
		files = append(files, f)
	}
	sort.Strings(files)
	for _, f := range files {
		fmt.Fprintf(&b, "-- templates/%s\n", f)
		for _, t := range lib.byFile[f] {
			fields, _ := json.Marshal(t.Fields)
			rail := "NULL"
			if t.Rail != nil {
				rail = sqlString(*t.Rail)
			}
			arr := make([]string, len(t.Senders))
			for i, s := range t.Senders {
				arr[i] = sqlString(s)
			}
			fmt.Fprintf(&b, "INSERT INTO sms_templates (id, format_version, senders, event_type, rail, funding_source, pattern, fields, priority, status, origin, description)\nVALUES (%s, %d, ARRAY[%s]::text[], %s, %s, %s,\n        %s,\n        %s::jsonb, %d, %s, %s,\n        %s)\nON CONFLICT DO NOTHING;\n",
				sqlString(t.ID), t.FormatVersion, strings.Join(arr, ", "), sqlString(t.EventType), rail, sqlString(t.FundingSource),
				sqlString(t.Pattern), sqlString(string(fields)), t.Priority, sqlString(t.Status), sqlString(t.Origin), sqlString(t.Description))
		}
		b.WriteString("\n")
	}
	return []byte(b.String())
}

func main() {
	root := flag.String("root", "../..", "path to db/seeds/templates-more/banks")
	write := flag.Bool("write", false, "rewrite fixtures/ and banks.sql")
	flag.Parse()
	lib, err := load(*root)
	if err != nil {
		fmt.Fprintln(os.Stderr, "load:", err)
		os.Exit(1)
	}
	out, errs := lib.check()
	if len(errs) > 0 {
		for _, e := range errs {
			fmt.Fprintln(os.Stderr, "FAIL", e)
		}
		os.Exit(1)
	}
	stale := lib.compareOutputs(out, *write)
	if len(stale) > 0 && !*write {
		for _, s := range stale {
			fmt.Fprintln(os.Stderr, "STALE", s)
		}
		fmt.Fprintln(os.Stderr, "generated files are out of date; run with -write")
		os.Exit(1)
	}
	nSamples := 0
	for _, ss := range lib.samples {
		nSamples += len(ss)
	}
	fmt.Printf("ok: %d senders, %d templates, %d samples, %d fixtures\n", len(lib.registry.Senders), len(lib.templates), nSamples, len(out)-1)
}

// compareOutputs reports generated files that differ from disk; with write it
// replaces them and removes fixtures that are no longer generated.
func (lib *library) compareOutputs(out map[string][]byte, write bool) []string {
	var stale []string
	existing, _ := filepath.Glob(filepath.Join(lib.root, "fixtures", "*.json"))
	for _, f := range existing {
		rel, _ := filepath.Rel(lib.root, f)
		if _, ok := out[rel]; !ok {
			stale = append(stale, rel+" (orphan)")
			if write {
				_ = os.Remove(f)
			}
		}
	}
	keys := make([]string, 0, len(out))
	for k := range out {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, k := range keys {
		p := filepath.Join(lib.root, k)
		cur, err := os.ReadFile(p)
		if err == nil && bytes.Equal(cur, out[k]) {
			continue
		}
		if err != nil && !errors.Is(err, os.ErrNotExist) {
			stale = append(stale, k+": "+err.Error())
			continue
		}
		stale = append(stale, k)
		if write {
			_ = os.MkdirAll(filepath.Dir(p), 0o755)
			if err := os.WriteFile(p, out[k], 0o644); err != nil {
				fmt.Fprintln(os.Stderr, "write:", err)
				os.Exit(1)
			}
		}
	}
	return stale
}
