package main

import (
	"bytes"
	"encoding/json"
	"os"
	"path/filepath"
	"reflect"
	"sort"
	"strings"
	"testing"
	"time"
)

const libRoot = "../.."

var specFixtures = filepath.Join("..", "..", "..", "..", "..", "..", "docs", "specs", "fixtures", "templates")

// TestSpecFixtures runs the shared conformance fixtures through this
// checker's engine, so the checker itself is held to the spec.
func TestSpecFixtures(t *testing.T) {
	files, _ := filepath.Glob(filepath.Join(specFixtures, "*.json"))
	if len(files) == 0 {
		t.Skip("spec fixtures not found")
	}
	for _, f := range files {
		t.Run(filepath.Base(f), func(t *testing.T) {
			b, err := os.ReadFile(f)
			if err != nil {
				t.Fatal(err)
			}
			var fx struct {
				Templates     []json.RawMessage `json:"templates"`
				TemplateState map[string]struct {
					FirstSeenAt   time.Time  `json:"first_seen_at"`
					LastMatchedAt *time.Time `json:"last_matched_at"`
				} `json:"template_state"`
				Mode       string    `json:"mode"`
				Sender     string    `json:"sender"`
				ReceivedAt time.Time `json:"received_at"`
				SMS        string    `json:"sms"`
				Expected   struct {
					CanonicalText    string          `json:"canonical_text"`
					NormalizedSender *string         `json:"normalized_sender"`
					Attempts         []Attempt       `json:"attempts"`
					Match            bool            `json:"match"`
					Result           json.RawMessage `json:"result"`
				} `json:"expected"`
			}
			if err := json.Unmarshal(b, &fx); err != nil {
				t.Fatal(err)
			}
			var tpls []Template
			for _, raw := range fx.Templates {
				vs, tpl := Validate(raw)
				for _, v := range vs {
					t.Errorf("fixture template should be valid: %s", v)
				}
				if tpl != nil {
					tpls = append(tpls, *tpl)
				}
			}
			mode := fx.Mode
			if mode == "" {
				mode = "new"
			}
			state := map[string]LocalState{}
			for id, s := range fx.TemplateState {
				state[id] = LocalState{FirstSeenAt: s.FirstSeenAt, LastMatchedAt: s.LastMatchedAt}
			}
			out, err := ProcessWithState(tpls, fx.Sender, fx.SMS, fx.ReceivedAt, mode, state)
			if err != nil {
				t.Fatal(err)
			}
			if out.Canonical != fx.Expected.CanonicalText {
				t.Errorf("canonical text\n got %q\nwant %q", out.Canonical, fx.Expected.CanonicalText)
			}
			if !reflect.DeepEqual(out.NormalizedSender, fx.Expected.NormalizedSender) {
				t.Errorf("normalized sender got %v want %v", out.NormalizedSender, fx.Expected.NormalizedSender)
			}
			if len(out.Attempts) != len(fx.Expected.Attempts) || (len(out.Attempts) > 0 && !reflect.DeepEqual(out.Attempts, fx.Expected.Attempts)) {
				t.Errorf("attempts got %v want %v (reasons %v)", out.Attempts, fx.Expected.Attempts, out.Reasons)
			}
			if (out.Result != nil) != fx.Expected.Match {
				t.Fatalf("match got %v want %v", out.Result != nil, fx.Expected.Match)
			}
			if out.Result != nil {
				var want any
				_ = json.Unmarshal(fx.Expected.Result, &want)
				if got := jsonNormalize(out.Result); !reflect.DeepEqual(got, want) {
					t.Errorf("result\n got %v\nwant %v", got, want)
				}
			}
		})
	}
}

// TestSpecInvalidFixtures checks that the validator reports the expected
// lowest rule code. T10 (rehydration) is not implemented by this checker.
func TestSpecInvalidFixtures(t *testing.T) {
	files, _ := filepath.Glob(filepath.Join(specFixtures, "invalid", "*.json"))
	if len(files) == 0 {
		t.Skip("spec fixtures not found")
	}
	for _, f := range files {
		t.Run(filepath.Base(f), func(t *testing.T) {
			b, _ := os.ReadFile(f)
			var fx struct {
				Template json.RawMessage `json:"template"`
				Expected struct {
					Rule string `json:"rule"`
				} `json:"expected"`
			}
			if err := json.Unmarshal(b, &fx); err != nil {
				t.Fatal(err)
			}
			if fx.Expected.Rule == "T10" {
				t.Skip("T10 rehydration is out of scope for the seed checker")
			}
			vs, _ := Validate(fx.Template)
			if len(vs) == 0 {
				t.Fatalf("expected %s, template validated cleanly", fx.Expected.Rule)
			}
			if vs[0].Rule != fx.Expected.Rule {
				t.Errorf("lowest rule %s (%s), want %s", vs[0].Rule, vs[0].Msg, fx.Expected.Rule)
			}
		})
	}
}

