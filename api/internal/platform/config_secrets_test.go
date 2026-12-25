package platform

import (
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func writeSecret(t *testing.T, content string) string {
	t.Helper()
	p := filepath.Join(t.TempDir(), "secret")
	if err := os.WriteFile(p, []byte(content), 0o600); err != nil {
		t.Fatal(err)
	}
	return p
}

func TestLoadConfigFileSecrets(t *testing.T) {
	token := strings.Repeat("f", 40)
	cases := []struct {
		name  string
		var_  string
		value string // file content
		check func(Config) string
		want  string
	}{
		{"app token", "APP_TOKEN", token + "\n", func(c Config) string { return c.AppToken }, token},
		{"openrouter key", "OPENROUTER_API_KEY", "or-key\r\n \t", func(c Config) string { return c.OpenRouterAPIKey }, "or-key"},
		{"database url", "DATABASE_URL", "postgres://u:p@db/x\n", func(c Config) string { return c.DatabaseURL }, "postgres://u:p@db/x"},
		{"review password", "REVIEW_PASSWORD", "0123456789abcdef\n", func(c Config) string { return c.ReviewPassword }, "0123456789abcdef"},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			env := validEnv()
			delete(env, tc.var_)
			env[tc.var_+"_FILE"] = writeSecret(t, tc.value)
			c, err := LoadConfig(lookup(env))
			if err != nil {
				t.Fatalf("LoadConfig: %v", err)
			}
			if got := tc.check(c); got != tc.want {
				t.Errorf("got %q, want %q", got, tc.want)
			}
		})
	}
}

func TestLoadConfigFileSecretErrors(t *testing.T) {
	secret := "do-not-echo-this-secret-value-0123456789"
	cases := []struct {
		name    string
		mutate  func(t *testing.T, e map[string]string)
		wantMsg []string
	}{
		{"both set", func(t *testing.T, e map[string]string) {
			e["APP_TOKEN"] = secret
			e["APP_TOKEN_FILE"] = writeSecret(t, secret)
		}, []string{"APP_TOKEN and APP_TOKEN_FILE are both set"}},
		{"unreadable", func(t *testing.T, e map[string]string) {
			delete(e, "REVIEW_PASSWORD")
			e["REVIEW_PASSWORD_FILE"] = "/nonexistent/review_password"
		}, []string{"REVIEW_PASSWORD_FILE", "/nonexistent/review_password"}},
		{"empty file", func(t *testing.T, e map[string]string) {
			e["DATABASE_PASSWORD_FILE"] = writeSecret(t, "\n\n")
		}, []string{"DATABASE_PASSWORD_FILE", "is empty"}},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			env := validEnv()
			tc.mutate(t, env)
			_, err := LoadConfig(lookup(env))
			if err == nil {
				t.Fatal("expected an error")
			}
			for _, w := range tc.wantMsg {
				if !strings.Contains(err.Error(), w) {
					t.Errorf("error %q does not contain %q", err, w)
				}
			}
			if strings.Contains(err.Error(), secret) {
				t.Errorf("error leaks the secret: %q", err)
			}
		})
	}
}

func TestLoadConfigDatabasePassword(t *testing.T) {
	cases := []struct {
		name, url, pw string
		wantPW        string
		wantErr       string
	}{
		{"adds password", "postgres://app@db:5432/catalog?sslmode=disable", "s3cr/t@x", "s3cr/t@x", ""},
		{"replaces password", "postgres://app:old@db/catalog", "new", "new", ""},
		{"postgresql scheme", "postgresql://app@db/catalog", "pw", "pw", ""},
		{"keyword form", "host=db user=app dbname=catalog", "pw", "", "must be a postgres:// URL"},
		{"no user", "postgres://db/catalog", "pw", "", "must name a user"},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			env := validEnv()
			env["DATABASE_URL"] = tc.url
			env["DATABASE_PASSWORD_FILE"] = writeSecret(t, tc.pw+"\n")
			c, err := LoadConfig(lookup(env))
			if tc.wantErr != "" {
				if err == nil || !strings.Contains(err.Error(), tc.wantErr) {
					t.Fatalf("err = %v, want %q", err, tc.wantErr)
				}
				if strings.Contains(err.Error(), tc.url) || strings.Contains(err.Error(), tc.pw) {
					t.Errorf("error echoes the URL or password: %q", err)
				}
				return
			}
			if err != nil {
				t.Fatalf("LoadConfig: %v", err)
			}
			u, err := url.Parse(c.DatabaseURL)
			if err != nil {
				t.Fatal(err)
			}
			if pw, _ := u.User.Password(); pw != tc.wantPW || u.User.Username() != "app" {
				t.Errorf("user %q password %q, want app %q", u.User.Username(), pw, tc.wantPW)
			}
		})
	}
	env := validEnv()
	env["DATABASE_PASSWORD"] = "plain-env"
	c, err := LoadConfig(lookup(env))
	if err != nil {
		t.Fatal(err)
	}
	if u, _ := url.Parse(c.DatabaseURL); u.Query().Get("sslmode") != "disable" {
		t.Errorf("query lost: %v", u)
	} else if pw, _ := u.User.Password(); pw != "plain-env" {
		t.Errorf("password = %q", pw)
	}
}

