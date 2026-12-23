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
		for _, w := range strings.Fields(s.SMS) {
			if strings.Contains(w, "@") && !isSyntheticAddress(w) {
				t.Errorf("sample %s contains %q; emails and VPAs in samples must use an example domain or a synthetic VPA handle", s.Name, w)
			}
		}
	}
}

// syntheticVPAHandles are UPI handles reserved for invented VPAs in samples.
// Real-looking handles (okaxis, ybl, paytm and so on) are rejected so a
// copied VPA cannot slip in.
var syntheticVPAHandles = map[string]bool{"example": true, "fakebank": true, "testupi": true}

// isSyntheticAddress reports whether an "@" token is an email on an example
// domain (example.com, example.org, example.net, *.invalid) or a VPA on a
// synthetic handle. Trailing punctuation from the SMS is ignored.
func isSyntheticAddress(w string) bool {
	w = strings.ToLower(strings.TrimRight(w, ".,;:)]'\""))
	at := strings.LastIndex(w, "@")
	if at < 0 {
		return true
	}
	domain := w[at+1:]
	switch {
	case domain == "example.com" || domain == "example.org" || domain == "example.net":
		return true
	case strings.HasSuffix(domain, ".example.com") || strings.HasSuffix(domain, ".invalid"):
		return true
	case syntheticVPAHandles[domain]:
		return true
	}
	return false
}

func TestIsSyntheticAddress(t *testing.T) {
	for w, want := range map[string]bool{
		"user@example.com.": true,
		"shop@fake.invalid": true,
		"merchant@fakebank": true,
		"payee@example":     true,
		"someone@gmail.com": false,
		"9876543210@ybl":    false,
		"shop.name@okaxis,": false,
	} {
		if got := isSyntheticAddress(w); got != want {
			t.Errorf("isSyntheticAddress(%q) = %v, want %v", w, got, want)
		}
	}
}

// TestAgainstSiblingLibraries runs this library's samples against the union
// of these templates and the sibling seed libraries (read only, when
// present), so a sibling template that shadows one of ours with different
// fields, or a duplicate (event_type, pattern) pair that the database's
// unique index would reject, is caught here.
func TestAgainstSiblingLibraries(t *testing.T) {
	lib, err := LoadLibrary(libRoot)
	if err != nil {
		t.Fatal(err)
	}
	var others []Template
	for _, glob := range []string{
		filepath.Join(libRoot, "..", "..", "templates", "library", "*.json"),
		filepath.Join(libRoot, "..", "banks", "templates", "*.json"),
	} {
		files, _ := filepath.Glob(glob)
		for _, f := range files {
			b, err := os.ReadFile(f)
			if err != nil {
				continue
			}
			var tpls []Template
			if err := json.Unmarshal(b, &tpls); err != nil {
				var doc struct {
					Templates []Template `json:"templates"`
				}
				if err2 := json.Unmarshal(b, &doc); err2 != nil {
					t.Logf("skipping unreadable sibling file %s: %v", f, err)
					continue
				}
				tpls = doc.Templates
			}
			others = append(others, tpls...)
		}
	}
	if len(others) == 0 {
		t.Skip("no sibling libraries present")
	}
	mine := map[string]bool{}
	keys := map[string]string{}
	for _, tp := range lib.Templates {
		mine[tp.ID] = true
		keys[tp.EventType+"\x00"+tp.Pattern] = tp.ID
	}
	for _, o := range others {
		if mine[o.ID] {
			t.Errorf("template id %s is also used by a sibling library", o.ID)
		}
		if id, dup := keys[o.EventType+"\x00"+o.Pattern]; dup {
			t.Errorf("template %s has the same event type and pattern as sibling %s", id, o.ID)
		}
	}
	union := append(append([]Template{}, lib.Templates...), others...)
	for _, s := range lib.Samples {
		at, _ := time.Parse(time.RFC3339, s.ReceivedAt)
		out, err := Process(union, s.Sender, s.SMS, at)
		if err != nil {
			t.Errorf("sample %s: %v", s.Name, err)
			continue
		}
		if s.TemplateID == nil {
			if out.Result != nil {
				t.Errorf("negative sample %s matched sibling template %s", s.Name, out.Result.TemplateID)
			}
			continue
		}
		if out.Result == nil {
			t.Errorf("sample %s matched nothing in the union", s.Name)
			continue
		}
		if out.Result.TemplateID != *s.TemplateID {
			if !reflect.DeepEqual(jsonNormalize(out.Result.Fields), jsonNormalize(s.ExpectedFields)) {
				t.Errorf("sample %s: sibling template %s wins with different fields %v", s.Name, out.Result.TemplateID, out.Result.Fields)
			} else {
				t.Logf("sample %s: sibling template %s wins with the same fields", s.Name, out.Result.TemplateID)
			}
		}
	}
}
