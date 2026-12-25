package templates

import (
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"
)

// Reference matcher for template-format.md sections 5, 7, 8 and 10. The server
// uses it for the rehydration check (T10); the conformance fixtures run
// against it so the Go and Kotlin engines stay in step.

// Mode is the processing mode of section 8.1.
type Mode string

const (
	ModeNew     Mode = "new"
	ModeReparse Mode = "reparse"
)

// Outcome names of section 8.2.
const (
	OutcomeSkippedWithdrawn = "skipped_withdrawn"
	OutcomeSkippedRetired   = "skipped_retired"
	OutcomeNoPatternMatch   = "no_pattern_match"
	OutcomeConversionFailed = "conversion_failed"
	OutcomeRequiredMissing  = "required_missing"
	OutcomeMatched          = "matched"
)

// LocalState is the per-template state kept on the phone (section 10).
type LocalState struct {
	FirstSeenAt   time.Time
	LastMatchedAt *time.Time
}

// Attempt is one candidate template and what happened to it.
type Attempt struct {
	TemplateID string `json:"template_id"`
	Outcome    string `json:"outcome"`
}

// Result is the section 8.3 match result.
type Result struct {
	TemplateID      string         `json:"template_id"`
	TemplateVersion int64          `json:"template_version"`
	EventType       string         `json:"event_type"`
	Rail            *string        `json:"rail"`
	FundingSource   string         `json:"funding_source"`
	Fields          map[string]any `json:"fields"`
}

// MatchInput is everything section 8.1 lists.
type MatchInput struct {
	Templates  []Template
	State      map[string]LocalState // missing ids default to first_seen_at = ReceivedAt
	Mode       Mode
	Sender     string
	Body       string
	ReceivedAt time.Time
}

// MatchOutput is the outcome of running the templates on one message.
type MatchOutput struct {
	CanonicalText    string
	NormalizedSender string // empty when the sender is invalid
	Attempts         []Attempt
	Matched          bool
	Result           *Result
	StateAfter       map[string]LocalState
}

var (
	senderPrefixRe = regexp.MustCompile(`^[A-Z0-9]{2}-(.+)$`)
	senderSuffixRe = regexp.MustCompile(`^(.+)-([A-Z])$`)
	senderIDRe     = regexp.MustCompile(`^[A-Z0-9]{2,20}$`)
)

// NormalizeSender implements section 5.1; ok is false for an invalid sender.
// The category letter is ignored here (SplitSender returns it).
func NormalizeSender(raw string) (string, bool) {
	id, _, ok := SplitSender(raw)
	return id, ok
}

// SplitSender implements section 5.1 and also returns the header's category:
// the single suffix letter the operator added (step 3), upper case, or ""
// when there was none. Any letter is dropped, not a fixed list, and inner
// hyphens are removed (step 4).
func SplitSender(raw string) (id, category string, ok bool) {
	s := strings.Trim(raw, " \t")
	var b strings.Builder
	for _, r := range s {
		if r >= 'a' && r <= 'z' {
			r -= 'a' - 'A'
		}
		b.WriteRune(r)
	}
	s = b.String()
	if m := senderPrefixRe.FindStringSubmatch(s); m != nil {
		s = m[1]
	}
	if m := senderSuffixRe.FindStringSubmatch(s); m != nil {
		s, category = m[1], m[2]
	}
	s = strings.ReplaceAll(s, "-", "")
	if !senderIDRe.MatchString(s) {
		return "", "", false
	}
	return s, category, true
}

// CanonicalText implements section 5.2.
func CanonicalText(body string) string {
	var b strings.Builder
	inRun := false
	for _, r := range body {
		if isW(r) {
			inRun = true
			continue
		}
		if inRun {
			b.WriteByte(' ')
			inRun = false
		}
		b.WriteRune(r)
	}
	if inRun {
		b.WriteByte(' ')
	}
	return strings.TrimSuffix(strings.TrimPrefix(b.String(), " "), " ")
}

const retireAfter = 183 * 24 * time.Hour

