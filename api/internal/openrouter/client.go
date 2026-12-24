// Package openrouter is a small client for the OpenAI-compatible chat
// completions API of OpenRouter. It implements platform.LLM
// (docs/specs/server-interfaces.md section 3.4). Nothing in this package logs
// request or response content.
package openrouter

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strconv"
	"strings"
	"time"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

// DefaultTimeout is the per-request timeout of the client New builds when hc
// is nil.
const DefaultTimeout = 60 * time.Second

// maxResponseBytes caps how much of a response body is read.
const maxResponseBytes = 4 << 20

// Client calls POST {baseURL}/chat/completions.
type Client struct {
	apiKey  string
	baseURL string
	model   string
	hc      *http.Client

	// MaxAttempts is the number of tries for a retryable failure (transport
	// error, 408, 429, 5xx). Default 3.
	MaxAttempts int
	// Backoff is the wait before the second try; it doubles after that.
	// Default 500 ms. A provider Retry-After (capped at MaxRetryWait) wins
	// when it is longer.
	Backoff time.Duration
	// MaxRetryWait caps a single wait between tries. Default 5 s.
	MaxRetryWait time.Duration

	sleep func(ctx context.Context, d time.Duration) error
}

// New returns a client. hc nil means an http.Client with a 60 s timeout.
func New(apiKey, baseURL, model string, hc *http.Client) *Client {
	if hc == nil {
		hc = &http.Client{Timeout: DefaultTimeout}
	}
	return &Client{
		apiKey:       apiKey,
		baseURL:      strings.TrimRight(baseURL, "/"),
		model:        model,
		hc:           hc,
		MaxAttempts:  3,
		Backoff:      500 * time.Millisecond,
		MaxRetryWait: 5 * time.Second,
		sleep:        sleepCtx,
	}
}

var _ platform.LLM = (*Client)(nil)

type wireMessage struct {
	Role    string `json:"role"`
	Content string `json:"content"`
}

type wireJSONSchema struct {
	Name   string          `json:"name"`
	Strict bool            `json:"strict"`
	Schema json.RawMessage `json:"schema"`
}

type wireResponseFormat struct {
	Type       string          `json:"type"`
	JSONSchema *wireJSONSchema `json:"json_schema,omitempty"`
}

type wireRequest struct {
	Model          string              `json:"model"`
	Messages       []wireMessage       `json:"messages"`
	Temperature    float64             `json:"temperature,omitempty"` // 0 means not sent
	MaxTokens      int                 `json:"max_tokens,omitempty"`
	ResponseFormat *wireResponseFormat `json:"response_format,omitempty"`
	Provider       *wireProvider       `json:"provider,omitempty"`
}

// wireProvider: with RequireParameters, OpenRouter routes only to endpoints
// that support every parameter sent, and answers 404 when there is none.
// Without it, unsupported parameters are silently ignored.
type wireProvider struct {
	RequireParameters bool `json:"require_parameters"`
}

type wireError struct {
	Code    json.RawMessage `json:"code"`
	Message string          `json:"message"`
}

type wireResponse struct {
	Model   string `json:"model"`
	Choices []struct {
		Message struct {
			Content *string `json:"content"`
		} `json:"message"`
		FinishReason string     `json:"finish_reason"`
		Error        *wireError `json:"error"`
	} `json:"choices"`
	Usage *struct {
		PromptTokens     int `json:"prompt_tokens"`
		CompletionTokens int `json:"completion_tokens"`
	} `json:"usage"`
	Error *wireError `json:"error"`
}

// Error is a non-retryable failure reported by the provider (for example a
// 400 for a malformed request). It carries the status only, never content.
type Error struct {
	Status int
}

func (e *Error) Error() string {
	return fmt.Sprintf("openrouter: request rejected with status %d", e.Status)
}

// attemptError is the outcome of one try.
type attemptError struct {
	err        error
	retryable  bool
	retryAfter time.Duration
}

// Chat sends one chat completion request and returns the assistant message.
// Transport errors, 408, 429 and 5xx are retried and, when tries run out,
// reported as platform.ErrLLMUnavailable. 401, 402 and 403 also map to
// ErrLLMUnavailable (the provider cannot be used), without retry.
//
// A zero Temperature is not sent: no endpoint of the GPT-6 models supports the
// parameter. A request with a schema sets provider.require_parameters, so the
// schema is never silently dropped; every other parameter sent must then be in
// the model's supported_parameters.
func (c *Client) Chat(ctx context.Context, req platform.ChatRequest) (platform.ChatResponse, error) {
	body, err := c.encode(req)
	if err != nil {
		return platform.ChatResponse{}, err
	}
	attempts := max(c.MaxAttempts, 1)
	wait := c.Backoff
	var last *attemptError
	for i := 0; i < attempts; i++ {
		if i > 0 {
			d := wait
			if last.retryAfter > d {
				d = last.retryAfter
			}
			if c.MaxRetryWait > 0 && d > c.MaxRetryWait {
				d = c.MaxRetryWait
			}
			if err := c.sleep(ctx, d); err != nil {
				return platform.ChatResponse{}, fmt.Errorf("%w: %v", platform.ErrLLMUnavailable, err)
			}
			wait *= 2
		}
		resp, aerr := c.try(ctx, body)
		if aerr == nil {
			return resp, nil
		}
		last = aerr
		if !aerr.retryable || ctx.Err() != nil {
			break
		}
	}
	return platform.ChatResponse{}, last.err
}

