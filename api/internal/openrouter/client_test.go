package openrouter

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

func noSleep(c *Client) *Client {
	c.sleep = func(ctx context.Context, d time.Duration) error { return ctx.Err() }
	return c
}

const okBody = `{"id":"gen-1","model":"openai/gpt-6-luna","choices":[{"index":0,"message":{"role":"assistant","content":"{\"a\":1}"},"finish_reason":"stop"}],"usage":{"prompt_tokens":120,"completion_tokens":30,"total_tokens":150}}`

func TestChatRequestShape(t *testing.T) {
	var got map[string]any
	var auth, path string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		auth, path = r.Header.Get("Authorization"), r.URL.Path
		b, _ := io.ReadAll(r.Body)
		if err := json.Unmarshal(b, &got); err != nil {
			t.Errorf("body not JSON: %v", err)
		}
		for _, h := range []string{"HTTP-Referer", "X-Title", "Cookie"} {
			if r.Header.Get(h) != "" {
				t.Errorf("unexpected identifying header %s", h)
			}
		}
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, okBody)
	}))
	defer srv.Close()

	c := New("test-key", srv.URL+"/api/v1/", "openai/gpt-6-luna", nil)
	resp, err := c.Chat(context.Background(), platform.ChatRequest{
		Messages:    []platform.ChatMessage{{Role: "system", Content: "sys"}, {Role: "user", Content: "hi"}},
		SchemaName:  "template",
		JSONSchema:  json.RawMessage(`{"type":"object"}`),
		MaxTokens:   800,
		Temperature: 0,
	})
	if err != nil {
		t.Fatal(err)
	}
	if path != "/api/v1/chat/completions" || auth != "Bearer test-key" {
		t.Fatalf("path %q auth %q", path, auth)
	}
	if resp.Content != `{"a":1}` || resp.Model != "openai/gpt-6-luna" || resp.PromptTokens != 120 || resp.CompletionTokens != 30 {
		t.Fatalf("resp = %+v", resp)
	}
	if got["model"] != "openai/gpt-6-luna" || got["max_tokens"] != float64(800) {
		t.Fatalf("body = %v", got)
	}
	// No endpoint of the configured model supports temperature.
	if _, ok := got["temperature"]; ok {
		t.Fatalf("temperature sent although unset: %v", got["temperature"])
	}
	if p, _ := got["provider"].(map[string]any); p["require_parameters"] != true {
		t.Fatalf("provider = %v, want require_parameters", got["provider"])
	}
	msgs := got["messages"].([]any)
	if len(msgs) != 2 || msgs[1].(map[string]any)["content"] != "hi" {
		t.Fatalf("messages = %v", msgs)
	}
	rf := got["response_format"].(map[string]any)
	js := rf["json_schema"].(map[string]any)
	if rf["type"] != "json_schema" || js["name"] != "template" || js["strict"] != true {
		t.Fatalf("response_format = %v", rf)
	}
	if _, ok := js["schema"].(map[string]any); !ok {
		t.Fatalf("schema = %v", js["schema"])
	}
}

func TestChatWithoutSchemaOmitsResponseFormat(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var m map[string]any
		b, _ := io.ReadAll(r.Body)
		if err := json.Unmarshal(b, &m); err != nil {
			t.Fatal(err)
		}
		if _, ok := m["response_format"]; ok {
			t.Error("response_format should be absent")
		}
		if _, ok := m["provider"]; ok {
			t.Error("provider should be absent without a schema")
		}
		if m["temperature"] != 0.5 {
			t.Errorf("temperature = %v, want the explicit 0.5", m["temperature"])
		}
		_, _ = io.WriteString(w, okBody)
	}))
	defer srv.Close()
	if _, err := New("k", srv.URL, "m", nil).Chat(context.Background(), platform.ChatRequest{
		Messages:    []platform.ChatMessage{{Role: "user", Content: "x"}},
		Temperature: 0.5,
	}); err != nil {
		t.Fatal(err)
	}
}

func TestRetriesThenSucceeds(t *testing.T) {
	var n atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch n.Add(1) {
		case 1:
			w.WriteHeader(http.StatusTooManyRequests)
		case 2:
			w.WriteHeader(http.StatusBadGateway)
		default:
			_, _ = io.WriteString(w, okBody)
		}
	}))
	defer srv.Close()
	c := noSleep(New("k", srv.URL, "m", nil))
	if _, err := c.Chat(context.Background(), platform.ChatRequest{}); err != nil {
		t.Fatal(err)
	}
	if n.Load() != 3 {
		t.Fatalf("calls = %d", n.Load())
	}
}

