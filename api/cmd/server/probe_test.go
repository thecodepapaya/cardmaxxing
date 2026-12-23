package main

import (
	"bytes"
	"crypto/ed25519"
	"encoding/base64"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestProbeURL(t *testing.T) {
	cases := []struct{ addr, want string }{
		{":8080", "http://127.0.0.1:8080/x"},
		{"0.0.0.0:8080", "http://127.0.0.1:8080/x"},
		{"[::]:8080", "http://127.0.0.1:8080/x"},
		{"127.0.0.1:9000", "http://127.0.0.1:9000/x"},
		{"[::1]:9000", "http://[::1]:9000/x"},
		{"localhost:9000", "http://localhost:9000/x"},
	}
	for _, c := range cases {
		got, err := probeURL(c.addr, "/x")
		if err != nil || got != c.want {
			t.Errorf("probeURL(%q) = %q, %v; want %q", c.addr, got, err, c.want)
		}
	}
	for _, bad := range []string{"8080", "", "host:"} {
		if _, err := probeURL(bad, "/x"); err == nil {
			t.Errorf("probeURL(%q) accepted", bad)
		}
	}
}

func listenAddr(srv *httptest.Server) string { return strings.TrimPrefix(srv.URL, "http://") }

func TestHealthcheck(t *testing.T) {
	cases := []struct {
		name   string
		status int
		want   int
	}{{"ok", 200, 0}, {"degraded", 503, 1}, {"not found", 404, 1}}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if r.URL.Path != "/healthz" || r.Method != http.MethodGet {
					w.WriteHeader(http.StatusTeapot)
					return
				}
				w.WriteHeader(c.status)
			}))
			defer srv.Close()
			// Only PUBLIC_ADDR is set: no secrets are needed.
			env := map[string]string{"PUBLIC_ADDR": listenAddr(srv)}
			var stderr bytes.Buffer
			if got := healthcheck(func(k string) string { return env[k] }, &stderr); got != c.want {
				t.Errorf("exit %d, want %d (%s)", got, c.want, stderr.String())
			}
		})
	}
	// Nothing listening.
	srv := httptest.NewServer(http.NotFoundHandler())
	addr := listenAddr(srv)
	srv.Close()
	if got := healthcheck(func(k string) string { return map[string]string{"PUBLIC_ADDR": addr}[k] }, &bytes.Buffer{}); got != 1 {
		t.Errorf("closed port: exit %d", got)
	}
}

func baseEnv(t *testing.T, internal string) map[string]string {
	pub := ed25519.NewKeyFromSeed(make([]byte, ed25519.SeedSize)).Public().(ed25519.PublicKey)
	return map[string]string{
		"DATABASE_URL":        "postgres://app@localhost/catalog",
		"APP_TOKEN":           strings.Repeat("t", 32),
		"SNAPSHOT_KEY_ID":     "test",
		"SNAPSHOT_PUBLIC_KEY": base64.StdEncoding.EncodeToString(pub),
		"INTERNAL_ADDR":       internal,
	}
}

func TestStatusCommand(t *testing.T) {
	pw := "review-password-0123"
	pwFile := filepath.Join(t.TempDir(), "review_password")
	if err := os.WriteFile(pwFile, []byte(pw+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	cases := []struct {
		name     string
		body     string
		code     int
		password bool
		want     int
	}{
		{"ok", `{"status":"ok"}`, 200, false, 0},
		{"stale", `{"status":"stale"}`, 200, false, 1},
		{"failed", `{"status":"failed"}`, 200, false, 1},
		{"empty", `{"status":"empty"}`, 200, false, 1},
		{"server error", `{"error":{}}`, 500, false, 1},
		{"not json", `nope`, 200, false, 1},
		{"ok with password file", `{"status":"ok"}`, 200, true, 0},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if r.URL.Path != "/status" {
					w.WriteHeader(http.StatusNotFound)
					return
				}
				u, p, ok := r.BasicAuth()
				if c.password && (!ok || u != "owner" || p != pw) {
					w.WriteHeader(http.StatusUnauthorized)
					return
				}
				if !c.password && ok {
					t.Error("credentials sent without REVIEW_PASSWORD")
				}
				w.WriteHeader(c.code)
				_, _ = w.Write([]byte(c.body))
			}))
			defer srv.Close()
			env := baseEnv(t, listenAddr(srv))
			if c.password {
				env["REVIEW_PASSWORD_FILE"] = pwFile
			}
			var stdout, stderr bytes.Buffer
			got := status(func(k string) string { return env[k] }, &stdout, &stderr)
			if got != c.want {
				t.Errorf("exit %d, want %d (stderr %s)", got, c.want, stderr.String())
			}
			if c.code == 200 && stdout.String() != c.body {
				t.Errorf("stdout %q, want %q", stdout.String(), c.body)
			}
			if strings.Contains(stdout.String()+stderr.String(), pw) {
				t.Error("password printed")
			}
		})
	}
	var stderr bytes.Buffer
	if got := status(func(string) string { return "" }, &bytes.Buffer{}, &stderr); got != 1 || !strings.Contains(stderr.String(), "APP_TOKEN") {
		t.Errorf("bad config: exit %d, stderr %q", got, stderr.String())
	}
}
