package ratelimit

import (
	"fmt"
	"math/rand"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"
	"time"
)

// TestNewClampsBadSettings: rate and burst below 1 behave as 1, and a nil
// clock is allowed.
func TestNewClampsBadSettings(t *testing.T) {
	for _, c := range []struct{ perMinute, burst int }{{0, 0}, {-5, -1}, {0, 1}, {1, 0}} {
		clk := newClock()
		l := New(c.perMinute, c.burst, clk.now)
		if ok, _ := l.Allow("k"); !ok {
			t.Fatalf("%+v: first request refused", c)
		}
		ok, retry := l.Allow("k")
		if ok || retry != time.Minute {
			t.Fatalf("%+v: second ok=%v retry=%v, want refused for 1m", c, ok, retry)
		}
	}
	if ok, _ := New(1, 1, nil).Allow("k"); !ok {
		t.Fatal("nil clock limiter refused its first request")
	}
}

// TestRetryAfterIsExact is a property test: for random rates and bursts,
// after the burst is spent, a request refused with retryAfter d is still
// refused just before d and admitted at d.
func TestRetryAfterIsExact(t *testing.T) {
	rng := rand.New(rand.NewSource(3))
	for i := 0; i < 300; i++ {
		perMinute, burst := 1+rng.Intn(120), 1+rng.Intn(10)
		clk := newClock()
		l := New(perMinute, burst, clk.now)
		for j := 0; j < burst; j++ {
			if ok, _ := l.Allow("k"); !ok {
				t.Fatalf("rate %d burst %d: request %d refused", perMinute, burst, j)
			}
		}
		clk.add(time.Duration(rng.Int63n(int64(30 * time.Second))))
		ok, retry := l.Allow("k")
		if ok {
			continue // enough time passed to refill a token
		}
		if retry <= 0 {
			t.Fatalf("rate %d burst %d: refused with retry %v", perMinute, burst, retry)
		}
		if retry > time.Millisecond {
			clk.add(retry - time.Millisecond)
			if ok, _ := l.Allow("k"); ok {
				t.Fatalf("rate %d burst %d: admitted %v before retry-after", perMinute, burst, time.Millisecond)
			}
			clk.add(time.Millisecond)
		} else {
			clk.add(retry)
		}
		if ok, r := l.Allow("k"); !ok {
			t.Fatalf("rate %d burst %d: refused at retry-after (again %v)", perMinute, burst, r)
		}
	}
}

// TestAdmittedNeverExceedsBudget: over any window of a simulated hour with
// random request times, a key gets at most burst + rate*elapsed tokens.
func TestAdmittedNeverExceedsBudget(t *testing.T) {
	rng := rand.New(rand.NewSource(11))
	for trial := 0; trial < 50; trial++ {
		perMinute, burst := 1+rng.Intn(30), 1+rng.Intn(5)
		clk := newClock()
		start := clk.now()
		l := New(perMinute, burst, clk.now)
		admitted := 0
		for i := 0; i < 2000; i++ {
			clk.add(time.Duration(rng.Int63n(int64(3 * time.Second))))
			if ok, _ := l.Allow("k"); ok {
				admitted++
			}
			elapsed := clk.now().Sub(start).Minutes()
			if budget := float64(burst) + elapsed*float64(perMinute); float64(admitted) > budget+1e-9 {
				t.Fatalf("rate %d burst %d: %d admitted after %.2f min, budget %.2f", perMinute, burst, admitted, elapsed, budget)
			}
		}
	}
}

// TestClockGoingBackwardsGrantsNothing: a clock step backwards must not mint
// tokens or panic.
func TestClockGoingBackwardsGrantsNothing(t *testing.T) {
	clk := newClock()
	l := New(6, 1, clk.now)
	if ok, _ := l.Allow("k"); !ok {
		t.Fatal("first refused")
	}
	clk.add(-time.Hour)
	if ok, _ := l.Allow("k"); ok {
		t.Fatal("clock step back granted a token")
	}
	clk.add(time.Hour)
	if ok, _ := l.Allow("k"); ok {
		t.Fatal("returning to the original time granted a token")
	}
	clk.add(10 * time.Second)
	if ok, _ := l.Allow("k"); !ok {
		t.Fatal("refill after 10 s did not happen")
	}
}

