package platform

import (
	"crypto/ed25519"
	"encoding/base64"
	"log/slog"
	"strings"
	"testing"
)

// testPublicKey is a deterministic, test-only Ed25519 public key.
var testPublicKey = ed25519.NewKeyFromSeed(make([]byte, ed25519.SeedSize)).Public().(ed25519.PublicKey)

func validEnv() map[string]string {
	return map[string]string{
		"DATABASE_URL":        "postgres://app:pw@localhost:5432/catalog?sslmode=disable",
		"APP_TOKEN":           strings.Repeat("t", 32),
		"SNAPSHOT_KEY_ID":     "test-2026-12",
		"SNAPSHOT_PUBLIC_KEY": base64.StdEncoding.EncodeToString(testPublicKey),
	}
}

func lookup(m map[string]string) func(string) string {
	return func(k string) string { return m[k] }
}

func TestLoadConfigDefaults(t *testing.T) {
	c, err := LoadConfig(lookup(validEnv()))
	if err != nil {
		t.Fatalf("LoadConfig: %v", err)
	}
	checks := []struct {
		name      string
		got, want any
	}{
		{"PublicAddr", c.PublicAddr, ":8080"},
		{"InternalAddr", c.InternalAddr, "127.0.0.1:8081"},
		{"OpenRouterAPIKey", c.OpenRouterAPIKey, ""},
		{"OpenRouterBaseURL", c.OpenRouterBaseURL, "https://openrouter.ai/api/v1"},
		{"OpenRouterModel", c.OpenRouterModel, "openai/gpt-6-luna"},
		{"MigrationsDir", c.MigrationsDir, "db/migrations"},
		{"SeedsDir", c.SeedsDir, "db/seeds"},
		{"TemplateRatePerMinute", c.TemplateRatePerMinute, 6},
		{"TemplateRateBurst", c.TemplateRateBurst, 3},
		{"TemplateDailyCap", c.TemplateDailyCap, 200},
		{"LogLevel", c.LogLevel, slog.LevelInfo},
		{"SnapshotKeyID", c.SnapshotKeyID, "test-2026-12"},
	}
	for _, ch := range checks {
		if ch.got != ch.want {
			t.Errorf("%s = %v, want %v", ch.name, ch.got, ch.want)
		}
	}
	if !c.SnapshotPublicKey.Equal(testPublicKey) {
		t.Errorf("SnapshotPublicKey not decoded correctly")
	}
}

func TestLoadConfigOverrides(t *testing.T) {
	env := validEnv()
	env["PUBLIC_ADDR"] = ":9000"
	env["INTERNAL_ADDR"] = ":9001"
	env["REVIEW_PASSWORD"] = "0123456789abcdef" // required: :9001 is not loopback
	env["OPENROUTER_API_KEY"] = "fake-key"
	env["OPENROUTER_BASE_URL"] = "http://127.0.0.1:1234/v1/"
	env["OPENROUTER_MODEL"] = "fake/model"
	env["MIGRATIONS_DIR"] = "/app/db/migrations"
	env["SEEDS_DIR"] = "/app/db/seeds"
	env["TEMPLATE_RATE_PER_MINUTE"] = "10"
	env["TEMPLATE_RATE_BURST"] = "5"
	env["TEMPLATE_DAILY_CAP"] = "50"
	env["LOG_LEVEL"] = "DEBUG"

	c, err := LoadConfig(lookup(env))
	if err != nil {
		t.Fatalf("LoadConfig: %v", err)
	}
	if c.PublicAddr != ":9000" || c.InternalAddr != ":9001" {
		t.Errorf("addrs = %q %q", c.PublicAddr, c.InternalAddr)
	}
	if c.OpenRouterAPIKey != "fake-key" || c.OpenRouterModel != "fake/model" {
		t.Errorf("openrouter = %q %q", c.OpenRouterAPIKey, c.OpenRouterModel)
	}
	if c.OpenRouterBaseURL != "http://127.0.0.1:1234/v1" {
		t.Errorf("base URL trailing slash not trimmed: %q", c.OpenRouterBaseURL)
	}
	if c.MigrationsDir != "/app/db/migrations" || c.SeedsDir != "/app/db/seeds" {
		t.Errorf("dirs = %q %q", c.MigrationsDir, c.SeedsDir)
	}
	if c.TemplateRatePerMinute != 10 || c.TemplateRateBurst != 5 || c.TemplateDailyCap != 50 {
		t.Errorf("rates = %d %d %d", c.TemplateRatePerMinute, c.TemplateRateBurst, c.TemplateDailyCap)
	}
	if c.LogLevel != slog.LevelDebug {
		t.Errorf("LogLevel = %v", c.LogLevel)
	}
}

