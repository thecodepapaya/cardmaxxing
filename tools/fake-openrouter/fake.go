// Package main is a small, deterministic stand-in for OpenRouter's
// OpenAI-compatible chat completions endpoint, for tests only.
//
// It never calls a real model. Replies are chosen like this:
//
//  1. Mode. The mode of a request is the first marker found in its messages
//     (see MarkerPrefix), else the server-wide mode (-mode flag or
//     PUT /_admin/mode). Mode "unavailable" answers 503 at once.
//  2. Canned responses. Files loaded from -responses (*.json, in file name
//     order). The first whose "match" substrings all occur in the
//     concatenated message contents, and whose "kind" fits, is used.
//  3. Built-in defaults. Extraction requests get {"facts": []}. Template
//     requests get a template derived deterministically from the scrubbed
//     text found in the user message (see derive.go).
//
// Like OpenRouter, a request with provider.require_parameters true gets 404
// when no endpoint of the model supports every parameter it sends (see
// params.go). Without the flag, unsupported parameters are ignored.
//
// Mode "fabricated-citation" then rewrites every "quote" in an extraction
// reply to a sentence that appears in no document. Mode "invalid-template"
// replaces a template reply with one that breaks the template rules (its
// pattern contains a placeholder and a lookahead).
//
// Every request is recorded in memory; GET /_admin/requests returns them, so
// a test can check exactly what was sent to "the model".
package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
)

// Modes.
const (
	ModeNormal             = "normal"
	ModeFabricatedCitation = "fabricated-citation"
	ModeInvalidTemplate    = "invalid-template"
	ModeUnavailable        = "unavailable"
)

// MarkerPrefix starts a per-request mode marker, e.g.
// "FAKE-OPENROUTER-MODE:invalid-template". The marker may appear anywhere in
// any message (inside a document, or inside scrubbed SMS text).
const MarkerPrefix = "FAKE-OPENROUTER-MODE:"

// FabricatedQuote is the text the fabricated-citation mode puts in every quote.
// It is chosen so that it appears in no test document.
const FabricatedQuote = "This sentence was invented by the fake model and appears in no document."

// Request kinds.
const (
	KindExtraction = "extraction"
	KindTemplate   = "template"
	KindOther      = "other"
	KindAny        = "any"
)

var validModes = map[string]bool{
	ModeNormal: true, ModeFabricatedCitation: true, ModeInvalidTemplate: true, ModeUnavailable: true,
}

// Canned is one canned response file.
type Canned struct {
	Name    string          `json:"name"`
	Match   []string        `json:"match"`
	Kind    string          `json:"kind"`    // extraction | template | other | any (default any)
	Content json.RawMessage `json:"content"` // returned as the assistant message (serialised JSON)
	Status  int             `json:"status"`  // default 200; >= 400 returns an OpenRouter-style error
	file    string
}

// ChatMessage, ChatRequest: the subset of the OpenAI request we read.
type ChatMessage struct {
	Role    string          `json:"role"`
	Content json.RawMessage `json:"content"`
}

type ChatRequest struct {
	Model          string          `json:"model"`
	Messages       []ChatMessage   `json:"messages"`
	Temperature    *float64        `json:"temperature"`
	MaxTokens      *int            `json:"max_tokens"`
	ResponseFormat *ResponseFormat `json:"response_format"`
}

type ResponseFormat struct {
	Type       string `json:"type"`
	JSONSchema *struct {
		Name   string          `json:"name"`
		Strict bool            `json:"strict"`
		Schema json.RawMessage `json:"schema"`
	} `json:"json_schema"`
}

// Recorded is what GET /_admin/requests returns per request.
type Recorded struct {
	Seq        int               `json:"seq"`
	Path       string            `json:"path"`
	AuthHeader bool              `json:"auth_header"` // Authorization: Bearer <non-empty> present
	Headers    map[string]string `json:"headers"`     // other request headers (Authorization omitted)
	Model      string            `json:"model"`
	Kind       string            `json:"kind"`
	SchemaName string            `json:"schema_name"`
	Mode       string            `json:"mode"`
	Canned     string            `json:"canned"` // canned response name, "" for built-in
	Status     int               `json:"status"`
	Messages   []RecordedMessage `json:"messages"`
	Body       string            `json:"body"`
}

type RecordedMessage struct {
	Role    string `json:"role"`
	Content string `json:"content"`
}

// Server is the fake.
type Server struct {
	mu         sync.Mutex
	mode       string
	canned     []Canned
	requireKey bool
	model      string
	log        []Recorded
}

