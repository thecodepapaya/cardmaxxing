package review

import (
	"crypto/sha256"
	"crypto/subtle"
	"net/http"
	"net/netip"
	"time"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
	"thecodepapaya.dev/cardmaxxing/api/internal/ratelimit"
)

// Failed review logins allowed per client before 429: a bucket of
// authFailureBurst refilling authFailureBurst per authFailureWindow.
const (
	authFailureBurst  = 10
	authFailureWindow = 15 * time.Minute
)

// Realm is the WWW-Authenticate challenge of the review page.
const Realm = `Basic realm="review", charset="UTF-8"`

// setHeaders puts the security headers on a review response, whatever answers it
// (page, redirect, error, 401 or 429). The page needs no script.
func setHeaders(h http.Header) {
	h.Set("Cache-Control", "no-store")
	h.Set("X-Robots-Tag", "noindex, nofollow")
	h.Set("X-Frame-Options", "DENY")
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Referrer-Policy", "same-origin")
	h.Set("Content-Security-Policy",
		"default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'")
}

// Protect puts HTTP Basic auth (REVIEW_USER / REVIEW_PASSWORD) in front of
// every route of next except GET /healthz (docs/specs/server-interfaces.md
// section 3.5). cmd/server wraps the internal listener in it; Register wraps
// the public path in it, before the path is stripped, so nothing there is
// exempt. With no password configured it only sets the headers; LoadConfig
// allows that only on a loopback INTERNAL_ADDR with no public path.
//
// User and password are compared in constant time over SHA-256 digests, so
// neither content nor length leaks. Requests that present wrong credentials
// take a token from a per-client failure bucket (client key as for rate
// limiting, CLIENT_IP_HEADER included, an IPv6 address cut to its /64); a client whose bucket is empty gets
// 429 with Retry-After before its credentials are even checked, so guessing
// stays throttled. Successful requests and requests with no credentials (a
// browser's first visit) take nothing.
func Protect(c platform.Config, now func() time.Time, next http.Handler) http.Handler {
	if c.ReviewPassword == "" {
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			setHeaders(w.Header())
			next.ServeHTTP(w, r)
		})
	}
	wantUser := sha256.Sum256([]byte(c.ReviewUser))
	wantPass := sha256.Sum256([]byte(c.ReviewPassword))
	failures := ratelimit.NewPer(authFailureBurst, authFailureWindow, authFailureBurst, now)
	clientKey := ratelimit.ClientKeyFunc(c.ClientIPHeader)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		setHeaders(w.Header())
		if (r.Method == http.MethodGet || r.Method == http.MethodHead) && r.URL.Path == "/healthz" {
			next.ServeHTTP(w, r)
			return
		}
		h := w.Header()
		key := loginKey(clientKey(r))
		if ok, retry := failures.Peek(key); !ok {
			h.Set("Retry-After", ratelimit.RetryAfterSeconds(retry))
			plain(w, http.StatusTooManyRequests, "too many failed logins; retry later")
			return
		}
		user, pass, present := r.BasicAuth()
		gotUser := sha256.Sum256([]byte(user))
		gotPass := sha256.Sum256([]byte(pass))
		match := subtle.ConstantTimeCompare(gotUser[:], wantUser[:]) & subtle.ConstantTimeCompare(gotPass[:], wantPass[:])
		if !present || match != 1 {
			if present {
				failures.Allow(key)
			}
			h.Set("WWW-Authenticate", Realm)
			plain(w, http.StatusUnauthorized, "authentication required")
			return
		}
		next.ServeHTTP(w, r)
	})
}

// loginKey is the client a failed login counts against: an IPv4 address, or the
// /64 of an IPv6 one, because one subscriber holds a whole /64 and could
// otherwise take a fresh budget with every address in it.
func loginKey(client string) string {
	ip, err := netip.ParseAddr(client)
	if err != nil {
		return client
	}
	ip = ip.Unmap().WithZone("")
	if ip.Is4() {
		return ip.String()
	}
	p, err := ip.Prefix(64)
	if err != nil {
		return client
	}
	return p.String()
}

func plain(w http.ResponseWriter, status int, text string) {
	w.Header().Set("Content-Type", "text/plain; charset=utf-8")
	w.WriteHeader(status)
	_, _ = w.Write([]byte(text + "\n"))
}