func TestLoadConfigErrors(t *testing.T) {
	cases := []struct {
		name    string
		mutate  func(map[string]string)
		wantMsg string
	}{
		{"missing database url", func(e map[string]string) { delete(e, "DATABASE_URL") }, "DATABASE_URL is required"},
		{"missing app token", func(e map[string]string) { delete(e, "APP_TOKEN") }, "APP_TOKEN is required"},
		{"short app token", func(e map[string]string) { e["APP_TOKEN"] = strings.Repeat("x", 31) }, "APP_TOKEN must be at least 32"},
		{"missing key id", func(e map[string]string) { delete(e, "SNAPSHOT_KEY_ID") }, "SNAPSHOT_KEY_ID is required"},
		{"bad key id", func(e map[string]string) { e["SNAPSHOT_KEY_ID"] = "has space" }, "SNAPSHOT_KEY_ID must match"},
		{"long key id", func(e map[string]string) { e["SNAPSHOT_KEY_ID"] = strings.Repeat("a", 65) }, "SNAPSHOT_KEY_ID must match"},
		{"missing public key", func(e map[string]string) { delete(e, "SNAPSHOT_PUBLIC_KEY") }, "SNAPSHOT_PUBLIC_KEY is required"},
		{"public key not base64", func(e map[string]string) { e["SNAPSHOT_PUBLIC_KEY"] = "!!!not-base64!!!" }, "not valid standard base64"},
		{"public key wrong size", func(e map[string]string) {
			e["SNAPSHOT_PUBLIC_KEY"] = base64.StdEncoding.EncodeToString(make([]byte, 31))
		}, "must decode to 32 bytes"},
		{"rate not a number", func(e map[string]string) { e["TEMPLATE_RATE_PER_MINUTE"] = "six" }, "TEMPLATE_RATE_PER_MINUTE must be a positive integer"},
		{"burst zero", func(e map[string]string) { e["TEMPLATE_RATE_BURST"] = "0" }, "TEMPLATE_RATE_BURST must be a positive integer"},
		{"cap negative", func(e map[string]string) { e["TEMPLATE_DAILY_CAP"] = "-1" }, "TEMPLATE_DAILY_CAP must be a positive integer"},
		{"bad log level", func(e map[string]string) { e["LOG_LEVEL"] = "verbose" }, "LOG_LEVEL must be one of"},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			env := validEnv()
			tc.mutate(env)
			_, err := LoadConfig(lookup(env))
			if err == nil {
				t.Fatal("expected an error")
			}
			if !strings.Contains(err.Error(), tc.wantMsg) {
				t.Errorf("error %q does not contain %q", err, tc.wantMsg)
			}
		})
	}
}

func TestLoadConfigReportsAllErrorsWithoutSecrets(t *testing.T) {
	secret := "short-secret-token"
	_, err := LoadConfig(lookup(map[string]string{"APP_TOKEN": secret}))
	if err == nil {
		t.Fatal("expected an error")
	}
	msg := err.Error()
	for _, want := range []string{"DATABASE_URL", "APP_TOKEN", "SNAPSHOT_KEY_ID", "SNAPSHOT_PUBLIC_KEY"} {
		if !strings.Contains(msg, want) {
			t.Errorf("error %q does not mention %s", msg, want)
		}
	}
	if strings.Contains(msg, secret) {
		t.Errorf("error leaks the app token: %q", msg)
	}
}

func TestParseLogLevel(t *testing.T) {
	for in, want := range map[string]slog.Level{
		"": slog.LevelInfo, "info": slog.LevelInfo, "debug": slog.LevelDebug,
		"warn": slog.LevelWarn, "Error": slog.LevelError,
	} {
		got, err := ParseLogLevel(in)
		if err != nil || got != want {
			t.Errorf("ParseLogLevel(%q) = %v, %v; want %v", in, got, err, want)
		}
	}
}
