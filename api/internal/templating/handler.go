// Package templating serves POST /v1/templates/generate: it turns the
// scrubbed text of an SMS no template matched into a candidate template
// through the model (docs/specs/server-interfaces.md section 3.4).
package templating

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"regexp"
	"slices"
	"strings"
	"time"
	"unicode/utf8"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
	"thecodepapaya.dev/cardmaxxing/api/internal/scrubcheck"
	"thecodepapaya.dev/cardmaxxing/api/internal/templates"
)

// Route is the one route this package registers.
const Route = "POST /v1/templates/generate"

// MaxBodyBytes is the request body limit (openapi: 413 above 8 KiB).
const MaxBodyBytes = 8 << 10

// GeneratedPriority is the priority of generated templates, below the usual
// 100 of curated ones so a curated template wins when both match.
const GeneratedPriority = 90

// LLMTimeout bounds one generation, retries included; the server's write
// timeout is 60 s.
const LLMTimeout = 50 * time.Second

var ist = time.FixedZone("Asia/Kolkata", 5*3600+30*60)

var (
	reSenderID = regexp.MustCompile(`^[A-Z0-9]{2,20}$`)
	reDigitRun = regexp.MustCompile(`[0-9]{7}`)
	reSHA256   = regexp.MustCompile(`^[0-9a-f]{64}$`)
)

// validSenderID reports whether id has the shape of a normalised sender id
// (template-format.md 5.1), holds at least one letter and has no run of 7 or
// more digits. Such an id is or contains a phone number, never a bank's
// registered header, so it is refused before anything is stored.
func validSenderID(id string) bool {
	return reSenderID.MatchString(id) && !reDigitRun.MatchString(id) &&
		strings.ContainsFunc(id, func(r rune) bool { return r >= 'A' && r <= 'Z' })
}

// TemplateID is "gen-" + the first 16 hex digits of
// sha256(event_type + "\n" + pattern).
func TemplateID(eventType, pattern string) string {
	sum := sha256.Sum256([]byte(eventType + "\n" + pattern))
	return "gen-" + hex.EncodeToString(sum[:])[:16]
}

// TemplateStore is the part of templates.Store this package uses.
type TemplateStore interface {
	InsertCandidate(ctx context.Context, t templates.Template) (tpl templates.Template, existed bool, err error)
	Get(ctx context.Context, id string) (templates.Template, error)
}

// RequestRecord is a template_generation_requests row as inserted.
type RequestRecord struct {
	SenderID      string
	ScrubbedText  string
	SHA256        string
	EventTypeHint *string
	CreatedAt     time.Time
}

// Completion is how a pending request ended.
type Completion struct {
	Succeeded        bool
	TemplateID       string
	Model            string
	Error            string
	PromptTokens     int
	CompletionTokens int
	LatencyMS        int
}

// Repo is the database access of this package (senders and
// template_generation_requests).
type Repo interface {
	// SenderRefused reports whether senders holds senderID as a retired or
	// promotional row. A sender with no row at all is not refused (P38).
	SenderRefused(ctx context.Context, senderID string) (bool, error)
	// CachedTemplateID returns the template of the latest succeeded request
	// with this sender and text hash whose template is not withdrawn.
	CachedTemplateID(ctx context.Context, senderID, sha string) (id string, found bool, err error)
	// CountModelRequestsSince counts requests not served from cache created
	// at or after since.
	CountModelRequestsSince(ctx context.Context, since time.Time) (int, error)
	InsertCacheHit(ctx context.Context, r RequestRecord, templateID string) error
	// InsertPending atomically counts model requests created at or after
	// since and, only when fewer than limit, inserts a pending row. ok is
	// false when the cap is reached. In the same transaction, and only when
	// the cap admits the request, a sender with no senders row gets one:
	// no issuer, display name = the id, kind transactional, status
	// unverified. Nothing about the caller is written. At most
	// MaxUnverifiedSenders such rows exist: one more takes the place of the
	// oldest one that no template came from and nobody asked for since
	// `since`, and when there is none the error is ErrSendersFull.
	InsertPending(ctx context.Context, r RequestRecord, since time.Time, limit int) (id int64, ok bool, err error)
	Complete(ctx context.Context, id int64, c Completion) error
}

// MaxUnverifiedSenders bounds the senders rows nobody has verified, so junk
// headers cannot fill the table or the review page.
const MaxUnverifiedSenders = 500