// TestMiddlewareRetryAfterRoundsUp: a fractional wait is reported in whole
// seconds rounded up, never 0.
func TestMiddlewareRetryAfterRoundsUp(t *testing.T) {
	cases := []struct {
		perMinute int
		want      string
	}{
		{7, "9"},   // 8.57 s
		{60, "1"},  // 1 s
		{120, "1"}, // 0.5 s rounds up to 1
		{1, "60"},
	}
	for _, c := range cases {
		clk := newClock()
		l := New(c.perMinute, 1, clk.now)
		h := l.Middleware(func(*http.Request) string { return "k" }, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {}))
		h.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest(http.MethodPost, "/", nil))
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, httptest.NewRequest(http.MethodPost, "/", nil))
		if rec.Code != http.StatusTooManyRequests || rec.Header().Get("Retry-After") != c.want {
			t.Errorf("rate %d: %d Retry-After %q, want %s", c.perMinute, rec.Code, rec.Header().Get("Retry-After"), c.want)
		}
	}
}

// TestClientKeySpoofing: a client cannot pick its own bucket by sending
// X-Forwarded-For or other proxy headers directly, and through the proxy the
// entry the proxy (Nginx Proxy Manager) appended (the last) wins over any the client sent.
func TestClientKeySpoofing(t *testing.T) {
	cases := []struct {
		name   string
		remote string
		hdr    map[string][]string
		want   string
	}{
		{"public peer, xff ignored", "203.0.113.5:1000", map[string][]string{"X-Forwarded-For": {"10.0.0.1"}}, "203.0.113.5"},
		{"public peer, x-real-ip ignored", "203.0.113.5:1000", map[string][]string{"X-Real-Ip": {"198.51.100.1"}}, "203.0.113.5"},
		{"public peer, forwarded ignored", "203.0.113.5:1000", map[string][]string{"Forwarded": {"for=198.51.100.1"}}, "203.0.113.5"},
		{"public ipv6 peer", "[2001:db8::5]:1000", map[string][]string{"X-Forwarded-For": {"198.51.100.1"}}, "2001:db8::5"},
		{"proxy, client-sent entry first", "127.0.0.1:1000", map[string][]string{"X-Forwarded-For": {"1.1.1.1, 203.0.113.7"}}, "203.0.113.7"},
		{"proxy, entry with spaces", "10.1.2.3:1000", map[string][]string{"X-Forwarded-For": {"  203.0.113.8  "}}, "203.0.113.8"},
		{"ipv6 loopback proxy", "[::1]:1000", map[string][]string{"X-Forwarded-For": {"203.0.113.9"}}, "203.0.113.9"},
		{"proxy, ipv6 client normalised", "127.0.0.1:1000", map[string][]string{"X-Forwarded-For": {"2001:DB8:0:0::1"}}, "2001:db8::1"},
		{"proxy, empty last entry", "127.0.0.1:1000", map[string][]string{"X-Forwarded-For": {"203.0.113.9,"}}, "127.0.0.1"},
	}
	for _, c := range cases {
		r := httptest.NewRequest(http.MethodGet, "/", nil)
		r.RemoteAddr = c.remote
		for k, vs := range c.hdr {
			for _, v := range vs {
				r.Header.Add(k, v)
			}
		}
		if got := ClientKey(r); got != c.want {
			t.Errorf("%s: got %q, want %q", c.name, got, c.want)
		}
	}
}

// TestConcurrentKeysAreIndependent: many goroutines on many keys each get
// exactly burst admissions at a frozen clock.
func TestConcurrentKeysAreIndependent(t *testing.T) {
	clk := newClock()
	const keys, burst, tries = 20, 4, 25
	l := New(1, burst, clk.now)
	var mu sync.Mutex
	admitted := map[string]int{}
	var wg sync.WaitGroup
	for k := 0; k < keys; k++ {
		for g := 0; g < tries; g++ {
			wg.Add(1)
			go func(key string) {
				defer wg.Done()
				if ok, _ := l.Allow(key); ok {
					mu.Lock()
					admitted[key]++
					mu.Unlock()
				}
			}(fmt.Sprintf("198.51.100.%d", k))
		}
	}
	wg.Wait()
	if len(admitted) != keys {
		t.Fatalf("%d keys admitted, want %d", len(admitted), keys)
	}
	for k, n := range admitted {
		if n != burst {
			t.Errorf("key %s admitted %d, want %d", k, n, burst)
		}
	}
	if l.Len() != keys {
		t.Errorf("buckets = %d", l.Len())
	}
}
