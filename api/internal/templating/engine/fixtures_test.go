package engine

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"
)

const fixturesDir = "../../../../docs/specs/fixtures/templates"

type fixtureState struct {
	FirstSeenAt   time.Time  `json:"first_seen_at"`
	LastMatchedAt *time.Time `json:"last_matched_at"`
}

type matchFixture struct {
	FixtureFormat int                     `json:"fixture_format"`
	Name          string                  `json:"name"`
	Templates     []json.RawMessage       `json:"templates"`
	TemplateState map[string]fixtureState `json:"template_state"`
	Mode          string                  `json:"mode"`
	Sender        string                  `json:"sender"`
	ReceivedAt    time.Time               `json:"received_at"`
	SMS           string                  `json:"sms"`
	Expected      struct {
		CanonicalText      string                  `json:"canonical_text"`
		NormalizedSender   *string                 `json:"normalized_sender"`
		Attempts           []Attempt               `json:"attempts"`
		Match              bool                    `json:"match"`
		Result             json.RawMessage         `json:"result"`
		TemplateStateAfter map[string]fixtureState `json:"template_state_after"`
	} `json:"expected"`
	Rehydration []struct {
		SampleSet      string          `json:"sample_set"`
		Text           string          `json:"text"`
		ExpectedFields json.RawMessage `json:"expected_fields"`
	} `json:"rehydration"`
}

type invalidFixture struct {
	Name     string          `json:"name"`
	Template json.RawMessage `json:"template"`
	Expected struct {
		Valid bool   `json:"valid"`
		Rule  string `json:"rule"`
	} `json:"expected"`
}

func readJSON(t *testing.T, path string, v any) {
	t.Helper()
	b, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := json.Unmarshal(b, v); err != nil {
		t.Fatalf("%s: %v", path, err)
	}
}

// normalise round-trips a value through JSON so it compares with decoded JSON.
func normalise(t *testing.T, v any) any {
	t.Helper()
	b, err := json.Marshal(v)
	if err != nil {
		t.Fatal(err)
	}
	var out any
	if err := json.Unmarshal(b, &out); err != nil {
		t.Fatal(err)
	}
	return out
}

