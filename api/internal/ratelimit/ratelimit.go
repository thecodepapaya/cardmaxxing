// Package ratelimit holds in-memory token buckets keyed by an opaque string
// (docs/specs/server-interfaces.md section 3.4). Keys live only in memory, idle
// buckets are evicted after ten minutes, and keys are never logged or stored.
package ratelimit

import (
	"encoding/json"
	"math"
	"net"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

// tokenEpsilon is one billionth of a token: 10 ns of refill at 6 per
// minute, yet far above float64 rounding error on a bucket of a few tokens.
const tokenEpsilon = 1e-9

// IdleTTL is how long an untouched bucket is kept before eviction.
const IdleTTL = 10 * time.Minute

// Limiter is a set of token buckets, one per key. Each bucket holds up to
// burst tokens and refills at perMinute tokens per minute.
type Limiter struct {
	mu        sync.Mutex
	perSecond float64
	burst     float64
	now       func() time.Time
	buckets   map[string]*bucket
	lastSweep time.Time
}

type bucket struct {
	tokens float64
	last   time.Time
}

// New returns a limiter. perMinute and burst below 1 are raised to 1; now nil
// means time.Now.
func New(perMinute, burst int, now func() time.Time) *Limiter {
	if perMinute < 1 {
		perMinute = 1
	}
	if burst < 1 {
		burst = 1
	}
	if now == nil {
		now = time.Now
	}
	return &Limiter{
		perSecond: float64(perMinute) / 60,
		burst:     float64(burst),
		now:       now,
		buckets:   map[string]*bucket{},
	}
}

// Allow takes one token from key's bucket. When none is left it returns
// false and how long until one is available.
func (l *Limiter) Allow(key string) (ok bool, retryAfter time.Duration) {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	l.sweep(now)
	b, found := l.buckets[key]
	if !found {
		b = &bucket{tokens: l.burst, last: now}
		l.buckets[key] = b
	} else if elapsed := now.Sub(b.last); elapsed > 0 {
		b.tokens = math.Min(l.burst, b.tokens+elapsed.Seconds()*l.perSecond)
		b.last = now
	}
	// The tolerance absorbs float rounding in the refill, so a client that
	// waits exactly the retryAfter it was given is admitted.
	if b.tokens >= 1-tokenEpsilon {
		b.tokens = math.Max(b.tokens-1, 0)
		return true, 0
	}
	wait := (1 - b.tokens) / l.perSecond
	return false, time.Duration(math.Ceil(wait * float64(time.Second)))
}

// sweep evicts idle buckets at most once per minute. A bucket idle for
// IdleTTL has refilled completely whenever the refill takes under ten minutes,
// so dropping it changes nothing for the client.
func (l *Limiter) sweep(now time.Time) {
	if now.Sub(l.lastSweep) < time.Minute {
		return
	}
	l.lastSweep = now
	for k, b := range l.buckets {
		if now.Sub(b.last) >= IdleTTL {
			delete(l.buckets, k)
		}
	}
}

// Len returns the number of live buckets (for tests and metrics).
func (l *Limiter) Len() int {
	l.mu.Lock()
	defer l.mu.Unlock()
	return len(l.buckets)
}

// Middleware rejects requests over the limit with 429, code "rate_limited",
// and a Retry-After header in whole seconds (at least 1).
func (l *Limiter) Middleware(key func(*http.Request) string, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		ok, retry := l.Allow(key(r))
		if !ok {
			secs := int(math.Ceil(retry.Seconds()))
			if secs < 1 {
				secs = 1
			}
			w.Header().Set("Retry-After", strconv.Itoa(secs))
			writeError(w, http.StatusTooManyRequests, "rate_limited", "too many requests; retry later")
			return
		}
		next.ServeHTTP(w, r)
	})
}

// writeError writes the API's standard error body ({"error":{"code","message"}}).
// It is duplicated here so this library does not depend on platform.
func writeError(w http.ResponseWriter, status int, code, message string) {
	body, _ := json.Marshal(map[string]map[string]string{"error": {"code": code, "message": message}})
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.WriteHeader(status)
	_, _ = w.Write(append(body, '\n'))
}

// ClientKey returns the client address: the host part of r.RemoteAddr, or,
// when the request comes from a loopback or private address (the deploy's
// Caddy reverse proxy, deploy/Caddyfile), the last X-Forwarded-For entry,
// which that proxy sets to the address it received the request from.
// Without this every client behind the proxy would share one bucket.
func ClientKey(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	if ip := net.ParseIP(host); ip != nil && (ip.IsLoopback() || ip.IsPrivate()) {
		if xff := r.Header.Values("X-Forwarded-For"); len(xff) > 0 {
			parts := strings.Split(xff[len(xff)-1], ",")
			if fwd := net.ParseIP(strings.TrimSpace(parts[len(parts)-1])); fwd != nil {
				return fwd.String()
			}
		}
	}
	return host
}
