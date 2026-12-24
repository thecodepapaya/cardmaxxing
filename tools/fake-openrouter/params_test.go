package main

import (
	"encoding/json"
	"strings"
	"testing"
)

func TestRequireParametersRejectsUnsupported(t *testing.T) {
	_, ts := newTestServer(t, ModeNormal, nil)
	for name, c := range map[string]struct {
		extra map[string]any
		want  int
	}{
		"supported":                      {map[string]any{"provider": map[string]any{"require_parameters": true}, "max_tokens": 100}, 200},
		"temperature required":           {map[string]any{"provider": map[string]any{"require_parameters": true}, "temperature": 0}, 404},
		"temperature ignored":            {map[string]any{"temperature": 0}, 200},
		"temperature, flag off":          {map[string]any{"provider": map[string]any{"require_parameters": false}, "temperature": 0}, 200},
		"no single endpoint takes both":  {map[string]any{"provider": map[string]any{"require_parameters": true}, "max_tokens": 1, "max_completion_tokens": 1}, 404},
		"routing keys are not parameter": {map[string]any{"provider": map[string]any{"require_parameters": true}, "stream": false, "user": "u"}, 200},
	} {
		t.Run(name, func(t *testing.T) {
			var body map[string]any
			if err := json.Unmarshal(chatBody(t, "catalog_facts", extractionSchema, "sys", "x"), &body); err != nil {
				t.Fatal(err)
			}
			delete(body, "temperature")
			for k, v := range c.extra {
				body[k] = v
			}
			raw, err := json.Marshal(body)
			if err != nil {
				t.Fatal(err)
			}
			status, r := post(t, ts.URL, raw, true)
			if status != c.want {
				t.Fatalf("status %d, want %d (%+v)", status, c.want, r.Error)
			}
			if c.want == 404 && !strings.HasPrefix(r.Error.Message, "No endpoints found that can handle the requested parameters.") {
				t.Fatalf("message %q", r.Error.Message)
			}
		})
	}
}
