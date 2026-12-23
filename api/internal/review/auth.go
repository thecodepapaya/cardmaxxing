package review

import (
	"crypto/sha256"
	"crypto/subtle"
	"net/http"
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

// Realm is the WWW-Authenticate challenge of the review listener.
const Realm = `Basic realm="review", charset="UTF-8"`

// Protect puts HTTP Basic auth (REVIEW_USER / REVIEW_PASSWORD) in front of
// every route of the internal listener except GET /healthz
// (docs/specs/server-interfaces.md section 3.5). With no password configured
// it returns next unchanged; LoadConfig allows that only on a loopback
// INTERNAL_ADDR.
//
// User and password are compared in constant time over SHA-256 digests, so
// neither content nor length leaks. Requests that present wrong credentials
// take a token from a per-client failure bucket (client key as for rate
// limiting, CLIENT_IP_HEADER included); a client whose bucket is empty gets
// 429 with Retry-After before its credentials are even checked, so guessing
// stays throttled. Successful requests and requests with no credentials (a
// browser's first visit) take nothing.
func Protect(c platform.Config, now func() time.Time, next http.Handler) http.Handler {
	if c.ReviewPassword == "" {
		return next
	}
	wantUser := sha256.Sum256([]byte(c.ReviewUser))
	wantPass := sha256.Sum256([]byte(c.ReviewPassword))
	failures := ratelimit.NewPer(authFailureBurst, authFailureWindow, authFailureBurst, now)
	clientKey := ratelimit.ClientKeyFunc(c.ClientIPHeader)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if (r.Method == http.MethodGet || r.Method == http.MethodHead) && r.URL.Path == "/healthz" {
			next.ServeHTTP(w, r)
			return
		}
		h := w.Header()
		h.Set("Cache-Control", "no-store")
		key := clientKey(r)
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

func plain(w http.ResponseWriter, status int, text string) {
	w.Header().Set("Content-Type", "text/plain; charset=utf-8")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.WriteHeader(status)
	_, _ = w.Write([]byte(text + "\n"))
}
