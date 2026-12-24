package main

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

func TestPublicRootAndUnknownRoutes(t *testing.T) {
	muxes := platform.NewMuxes()
	registerBaseRoutes(muxes, platform.HealthHandler(nil))

	for _, tc := range []struct {
		method, path string
		status       int
		body         string
	}{
		{http.MethodGet, "/", http.StatusOK, `{"status":"ok"}`},
		{http.MethodHead, "/", http.StatusOK, ""},
		{http.MethodPost, "/", http.StatusNotFound, ""},
		{http.MethodGet, "/nope", http.StatusNotFound, ""},
	} {
		rec := httptest.NewRecorder()
		muxes.Public.ServeHTTP(rec, httptest.NewRequest(tc.method, tc.path, nil))
		if rec.Code != tc.status {
			t.Errorf("%s %s = %d, want %d", tc.method, tc.path, rec.Code, tc.status)
		}
		// The recorder keeps a HEAD body; only a real server drops it.
		if tc.body != "" {
			if got := strings.TrimSpace(rec.Body.String()); got != tc.body {
				t.Errorf("%s %s body = %q, want %q", tc.method, tc.path, got, tc.body)
			}
			if ct := rec.Header().Get("Content-Type"); !strings.HasPrefix(ct, "application/json") {
				t.Errorf("%s %s Content-Type = %q", tc.method, tc.path, ct)
			}
		}
	}
}