// NewServer builds a fake with the given default mode and canned responses.
func NewServer(mode string, canned []Canned, requireKey bool) (*Server, error) {
	if mode == "" {
		mode = ModeNormal
	}
	if !validModes[mode] {
		return nil, fmt.Errorf("unknown mode %q", mode)
	}
	return &Server{mode: mode, canned: canned, requireKey: requireKey, model: "fake/openrouter-e2e"}, nil
}

// LoadCanned reads every *.json in dir, sorted by file name.
func LoadCanned(dir string) ([]Canned, error) {
	if dir == "" {
		return nil, nil
	}
	paths, err := filepath.Glob(filepath.Join(dir, "*.json"))
	if err != nil {
		return nil, err
	}
	sort.Strings(paths)
	var out []Canned
	for _, p := range paths {
		raw, err := os.ReadFile(p)
		if err != nil {
			return nil, err
		}
		var c Canned
		dec := json.NewDecoder(bytes.NewReader(raw))
		dec.DisallowUnknownFields()
		if err := dec.Decode(&c); err != nil {
			return nil, fmt.Errorf("%s: %w", p, err)
		}
		if c.Kind == "" {
			c.Kind = KindAny
		}
		switch c.Kind {
		case KindExtraction, KindTemplate, KindOther, KindAny:
		default:
			return nil, fmt.Errorf("%s: unknown kind %q", p, c.Kind)
		}
		if len(c.Match) == 0 {
			return nil, fmt.Errorf("%s: match must list at least one substring", p)
		}
		if c.Status == 0 {
			c.Status = http.StatusOK
		}
		if c.Status < 400 {
			var obj map[string]any
			if err := json.Unmarshal(c.Content, &obj); err != nil {
				return nil, fmt.Errorf("%s: content must be a JSON object: %w", p, err)
			}
		}
		if c.Name == "" {
			c.Name = strings.TrimSuffix(filepath.Base(p), ".json")
		}
		c.file = p
		out = append(out, c)
	}
	return out, nil
}

// Handler returns the HTTP handler.
func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("POST /chat/completions", s.chat)
	mux.HandleFunc("POST /api/v1/chat/completions", s.chat)
	mux.HandleFunc("POST /v1/chat/completions", s.chat)
	mux.HandleFunc("GET /_admin/requests", s.listRequests)
	mux.HandleFunc("DELETE /_admin/requests", s.clearRequests)
	mux.HandleFunc("GET /_admin/mode", s.getMode)
	mux.HandleFunc("PUT /_admin/mode", s.putMode)
	mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, _ *http.Request) {
		writeJSON(w, http.StatusOK, map[string]string{"status": "ok"})
	})
	return mux
}

func (s *Server) chat(w http.ResponseWriter, r *http.Request) {
	body, err := io.ReadAll(io.LimitReader(r.Body, 8<<20))
	if err != nil {
		writeError(w, http.StatusBadRequest, "cannot read body")
		return
	}
	rec := Recorded{Path: r.URL.Path, Body: string(body), Headers: map[string]string{}}
	for k, v := range r.Header {
		if strings.EqualFold(k, "Authorization") {
			continue
		}
		rec.Headers[k] = strings.Join(v, ", ")
	}
	auth := r.Header.Get("Authorization")
	rec.AuthHeader = strings.HasPrefix(auth, "Bearer ") && strings.TrimSpace(strings.TrimPrefix(auth, "Bearer ")) != ""

	status, payload := s.answer(&rec, body)
	rec.Status = status
	s.mu.Lock()
	rec.Seq = len(s.log) + 1
	s.log = append(s.log, rec)
	s.mu.Unlock()
	writeJSON(w, status, payload)
}

// answer decides the reply. It fills rec with what it learnt.
func (s *Server) answer(rec *Recorded, body []byte) (int, any) {
	if s.requireKey && !rec.AuthHeader {
		return http.StatusUnauthorized, errorBody(http.StatusUnauthorized, "missing bearer token")
	}
	var req ChatRequest
	if err := json.Unmarshal(body, &req); err != nil {
		return http.StatusBadRequest, errorBody(http.StatusBadRequest, "body is not a JSON chat request")
	}
	rec.Model = req.Model
	for _, m := range req.Messages {
		rec.Messages = append(rec.Messages, RecordedMessage{Role: m.Role, Content: messageText(m.Content)})
	}
	if req.Model == "" || len(req.Messages) == 0 {
		return http.StatusBadRequest, errorBody(http.StatusBadRequest, "model and messages are required")
	}
	if p := unroutableParameters(body); p != nil {
		return http.StatusNotFound, errorBody(http.StatusNotFound,
			"No endpoints found that can handle the requested parameters. (fake-openrouter: sent "+strings.Join(p, ", ")+")")
	}
	schemaName, schema := "", json.RawMessage(nil)
	if rf := req.ResponseFormat; rf != nil && rf.JSONSchema != nil {
		schemaName, schema = rf.JSONSchema.Name, rf.JSONSchema.Schema
	}
	rec.SchemaName = schemaName
	rec.Kind = classify(schemaName, schema)

	all := allText(rec.Messages)
	rec.Mode = s.modeFor(all)
	if rec.Mode == ModeUnavailable {
		return http.StatusServiceUnavailable, errorBody(http.StatusServiceUnavailable, "fake provider unavailable")
	}

	content, cannedName, status, err := s.content(rec.Kind, rec.Mode, rec.Messages, all, schema)
	rec.Canned = cannedName
	if err != nil {
		return http.StatusBadRequest, errorBody(http.StatusBadRequest, err.Error())
	}
	if status >= 400 {
		return status, errorBody(status, "canned error "+cannedName)
	}
	return http.StatusOK, completion(s.model, content, all)
}

