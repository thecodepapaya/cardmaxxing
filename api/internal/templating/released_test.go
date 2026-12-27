package templating

import (
	"encoding/json"
	"maps"
	"net/http"
	"os"
	"slices"
	"strings"
	"testing"

	"thecodepapaya.dev/cardmaxxing/api/internal/openrouter"
	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

// What the app sends and reads (docs/specs/data-pack.md section 4). No release is
// protected yet (D117); once one has users, no expectation here is edited: a new shape is a
// new route. The bodies are written
// out, because one made by today's code would change with it.
func TestReleasedAppContract(t *testing.T) {
	const zeros = "0000000000000000000000000000000000000000000000000000000000000000"
	body := func(text, hint string) string {
		return `{"sender_id":"AUBANK","scrubbed_text":"` + text + `",` + hint + `"scrub_rules":"` + zeros + `"}`
	}

	// The app reads the template strictly: one property it does not know and it is lost.
	raw, err := os.ReadFile("../../../scraper/scraper/pack/released/templates.1.schema.json")
	if err != nil {
		t.Fatal(err)
	}
	type object struct {
		Required   []string                   `json:"required"`
		Properties map[string]json.RawMessage `json:"properties"`
	}
	var schema struct {
		Defs map[string]object `json:"$defs"`
	}
	if err := json.Unmarshal(raw, &schema); err != nil {
		t.Fatal(err)
	}
	known := schema.Defs["template"]
	if len(known.Required) == 0 {
		t.Fatal("no template in the frozen schema")
	}

	// Without a hint, and with every event type the app can detect.
	hints := []string{""}
	for _, h := range []string{"spend", "refund", "payment_received", "statement_generated", "due_reminder",
		"balance_update", "fee_charged", "emi_conversion", "reward_points_credited", "lounge_voucher_issued", "terms_change"} {
		hints = append(hints, `"event_type_hint":"`+h+`",`)
	}
	for _, hint := range hints {
		e := newEnv(t, 10)
		e.llm.Replies = []openrouter.FakeReply{{Response: platform.ChatResponse{Content: auOutput(auPattern), Model: "m"}}}
		r := e.post(t, testToken, body(auSample, hint))
		if r.code != http.StatusOK {
			t.Fatalf("hint %q: status %d body %v", hint, r.code, r.body)
		}
		if _, ok := r.body["cached"].(bool); !ok {
			t.Errorf("cached = %v, want a boolean", r.body["cached"])
		}
		tpl, _ := r.body["template"].(map[string]any)
		for _, name := range slices.Sorted(maps.Keys(tpl)) {
			if _, ok := known.Properties[name]; !ok {
				t.Errorf("template.%s is unknown to a released app", name)
			}
		}
		for _, name := range known.Required {
			if _, ok := tpl[name]; !ok {
				t.Errorf("template.%s is missing, a released app needs it", name)
			}
		}
	}

	// Other rules than the server's: the code that makes the app sync its pack and try again.
	r := newEnv(t, 10).post(t, testToken, body(strings.ReplaceAll(auSample, "{AMT}", "500"), ""))
	if r.code != http.StatusConflict || errCode(r) != "scrub_rules_outdated" {
		t.Errorf("got %d %q, want 409 scrub_rules_outdated", r.code, errCode(r))
	}
}