func TestLoadConfigReviewAuth(t *testing.T) {
	pw := "0123456789abcdef"
	cases := []struct {
		name    string
		env     map[string]string
		wantErr string
	}{
		{"default loopback, no password", map[string]string{}, ""},
		{"localhost, no password", map[string]string{"INTERNAL_ADDR": "localhost:8081"}, ""},
		{"ipv6 loopback, no password", map[string]string{"INTERNAL_ADDR": "[::1]:8081"}, ""},
		{"all interfaces, no password", map[string]string{"INTERNAL_ADDR": ":8081"}, "REVIEW_PASSWORD is required when INTERNAL_ADDR is not loopback"},
		{"0.0.0.0, no password", map[string]string{"INTERNAL_ADDR": "0.0.0.0:8081"}, "REVIEW_PASSWORD is required"},
		{"private ip, no password", map[string]string{"INTERNAL_ADDR": "10.0.0.5:8081"}, "REVIEW_PASSWORD is required"},
		{"all interfaces with password", map[string]string{"INTERNAL_ADDR": ":8081", "REVIEW_PASSWORD": pw}, ""},
		{"short password", map[string]string{"REVIEW_PASSWORD": "short"}, "REVIEW_PASSWORD must be at least 16"},
		{"public path with password", map[string]string{"REVIEW_PUBLIC_PATH": "/review", "REVIEW_PASSWORD": pw}, ""},
		{"public path, no password", map[string]string{"REVIEW_PUBLIC_PATH": "/review"}, "REVIEW_PASSWORD is required when REVIEW_PUBLIC_PATH is set"},
		{"public path, old default password", map[string]string{"REVIEW_PUBLIC_PATH": "/review", "REVIEW_PASSWORD": "cardmaxxing-review-default"}, "published in the repo"},
		{"public path, dev password", map[string]string{"REVIEW_PUBLIC_PATH": "/review", "REVIEW_PASSWORD": "local-dev-review"}, "published in the repo"},
		{"public path is the root", map[string]string{"REVIEW_PUBLIC_PATH": "/", "REVIEW_PASSWORD": pw}, "REVIEW_PUBLIC_PATH must be"},
		{"public path without slash", map[string]string{"REVIEW_PUBLIC_PATH": "review", "REVIEW_PASSWORD": pw}, "REVIEW_PUBLIC_PATH must be"},
		{"public path over the API", map[string]string{"REVIEW_PUBLIC_PATH": "/v1/", "REVIEW_PASSWORD": pw}, "REVIEW_PUBLIC_PATH must be"},
		{"public path over health", map[string]string{"REVIEW_PUBLIC_PATH": "/healthz", "REVIEW_PASSWORD": pw}, "REVIEW_PUBLIC_PATH must be"},
		{"public path with a wildcard", map[string]string{"REVIEW_PUBLIC_PATH": "/{x}", "REVIEW_PASSWORD": pw}, "REVIEW_PUBLIC_PATH must be"},
		{"two segments", map[string]string{"REVIEW_PUBLIC_PATH": "/a/b", "REVIEW_PASSWORD": pw}, "REVIEW_PUBLIC_PATH must be"},
		{"user with colon", map[string]string{"REVIEW_USER": "a:b"}, "REVIEW_USER must be"},
		{"bad internal addr", map[string]string{"INTERNAL_ADDR": "8081"}, "INTERNAL_ADDR must be host:port"},
		{"bad public addr", map[string]string{"PUBLIC_ADDR": "localhost"}, "PUBLIC_ADDR must be host:port"},
		{"host with port", map[string]string{"REVIEW_ALLOWED_HOSTS": "review.example.com:443"}, "REVIEW_ALLOWED_HOSTS"},
		{"host with scheme", map[string]string{"REVIEW_ALLOWED_HOSTS": "https://review.example.com"}, "REVIEW_ALLOWED_HOSTS"},
		{"bad header", map[string]string{"CLIENT_IP_HEADER": "CF Connecting IP"}, "CLIENT_IP_HEADER"},
		{"bad max age", map[string]string{"STATUS_MAX_SNAPSHOT_AGE": "36"}, "STATUS_MAX_SNAPSHOT_AGE"},
		{"negative shutdown", map[string]string{"SHUTDOWN_TIMEOUT": "-1s"}, "SHUTDOWN_TIMEOUT"},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			env := validEnv()
			for k, v := range tc.env {
				env[k] = v
			}
			_, err := LoadConfig(lookup(env))
			if tc.wantErr == "" {
				if err != nil {
					t.Fatalf("LoadConfig: %v", err)
				}
				return
			}
			if err == nil || !strings.Contains(err.Error(), tc.wantErr) {
				t.Fatalf("err = %v, want %q", err, tc.wantErr)
			}
			if strings.Contains(err.Error(), pw) {
				t.Errorf("error leaks the password")
			}
		})
	}
}