// Match runs the templates on one message per section 8.2.
func Match(in MatchInput) MatchOutput {
	out := MatchOutput{StateAfter: map[string]LocalState{}}
	for id, s := range in.State {
		out.StateAfter[id] = s
	}
	sender, ok := NormalizeSender(in.Sender)
	if !ok {
		return out
	}
	out.NormalizedSender = sender
	out.CanonicalText = CanonicalText(in.Body)
	if out.CanonicalText == "" {
		return out
	}
	var cands []Template
	for _, t := range in.Templates {
		if contains(t.Senders, sender) {
			cands = append(cands, t)
		}
	}
	sort.SliceStable(cands, func(i, j int) bool {
		if cands[i].Priority != cands[j].Priority {
			return cands[i].Priority > cands[j].Priority
		}
		return cands[i].ID < cands[j].ID
	})
	for _, t := range cands {
		outcome, res := tryTemplate(t, out.CanonicalText, in, in.State)
		out.Attempts = append(out.Attempts, Attempt{TemplateID: t.ID, Outcome: outcome})
		if outcome == OutcomeMatched {
			out.Matched, out.Result = true, res
			st, has := out.StateAfter[t.ID]
			if !has {
				st = LocalState{FirstSeenAt: in.ReceivedAt}
			}
			if st.LastMatchedAt == nil || in.ReceivedAt.After(*st.LastMatchedAt) {
				at := in.ReceivedAt
				st.LastMatchedAt = &at
			}
			out.StateAfter[t.ID] = st
			break
		}
	}
	return out
}

func tryTemplate(t Template, text string, in MatchInput, state map[string]LocalState) (string, *Result) {
	if t.Status == "withdrawn" {
		return OutcomeSkippedWithdrawn, nil
	}
	if in.Mode != ModeReparse {
		st, has := state[t.ID]
		if !has {
			st = LocalState{FirstSeenAt: in.ReceivedAt}
		}
		ref := st.FirstSeenAt
		if st.LastMatchedAt != nil {
			ref = *st.LastMatchedAt
		}
		if in.ReceivedAt.Sub(ref) > retireAfter {
			return OutcomeSkippedRetired, nil
		}
	}
	re, err := regexp.Compile(t.Pattern)
	if err != nil {
		return OutcomeNoPatternMatch, nil
	}
	idx := re.FindStringSubmatchIndex(text)
	if idx == nil {
		return OutcomeNoPatternMatch, nil
	}
	fields, err := ParseFields(t.Fields)
	if err != nil {
		return OutcomeNoPatternMatch, nil
	}
	values := map[string]any{}
	for name, f := range fields {
		gi := re.SubexpIndex(f.Group)
		if gi < 0 || idx[2*gi] < 0 {
			continue
		}
		start, end := idx[2*gi], idx[2*gi+1]
		if start == end {
			continue
		}
		v, present, ok := convert(fieldTypes[name], f, text, start, end, in.ReceivedAt)
		if !ok {
			return OutcomeConversionFailed, nil
		}
		if present {
			values[name] = v
		}
	}
	er := eventRules[t.EventType]
	for _, name := range er.required {
		if _, ok := values[name]; !ok {
			return OutcomeRequiredMissing, nil
		}
	}
	for _, set := range er.sets {
		found := false
		for _, name := range set {
			if _, ok := values[name]; ok {
				found = true
			}
		}
		if !found {
			return OutcomeRequiredMissing, nil
		}
	}
	return OutcomeMatched, &Result{
		TemplateID: t.ID, TemplateVersion: t.Version, EventType: t.EventType, Rail: t.Rail,
		FundingSource: t.FundingSource, Fields: values,
	}
}

