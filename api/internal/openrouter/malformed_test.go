package openrouter

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

// TestMalformedProviderResponses: a 200 that is not a usable completion is
// ErrLLMUnavailable (retried), never a silent empty success, and the error
// text never carries the response body.
func TestMalformedProviderResponses(t *testing.T) {
	cases := []struct {
		name      string
		body      string
		wantCalls int32 // with MaxAttempts 3
	}{
		{"not json", `<html>oops SECRET</html>`, 3},
		{"no choices", `{"model":"m","choices":[]}`, 3},
		{"null content", `{"choices":[{"message":{"content":null}}]}`, 3},
		{"choice error", `{"choices":[{"message":{"content":"x"},"error":{"code":"502","message":"SECRET"}}]}`, 3},
		{"top error 429 numeric", `{"error":{"code":429,"message":"SECRET"}}`, 3},
		{"top error 503 string", `{"error":{"code":"503","message":"SECRET"}}`, 3},
		{"top error unknown code", `{"error":{"code":"weird","message":"SECRET"}}`, 3},
		{"top error 400 not retried", `{"error":{"code":400,"message":"SECRET"}}`, 1},
		{"top error 401 not retried", `{"error":{"code":"401","message":"SECRET"}}`, 1},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			var calls atomic.Int32
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				calls.Add(1)
				_, _ = io.WriteString(w, c.body)
			}))
			defer srv.Close()
			cl := noSleep(New("k", srv.URL, "m", nil))
			cl.MaxAttempts = 3
			_, err := cl.Chat(context.Background(), platform.ChatRequest{Messages: []platform.ChatMessage{{Role: "user", Content: "x"}}})
			if !errors.Is(err, platform.ErrLLMUnavailable) {
				t.Fatalf("err = %v, want ErrLLMUnavailable", err)
			}
			if strings.Contains(err.Error(), "SECRET") {
				t.Fatalf("error leaks response content: %v", err)
			}
			if got := calls.Load(); got != c.wantCalls {
				t.Fatalf("calls = %d, want %d", got, c.wantCalls)
			}
		})
	}
}

func TestNonRetryableStatusIsTypedError(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusBadRequest)
		_, _ = io.WriteString(w, `{"error":{"message":"SECRET prompt echo"}}`)
	}))
	defer srv.Close()
	_, err := noSleep(New("k", srv.URL, "m", nil)).Chat(context.Background(), platform.ChatRequest{})
	var e *Error
	if !errors.As(err, &e) || e.Status != 400 || errors.Is(err, platform.ErrLLMUnavailable) {
		t.Fatalf("err = %v", err)
	}
	if strings.Contains(e.Error(), "SECRET") || !strings.Contains(e.Error(), "400") {
		t.Fatalf("message = %q", e.Error())
	}
}

func TestInvalidSchemaRejectedBeforeSending(t *testing.T) {
	var calls atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { calls.Add(1) }))
	defer srv.Close()
	_, err := New("k", srv.URL, "m", nil).Chat(context.Background(), platform.ChatRequest{JSONSchema: json.RawMessage(`{not json`)})
	if err == nil || calls.Load() != 0 {
		t.Fatalf("err = %v, calls = %d", err, calls.Load())
	}
}

func TestErrorCodeAndRetryAfterParsing(t *testing.T) {
	codes := map[string]int{`429`: 429, `"503"`: 503, `"x"`: 0, `null`: 0, `{}`: 0, ``: 0}
	for raw, want := range codes {
		if got := errorCode(json.RawMessage(raw)); got != want {
			t.Errorf("errorCode(%s) = %d, want %d", raw, got, want)
		}
	}
	future := time.Now().Add(time.Hour).UTC().Format(http.TimeFormat)
	past := time.Now().Add(-time.Hour).UTC().Format(http.TimeFormat)
	cases := []struct {
		v        string
		min, max time.Duration
	}{
		{"", 0, 0},
		{"7", 7 * time.Second, 7 * time.Second},
		{" 7 ", 7 * time.Second, 7 * time.Second},
		{"0", 0, 0},
		{"-5", 0, 0},
		{"soon", 0, 0},
		{past, 0, 0},
		{future, 58 * time.Minute, time.Hour},
	}
	for _, c := range cases {
		if got := parseRetryAfter(c.v); got < c.min || got > c.max {
			t.Errorf("parseRetryAfter(%q) = %v, want in [%v, %v]", c.v, got, c.min, c.max)
		}
	}
}
