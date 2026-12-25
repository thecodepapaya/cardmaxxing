package review

import (
	"encoding/base64"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

const testReviewPassword = "correct-horse-battery-staple"

type testClock struct {
	mu sync.Mutex
	t  time.Time
}

func (c *testClock) now() time.Time { c.mu.Lock(); defer c.mu.Unlock(); return c.t }
func (c *testClock) add(d time.Duration) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.t = c.t.Add(d)
}

func protected(t *testing.T, clk *testClock, cfg platform.Config) http.Handler {
	t.Helper()
	mux := http.NewServeMux()
	ok := func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusNoContent) }
	mux.HandleFunc("GET /healthz", ok)
	mux.HandleFunc("GET /{$}", ok)
	mux.HandleFunc("GET /status", ok)
	mux.HandleFunc("POST /templates/{id}/activate", ok)
	return Protect(cfg, clk.now, mux)
}

func authCfg() platform.Config {
	return platform.Config{ReviewUser: "owner", ReviewPassword: testReviewPassword, InternalAddr: ":8081"}
}

func call(h http.Handler, method, path, remote, auth string, hdr map[string]string) *httptest.ResponseRecorder {
	r := httptest.NewRequest(method, path, nil)
	r.RemoteAddr = remote
	if auth != "" {
		r.Header.Set("Authorization", auth)
	}
	for k, v := range hdr {
		r.Header.Set(k, v)
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, r)
	return rec
}

func basic(user, pass string) string {
	return "Basic " + base64.StdEncoding.EncodeToString([]byte(user+":"+pass))
}

func TestProtectBasicAuth(t *testing.T) {
	clk := &testClock{t: fixedNow}
	h := protected(t, clk, authCfg())
	good := basic("owner", testReviewPassword)
	cases := []struct {
		name, method, path, auth string
		want                     int
	}{
		{"healthz open", "GET", "/healthz", "", 204},
		{"healthz HEAD open", "HEAD", "/healthz", "", 204},
		{"healthz with bad creds still open", "GET", "/healthz", basic("x", "y"), 204},
		{"index needs auth", "GET", "/", "", 401},
		{"status needs auth", "GET", "/status", "", 401},
		{"post needs auth", "POST", "/templates/x/activate", "", 401},
		{"unknown route needs auth", "GET", "/nope", "", 401},
		{"healthz POST not exempt", "POST", "/healthz", "", 401},
		{"good creds", "GET", "/", good, 204},
		{"good creds status", "GET", "/status", good, 204},
		{"good creds post", "POST", "/templates/x/activate", good, 204},
		{"wrong password", "GET", "/", basic("owner", testReviewPassword+"x"), 401},
		{"password prefix", "GET", "/", basic("owner", testReviewPassword[:16]), 401},
		{"wrong user", "GET", "/", basic("Owner", testReviewPassword), 401},
		{"empty user", "GET", "/", basic("", testReviewPassword), 401},
		{"bearer", "GET", "/", "Bearer " + testReviewPassword, 401},
		{"malformed basic", "GET", "/", "Basic !!!", 401},
	}
	for i, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			// A fresh client per case so the failure budget does not interfere.
			remote := fmt.Sprintf("192.0.2.%d:1000", i+1)
			rec := call(h, c.method, c.path, remote, c.auth, nil)
			if rec.Code != c.want {
				t.Fatalf("status %d, want %d", rec.Code, c.want)
			}
			if c.want == 401 {
				if got := rec.Header().Get("WWW-Authenticate"); got != `Basic realm="review", charset="UTF-8"` {
					t.Errorf("WWW-Authenticate = %q", got)
				}
				if rec.Header().Get("Cache-Control") != "no-store" {
					t.Errorf("401 Cache-Control = %q", rec.Header().Get("Cache-Control"))
				}
				if strings.Contains(rec.Body.String(), testReviewPassword) {
					t.Error("body echoes the password")
				}
			}
		})
	}
}

func TestProtectNoPasswordIsPassThrough(t *testing.T) {
	clk := &testClock{t: fixedNow}
	h := protected(t, clk, platform.Config{ReviewUser: "owner", InternalAddr: "127.0.0.1:8081"})
	if rec := call(h, "GET", "/", "127.0.0.1:1", "", nil); rec.Code != 204 {
		t.Fatalf("status %d", rec.Code)
	}
}