// ErrSendersFull reports that a new sender cannot be recorded, so its request
// was not either.
var ErrSendersFull = errors.New("templating: too many unverified senders wait for the owner")

// Service handles generation requests. All fields are required except
// Logger.
type Service struct {
	Repo     Repo
	Store    TemplateStore
	LLM      platform.LLM // nil disables generation (503)
	Validate func(templates.Template) error
	Now      func() time.Time
	DailyCap int
	Logger   *slog.Logger
}

type generateRequest struct {
	SenderID      *string `json:"sender_id"`
	ScrubbedText  *string `json:"scrubbed_text"`
	EventTypeHint *string `json:"event_type_hint"`
	// ScrubRules is the SHA-256 of the rule set the phone checked with. It is
	// neither stored nor logged.
	ScrubRules *string `json:"scrub_rules"`
}

type generateResponse struct {
	Template templates.Template `json:"template"`
	Cached   bool               `json:"cached"`
}

func (s *Service) log() *slog.Logger {
	if s.Logger != nil {
		return s.Logger
	}
	return slog.New(slog.NewTextHandler(io.Discard, nil))
}

// ServeHTTP handles POST /v1/templates/generate after the app token, rate
// limit and body limit middleware. Error messages never contain request
// content, and nothing here logs the text.
func (s *Service) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()

	body, err := io.ReadAll(io.LimitReader(r.Body, MaxBodyBytes+1))
	if err != nil {
		var mbe *http.MaxBytesError
		if errors.As(err, &mbe) {
			platform.WriteError(w, http.StatusRequestEntityTooLarge, platform.CodeBodyTooLarge, "request body is too large")
			return
		}
		platform.WriteError(w, http.StatusBadRequest, platform.CodeBadRequest, "could not read request body")
		return
	}
	if len(body) > MaxBodyBytes {
		platform.WriteError(w, http.StatusRequestEntityTooLarge, platform.CodeBodyTooLarge, "request body is too large")
		return
	}
	req, msg := decodeRequest(body)
	if msg != "" {
		platform.WriteError(w, http.StatusBadRequest, platform.CodeBadRequest, msg)
		return
	}
	senderID, text := *req.SenderID, *req.ScrubbedText

	// Step 2: the id must look like a sender header, and the registry must
	// not list it as retired or promotional. It need not be listed at all.
	if !validSenderID(senderID) {
		platform.WriteError(w, http.StatusUnprocessableEntity, platform.CodeUnknownSender,
			"sender_id must match ^[A-Z0-9]{2,20}$, hold at least one letter and no run of 7 or more digits")
		return
	}
	refused, err := s.Repo.SenderRefused(ctx, senderID)
	if err != nil {
		s.internal(w, "sender lookup failed", err)
		return
	}
	if refused {
		platform.WriteError(w, http.StatusUnprocessableEntity, platform.CodeUnknownSender, "sender_id is a retired or promotional sender")
		return
	}
	problem := checkText(text)
	if problem != textOK && (req.ScrubRules == nil || *req.ScrubRules != scrubcheck.SHA256) {
		// The phone checked with other rules, so the text need not be its fault:
		// it gets the newer pack and checks again (data-pack.md section 8).
		platform.WriteError(w, http.StatusConflict, platform.CodeScrubRulesOutdated,
			"scrubbed_text breaks a rule of the server's rule set, which is not the one it was checked with; sync the data pack and check again")
		return
	}
	switch problem {
	case textTooLong:
		platform.WriteError(w, http.StatusUnprocessableEntity, platform.CodeTextTooLong, "scrubbed_text is longer than 2000 characters")
		return
	case textUnscrubbed:
		platform.WriteError(w, http.StatusUnprocessableEntity, platform.CodeUnscrubbedText,
			"scrubbed_text still contains values that must be replaced by placeholders")
		return
	}

	sum := sha256.Sum256([]byte(text))
	rec := RequestRecord{
		SenderID:      senderID,
		ScrubbedText:  text,
		SHA256:        hex.EncodeToString(sum[:]),
		EventTypeHint: req.EventTypeHint,
		CreatedAt:     s.Now(),
	}

	// Step 3: an identical earlier request answers without a model call.
	if id, found, err := s.Repo.CachedTemplateID(ctx, rec.SenderID, rec.SHA256); err != nil {
		s.internal(w, "cache lookup failed", err)
		return
	} else if found {
		tpl, err := s.Store.Get(ctx, id)
		if err != nil {
			s.internal(w, "cached template lookup failed", err)
			return
		}
		if err := s.Repo.InsertCacheHit(ctx, rec, id); err != nil {
			s.internal(w, "recording request failed", err)
			return
		}
		platform.WriteJSON(w, http.StatusOK, generateResponse{Template: forSender(tpl, senderID), Cached: true})
		return
	}

	// Step 4: global daily cap on model calls, per India-time day. This
	// first count keeps the spec's order (429 before 503); InsertPending
	// repeats it atomically with the insert.
	now := rec.CreatedAt.In(ist)
	dayStart := time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, ist)
	capReached := func() {
		retry := int(dayStart.Add(24*time.Hour).Sub(now).Seconds()) + 1
		w.Header().Set("Retry-After", fmt.Sprint(max(retry, 1)))
		platform.WriteError(w, http.StatusTooManyRequests, platform.CodeDailyCapReached, "daily generation limit reached; retry tomorrow")
	}
	n, err := s.Repo.CountModelRequestsSince(ctx, dayStart)
	if err != nil {
		s.internal(w, "daily cap lookup failed", err)
		return
	}
	if n >= s.DailyCap {
		capReached()
		return
	}

	// Step 5.
	if s.LLM == nil {
		platform.WriteError(w, http.StatusServiceUnavailable, platform.CodeLLMUnavailable, "template generation is not configured")
		return
	}

	// Step 6. A sender the registry does not hold is recorded here, as
	// unverified, in the transaction that inserts the request row: after the
	// rate limit and the daily cap, so at most DailyCap rows a day appear.
	reqID, ok, err := s.Repo.InsertPending(ctx, rec, dayStart, s.DailyCap)
	if errors.Is(err, ErrSendersFull) {
		s.log().Error("templating: a new sender was refused; review the unverified senders on /senders", "limit", MaxUnverifiedSenders)
		capReached()
		return
	}
	if err != nil {
		s.internal(w, "recording request failed", err)
		return
	}
	if !ok {
		capReached()
		return
	}
	// Finish the bookkeeping even if the client goes away.
	bg := context.WithoutCancel(ctx)

	llmCtx, cancel := context.WithTimeout(ctx, LLMTimeout)
	started := time.Now()
	resp, err := s.LLM.Chat(llmCtx, buildRequest(senderID, text, req.EventTypeHint))
	cancel()
	done := Completion{
		Model:            resp.Model,
		PromptTokens:     max(resp.PromptTokens, 0),
		CompletionTokens: max(resp.CompletionTokens, 0),
		LatencyMS:        int(time.Since(started).Milliseconds()),
	}
	if err != nil {
		done.Error = "llm_unavailable"
		s.complete(bg, reqID, done)
		platform.WriteError(w, http.StatusServiceUnavailable, platform.CodeLLMUnavailable, "the model provider is unavailable")
		return
	}

	// Steps 7 and 8.
	tpl, code, detail := s.templateFrom(resp.Content, senderID, text)
	if code != "" {
		done.Error = truncate(code+": "+detail, 500)
		s.complete(bg, reqID, done)
		platform.WriteError(w, http.StatusBadGateway, platform.CodeInvalidModelOutput,
			"the generated template failed validation rule "+code)
		return
	}

	// Step 9.
	stored, _, err := s.Store.InsertCandidate(bg, tpl)
	if err != nil {
		done.Error = "store_failed"
		s.complete(bg, reqID, done)
		s.internal(w, "storing template failed", err)
		return
	}
	if stored.Status == "withdrawn" {
		// The same pattern was stored before and later withdrawn; a withdrawn
		// template is never handed out.
		done.Error = "withdrawn_template"
		s.complete(bg, reqID, done)
		platform.WriteError(w, http.StatusBadGateway, platform.CodeInvalidModelOutput,
			"the generated template matches a withdrawn template")
		return
	}
	done.Succeeded = true
	done.TemplateID = stored.ID
	// The template is stored, so the caller gets it even if the bookkeeping
	// fails; a 500 here would only make the phone retry and spend another
	// model call. The failure is logged with the request id for cleanup.
	s.complete(bg, reqID, done)
	platform.WriteJSON(w, http.StatusOK, generateResponse{Template: forSender(stored, senderID), Cached: false})
}