func (s *Server) modeFor(all string) string {
	if i := strings.Index(all, MarkerPrefix); i >= 0 {
		rest := all[i+len(MarkerPrefix):]
		end := strings.IndexFunc(rest, func(r rune) bool {
			return (r < 'a' || r > 'z') && r != '-'
		})
		if end < 0 {
			end = len(rest)
		}
		if m := rest[:end]; validModes[m] {
			return m
		}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.mode
}

// content returns the assistant message text (JSON).
func (s *Server) content(kind, mode string, msgs []RecordedMessage, all string, schema json.RawMessage) (string, string, int, error) {
	var reply map[string]any
	name := ""
	status := http.StatusOK
	if c := s.match(kind, all); c != nil {
		name, status = c.Name, c.Status
		if status >= 400 {
			return "", name, status, nil
		}
		if err := json.Unmarshal(c.Content, &reply); err != nil {
			return "", name, 0, err
		}
	}
	switch kind {
	case KindExtraction:
		if reply == nil {
			reply = map[string]any{"facts": []any{}}
		}
		if mode == ModeFabricatedCitation {
			fabricateQuotes(reply)
		}
	case KindTemplate:
		if mode == ModeInvalidTemplate {
			reply = invalidTemplate()
			break
		}
		if reply == nil {
			in, err := findTemplateInput(msgs)
			if err != nil {
				return "", "", 0, err
			}
			t, err := DeriveTemplate(in.Text, in.EventTypeHint)
			if err != nil {
				return "", "", 0, err
			}
			reply = t
		}
		shapeFields(reply, schema)
	default:
		if reply == nil {
			return "", "", 0, errors.New("fake-openrouter: no canned response for this request")
		}
	}
	out, err := json.Marshal(reply)
	if err != nil {
		return "", name, 0, err
	}
	return string(out), name, status, nil
}

func (s *Server) match(kind, all string) *Canned {
	for i := range s.canned {
		c := &s.canned[i]
		if c.Kind != KindAny && c.Kind != kind {
			continue
		}
		ok := true
		for _, m := range c.Match {
			if !strings.Contains(all, m) {
				ok = false
				break
			}
		}
		if ok {
			return c
		}
	}
	return nil
}

// classify tells extraction from template generation by the structured-output
// schema the caller asked for.
func classify(name string, schema json.RawMessage) string {
	lname := strings.ToLower(name)
	var sc struct {
		Properties map[string]json.RawMessage `json:"properties"`
	}
	_ = json.Unmarshal(schema, &sc)
	_, hasFacts := sc.Properties["facts"]
	_, hasPattern := sc.Properties["pattern"]
	_, hasFields := sc.Properties["fields"]
	switch {
	case hasFacts || strings.Contains(lname, "fact"):
		return KindExtraction
	case (hasPattern && hasFields) || strings.Contains(lname, "template"):
		return KindTemplate
	default:
		return KindOther
	}
}

// fabricateQuotes replaces every string under a "quote" key, at any depth.
func fabricateQuotes(v any) {
	switch t := v.(type) {
	case map[string]any:
		for k, x := range t {
			if k == "quote" {
				if _, ok := x.(string); ok {
					t[k] = FabricatedQuote
					continue
				}
			}
			fabricateQuotes(x)
		}
	case []any:
		for _, x := range t {
			fabricateQuotes(x)
		}
	}
}

// shapeFields adapts a template's "fields" to the shape the caller's schema
// asks for. Canned and derived templates use the template object's map form
// ({"amount": {"group": "amt"}}, template-format.md section 7). Strict
// structured output cannot express free-form keys, so a caller may instead
// ask for an array of {"field", "group", "format"} items; then the map is
// converted, sorted by field name, with "format": null where absent.
func shapeFields(reply map[string]any, schema json.RawMessage) {
	var sc struct {
		Properties map[string]struct {
			Type  any `json:"type"`
			Items *struct {
				Properties map[string]json.RawMessage `json:"properties"`
			} `json:"items"`
		} `json:"properties"`
	}
	if json.Unmarshal(schema, &sc) != nil {
		return
	}
	spec, ok := sc.Properties["fields"]
	if !ok || spec.Type != "array" {
		return
	}
	m, ok := reply["fields"].(map[string]any)
	if !ok {
		return
	}
	nameKey := "field"
	if spec.Items != nil {
		if _, has := spec.Items.Properties["name"]; has {
			nameKey = "name"
		}
	}
	names := make([]string, 0, len(m))
	for k := range m {
		names = append(names, k)
	}
	sort.Strings(names)
	out := make([]any, 0, len(m))
	for _, k := range names {
		f, _ := m[k].(map[string]any)
		item := map[string]any{nameKey: k, "group": f["group"], "format": nil}
		if v, has := f["format"]; has {
			item["format"] = v
		}
		out = append(out, item)
	}
	reply["fields"] = out
}

// invalidTemplate breaks T02 (lookahead) and T09 (placeholder in the pattern).
func invalidTemplate() map[string]any {
	return map[string]any{
		"event_type":     "spend",
		"rail":           "card",
		"funding_source": "credit_card",
		"pattern":        `^Rs\.(?<amt>\{AMT\})(?=x) spent on card XX(?<card>[0-9]{4})`,
		"fields": map[string]any{
			"amount":     map[string]any{"group": "amt"},
			"card_last4": map[string]any{"group": "card"},
		},
		"description": "Deliberately invalid template from fake-openrouter.",
	}
}

func completion(model, content, prompt string) map[string]any {
	promptTokens := len(prompt)/4 + 1
	completionTokens := len(content)/4 + 1
	return map[string]any{
		"id":      "gen-fake-0001",
		"object":  "chat.completion",
		"created": 1798000000,
		"model":   model,
		"choices": []any{map[string]any{
			"index":         0,
			"message":       map[string]any{"role": "assistant", "content": content},
			"finish_reason": "stop",
		}},
		"usage": map[string]any{
			"prompt_tokens":     promptTokens,
			"completion_tokens": completionTokens,
			"total_tokens":      promptTokens + completionTokens,
			// OpenRouter sends these with every reply; the values are made up.
			"completion_tokens_details": map[string]any{"reasoning_tokens": completionTokens / 2},
			"cost":                      float64(promptTokens+completionTokens) / 1e6,
		},
	}
}

func (s *Server) listRequests(w http.ResponseWriter, _ *http.Request) {
	s.mu.Lock()
	out := append([]Recorded{}, s.log...)
	s.mu.Unlock()
	writeJSON(w, http.StatusOK, map[string]any{"requests": out})
}

func (s *Server) clearRequests(w http.ResponseWriter, _ *http.Request) {
	s.mu.Lock()
	s.log = nil
	s.mu.Unlock()
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) getMode(w http.ResponseWriter, _ *http.Request) {
	s.mu.Lock()
	m := s.mode
	s.mu.Unlock()
	writeJSON(w, http.StatusOK, map[string]string{"mode": m})
}

func (s *Server) putMode(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Mode string `json:"mode"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 4096)).Decode(&in); err != nil || !validModes[in.Mode] {
		writeError(w, http.StatusBadRequest, "mode must be one of normal, fabricated-citation, invalid-template, unavailable")
		return
	}
	s.mu.Lock()
	s.mode = in.Mode
	s.mu.Unlock()
	writeJSON(w, http.StatusOK, map[string]string{"mode": in.Mode})
}

// messageText flattens a message content that is a string or a list of parts.
func messageText(raw json.RawMessage) string {
	var s string
	if json.Unmarshal(raw, &s) == nil {
		return s
	}
	var parts []struct {
		Type string `json:"type"`
		Text string `json:"text"`
	}
	if json.Unmarshal(raw, &parts) == nil {
		var b strings.Builder
		for _, p := range parts {
			b.WriteString(p.Text)
		}
		return b.String()
	}
	return string(raw)
}

func allText(msgs []RecordedMessage) string {
	var b strings.Builder
	for _, m := range msgs {
		b.WriteString(m.Content)
		b.WriteByte('\n')
	}
	return b.String()
}

func errorBody(code int, msg string) map[string]any {
	return map[string]any{"error": map[string]any{"code": code, "message": msg}}
}

func writeError(w http.ResponseWriter, status int, msg string) {
	writeJSON(w, status, errorBody(status, msg))
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	enc := json.NewEncoder(w)
	enc.SetEscapeHTML(false)
	_ = enc.Encode(v)
}