func TestProtectFailureRateLimit(t *testing.T) {
	clk := &testClock{t: fixedNow}
	h := protected(t, clk, authCfg())
	good := basic("owner", testReviewPassword)
	bad := basic("owner", "guess-guess-guess")
	attacker := "203.0.113.50:4000"

	// Successful and credential-less requests take nothing from the budget.
	for i := 0; i < 30; i++ {
		if rec := call(h, "GET", "/", attacker, good, nil); rec.Code != 204 {
			t.Fatalf("good request %d: %d", i, rec.Code)
		}
		if rec := call(h, "GET", "/", attacker, "", nil); rec.Code != 401 {
			t.Fatalf("no-credential request %d: %d", i, rec.Code)
		}
	}
	for i := 0; i < authFailureBurst; i++ {
		if rec := call(h, "GET", "/", attacker, bad, nil); rec.Code != 401 {
			t.Fatalf("failure %d: %d", i, rec.Code)
		}
	}
	rec := call(h, "GET", "/", attacker, bad, nil)
	if rec.Code != 429 || rec.Header().Get("Retry-After") != "90" || rec.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("after budget: %d Retry-After %q headers %v", rec.Code, rec.Header().Get("Retry-After"), rec.Header())
	}
	// Even the right password is refused while blocked, so guessing stays throttled.
	if rec := call(h, "GET", "/", attacker, good, nil); rec.Code != 429 {
		t.Fatalf("good creds while blocked: %d", rec.Code)
	}
	// Health stays reachable.
	if rec := call(h, "GET", "/healthz", attacker, "", nil); rec.Code != 204 {
		t.Fatalf("healthz while blocked: %d", rec.Code)
	}
	// Other clients are unaffected.
	if rec := call(h, "GET", "/", "203.0.113.51:4000", good, nil); rec.Code != 204 {
		t.Fatalf("other client: %d", rec.Code)
	}
	// One token back after 90 s (10 per 15 minutes).
	clk.add(90 * time.Second)
	if rec := call(h, "GET", "/", attacker, good, nil); rec.Code != 204 {
		t.Fatalf("after refill: %d", rec.Code)
	}
}

func TestProtectFailureKeyUsesClientIPHeader(t *testing.T) {
	clk := &testClock{t: fixedNow}
	cfg := authCfg()
	cfg.ClientIPHeader = "Cf-Connecting-Ip"
	h := protected(t, clk, cfg)
	bad := basic("owner", "nope-nope-nope-nope")
	proxy := "172.18.0.4:5000" // the reverse proxy on the Docker network
	for i := 0; i < authFailureBurst; i++ {
		call(h, "GET", "/", proxy, bad, map[string]string{"CF-Connecting-IP": "198.51.100.20"})
	}
	if rec := call(h, "GET", "/", proxy, bad, map[string]string{"CF-Connecting-IP": "198.51.100.20"}); rec.Code != 429 {
		t.Fatalf("blocked client: %d", rec.Code)
	}
	// A different client behind the same proxy is not blocked.
	if rec := call(h, "GET", "/", proxy, basic("owner", testReviewPassword), map[string]string{"CF-Connecting-IP": "198.51.100.21"}); rec.Code != 204 {
		t.Fatalf("other client behind proxy: %d", rec.Code)
	}
}

func TestAllowedHostAndSameOrigin(t *testing.T) {
	s := &server{hosts: map[string]bool{"review.example.com": true}}
	cases := []struct {
		name       string
		host       string
		hdr        map[string]string
		wantHost   bool
		wantOrigin bool
	}{
		{"loopback", "127.0.0.1:8081", nil, true, true},
		{"localhost", "localhost:8081", nil, true, true},
		{"ipv6 loopback", "[::1]:8081", nil, true, true},
		{"allowed host behind proxy", "review.example.com", map[string]string{"Origin": "https://review.example.com", "Sec-Fetch-Site": "same-origin"}, true, true},
		{"allowed host, case and trailing dot", "Review.Example.COM.", nil, true, true},
		{"allowed host, origin case differs", "review.example.com", map[string]string{"Origin": "https://REVIEW.example.com"}, true, true},
		{"allowed host with port", "review.example.com:8081", map[string]string{"Origin": "http://review.example.com:8081"}, true, true},
		{"rebinding name", "attacker.example", map[string]string{"Origin": "http://attacker.example"}, false, true},
		{"subdomain of allowed", "x.review.example.com", nil, false, true},
		{"cross-origin post", "review.example.com", map[string]string{"Origin": "https://evil.example"}, true, false},
		{"origin null", "review.example.com", map[string]string{"Origin": "null"}, true, false},
		{"origin null, browser says same-origin", "review.example.com", map[string]string{"Origin": "null", "Sec-Fetch-Site": "same-origin"}, true, true},
		{"origin null, cross-site", "review.example.com", map[string]string{"Origin": "null", "Sec-Fetch-Site": "cross-site"}, true, false},
		{"foreign origin, same-origin fetch", "review.example.com", map[string]string{"Origin": "https://evil.example", "Sec-Fetch-Site": "same-origin"}, true, false},
		{"cross-site fetch", "review.example.com", map[string]string{"Sec-Fetch-Site": "cross-site"}, true, false},
		{"same-site fetch", "review.example.com", map[string]string{"Sec-Fetch-Site": "same-site"}, true, false},
		{"origin port differs", "review.example.com", map[string]string{"Origin": "https://review.example.com:8443"}, true, false},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			r := httptest.NewRequest("POST", "/templates/x/activate", nil)
			r.Host = c.host
			for k, v := range c.hdr {
				r.Header.Set(k, v)
			}
			if got := s.allowedHost(r); got != c.wantHost {
				t.Errorf("allowedHost = %v, want %v", got, c.wantHost)
			}
			if got := s.sameOrigin(r); got != c.wantOrigin {
				t.Errorf("sameOrigin = %v, want %v", got, c.wantOrigin)
			}
		})
	}
	// Without REVIEW_ALLOWED_HOSTS only loopback names pass.
	r := httptest.NewRequest("GET", "/", nil)
	r.Host = "review.example.com"
	if (&server{hosts: map[string]bool{}}).allowedHost(r) {
		t.Error("unlisted host allowed")
	}
}