// forSender names senderID in the answer to the phone that asked, whose own
// test of the template needs it, when the stored row does not: an unverified
// sender is not added to a template the owner has already decided on, so no
// other phone receives the wider list.
func forSender(t templates.Template, senderID string) templates.Template {
	if !slices.Contains(t.Senders, senderID) && len(t.Senders) < templates.MaxSenders {
		t.Senders = append(slices.Clone(t.Senders), senderID)
	}
	return t
}

// templateFrom turns model output into a validated template, or returns the
// rule code ("T01".."T11") and a detail for the failure.
func (s *Service) templateFrom(content, senderID, text string) (templates.Template, string, string) {
	out, err := decodeOutput(content)
	if err != nil {
		return templates.Template{}, "T01", err.Error()
	}
	tpl, err := buildTemplate(out, senderID, text)
	if err != nil {
		return templates.Template{}, "T01", err.Error()
	}
	if err := s.Validate(tpl); err != nil {
		code, detail := ruleCode(err)
		return templates.Template{}, code, detail
	}
	return tpl, "", ""
}

// ruleCode extracts the rule code from a validator error. Validate
// functions report *templates.RuleError (Register adapts templates.RuleError).
func ruleCode(err error) (string, string) {
	var re *templates.RuleError
	if errors.As(err, &re) {
		return re.Code, re.Detail
	}
	return "T01", err.Error()
}

