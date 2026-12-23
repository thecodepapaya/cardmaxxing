package ratelimit

import (
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

// TestClientKeyFuncHeader: CLIENT_IP_HEADER is trusted only from a loopback or
// private peer, and only when it holds exactly one valid IP; otherwise the
// X-Forwarded-For rule and then the peer apply.
func TestClientKeyFuncHeader(t *testing.T) {
	const cf = "CF-Connecting-IP"
	cases := []struct {
		name   string
		header string
		remote string
		hdr    map[string][]string
		want   string
	}{
		{"proxy, cf header used", cf, "172.18.0.3:5000", map[string][]string{cf: {"198.51.100.7"}, "X-Forwarded-For": {"104.16.0.1"}}, "198.51.100.7"},
		{"proxy, cf header ipv6 normalised", cf, "[fd00::3]:5000", map[string][]string{cf: {" 2001:DB8::0:7 "}}, "2001:db8::7"},
		{"proxy, header lookup case-insensitive", "cf-connecting-ip", "10.0.0.2:5000", map[string][]string{cf: {"203.0.113.4"}}, "203.0.113.4"},
		{"public peer, cf header ignored", cf, "203.0.113.5:1000", map[string][]string{cf: {"198.51.100.1"}}, "203.0.113.5"},
		{"public peer, cf and xff ignored", cf, "[2001:db8::5]:1000", map[string][]string{cf: {"198.51.100.1"}, "X-Forwarded-For": {"198.51.100.2"}}, "2001:db8::5"},
		{"proxy, malformed cf falls back to xff", cf, "172.18.0.3:5000", map[string][]string{cf: {"not-an-ip"}, "X-Forwarded-For": {"1.1.1.1, 104.16.0.1"}}, "104.16.0.1"},
		{"proxy, list in cf falls back to xff", cf, "172.18.0.3:5000", map[string][]string{cf: {"198.51.100.1, 198.51.100.2"}, "X-Forwarded-For": {"104.16.0.1"}}, "104.16.0.1"},
		{"proxy, repeated cf falls back to xff", cf, "172.18.0.3:5000", map[string][]string{cf: {"198.51.100.1", "198.51.100.2"}, "X-Forwarded-For": {"104.16.0.1"}}, "104.16.0.1"},
		{"proxy, empty cf, no xff: peer", cf, "172.18.0.3:5000", map[string][]string{cf: {""}}, "172.18.0.3"},
		{"proxy, ip with port rejected", cf, "127.0.0.1:5000", map[string][]string{cf: {"198.51.100.1:443"}}, "127.0.0.1"},
		{"no header configured: cf ignored", "", "172.18.0.3:5000", map[string][]string{cf: {"198.51.100.7"}, "X-Forwarded-For": {"104.16.0.1"}}, "104.16.0.1"},
		{"unparseable remote addr", cf, "pipe", map[string][]string{cf: {"198.51.100.7"}}, "pipe"},
	}
	for _, c := range cases {
		r := httptest.NewRequest(http.MethodGet, "/", nil)
		r.RemoteAddr = c.remote
		for k, vs := range c.hdr {
			for _, v := range vs {
				r.Header.Add(k, v)
			}
		}
		if got := ClientKeyFunc(c.header)(r); got != c.want {
			t.Errorf("%s: got %q, want %q", c.name, got, c.want)
		}
	}
}

func TestClientKeyFuncEmptyMatchesClientKey(t *testing.T) {
	r := httptest.NewRequest(http.MethodGet, "/", nil)
	r.RemoteAddr = "10.0.0.9:1"
	r.Header.Add("X-Forwarded-For", "198.51.100.3")
	if a, b := ClientKey(r), ClientKeyFunc("")(r); a != b || a != "198.51.100.3" {
		t.Fatalf("ClientKey %q, ClientKeyFunc(\"\") %q", a, b)
	}
}

func TestNewPerAndPeek(t *testing.T) {
	c := newClock()
	l := NewPer(10, 15*time.Minute, 10, c.now)
	if ok, _ := l.Peek("k"); !ok || l.Len() != 0 {
		t.Fatalf("peek on unknown key: ok=%v len=%d", ok, l.Len())
	}
	for i := 0; i < 10; i++ {
		if ok, _ := l.Allow("k"); !ok {
			t.Fatalf("allow %d refused", i)
		}
		if i < 9 {
			if ok, _ := l.Peek("k"); !ok {
				t.Fatalf("peek after %d refused", i+1)
			}
		}
	}
	ok, retry := l.Peek("k")
	if ok || retry != 90*time.Second {
		t.Fatalf("peek after burst: ok=%v retry=%v, want false 90s", ok, retry)
	}
	// Peek takes nothing: still refused, same wait.
	if ok2, retry2 := l.Peek("k"); ok2 || retry2 != retry {
		t.Fatalf("peek consumed: %v %v", ok2, retry2)
	}
	c.add(90 * time.Second)
	if ok, _ := l.Peek("k"); !ok {
		t.Fatal("peek after refill refused")
	}
	if got := RetryAfterSeconds(1500 * time.Millisecond); got != "2" {
		t.Errorf("RetryAfterSeconds = %s", got)
	}
	if got := RetryAfterSeconds(0); got != "1" {
		t.Errorf("RetryAfterSeconds(0) = %s", got)
	}
}

func TestMiddlewareNoStore(t *testing.T) {
	l := New(1, 1, newClock().now)
	h := l.Middleware(ClientKey, http.HandlerFunc(func(http.ResponseWriter, *http.Request) {}))
	h.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest(http.MethodPost, "/", nil))
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest(http.MethodPost, "/", nil))
	if rec.Code != http.StatusTooManyRequests || rec.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("%d %v", rec.Code, rec.Header())
	}
}