// TestLibrary validates every template and runs every sample.
func TestLibrary(t *testing.T) {
	lib, err := LoadLibrary(libRoot)
	if err != nil {
		t.Fatal(err)
	}
	if len(lib.Templates) == 0 || len(lib.Samples) == 0 {
		t.Fatal("library is empty")
	}
	for _, p := range lib.Check() {
		t.Error(p)
	}
}

// TestGeneratedFilesUpToDate fails when fixtures/ or the SQL seed differ from
// what `go run . -write` would produce.
func TestGeneratedFilesUpToDate(t *testing.T) {
	lib, err := LoadLibrary(libRoot)
	if err != nil {
		t.Fatal(err)
	}
	fx, err := lib.Fixtures()
	if err != nil {
		t.Fatal(err)
	}
	var onDisk []string
	_ = filepath.Walk(filepath.Join(libRoot, "fixtures"), func(p string, info os.FileInfo, err error) error {
		if err == nil && !info.IsDir() {
			rel, _ := filepath.Rel(libRoot, p)
			onDisk = append(onDisk, rel)
		}
		return nil
	})
	var want []string
	for rel, b := range fx {
		want = append(want, rel)
		got, err := os.ReadFile(filepath.Join(libRoot, rel))
		if err != nil || !bytes.Equal(got, b) {
			t.Errorf("%s is stale; run: go run . -write", rel)
		}
	}
	sort.Strings(onDisk)
	sort.Strings(want)
	if !reflect.DeepEqual(onDisk, want) {
		t.Errorf("fixture set differs; run: go run . -write")
	}
	sql, err := lib.SQL()
	if err != nil {
		t.Fatal(err)
	}
	got, _ := os.ReadFile(filepath.Join(libRoot, SQLFile))
	if string(got) != sql {
		t.Errorf("%s is stale; run: go run . -write", SQLFile)
	}
}

// TestDialectRejects spot-checks constructs the dialect forbids.
func TestDialectRejects(t *testing.T) {
	bad := []string{`\d+`, `(?i)abc`, `(abc)`, `a{,3}`, `a++`, `(?:[0-9,]+)+`, `[a&&b]`, `a{`, `(?=x)`,
		`a^b`, `(?<A>x)`, `[a-]`, `(?<x>a)(?<x>b)`, "a\tb", `(?:a{20}){60}`}
	for _, p := range bad {
		if _, err := CheckDialect(p); err == nil {
			t.Errorf("pattern %q should be rejected", p)
		}
	}
	good := []string{`^Rs\.(?<amt>[0-9,]+(?:\.[0-9]{1,2})?)$`, `[^!]{1,40}! `, `(?:,[0-9]{2,3})*`, `You[’']ve`, `[a-z \-]{1,30}?`}
	for _, p := range good {
		if _, err := CheckDialect(p); err != nil {
			t.Errorf("pattern %q should be accepted: %v", p, err)
		}
	}
}

// TestNoLongDigitRunsLookPersonal is a guard for synthetic data: card and
// account digits in samples must be short masked suffixes, never full numbers.
func TestNoLongDigitRunsLookPersonal(t *testing.T) {
	lib, err := LoadLibrary(libRoot)
	if err != nil {
		t.Fatal(err)
	}
	for _, s := range lib.Samples {
		run := 0
		for _, c := range s.SMS {
			if c >= '0' && c <= '9' {
				run++
				if run > 12 {
					t.Errorf("sample %s has a digit run longer than 12; card numbers must be masked", s.Name)
					break
				}
			} else {
				run = 0
			}
		}
		if strings.Contains(strings.ToLower(s.SMS), "@") && !strings.Contains(s.SMS, "example") {
			for _, w := range strings.Fields(s.SMS) {
				if strings.Contains(w, "@") {
					t.Logf("sample %s contains %q; confirm it is synthetic", s.Name, w)
				}
			}
		}
	}
}