// completeRetryDelay is the pause before the one retry of Repo.Complete.
var completeRetryDelay = 200 * time.Millisecond

// completeWithRetry calls Repo.Complete and, if that fails, once more after
// a short pause, so a transient database error does not leave the row
// pending (pending rows count toward the daily cap and are never a cache
// source).
func (s *Service) completeWithRetry(ctx context.Context, id int64, c Completion) error {
	err := s.Repo.Complete(ctx, id, c)
	if err == nil {
		return nil
	}
	s.log().Warn("templating: recording request outcome failed; retrying", "request_id", id, "error", err)
	t := time.NewTimer(completeRetryDelay)
	defer t.Stop()
	select {
	case <-ctx.Done():
		return errors.Join(err, ctx.Err())
	case <-t.C:
	}
	return s.Repo.Complete(ctx, id, c)
}

func (s *Service) complete(ctx context.Context, id int64, c Completion) {
	if err := s.completeWithRetry(ctx, id, c); err != nil {
		s.log().Error("templating: recording request outcome failed; the row stays pending", "request_id", id, "error", err)
	}
}

func (s *Service) internal(w http.ResponseWriter, what string, err error) {
	s.log().Error("templating: "+what, "error", err)
	platform.WriteError(w, http.StatusInternalServerError, platform.CodeInternal, "internal error")
}

// decodeRequest parses and checks the body against GenerateTemplateRequest.
// The returned message never quotes request content.
func decodeRequest(body []byte) (generateRequest, string) {
	dec := json.NewDecoder(bytes.NewReader(body))
	dec.DisallowUnknownFields()
	var req generateRequest
	if err := dec.Decode(&req); err != nil {
		return req, "body must be a JSON object with sender_id, scrubbed_text and optional event_type_hint and scrub_rules"
	}
	if _, err := dec.Token(); err != io.EOF {
		return req, "unexpected data after the JSON object"
	}
	if req.SenderID == nil {
		return req, "sender_id is required"
	}
	if req.ScrubbedText == nil || *req.ScrubbedText == "" {
		return req, "scrubbed_text is required"
	}
	if !utf8.ValidString(*req.ScrubbedText) {
		return req, "scrubbed_text must be valid UTF-8"
	}
	if req.ScrubRules != nil && !reSHA256.MatchString(*req.ScrubRules) {
		return req, "scrub_rules must be 64 lower-case hex digits"
	}
	if req.EventTypeHint != nil {
		ok := false
		for _, e := range EventTypes {
			if e == *req.EventTypeHint {
				ok = true
			}
		}
		if !ok {
			return req, "event_type_hint is not a known event type"
		}
	}
	return req, ""
}

func truncate(s string, n int) string {
	r := []rune(s)
	if len(r) <= n {
		return s
	}
	return string(r[:n])
}