func TestStatusMapping(t *testing.T) {
	cases := []struct {
		status      int
		body        string
		unavailable bool
		calls       int32
	}{
		{http.StatusServiceUnavailable, `{}`, true, 3},
		{http.StatusTooManyRequests, `{}`, true, 3},
		{http.StatusUnauthorized, `{}`, true, 1},
		{http.StatusPaymentRequired, `{}`, true, 1},
		{http.StatusBadRequest, `{"error":{"code":400,"message":"bad"}}`, false, 1},
		{http.StatusOK, `{"error":{"code":502,"message":"upstream"}}`, true, 3},
		{http.StatusOK, `{"error":{"code":400,"message":"bad"}}`, true, 1},
		{http.StatusOK, `{"choices":[]}`, true, 3},
		{http.StatusOK, `not json`, true, 3},
	}
	for _, tc := range cases {
		var n atomic.Int32
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			n.Add(1)
			w.WriteHeader(tc.status)
			_, _ = io.WriteString(w, tc.body)
		}))
		c := noSleep(New("k", srv.URL, "m", nil))
		_, err := c.Chat(context.Background(), platform.ChatRequest{})
		srv.Close()
		if err == nil {
			t.Errorf("%d %s: want error", tc.status, tc.body)
			continue
		}
		if got := errors.Is(err, platform.ErrLLMUnavailable); got != tc.unavailable {
			t.Errorf("%d %s: unavailable = %v (%v)", tc.status, tc.body, got, err)
		}
		if n.Load() != tc.calls {
			t.Errorf("%d %s: calls = %d, want %d", tc.status, tc.body, n.Load(), tc.calls)
		}
	}
}

func TestTransportErrorIsUnavailable(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {}))
	url := srv.URL
	srv.Close()
	c := noSleep(New("k", url, "m", nil))
	if _, err := c.Chat(context.Background(), platform.ChatRequest{}); !errors.Is(err, platform.ErrLLMUnavailable) {
		t.Fatalf("err = %v", err)
	}
}

func TestTimeoutAndCancel(t *testing.T) {
	block := make(chan struct{})
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		select {
		case <-block:
		case <-r.Context().Done():
		}
	}))
	defer srv.Close()
	defer close(block)
	c := New("k", srv.URL, "m", &http.Client{Timeout: 50 * time.Millisecond})
	c.MaxAttempts = 2
	c.Backoff = time.Millisecond
	start := time.Now()
	if _, err := c.Chat(context.Background(), platform.ChatRequest{}); !errors.Is(err, platform.ErrLLMUnavailable) {
		t.Fatalf("err = %v", err)
	}
	if time.Since(start) > 2*time.Second {
		t.Fatal("timeout not applied")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Millisecond)
	defer cancel()
	c2 := New("k", srv.URL, "m", nil)
	if _, err := c2.Chat(ctx, platform.ChatRequest{}); !errors.Is(err, platform.ErrLLMUnavailable) {
		t.Fatalf("ctx err = %v", err)
	}
}

func TestRetryAfterHonouredAndCapped(t *testing.T) {
	var waits []time.Duration
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Retry-After", "30")
		w.WriteHeader(http.StatusTooManyRequests)
	}))
	defer srv.Close()
	c := New("k", srv.URL, "m", nil)
	c.sleep = func(ctx context.Context, d time.Duration) error { waits = append(waits, d); return nil }
	_, _ = c.Chat(context.Background(), platform.ChatRequest{})
	if len(waits) != 2 || waits[0] != 5*time.Second || waits[1] != 5*time.Second {
		t.Fatalf("waits = %v", waits)
	}
}

func TestFake(t *testing.T) {
	f := &Fake{Replies: []FakeReply{{Response: platform.ChatResponse{Content: "x"}}}}
	if r, err := f.Chat(context.Background(), platform.ChatRequest{SchemaName: "s"}); err != nil || r.Content != "x" {
		t.Fatalf("%v %v", r, err)
	}
	if _, err := f.Chat(context.Background(), platform.ChatRequest{}); !errors.Is(err, platform.ErrLLMUnavailable) {
		t.Fatalf("exhausted fake: %v", err)
	}
	if len(f.Calls()) != 2 || f.Calls()[0].SchemaName != "s" {
		t.Fatalf("calls = %v", f.Calls())
	}
}
