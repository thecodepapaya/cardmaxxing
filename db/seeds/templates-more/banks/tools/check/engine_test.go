package main

// Proves this checker's engine against the spec's own conformance fixtures,
// so that a green run over the seed library means what the spec means.

import (
	"encoding/json"
	"os"
	"path/filepath"
	"reflect"
	"testing"
	"time"
)

const specFixtures = "../../../../../../docs/specs/fixtures/templates"

type specFixture struct {
	Name          string                     `json:"name"`
	Templates     []*Template                `json:"templates"`
	TemplateState map[string]json.RawMessage `json:"template_state"`
	Mode          string                     `json:"mode"`
	Sender        string                     `json:"sender"`
	ReceivedAt    string                     `json:"received_at"`
	SMS           string                     `json:"sms"`
	Expected      struct {
		CanonicalText      string          `json:"canonical_text"`
		NormalizedSender   *string         `json:"normalized_sender"`
		Attempts           []Attempt       `json:"attempts"`
		Match              bool            `json:"match"`
		Result             json.RawMessage `json:"result"`
		TemplateStateAfter json.RawMessage `json:"template_state_after"`
	} `json:"expected"`
	Rehydration []struct {
		SampleSet      string         `json:"sample_set"`
		Text           string         `json:"text"`
		ExpectedFields map[string]any `json:"expected_fields"`
	} `json:"rehydration"`
}

type rawState struct {
	FirstSeenAt   string  `json:"first_seen_at"`
	LastMatchedAt *string `json:"last_matched_at"`
}

func TestSpecConformanceFixtures(t *testing.T) {
	files, _ := filepath.Glob(filepath.Join(specFixtures, "*.json"))
	if len(files) == 0 {
		t.Fatalf("no spec fixtures found under %s", specFixtures)
	}
	for _, f := range files {
		t.Run(filepath.Base(f), func(t *testing.T) {
			b, err := os.ReadFile(f)
			if err != nil {
				t.Fatal(err)
			}
			var fx specFixture
			if err := json.Unmarshal(b, &fx); err != nil {
				t.Fatal(err)
			}
			for _, tpl := range fx.Templates {
				if err := Validate(tpl); err != nil {
					t.Fatalf("template %s invalid: %v", tpl.ID, err)
				}
			}
			at, err := time.Parse(time.RFC3339, fx.ReceivedAt)
			if err != nil {
				t.Fatal(err)
			}
			mode := fx.Mode
			if mode == "" {
				mode = "new"
			}
			state := map[string]*State{}
			for _, tpl := range fx.Templates {
				state[tpl.ID] = &State{FirstSeenAt: at}
			}
			for id, raw := range fx.TemplateState {
				var rs rawState
				if err := json.Unmarshal(raw, &rs); err != nil {
					t.Fatal(err)
				}
				fs, _ := time.Parse(time.RFC3339, rs.FirstSeenAt)
				st := &State{FirstSeenAt: fs}
				if rs.LastMatchedAt != nil {
					lm, _ := time.Parse(time.RFC3339, *rs.LastMatchedAt)
					st.LastMatchedAt = &lm
				}
				state[id] = st
			}
			if got := Canonical(fx.SMS); got != fx.Expected.CanonicalText {
				t.Errorf("canonical: got %q want %q", got, fx.Expected.CanonicalText)
			}
			norm, valid, attempts, res := Match(fx.Templates, state, fx.Sender, fx.SMS, at, mode)
			if fx.Expected.NormalizedSender == nil {
				if valid {
					t.Errorf("sender should be invalid, got %q", norm)
				}
			} else if norm != *fx.Expected.NormalizedSender {
				t.Errorf("sender: got %q want %q", norm, *fx.Expected.NormalizedSender)
			}
			if !reflect.DeepEqual(attempts, fx.Expected.Attempts) && !(len(attempts) == 0 && len(fx.Expected.Attempts) == 0) {
				t.Errorf("attempts: got %v want %v", attempts, fx.Expected.Attempts)
			}
			if (res != nil) != fx.Expected.Match {
				t.Fatalf("match: got %v want %v", res != nil, fx.Expected.Match)
			}
			if res != nil {
				var want, got any
				_ = json.Unmarshal(fx.Expected.Result, &want)
				_ = json.Unmarshal([]byte(mustJSON(res)), &got)
				if !reflect.DeepEqual(got, want) {
					t.Errorf("result:\n got %s\nwant %s", mustJSON(got), mustJSON(want))
				}
			}
			for _, rh := range fx.Rehydration {
				text, err := Rehydrate(fx.Templates[0].ScrubbedSample, rh.SampleSet)
				if err != nil {
					t.Fatal(err)
				}
				if text != rh.Text {
					t.Errorf("rehydration %s: got %q want %q", rh.SampleSet, text, rh.Text)
				}
				outcome, fields := Apply(fx.Templates[0], Canonical(text), time.Date(2026, 12, 15, 12, 0, 0, 0, ist))
				if outcome != "matched" {
					t.Fatalf("rehydration %s: %s", rh.SampleSet, outcome)
				}
				var got any
				_ = json.Unmarshal([]byte(mustJSON(fields)), &got)
				if !reflect.DeepEqual(got, any(toAny(rh.ExpectedFields))) {
					t.Errorf("rehydration fields %s: got %s want %s", rh.SampleSet, mustJSON(fields), mustJSON(rh.ExpectedFields))
				}
			}
		})
	}
}

func toAny(m map[string]any) any {
	var v any
	_ = json.Unmarshal([]byte(mustJSON(m)), &v)
	return v
}

func TestSpecInvalidFixtures(t *testing.T) {
	files, _ := filepath.Glob(filepath.Join(specFixtures, "invalid", "*.json"))
	if len(files) == 0 {
		t.Fatalf("no spec invalid fixtures found under %s/invalid", specFixtures)
	}
	for _, f := range files {
		t.Run(filepath.Base(f), func(t *testing.T) {
			b, err := os.ReadFile(f)
			if err != nil {
				t.Fatal(err)
			}
			var fx struct {
				Template json.RawMessage `json:"template"`
				Expected struct {
					Rule string `json:"rule"`
				} `json:"expected"`
			}
			if err := json.Unmarshal(b, &fx); err != nil {
				t.Fatal(err)
			}
			code := ""
			tpl, err := decodeTemplateStrict(fx.Template)
			if err != nil {
				code = "T01"
			} else if verr := Validate(tpl); verr != nil {
				code = verr.(ruleErr).Code
			}
			if code != fx.Expected.Rule {
				t.Errorf("got rule %q want %q", code, fx.Expected.Rule)
			}
		})
	}
}
