package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestCheckPIIPublishedPhoneNumbers(t *testing.T) {
	const (
		phones = `{"a": "call +91 22 6232 7777", "b": "desk 9876543210", "c": "+44 20 7946 0958"}`
		card   = `{"a": "4111 1111 1111 1111"}`
		email  = `{"a": "someone@realbank.co.in"}`
	)
	cases := []struct {
		name, file, text, want string // want "" means no finding
	}{
		{"catalog phones", "data/pack/catalog.json", phones, ""},
		{"lounges phones", "data/pack/lounges.json", phones, ""},
		{"catalog card", "data/pack/catalog.json", card, "Luhn"},
		{"lounges card", "data/pack/lounges.json", card, "Luhn"},
		{"catalog email", "data/pack/catalog.json", email, "email address"},
		{"lounges email", "data/pack/lounges.json", email, "email address"},
		{"another part", "data/pack/templates.json", phones, "phone number"},
		{"same name elsewhere", "data/catalog.json", phones, "phone number"},
		{"a fixture", packFixtureDir + "/catalog.json", phones, "phone number"},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			root := t.TempDir()
			path := filepath.Join(root, filepath.FromSlash(c.file))
			if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
				t.Fatal(err)
			}
			if err := os.WriteFile(path, []byte(c.text), 0o600); err != nil {
				t.Fatal(err)
			}
			rep := &Report{}
			CheckPII(rep, root)
			got := strings.Join(rep.Fails, "\n")
			if c.want == "" && got != "" || !strings.Contains(got, c.want) {
				t.Errorf("findings = %q, want %q", got, c.want)
			}
		})
	}
}
