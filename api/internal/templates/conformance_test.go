package templates

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"reflect"
	"testing"
	"time"
)

const fixtureDir = "../../../docs/specs/fixtures/templates"

type stateJSON struct {
	FirstSeenAt   time.Time  `json:"first_seen_at"`
	LastMatchedAt *time.Time `json:"last_matched_at"`
}

type fixtureFile struct {
	Name          string               `json:"name"`
	Templates     []Template           `json:"templates"`
	TemplateState map[string]stateJSON `json:"template_state"`
	Mode          string               `json:"mode"`
	Sender        string               `json:"sender"`
	ReceivedAt    time.Time            `json:"received_at"`
	SMS           string               `json:"sms"`
	Expected      struct {
		CanonicalText  string               `json:"canonical_text"`
		NormalizedSend *string              `json:"normalized_sender"`
		Attempts       []Attempt            `json:"attempts"`
		Match          bool                 `json:"match"`
		Result         *Result              `json:"result"`
		StateAfter     map[string]stateJSON `json:"template_state_after"`
	} `json:"expected"`
	Rehydration []struct {
		SampleSet      string         `json:"sample_set"`
		Text           string         `json:"text"`
		ExpectedFields map[string]any `json:"expected_fields"`
	} `json:"rehydration"`
}

func fixtureFiles(t *testing.T, dir string) []string {
	t.Helper()
	files, err := filepath.Glob(filepath.Join(dir, "*.json"))
	if err != nil || len(files) == 0 {
		t.Skipf("no fixtures in %s", dir)
	}
	return files
}

func jsonEqual(t *testing.T, a, b any) bool {
	t.Helper()
	ab, _ := json.Marshal(a)
	bb, _ := json.Marshal(b)
	var av, bv any
	_ = json.Unmarshal(ab, &av)
	_ = json.Unmarshal(bb, &bv)
	return reflect.DeepEqual(av, bv)
}

func TestConformanceFixtures(t *testing.T) {
	for _, file := range fixtureFiles(t, fixtureDir) {
		raw, err := os.ReadFile(file)
		if err != nil {
			t.Fatal(err)
		}
		var fx fixtureFile
		if err := json.Unmarshal(raw, &fx); err != nil {
			t.Fatalf("%s: %v", file, err)
		}
		t.Run(fx.Name, func(t *testing.T) {
			for _, tpl := range fx.Templates {
				if err := Validate(tpl); err != nil {
					t.Errorf("template %s should validate: %v", tpl.ID, err)
				}
			}
			state := map[string]LocalState{}
			for id, s := range fx.TemplateState {
				state[id] = LocalState{FirstSeenAt: s.FirstSeenAt, LastMatchedAt: s.LastMatchedAt}
			}
			mode := Mode(fx.Mode)
			if mode == "" {
				mode = ModeNew
			}
			out := Match(MatchInput{Templates: fx.Templates, State: state, Mode: mode,
				Sender: fx.Sender, Body: fx.SMS, ReceivedAt: fx.ReceivedAt})

			wantSender := ""
			if fx.Expected.NormalizedSend != nil {
				wantSender = *fx.Expected.NormalizedSend
			}
			if out.NormalizedSender != wantSender {
				t.Errorf("sender %q, want %q", out.NormalizedSender, wantSender)
			}
			if wantSender != "" && out.CanonicalText != fx.Expected.CanonicalText {
				t.Errorf("canonical %q, want %q", out.CanonicalText, fx.Expected.CanonicalText)
			}
			if len(out.Attempts) != len(fx.Expected.Attempts) || (len(out.Attempts) > 0 && !reflect.DeepEqual(out.Attempts, fx.Expected.Attempts)) {
				t.Errorf("attempts %+v, want %+v", out.Attempts, fx.Expected.Attempts)
			}
			if out.Matched != fx.Expected.Match {
				t.Fatalf("matched %v, want %v", out.Matched, fx.Expected.Match)
			}
			if fx.Expected.Match && !jsonEqual(t, out.Result, fx.Expected.Result) {
				got, _ := json.Marshal(out.Result)
				want, _ := json.Marshal(fx.Expected.Result)
				t.Errorf("result\n got %s\nwant %s", got, want)
			}
			for id, want := range fx.Expected.StateAfter {
				got, ok := out.StateAfter[id]
				if !ok || !got.FirstSeenAt.Equal(want.FirstSeenAt) {
					t.Errorf("state_after[%s] first_seen %+v, want %+v", id, got, want)
					continue
				}
				if (got.LastMatchedAt == nil) != (want.LastMatchedAt == nil) ||
					(got.LastMatchedAt != nil && !got.LastMatchedAt.Equal(*want.LastMatchedAt)) {
					t.Errorf("state_after[%s] last_matched %v, want %v", id, got.LastMatchedAt, want.LastMatchedAt)
				}
			}
			for _, rh := range fx.Rehydration {
				set := 0
				if rh.SampleSet == "B" {
					set = 1
				}
				text, ok := Rehydrate(fx.Templates[0].ScrubbedSample, set)
				if !ok || text != rh.Text {
					t.Errorf("rehydrated set %s = %q, want %q", rh.SampleSet, text, rh.Text)
				}
				res := Match(MatchInput{Templates: fx.Templates, Mode: ModeNew, Sender: fx.Templates[0].Senders[0],
					Body: rh.Text, ReceivedAt: time.Date(2026, 12, 15, 12, 0, 0, 0, time.FixedZone("IST", 19800))})
				if !res.Matched || !jsonEqual(t, res.Result.Fields, rh.ExpectedFields) {
					t.Errorf("set %s: matched=%v result=%+v want fields %v", rh.SampleSet, res.Matched, res.Result, rh.ExpectedFields)
				}
			}
		})
	}
}

func TestInvalidFixtures(t *testing.T) {
	for _, file := range fixtureFiles(t, filepath.Join(fixtureDir, "invalid")) {
		raw, err := os.ReadFile(file)
		if err != nil {
			t.Fatal(err)
		}
		var fx struct {
			Name     string          `json:"name"`
			Template json.RawMessage `json:"template"`
			Expected struct {
				Rule string `json:"rule"`
			} `json:"expected"`
		}
		if err := json.Unmarshal(raw, &fx); err != nil {
			t.Fatalf("%s: %v", file, err)
		}
		t.Run(fx.Name, func(t *testing.T) {
			err := ValidateJSON(fx.Template)
			var re *RuleError
			if !errors.As(err, &re) {
				t.Fatalf("expected rule %s, got %v", fx.Expected.Rule, err)
			}
			if re.Code != fx.Expected.Rule {
				t.Errorf("rule %s (%s), want %s", re.Code, re.Detail, fx.Expected.Rule)
			}
		})
	}
}