var (
	amountRe  = regexp.MustCompile(`^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)(?:\.[0-9]{1,2})?$`)
	integerRe = regexp.MustCompile(`^(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{2,3})+)$`)
	last4Re   = regexp.MustCompile(`^[0-9]{4,8}$`)
	acctRe    = regexp.MustCompile(`^[0-9]{3,18}$`)
	refRe     = regexp.MustCompile(`^[A-Za-z0-9]{4,40}$`)
	vpaRe     = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]{0,255}@[A-Za-z][A-Za-z0-9.]{1,63}$`)
	alpha3Re  = regexp.MustCompile(`^[A-Za-z]{3}$`)
)

func isDigit(r rune) bool { return r >= '0' && r <= '9' }

// digitIsolated implements the digit isolation rule of section 7.1.
func digitIsolated(text string, start, end int) bool {
	if start > 0 {
		r, size := utf8.DecodeLastRuneInString(text[:start])
		if isDigit(r) {
			return false
		}
		if r == '.' || r == ',' {
			if p, _ := utf8.DecodeLastRuneInString(text[:start-size]); isDigit(p) && start-size > 0 {
				return false
			}
		}
	}
	if end < len(text) {
		r, size := utf8.DecodeRuneInString(text[end:])
		if isDigit(r) {
			return false
		}
		if r == '.' || r == ',' {
			if end+size < len(text) {
				if n, _ := utf8.DecodeRuneInString(text[end+size:]); isDigit(n) {
					return false
				}
			}
		}
	}
	return true
}

// convert applies section 7.1. present is false when the field is absent
// (empty text); ok is false on conversion failure.
func convert(ft fieldType, f FieldSpec, text string, start, end int, receivedAt time.Time) (value any, present, ok bool) {
	raw := text[start:end]
	switch ft {
	case tAmount, tInteger, tLast4, tAccountSuffix:
		if !digitIsolated(text, start, end) {
			return nil, false, false
		}
	}
	switch ft {
	case tAmount:
		if !amountRe.MatchString(raw) {
			return nil, false, false
		}
		whole, frac, _ := strings.Cut(strings.ReplaceAll(raw, ",", ""), ".")
		if len(whole) > 13 {
			return nil, false, false
		}
		for len(frac) < 2 {
			frac += "0"
		}
		n, err := strconv.ParseInt(whole+frac, 10, 64)
		if err != nil {
			return nil, false, false
		}
		return n, true, true
	case tInteger:
		if !integerRe.MatchString(raw) {
			return nil, false, false
		}
		digits := strings.ReplaceAll(raw, ",", "")
		if len(digits) > 15 {
			return nil, false, false
		}
		n, err := strconv.ParseInt(digits, 10, 64)
		if err != nil {
			return nil, false, false
		}
		return n, true, true
	case tLast4:
		// A longer printed ending (some cards print 5) is read as its last 4;
		// digit isolation above covered the whole run.
		if !last4Re.MatchString(raw) {
			return nil, false, false
		}
		return raw[len(raw)-4:], true, true
	case tAccountSuffix:
		// 3 to 6 digits as printed; a longer run gives its last 4.
		if !acctRe.MatchString(raw) {
			return nil, false, false
		}
		if len(raw) > 6 {
			raw = raw[len(raw)-4:]
		}
		return raw, true, true
	case tRef:
		if !refRe.MatchString(raw) {
			return nil, false, false
		}
		return raw, true, true
	case tVPA:
		if !vpaRe.MatchString(raw) {
			return nil, false, false
		}
		return strings.ToLower(raw), true, true
	case tText:
		s := strings.Trim(raw, " ")
		if s == "" {
			return nil, false, true
		}
		if utf8.RuneCountInString(s) > 120 {
			return nil, false, false
		}
		return s, true, true
	case tCurrency:
		switch strings.ToLower(raw) {
		case "rs", "rs.", "inr", "₹":
			return "INR", true, true
		case "$", "us$":
			return "USD", true, true
		case "€":
			return "EUR", true, true
		case "£":
			return "GBP", true, true
		}
		if !alpha3Re.MatchString(raw) {
			return nil, false, false
		}
		return strings.ToUpper(raw), true, true
	case tDate:
		d, good := parseDate(f.Format, raw, receivedAt)
		if !good {
			return nil, false, false
		}
		return d, true, true
	case tTime:
		d, good := parseTime(f.Format, raw)
		if !good {
			return nil, false, false
		}
		return d, true, true
	}
	return nil, false, false
}
