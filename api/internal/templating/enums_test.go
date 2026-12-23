package templating

import (
	"encoding/json"
	"os"
	"path/filepath"
	"slices"
	"testing"
)

// TestEnumsMatchSchema keeps the model's output schema in step with
// docs/specs/template.schema.json.
func TestEnumsMatchSchema(t *testing.T) {
	raw, err := os.ReadFile(filepath.Join("..", "..", "..", "docs", "specs", "template.schema.json"))
	if err != nil {
		t.Fatal(err)
	}
	var schema struct {
		Properties map[string]struct {
			Enum []any `json:"enum"`
		} `json:"properties"`
	}
	if err := json.Unmarshal(raw, &schema); err != nil {
		t.Fatal(err)
	}
	strs := func(name string) []string {
		var out []string
		for _, v := range schema.Properties[name].Enum {
			if s, ok := v.(string); ok {
				out = append(out, s)
			}
		}
		return out
	}
	for name, got := range map[string][]string{"event_type": EventTypes, "rail": Rails, "funding_source": FundingSources} {
		if want := strs(name); !slices.Equal(got, want) {
			t.Errorf("%s: have %v, schema says %v", name, got, want)
		}
	}
}
