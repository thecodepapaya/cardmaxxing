package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"time"

	"thecodepapaya.dev/cardmaxxing/db/seeds/templates/checker/tpl"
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

// The SQL seed is not written here: db/seeds/build.py merges this library with
// db/seeds/templates-more into db/seeds/0300_sms_senders_templates.sql.