func (c *Client) encode(req platform.ChatRequest) ([]byte, error) {
	wr := wireRequest{
		Model:       c.model,
		Temperature: req.Temperature,
		MaxTokens:   req.MaxTokens,
	}
	for _, m := range req.Messages {
		wr.Messages = append(wr.Messages, wireMessage{Role: m.Role, Content: m.Content})
	}
	if len(req.JSONSchema) > 0 {
		name := req.SchemaName
		if name == "" {
			name = "response"
		}
		if !json.Valid(req.JSONSchema) {
			return nil, errors.New("openrouter: JSONSchema is not valid JSON")
		}
		wr.ResponseFormat = &wireResponseFormat{
			Type:       "json_schema",
			JSONSchema: &wireJSONSchema{Name: name, Strict: true, Schema: req.JSONSchema},
		}
		wr.Provider = &wireProvider{RequireParameters: true}
	}
	return json.Marshal(wr)
}

func unavailable(format string, a ...any) error {
	return fmt.Errorf("%w: %s", platform.ErrLLMUnavailable, fmt.Sprintf(format, a...))
}

func (c *Client) try(ctx context.Context, body []byte) (platform.ChatResponse, *attemptError) {
	hreq, err := http.NewRequestWithContext(ctx, http.MethodPost, c.baseURL+"/chat/completions", bytes.NewReader(body))
	if err != nil {
		return platform.ChatResponse{}, &attemptError{err: fmt.Errorf("openrouter: build request: %w", err)}
	}
	hreq.Header.Set("Authorization", "Bearer "+c.apiKey)
	hreq.Header.Set("Content-Type", "application/json")
	hreq.Header.Set("Accept", "application/json")

	res, err := c.hc.Do(hreq)
	if err != nil {
		return platform.ChatResponse{}, &attemptError{err: unavailable("transport error"), retryable: ctx.Err() == nil}
	}
	defer func() { _ = res.Body.Close() }()
	data, err := io.ReadAll(io.LimitReader(res.Body, maxResponseBytes))
	if err != nil {
		return platform.ChatResponse{}, &attemptError{err: unavailable("reading response"), retryable: ctx.Err() == nil}
	}

	switch {
	case res.StatusCode == http.StatusRequestTimeout || res.StatusCode == http.StatusTooManyRequests || res.StatusCode >= 500:
		return platform.ChatResponse{}, &attemptError{
			err:        unavailable("status %d", res.StatusCode),
			retryable:  true,
			retryAfter: parseRetryAfter(res.Header.Get("Retry-After")),
		}
	case res.StatusCode == http.StatusUnauthorized || res.StatusCode == http.StatusPaymentRequired || res.StatusCode == http.StatusForbidden:
		return platform.ChatResponse{}, &attemptError{err: unavailable("status %d", res.StatusCode)}
	case res.StatusCode != http.StatusOK:
		return platform.ChatResponse{}, &attemptError{err: &Error{Status: res.StatusCode}}
	}

	var wr wireResponse
	if err := json.Unmarshal(data, &wr); err != nil {
		return platform.ChatResponse{}, &attemptError{err: unavailable("malformed response"), retryable: true}
	}
	// OpenRouter can report an error inside a 200 response.
	if wr.Error != nil {
		code := errorCode(wr.Error.Code)
		retry := code == 0 || code == 408 || code == 429 || code >= 500
		return platform.ChatResponse{}, &attemptError{err: unavailable("provider error %d", code), retryable: retry}
	}
	if len(wr.Choices) == 0 {
		return platform.ChatResponse{}, &attemptError{err: unavailable("response has no choices"), retryable: true}
	}
	ch := wr.Choices[0]
	if ch.Error != nil {
		return platform.ChatResponse{}, &attemptError{err: unavailable("provider error %d", errorCode(ch.Error.Code)), retryable: true}
	}
	if ch.Message.Content == nil {
		return platform.ChatResponse{}, &attemptError{err: unavailable("response has no content"), retryable: true}
	}
	out := platform.ChatResponse{Content: *ch.Message.Content, Model: wr.Model}
	if wr.Usage != nil {
		out.PromptTokens = wr.Usage.PromptTokens
		out.CompletionTokens = wr.Usage.CompletionTokens
	}
	return out, nil
}

func errorCode(raw json.RawMessage) int {
	var n int
	if json.Unmarshal(raw, &n) == nil {
		return n
	}
	var s string
	if json.Unmarshal(raw, &s) == nil {
		if n, err := strconv.Atoi(s); err == nil {
			return n
		}
	}
	return 0
}

func parseRetryAfter(v string) time.Duration {
	if v == "" {
		return 0
	}
	if secs, err := strconv.Atoi(strings.TrimSpace(v)); err == nil && secs > 0 {
		return time.Duration(secs) * time.Second
	}
	if t, err := http.ParseTime(v); err == nil {
		if d := time.Until(t); d > 0 {
			return d
		}
	}
	return 0
}

func sleepCtx(ctx context.Context, d time.Duration) error {
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-t.C:
		return nil
	}
}
