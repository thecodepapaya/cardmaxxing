package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"sort"
	"strings"
	"time"

	"cccompare.app/db/seeds/templates/checker/tpl"
)

// SampleRun is the outcome of running one sample against the whole library.
type SampleRun struct {
	Sample  *Sample
	Name    string
	Outcome tpl.Outcome
}

// RunSamples runs every sample against every library template (active and
// candidate alike, so a template that steals another's messages is caught).
func RunSamples(lib *Library) ([]SampleRun, problems) {
	var errs problems
	e, err := tpl.NewEngine(lib.Templates)
	if err != nil {
		errs.add("compile: %v", err)
		return nil, errs
	}
	positives := map[string]int{}
	var runs []SampleRun
	negCount := map[string]int{}
	for _, s := range lib.Samples {
		received, _ := time.Parse(time.RFC3339, s.ReceivedAt)
		out := e.Process(tpl.Input{Sender: s.Sender, Body: s.SMS, ReceivedAt: received, Mode: tpl.ModeNew}, nil)
		var name string
		if s.TemplateID == nil {
			negCount[s.bank]++
			name = fmt.Sprintf("%s-negative-%d", s.bank, negCount[s.bank])
			if out.Result != nil {
				errs.add("%s: negative sample matched %s", name, out.Result.TemplateID)
			}
		} else {
			id := *s.TemplateID
			positives[id]++
			name = fmt.Sprintf("%s-s%d", id, positives[id])
			if _, ok := lib.Raw[id]; !ok {
				errs.add("%s: template %s is not in the library", name, id)
				continue
			}
			if lib.Bank[id] != s.bank {
				errs.add("%s: sample is in samples/%s.json but the template is in library/%s.json", name, s.bank, lib.Bank[id])
			}
			switch {
			case out.Result == nil:
				errs.add("%s: no template matched; attempts %v", name, out.Attempts)
				continue
			case out.Result.TemplateID != id:
				errs.add("%s: matched %s instead of %s", name, out.Result.TemplateID, id)
				continue
			}
			if err := sameFields(out.Result.Fields, s.Fields); err != nil {
				errs.add("%s: fields: %v", name, err)
			}
		}
		runs = append(runs, SampleRun{Sample: s, Name: name, Outcome: out})
	}
	for _, t := range lib.Templates {
		if positives[t.ID] == 0 {
			errs.add("%s: no positive sample", t.ID)
		}
	}
	return runs, errs
}

func sameFields(got map[string]any, want map[string]any) error {
	g, _ := json.Marshal(got)
	w, _ := json.Marshal(want)
	var gv, wv any
	_ = json.Unmarshal(g, &gv)
	_ = json.Unmarshal(w, &wv)
	gb, _ := json.Marshal(gv)
	wb, _ := json.Marshal(wv)
	if !bytes.Equal(gb, wb) {
		return fmt.Errorf("\n   got  %s\n   want %s", gb, wb)
	}
	return nil
}

// BuildFixtures renders one conformance fixture (template-format.md 13) per
// sample. Each fixture carries the templates that were tried, in trial order,
// so it is self-contained and reproduces the same attempts list.
func BuildFixtures(lib *Library, runs []SampleRun) (map[string][]byte, error) {
	byID := map[string]*tpl.Template{}
	for _, t := range lib.Templates {
		byID[t.ID] = t
	}
	out := map[string][]byte{}
	for _, r := range runs {
		s := r.Sample
		var ts []json.RawMessage
		for _, a := range r.Outcome.Attempts {
			b, err := marshalCompact(byID[a.TemplateID])
			if err != nil {
				return nil, err
			}
			ts = append(ts, b)
		}
		desc := s.Description
		if s.TemplateID != nil {
			lead := "Seed sample for " + *s.TemplateID + "."
			if desc == "" {
				desc = lead
			} else {
				desc = lead + " " + desc
			}
		}
		attempts := r.Outcome.Attempts
		if attempts == nil {
			attempts = []tpl.Attempt{}
		}
		f := tpl.Fixture{
			FixtureFormat: 1,
			Name:          r.Name,
			Description:   desc,
			Templates:     ts,
			Sender:        s.Sender,
			ReceivedAt:    s.ReceivedAt,
			SMS:           s.SMS,
			Expected: tpl.FixtureExpected{
				CanonicalText:    r.Outcome.CanonicalText,
				NormalizedSender: r.Outcome.NormalizedSender,
				Attempts:         attempts,
				Match:            r.Outcome.Result != nil,
				Result:           r.Outcome.Result,
			},
		}
		if f.Templates == nil {
			f.Templates = []json.RawMessage{}
		}
		b, err := marshalIndent(f)
		if err != nil {
			return nil, err
		}
		out[r.Name+".json"] = b
	}
	return out, nil
}

