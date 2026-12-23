package tpl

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

// Fixture is a top-level conformance fixture (template-format.md 13).
type Fixture struct {
	FixtureFormat int                        `json:"fixture_format"`
	Name          string                     `json:"name"`
	Description   string                     `json:"description"`
	Templates     []json.RawMessage          `json:"templates"`
	TemplateState map[string]FixtureState    `json:"template_state,omitempty"`
	Mode          string                     `json:"mode,omitempty"`
	Sender        string                     `json:"sender"`
	ReceivedAt    string                     `json:"received_at"`
	SMS           string                     `json:"sms"`
	Expected      FixtureExpected            `json:"expected"`
	Rehydration   []FixtureRehydration       `json:"rehydration,omitempty"`
}

// FixtureState is one template's local state.
type FixtureState struct {
	FirstSeenAt   string  `json:"first_seen_at"`
	LastMatchedAt *string `json:"last_matched_at"`
}

// FixtureExpected is the expected outcome.
type FixtureExpected struct {
	CanonicalText      string                  `json:"canonical_text"`
	NormalizedSender   *string                 `json:"normalized_sender"`
	Attempts           []Attempt               `json:"attempts"`
	Match              bool                    `json:"match"`
	Result             *Result                 `json:"result,omitempty"`
	TemplateStateAfter map[string]FixtureState `json:"template_state_after,omitempty"`
}

// FixtureRehydration is one rehydrated text.
type FixtureRehydration struct {
	SampleSet      string         `json:"sample_set"`
	Text           string         `json:"text"`
	ExpectedFields map[string]any `json:"expected_fields"`
}

// InvalidFixture is a fixture from fixtures/templates/invalid.
type InvalidFixture struct {
	FixtureFormat int             `json:"fixture_format"`
	Name          string          `json:"name"`
	Description   string          `json:"description"`
	Template      json.RawMessage `json:"template"`
	Expected      struct {
		Valid bool   `json:"valid"`
		Rule  string `json:"rule"`
	} `json:"expected"`
}

func parseInstant(s string) (time.Time, error) { return time.Parse(time.RFC3339, s) }

// RunFixture checks one top-level fixture. Every template must be valid and
// the engine must reproduce every expected value.
func RunFixture(v *Validator, raw []byte) error {
	var f Fixture
	if err := json.Unmarshal(raw, &f); err != nil {
		return err
	}
	if f.FixtureFormat != 1 {
		return fmt.Errorf("fixture_format %d", f.FixtureFormat)
	}
	var ts []*Template
	for _, rt := range f.Templates {
		t, vi := v.Validate(rt)
		if vi != nil {
			return fmt.Errorf("template invalid: %v", vi)
		}
		ts = append(ts, t)
	}
	e, err := NewEngine(ts)
	if err != nil {
		return err
	}
	received, err := parseInstant(f.ReceivedAt)
	if err != nil {
		return err
	}
	var state map[string]*State
	if f.TemplateState != nil || f.Expected.TemplateStateAfter != nil {
		state = map[string]*State{}
		for _, t := range ts {
			state[t.ID] = &State{FirstSeenAt: received}
		}
		for id, s := range f.TemplateState {
			st, err := toState(s)
			if err != nil {
				return err
			}
			state[id] = st
		}
	}
	out := e.Process(Input{Sender: f.Sender, Body: f.SMS, ReceivedAt: received, Mode: f.Mode}, state)
	if out.CanonicalText != f.Expected.CanonicalText {
		return fmt.Errorf("canonical text:\n got %q\nwant %q", out.CanonicalText, f.Expected.CanonicalText)
	}
	if !reflect.DeepEqual(out.NormalizedSender, f.Expected.NormalizedSender) {
		return fmt.Errorf("normalized sender: got %v want %v", deref(out.NormalizedSender), deref(f.Expected.NormalizedSender))
	}
	gotAttempts := out.Attempts
	if gotAttempts == nil {
		gotAttempts = []Attempt{}
	}
	wantAttempts := f.Expected.Attempts
	if wantAttempts == nil {
		wantAttempts = []Attempt{}
	}
	if !reflect.DeepEqual(gotAttempts, wantAttempts) {
		return fmt.Errorf("attempts: got %v want %v", gotAttempts, wantAttempts)
	}
	if (out.Result != nil) != f.Expected.Match {
		return fmt.Errorf("match: got %v want %v", out.Result != nil, f.Expected.Match)
	}
	if out.Result != nil {
		if err := sameJSON(out.Result, f.Expected.Result); err != nil {
			return fmt.Errorf("result: %v", err)
		}
	}
	if f.Expected.TemplateStateAfter != nil {
		for id, want := range f.Expected.TemplateStateAfter {
			got, ok := state[id]
			if !ok {
				return fmt.Errorf("state for %s missing", id)
			}
			ws, err := toState(want)
			if err != nil {
				return err
			}
			if !got.FirstSeenAt.Equal(ws.FirstSeenAt) || !sameInstantPtr(got.LastMatchedAt, ws.LastMatchedAt) {
				return fmt.Errorf("state after for %s: got %+v want %+v", id, got, ws)
			}
		}
	}
	for _, rh := range f.Rehydration {
		if len(ts) == 0 {
			return fmt.Errorf("rehydration without template")
		}
		var tmpl *Template
		for _, t := range ts {
			if t.ScrubbedSample != "" {
				tmpl = t
			}
		}
		if tmpl == nil {
			return fmt.Errorf("rehydration without scrubbed_sample")
		}
		set := 0
		if rh.SampleSet == "B" {
			set = 1
		}
		gen, err := Rehydrate(tmpl.ScrubbedSample, set)
		if err != nil {
			return err
		}
		if gen.Text != rh.Text {
			return fmt.Errorf("rehydrated text %s:\n got %q\nwant %q", rh.SampleSet, gen.Text, rh.Text)
		}
		one, _ := NewEngine([]*Template{tmpl})
		ro := one.Process(Input{Sender: tmpl.Senders[0], Body: rh.Text, ReceivedAt: RehydrationReceivedAt}, nil)
		if ro.Result == nil {
			return fmt.Errorf("rehydrated text %s does not match", rh.SampleSet)
		}
		if err := sameJSON(ro.Result.Fields, rh.ExpectedFields); err != nil {
			return fmt.Errorf("rehydration %s fields: %v", rh.SampleSet, err)
		}
	}
	return nil
}