func TestMatchFixtures(t *testing.T) {
	files, err := filepath.Glob(filepath.Join(fixturesDir, "*.json"))
	if err != nil {
		t.Fatal(err)
	}
	if len(files) == 0 {
		t.Fatal("no fixtures found")
	}
	for _, path := range files {
		t.Run(strings.TrimSuffix(filepath.Base(path), ".json"), func(t *testing.T) {
			var fx matchFixture
			readJSON(t, path, &fx)
			var compiled []*Compiled
			for _, raw := range fx.Templates {
				if err := ValidateJSON(raw); err != nil {
					t.Fatalf("fixture template is invalid: %v", err)
				}
				var tpl Template
				if err := json.Unmarshal(raw, &tpl); err != nil {
					t.Fatal(err)
				}
				c, err := Compile(tpl)
				if err != nil {
					t.Fatal(err)
				}
				compiled = append(compiled, c)
			}
			state := map[string]State{}
			for _, c := range compiled {
				state[c.T.ID] = State{FirstSeenAt: fx.ReceivedAt}
			}
			for id, s := range fx.TemplateState {
				state[id] = State{FirstSeenAt: s.FirstSeenAt, LastMatchedAt: s.LastMatchedAt}
			}
			out := Process(Input{Sender: fx.Sender, Body: fx.SMS, ReceivedAt: fx.ReceivedAt, Mode: fx.Mode}, compiled, state)

			if out.CanonicalText != fx.Expected.CanonicalText {
				t.Errorf("canonical text\n got %q\nwant %q", out.CanonicalText, fx.Expected.CanonicalText)
			}
			if fx.Expected.NormalizedSender == nil {
				if out.SenderValid {
					t.Errorf("sender %q should be invalid, got %q", fx.Sender, out.NormalizedSender)
				}
			} else if out.NormalizedSender != *fx.Expected.NormalizedSender {
				t.Errorf("normalized sender %q, want %q", out.NormalizedSender, *fx.Expected.NormalizedSender)
			}
			if !reflect.DeepEqual(out.Attempts, fx.Expected.Attempts) && !(len(out.Attempts) == 0 && len(fx.Expected.Attempts) == 0) {
				t.Errorf("attempts\n got %+v\nwant %+v", out.Attempts, fx.Expected.Attempts)
			}
			if (out.Result != nil) != fx.Expected.Match {
				t.Fatalf("match = %v, want %v", out.Result != nil, fx.Expected.Match)
			}
			if fx.Expected.Match {
				var want any
				if err := json.Unmarshal(fx.Expected.Result, &want); err != nil {
					t.Fatal(err)
				}
				if got := normalise(t, out.Result); !reflect.DeepEqual(got, want) {
					t.Errorf("result\n got %v\nwant %v", got, want)
				}
			}
			for id, want := range fx.Expected.TemplateStateAfter {
				got := state[id]
				if !got.FirstSeenAt.Equal(want.FirstSeenAt) {
					t.Errorf("%s first_seen_at %v, want %v", id, got.FirstSeenAt, want.FirstSeenAt)
				}
				switch {
				case want.LastMatchedAt == nil && got.LastMatchedAt != nil:
					t.Errorf("%s last_matched_at %v, want null", id, *got.LastMatchedAt)
				case want.LastMatchedAt != nil && (got.LastMatchedAt == nil || !got.LastMatchedAt.Equal(*want.LastMatchedAt)):
					t.Errorf("%s last_matched_at %v, want %v", id, got.LastMatchedAt, *want.LastMatchedAt)
				}
			}

			if len(fx.Rehydration) > 0 {
				var tpl Template
				if err := json.Unmarshal(fx.Templates[0], &tpl); err != nil {
					t.Fatal(err)
				}
				got, err := RehydrationMatches(tpl)
				if err != nil {
					t.Fatalf("rehydration: %v", err)
				}
				if len(got) != len(fx.Rehydration) {
					t.Fatalf("rehydration runs %d, want %d", len(got), len(fx.Rehydration))
				}
				for i, want := range fx.Rehydration {
					if got[i].SampleSet != want.SampleSet || got[i].Text != want.Text {
						t.Errorf("set %s text\n got %q\nwant %q", want.SampleSet, got[i].Text, want.Text)
					}
					var wantFields any
					if err := json.Unmarshal(want.ExpectedFields, &wantFields); err != nil {
						t.Fatal(err)
					}
					if g := normalise(t, got[i].Fields); !reflect.DeepEqual(g, wantFields) {
						t.Errorf("set %s fields\n got %v\nwant %v", want.SampleSet, g, wantFields)
					}
				}
			}
		})
	}
}

func TestInvalidFixtures(t *testing.T) {
	files, err := filepath.Glob(filepath.Join(fixturesDir, "invalid", "*.json"))
	if err != nil {
		t.Fatal(err)
	}
	if len(files) == 0 {
		t.Fatal("no invalid fixtures found")
	}
	for _, path := range files {
		t.Run(strings.TrimSuffix(filepath.Base(path), ".json"), func(t *testing.T) {
			var fx invalidFixture
			readJSON(t, path, &fx)
			err := ValidateJSON(fx.Template)
			if fx.Expected.Valid {
				if err != nil {
					t.Fatalf("want valid, got %v", err)
				}
				return
			}
			var re *RuleError
			if !errors.As(err, &re) {
				t.Fatalf("want rule %s, got %v", fx.Expected.Rule, err)
			}
			if re.Code != fx.Expected.Rule {
				t.Fatalf("want rule %s, got %v", fx.Expected.Rule, re)
			}
		})
	}
}