func TestLoadConfigReviewPublicPath(t *testing.T) {
	for in, want := range map[string]string{"": "", "/review": "/review", "/review/": "/review", "/my-page2": "/my-page2"} {
		env := validEnv()
		env["REVIEW_PASSWORD"], env["REVIEW_PUBLIC_PATH"] = "0123456789abcdef", in
		c, err := LoadConfig(lookup(env))
		if err != nil || c.ReviewPublicPath != want {
			t.Errorf("REVIEW_PUBLIC_PATH=%q: %q, %v", in, c.ReviewPublicPath, err)
		}
	}
}

func TestLoadConfigNewVariables(t *testing.T) {
	c, err := LoadConfig(lookup(validEnv()))
	if err != nil {
		t.Fatal(err)
	}
	if c.ReviewUser != "owner" || c.ReviewPassword != "" || c.ReviewAllowedHosts != nil || c.ClientIPHeader != "" ||
		c.StatusMaxSnapshotAge != 36*time.Hour || c.ShutdownTimeout != 10*time.Second {
		t.Errorf("defaults: %+v", c)
	}
	env := validEnv()
	env["REVIEW_USER"] = "admin"
	env["REVIEW_ALLOWED_HOSTS"] = " Review.Example.com, ,other.example.org. "
	env["CLIENT_IP_HEADER"] = "cf-connecting-ip"
	env["STATUS_MAX_SNAPSHOT_AGE"] = "48h"
	env["SHUTDOWN_TIMEOUT"] = "25s"
	c, err = LoadConfig(lookup(env))
	if err != nil {
		t.Fatal(err)
	}
	if c.ReviewUser != "admin" || strings.Join(c.ReviewAllowedHosts, ",") != "review.example.com,other.example.org" ||
		c.ClientIPHeader != "Cf-Connecting-Ip" || c.StatusMaxSnapshotAge != 48*time.Hour || c.ShutdownTimeout != 25*time.Second {
		t.Errorf("overrides: %+v", c)
	}
}

func TestIsLoopbackAddr(t *testing.T) {
	for addr, want := range map[string]bool{
		"127.0.0.1:8081": true, "127.0.0.2:1": true, "localhost:8081": true, "LOCALHOST:1": true, "[::1]:8081": true,
		":8081": false, "0.0.0.0:8081": false, "[::]:8081": false, "10.0.0.1:8081": false, "example.com:8081": false, "bad": false,
	} {
		if got := IsLoopbackAddr(addr); got != want {
			t.Errorf("IsLoopbackAddr(%q) = %v, want %v", addr, got, want)
		}
	}
}