func deref(s *string) string {
	if s == nil {
		return "<null>"
	}
	return *s
}

func toState(s FixtureState) (*State, error) {
	fs, err := parseInstant(s.FirstSeenAt)
	if err != nil {
		return nil, err
	}
	st := &State{FirstSeenAt: fs}
	if s.LastMatchedAt != nil {
		lm, err := parseInstant(*s.LastMatchedAt)
		if err != nil {
			return nil, err
		}
		st.LastMatchedAt = &lm
	}
	return st, nil
}

func sameInstantPtr(a, b *time.Time) bool {
	if a == nil || b == nil {
		return a == nil && b == nil
	}
	return a.Equal(*b)
}

// sameJSON compares two values by their JSON encoding (numbers normalised).
func sameJSON(got, want any) error {
	g, err := normaliseJSON(got)
	if err != nil {
		return err
	}
	w, err := normaliseJSON(want)
	if err != nil {
		return err
	}
	if !reflect.DeepEqual(g, w) {
		gb, _ := json.Marshal(g)
		wb, _ := json.Marshal(w)
		return fmt.Errorf("\n got %s\nwant %s", gb, wb)
	}
	return nil
}

func normaliseJSON(v any) (any, error) {
	b, err := json.Marshal(v)
	if err != nil {
		return nil, err
	}
	var out any
	dec := json.NewDecoder(bytes.NewReader(b))
	dec.UseNumber()
	if err := dec.Decode(&out); err != nil {
		return nil, err
	}
	return out, nil
}

// RunInvalidFixture checks that the validator reports the expected rule.
func RunInvalidFixture(v *Validator, raw []byte) error {
	var f InvalidFixture
	if err := json.Unmarshal(raw, &f); err != nil {
		return err
	}
	_, vi := v.Validate(f.Template)
	if vi == nil {
		return fmt.Errorf("validator accepted template, want %s", f.Expected.Rule)
	}
	if vi.Rule != f.Expected.Rule {
		return fmt.Errorf("got %v, want %s", vi, f.Expected.Rule)
	}
	return nil
}

// RunConformanceDir runs every fixture in dir (top level) and dir/invalid.
// It returns the number of fixtures run and one error string per failure.
func RunConformanceDir(v *Validator, dir string) (int, []string) {
	var failures []string
	n := 0
	run := func(pattern string, fn func(*Validator, []byte) error) {
		files, _ := filepath.Glob(filepath.Join(dir, pattern))
		sort.Strings(files)
		for _, f := range files {
			raw, err := os.ReadFile(f)
			n++
			if err == nil {
				err = fn(v, raw)
			}
			if err != nil {
				failures = append(failures, fmt.Sprintf("%s: %v", filepath.Base(f), strings.TrimSpace(err.Error())))
			}
		}
	}
	run("*.json", RunFixture)
	run(filepath.Join("invalid", "*.json"), RunInvalidFixture)
	return n, failures
}
