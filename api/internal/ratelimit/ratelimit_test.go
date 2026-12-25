package ratelimit

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"
	"time"
)

type clock struct {
	mu sync.Mutex
	t  time.Time
}

func (c *clock) now() time.Time { c.mu.Lock(); defer c.mu.Unlock(); return c.t }
func (c *clock) add(d time.Duration) {
	c.mu.Lock()
	c.t = c.t.Add(d)
	c.mu.Unlock()
}

func newClock() *clock { return &clock{t: time.Date(2026, 12, 23, 10, 0, 0, 0, time.UTC)} }

func TestBurstThenRefill(t *testing.T) {
	c := newClock()
	l := New(6, 3, c.now) // one token every 10 s
	for i := 0; i < 3; i++ {
		if ok, _ := l.Allow("a"); !ok {
			t.Fatalf("request %d should pass", i)
		}
	}
	ok, retry := l.Allow("a")
	if ok {
		t.Fatal("fourth request should be limited")
	}
	if retry != 10*time.Second {
		t.Fatalf("retryAfter = %v, want 10s", retry)
	}
	c.add(5 * time.Second)
	if ok, retry := l.Allow("a"); ok || retry != 5*time.Second {
		t.Fatalf("after 5s: ok=%v retry=%v", ok, retry)
	}
	c.add(5 * time.Second)
	if ok, _ := l.Allow("a"); !ok {
		t.Fatal("after 10s one token should be back")
	}
	// Another key has its own bucket.
	if ok, _ := l.Allow("b"); !ok {
		t.Fatal("key b should be independent")
	}
}

func TestRefillCapsAtBurst(t *testing.T) {
	c := newClock()
	l := New(60, 2, c.now)
	l.Allow("a")
	c.add(time.Hour)
	for i := 0; i < 2; i++ {
		if ok, _ := l.Allow("a"); !ok {
			t.Fatalf("request %d should pass", i)
		}
	}
	if ok, _ := l.Allow("a"); ok {
		t.Fatal("bucket should hold at most burst tokens")
	}
}

func TestIdleEviction(t *testing.T) {
	c := newClock()
	l := New(6, 3, c.now)
	l.Allow("a")
	l.Allow("b")
	if l.Len() != 2 {
		t.Fatalf("len = %d", l.Len())
	}
	c.add(IdleTTL + time.Second)
	l.Allow("c")
	if l.Len() != 1 {
		t.Fatalf("idle buckets not evicted, len = %d", l.Len())
	}
}

// A slow bucket outlives IdleTTL: dropping it half full would hand the client a
// fresh budget early (failed review logins refill in 15 minutes).
func TestIdleEvictionWaitsForRefill(t *testing.T) {
	c := newClock()
	l := NewPer(10, 15*time.Minute, 10, c.now)
	for range 10 {
		l.Allow("a")
	}
	c.add(IdleTTL + time.Second)
	l.Allow("b") // sweeps
	n := 0
	for ok, _ := l.Allow("a"); ok; ok, _ = l.Allow("a") {
		n++
	}
	if n != 6 {
		t.Fatalf("%d tokens after 10 of 15 minutes, want 6", n)
	}
	c.add(15*time.Minute + time.Second)
	l.Allow("c")
	if l.Len() != 1 {
		t.Fatalf("full buckets not evicted, len = %d", l.Len())
	}
}

func TestMiddleware(t *testing.T) {
	c := newClock()
	l := New(6, 1, c.now)
	h := l.Middleware(ClientKey, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	req := func(addr string) *httptest.ResponseRecorder {
		r := httptest.NewRequest(http.MethodPost, "/x", nil)
		r.RemoteAddr = addr
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, r)
		return rec
	}
	if rec := req("192.0.2.1:1111"); rec.Code != http.StatusNoContent {
		t.Fatalf("first: %d", rec.Code)
	}
	rec := req("192.0.2.1:2222") // same host, different port
	if rec.Code != http.StatusTooManyRequests {
		t.Fatalf("second: %d", rec.Code)
	}
	if got := rec.Header().Get("Retry-After"); got != "10" {
		t.Fatalf("Retry-After = %q", got)
	}
	var body struct {
		Error struct{ Code, Message string } `json:"error"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil || body.Error.Code != "rate_limited" {
		t.Fatalf("body = %s (%v)", rec.Body.String(), err)
	}
	if rec := req("[2001:db8::1]:443"); rec.Code != http.StatusNoContent {
		t.Fatalf("other client: %d", rec.Code)
	}
}

func TestClientKey(t *testing.T) {
	r := httptest.NewRequest(http.MethodGet, "/", nil)
	r.RemoteAddr = "[2001:db8::1]:443"
	if got := ClientKey(r); got != "2001:db8::1" {
		t.Fatalf("got %q", got)
	}
	r.RemoteAddr = "not-an-addr"
	if got := ClientKey(r); got != "not-an-addr" {
		t.Fatalf("got %q", got)
	}
}

func TestClientKeyBehindProxy(t *testing.T) {
	cases := []struct {
		remote string
		xff    []string
		want   string
	}{
		// From the proxy (private address): the last forwarded entry wins.
		{"172.18.0.5:41000", []string{"198.51.100.7"}, "198.51.100.7"},
		{"172.18.0.5:41000", []string{"203.0.113.9, 198.51.100.7"}, "198.51.100.7"},
		{"127.0.0.1:41000", []string{"203.0.113.9", "2001:db8::2"}, "2001:db8::2"},
		// Unparseable header: fall back to the peer.
		{"10.0.0.2:41000", []string{"garbage"}, "10.0.0.2"},
		{"10.0.0.2:41000", nil, "10.0.0.2"},
		// A public peer cannot choose its own key.
		{"192.0.2.1:41000", []string{"198.51.100.7"}, "192.0.2.1"},
	}
	for _, c := range cases {
		r := httptest.NewRequest(http.MethodGet, "/", nil)
		r.RemoteAddr = c.remote
		for _, v := range c.xff {
			r.Header.Add("X-Forwarded-For", v)
		}
		if got := ClientKey(r); got != c.want {
			t.Errorf("remote %s xff %q: got %q, want %q", c.remote, c.xff, got, c.want)
		}
	}
}

func TestConcurrentAllow(t *testing.T) {
	l := New(1, 50, nil)
	var wg sync.WaitGroup
	var mu sync.Mutex
	passed := 0
	for i := 0; i < 200; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if ok, _ := l.Allow("k"); ok {
				mu.Lock()
				passed++
				mu.Unlock()
			}
		}()
	}
	wg.Wait()
	if passed < 50 || passed > 51 {
		t.Fatalf("passed = %d, want about 50", passed)
	}
}
