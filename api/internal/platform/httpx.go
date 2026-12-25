package platform

import (
	"bytes"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"runtime/debug"
	"time"
)

// Error codes of openapi.yaml components.schemas.Error.
const (
	CodeBadRequest         = "bad_request"
	CodeUnauthorized       = "unauthorized"
	CodeNotFound           = "not_found"
	CodeMethodNotAllowed   = "method_not_allowed"
	CodeBodyTooLarge       = "body_too_large"
	CodeUnknownSender      = "unknown_sender"
	CodeUnscrubbedText     = "unscrubbed_text"
	CodeTextTooLong        = "text_too_long"
	CodeScrubRulesOutdated = "scrub_rules_outdated"
	CodeRateLimited        = "rate_limited"
	CodeDailyCapReached    = "daily_cap_reached"
	CodeInvalidModelOutput = "invalid_model_output"
	CodeLLMUnavailable     = "llm_unavailable"
	CodeInternal           = "internal"
)

// AppTokenHeader carries the shared app token.
const AppTokenHeader = "X-App-Token"

// ErrorBody is the JSON error shape {"error":{"code":..., "message":...}}.
type ErrorBody struct {
	Error ErrorDetail `json:"error"`
}

// ErrorDetail is the inner object of ErrorBody.
type ErrorDetail struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

// WriteJSON writes v as JSON with the given status.
func WriteJSON(w http.ResponseWriter, status int, v any) {
	var buf bytes.Buffer
	enc := json.NewEncoder(&buf)
	enc.SetEscapeHTML(false)
	if err := enc.Encode(v); err != nil {
		writeRaw(w, http.StatusInternalServerError,
			[]byte(`{"error":{"code":"internal","message":"failed to encode response"}}`+"\n"))
		return
	}
	writeRaw(w, status, buf.Bytes())
}

func writeRaw(w http.ResponseWriter, status int, body []byte) {
	h := w.Header()
	h.Set("Content-Type", "application/json; charset=utf-8")
	h.Set("X-Content-Type-Options", "nosniff")
	h.Del("Content-Length")
	w.WriteHeader(status)
	_, _ = w.Write(body)
}

// WriteError writes the standard error body. message must never contain
// request content.
func WriteError(w http.ResponseWriter, status int, code, message string) {
	WriteJSON(w, status, ErrorBody{Error: ErrorDetail{Code: code, Message: message}})
}

// NoStore sets Cache-Control: no-store before next runs, so every response
// next writes (errors included) carries it unless next overrides it.
func NoStore(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		next.ServeHTTP(w, r)
	})
}

// RequireAppToken rejects requests whose X-App-Token does not equal token with
// 401 "unauthorized" and Cache-Control: no-store. The comparison is constant-time over SHA-256 digests so
// neither content nor length leaks through timing.
func RequireAppToken(token string, next http.Handler) http.Handler {
	want := sha256.Sum256([]byte(token))
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		got := r.Header.Get(AppTokenHeader)
		gotSum := sha256.Sum256([]byte(got))
		if token == "" || got == "" || subtle.ConstantTimeCompare(want[:], gotSum[:]) != 1 {
			w.Header().Set("Cache-Control", "no-store")
			WriteError(w, http.StatusUnauthorized, CodeUnauthorized, "missing or invalid app token")
			return
		}
		next.ServeHTTP(w, r)
	})
}

// LimitBody rejects bodies larger than maxBytes with 413 "body_too_large".
// It buffers up to maxBytes, so the next handler sees a body that is known to
// fit and never meets a mid-read size error.
func LimitBody(maxBytes int64, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		tooLarge := func() {
			WriteError(w, http.StatusRequestEntityTooLarge, CodeBodyTooLarge,
				"request body is too large")
		}
		if r.ContentLength > maxBytes {
			tooLarge()
			return
		}
		if r.Body == nil || r.Body == http.NoBody {
			next.ServeHTTP(w, r)
			return
		}
		data, err := io.ReadAll(io.LimitReader(r.Body, maxBytes+1))
		_ = r.Body.Close()
		if err != nil {
			WriteError(w, http.StatusBadRequest, CodeBadRequest, "could not read request body")
			return
		}
		if int64(len(data)) > maxBytes {
			tooLarge()
			return
		}
		r.Body = io.NopCloser(bytes.NewReader(data))
		r.ContentLength = int64(len(data))
		next.ServeHTTP(w, r)
	})
}

// Recover turns a panic into 500 "internal" (when nothing was written yet)
// and logs the stack. http.ErrAbortHandler is re-raised as net/http expects.
func Recover(log *slog.Logger, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		sw, ok := w.(*statusWriter)
		if !ok {
			sw = &statusWriter{ResponseWriter: w}
		}
		defer func() {
			v := recover()
			if v == nil {
				return
			}
			if err, isErr := v.(error); isErr && errors.Is(err, http.ErrAbortHandler) {
				panic(v)
			}
			log.Error("panic in handler",
				"method", r.Method, "route", routeOf(r), "stack", string(debug.Stack()))
			if !sw.wroteHeader {
				WriteError(sw, http.StatusInternalServerError, CodeInternal, "internal error")
			}
		}()
		next.ServeHTTP(sw, r)
	})
}

// AccessLog logs method, route pattern, status and duration of each request.
// It never logs the client address, the body, the query or the path values.
func AccessLog(log *slog.Logger, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		sw := &statusWriter{ResponseWriter: w}
		next.ServeHTTP(sw, r)
		status := sw.status
		if !sw.wroteHeader {
			status = http.StatusOK
		}
		log.LogAttrs(r.Context(), slog.LevelInfo, "request",
			slog.String("method", r.Method),
			slog.String("route", routeOf(r)),
			slog.Int("status", status),
			slog.Duration("duration", time.Since(start)),
		)
	})
}

// routeOf returns the ServeMux pattern that matched r (set by ServeMux on the
// request it was given), or "unmatched". The raw path is never logged because
// it can carry wildcard values.
func routeOf(r *http.Request) string {
	if r.Pattern != "" {
		return r.Pattern
	}
	return "unmatched"
}

// statusWriter records the status code written through it.
type statusWriter struct {
	http.ResponseWriter
	status      int
	wroteHeader bool
}

func (s *statusWriter) WriteHeader(code int) {
	if !s.wroteHeader {
		s.status = code
		s.wroteHeader = true
	}
	s.ResponseWriter.WriteHeader(code)
}

func (s *statusWriter) Write(b []byte) (int, error) {
	if !s.wroteHeader {
		s.status = http.StatusOK
		s.wroteHeader = true
	}
	return s.ResponseWriter.Write(b)
}

// Unwrap lets http.ResponseController reach the underlying writer.
func (s *statusWriter) Unwrap() http.ResponseWriter { return s.ResponseWriter }

// Flush supports streaming handlers.
func (s *statusWriter) Flush() {
	if f, ok := s.ResponseWriter.(http.Flusher); ok {
		if !s.wroteHeader {
			s.status = http.StatusOK
			s.wroteHeader = true
		}
		f.Flush()
	}
}