func marshalCompact(v any) ([]byte, error) {
	var buf bytes.Buffer
	enc := json.NewEncoder(&buf)
	enc.SetEscapeHTML(false)
	if err := enc.Encode(v); err != nil {
		return nil, err
	}
	return bytes.TrimRight(buf.Bytes(), "\n"), nil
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

// ---- seed.sql ----

func sqlString(s string) string {
	return "'" + strings.ReplaceAll(s, "'", "''") + "'"
}

func sqlNullable(s *string) string {
	if s == nil {
		return "NULL"
	}
	return sqlString(*s)
}

func sqlArray(ss []string) string {
	q := make([]string, len(ss))
	for i, s := range ss {
		q[i] = sqlString(s)
	}
	return "ARRAY[" + strings.Join(q, ", ") + "]::text[]"
}

// BuildSQL renders seed.sql: issuers (only when no issuer with that id or
// name exists), senders, and templates, all idempotent.
func BuildSQL(lib *Library) []byte {
	var b strings.Builder
	b.WriteString(`-- SMS sender registry and curated SMS templates.
-- GENERATED by db/seeds/templates/checker ("go run . generate") from
-- senders.json and library/*.json. Do not edit by hand; edit the JSON and
-- regenerate. Safe to apply more than once.
--
-- Issuers use the catalog seed's ids and exact names (db/seeds/catalog), so
-- this file and the catalog seed load in either order without duplicates.
-- An issuer is inserted only when no issuer with the same id or name exists.
-- Senders resolve their issuer by id first, then by name. Templates get their
-- version from the sms_templates_versioning trigger.

-- Patterns below are standard strings (backslashes literal). On is the
-- server default; set it at session level so it also holds under plain psql.
SET standard_conforming_strings = on;

`)
	b.WriteString("INSERT INTO issuers (id, name, short_name, website)\nSELECT v.id, v.name, v.short_name, v.website\nFROM (VALUES\n")
	for i, is := range lib.Registry.Issuers {
		sep := ","
		if i == len(lib.Registry.Issuers)-1 {
			sep = ""
		}
		fmt.Fprintf(&b, "    (%s, %s, %s, %s::text)%s\n", sqlString(is.ID), sqlString(is.Name), sqlString(is.ShortName), sqlNullable(is.Website), sep)
	}
	b.WriteString(") AS v(id, name, short_name, website)\nWHERE NOT EXISTS (SELECT 1 FROM issuers i WHERE i.id = v.id OR lower(i.name) = lower(v.name));\n\n")

	issuerName := map[string]string{}
	for _, is := range lib.Registry.Issuers {
		issuerName[is.ID] = is.Name
	}
	b.WriteString("INSERT INTO senders (id, issuer_id, display_name, kind)\nSELECT v.id,\n       (SELECT i.id FROM issuers i\n         WHERE i.id = v.issuer_id OR lower(i.name) = lower(v.issuer_name)\n         ORDER BY (i.id = v.issuer_id) DESC, i.id LIMIT 1),\n       v.display_name, v.kind\nFROM (VALUES\n")
	for i, s := range lib.Registry.Senders {
		sep := ","
		if i == len(lib.Registry.Senders)-1 {
			sep = ""
		}
		fmt.Fprintf(&b, "    (%s, %s, %s, %s, %s)%s\n", sqlString(s.ID), sqlString(s.IssuerID), sqlString(issuerName[s.IssuerID]),
			sqlString(s.DisplayName), sqlString(s.Kind), sep)
	}
	b.WriteString(") AS v(id, issuer_id, issuer_name, display_name, kind)\nON CONFLICT (id) DO NOTHING;\n\n")

	ts := append([]*tpl.Template(nil), lib.Templates...)
	sort.SliceStable(ts, func(i, j int) bool { return ts[i].Version < ts[j].Version })
	for _, t := range ts {
		fields, _ := marshalCompact(t.Fields)
		rail := "NULL"
		if t.Rail != nil {
			rail = sqlString(*t.Rail)
		}
		fmt.Fprintf(&b, "INSERT INTO sms_templates (id, format_version, senders, event_type, rail, funding_source, pattern, fields, priority, status, origin, description)\nVALUES (%s, %d, %s, %s, %s, %s,\n        %s,\n        %s::jsonb,\n        %d, %s, %s,\n        %s)\nON CONFLICT DO NOTHING;\n\n",
			sqlString(t.ID), t.FormatVersion, sqlArray(t.Senders), sqlString(t.EventType), rail, sqlString(t.FundingSource),
			sqlString(t.Pattern), sqlString(string(fields)), t.Priority, sqlString(t.Status), sqlString(t.Origin), sqlString(t.Description))
	}
	return []byte(b.String())
}
