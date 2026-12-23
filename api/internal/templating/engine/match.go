package engine

import (
	"fmt"
	"regexp"
	"sort"
	"strings"
	"time"
)

// Matching, template-format.md sections 5, 8 and 10.

var ist = time.FixedZone("IST", 5*3600+30*60)

// RetirementAge is the six months of section 10, fixed at 183 days.
const RetirementAge = 183 * 24 * time.Hour

// Outcomes of section 8.2.
const (
	OutcomeSkippedWithdrawn = "skipped_withdrawn"
	OutcomeSkippedRetired   = "skipped_retired"
	OutcomeNoPatternMatch   = "no_pattern_match"
	OutcomeConversionFailed = "conversion_failed"
	OutcomeRequiredMissing  = "required_missing"
	OutcomeMatched          = "matched"
)

// Modes of section 8.1.
const (
	ModeNew     = "new"
	ModeReparse = "reparse"
)

var (
	reSenderPrefix = regexp.MustCompile(`^[A-Z0-9]{2}-(.+)$`)
	reSenderSuffix = regexp.MustCompile(`^(.+)-[STPG]$`)
)

// NormalizeSender implements section 5.1. ok is false for an invalid sender.
func NormalizeSender(raw string) (string, bool) {
	s := strings.Trim(raw, " \t")
	s = asciiUpper(s)
	if m := reSenderPrefix.FindStringSubmatch(s); m != nil {
		s = m[1]
	}
	if m := reSenderSuffix.FindStringSubmatch(s); m != nil {
		s = m[1]
	}
	if !reSender.MatchString(s) {
		return "", false
	}
	return s, true
}

func asciiUpper(s string) string {
	b := []byte(s)
	for i, c := range b {
		if c >= 'a' && c <= 'z' {
			b[i] = c - 32
		}
	}
	return string(b)
}

// CanonicalText implements section 5.2.
func CanonicalText(body string) string {
	var b strings.Builder
	inW := false
	for _, r := range body {
		if isW(r) {
			if !inW {
				b.WriteByte(' ')
			}
			inW = true
			continue
		}
		inW = false
		b.WriteRune(r)
	}
	s := b.String()
	s = strings.TrimPrefix(s, " ")
	s = strings.TrimSuffix(s, " ")
	return s
}

// State is the phone-local state of one template (section 10).
type State struct {
	FirstSeenAt   time.Time
	LastMatchedAt *time.Time
}

// Retired reports whether a template with this state is retired as of t.
func (s State) Retired(t time.Time) bool {
	ref := s.FirstSeenAt
	if s.LastMatchedAt != nil {
		ref = *s.LastMatchedAt
	}
	return t.Sub(ref) > RetirementAge
}

// Compiled is a template prepared for matching.
type Compiled struct {
	T      Template
	re     *regexp.Regexp
	fields []compiledField
}

type compiledField struct {
	name   string
	typ    string
	format string
	index  int // subexpression index
}

// Compile prepares a template for matching. It checks only what matching
// needs (the pattern compiles, groups exist, field names are known); use
// Validate for the full rule set.
func Compile(t Template) (*Compiled, error) {
	re, err := regexp.Compile(t.Pattern)
	if err != nil {
		return nil, fmt.Errorf("template %s: %w", t.ID, err)
	}
	specs, err := parseFields(t.Fields)
	if err != nil {
		return nil, fmt.Errorf("template %s: fields: %w", t.ID, err)
	}
	c := &Compiled{T: t, re: re}
	for name, spec := range specs {
		typ, ok := fieldTypes[name]
		if !ok {
			return nil, fmt.Errorf("template %s: unknown field %q", t.ID, name)
		}
		idx := re.SubexpIndex(spec.Group)
		if idx < 0 {
			return nil, fmt.Errorf("template %s: group %q not in pattern", t.ID, spec.Group)
		}
		c.fields = append(c.fields, compiledField{name: name, typ: typ, format: spec.Format, index: idx})
	}
	sort.Slice(c.fields, func(i, j int) bool { return c.fields[i].name < c.fields[j].name })
	return c, nil
}

// span is a captured value's byte range in the canonical text.
type span struct{ start, end int }

// apply runs one template's pattern and conversions on canonical text.
func (c *Compiled) apply(text string, received time.Time) (outcome string, values map[string]any, spans map[string]span) {
	loc := c.re.FindStringSubmatchIndex(text)
	if loc == nil {
		return OutcomeNoPatternMatch, nil, nil
	}
	values = map[string]any{}
	spans = map[string]span{}
	for _, f := range c.fields {
		start, end := loc[2*f.index], loc[2*f.index+1]
		if start < 0 || start == end {
			continue
		}
		if needsIsolation(f.typ) && !digitIsolated(text, start, end) {
			return OutcomeConversionFailed, nil, nil
		}
		v, present, ok := convertValue(f.typ, f.format, text[start:end], received)
		if !ok {
			return OutcomeConversionFailed, nil, nil
		}
		if present {
			values[f.name] = v
			spans[f.name] = span{start, end}
		}
	}
	rule := eventRules[c.T.EventType]
	for _, f := range rule.required {
		if _, ok := values[f]; !ok {
			return OutcomeRequiredMissing, nil, nil
		}
	}
	for _, set := range rule.sets {
		found := false
		for _, f := range set {
			if _, ok := values[f]; ok {
				found = true
				break
			}
		}
		if !found {
			return OutcomeRequiredMissing, nil, nil
		}
	}
	return OutcomeMatched, values, spans
}

// Input is one message to process.
type Input struct {
	Sender     string
	Body       string
	ReceivedAt time.Time
	Mode       string // ModeNew (default) or ModeReparse
}

// Attempt is one entry of the trial list.
type Attempt struct {
	TemplateID string `json:"template_id"`
	Outcome    string `json:"outcome"`
}

// Result is the match result of section 8.3.
type Result struct {
	TemplateID      string         `json:"template_id"`
	TemplateVersion int64          `json:"template_version"`
	EventType       string         `json:"event_type"`
	Rail            *string        `json:"rail"`
	FundingSource   string         `json:"funding_source"`
	Fields          map[string]any `json:"fields"`
}

// Outcome is the full result of processing one message.
type Outcome struct {
	CanonicalText    string
	NormalizedSender string // "" when invalid
	SenderValid      bool
	Attempts         []Attempt
	Result           *Result // nil when nothing matched
}

// Process runs the order of trial of section 8.2. state holds the local
// state per template id and is updated in place after a match (section 10).
// A template with no entry in state is treated as first seen at the
// message's received_at.
func Process(in Input, templates []*Compiled, state map[string]State) Outcome {
	out := Outcome{Attempts: []Attempt{}}
	out.CanonicalText = CanonicalText(in.Body)
	sender, ok := NormalizeSender(in.Sender)
	if !ok {
		return out
	}
	out.NormalizedSender, out.SenderValid = sender, true
	if out.CanonicalText == "" {
		return out
	}
	var cands []*Compiled
	for _, c := range templates {
		if contains(c.T.Senders, sender) {
			cands = append(cands, c)
		}
	}
	sort.SliceStable(cands, func(i, j int) bool {
		if cands[i].T.Priority != cands[j].T.Priority {
			return cands[i].T.Priority > cands[j].T.Priority
		}
		return cands[i].T.ID < cands[j].T.ID
	})
	mode := in.Mode
	if mode == "" {
		mode = ModeNew
	}
	for _, c := range cands {
		var outcome string
		var values map[string]any
		st, has := state[c.T.ID]
		if !has {
			st = State{FirstSeenAt: in.ReceivedAt}
		}
		switch {
		case c.T.Status == "withdrawn":
			outcome = OutcomeSkippedWithdrawn
		case mode == ModeNew && st.Retired(in.ReceivedAt):
			outcome = OutcomeSkippedRetired
		default:
			outcome, values, _ = c.apply(out.CanonicalText, in.ReceivedAt)
		}
		out.Attempts = append(out.Attempts, Attempt{TemplateID: c.T.ID, Outcome: outcome})
		if outcome != OutcomeMatched {
			continue
		}
		if st.LastMatchedAt == nil || in.ReceivedAt.After(*st.LastMatchedAt) {
			t := in.ReceivedAt
			st.LastMatchedAt = &t
		}
		if state != nil {
			state[c.T.ID] = st
		}
		out.Result = &Result{
			TemplateID:      c.T.ID,
			TemplateVersion: c.T.Version,
			EventType:       c.T.EventType,
			Rail:            c.T.Rail,
			FundingSource:   c.T.FundingSource,
			Fields:          values,
		}
		break
	}
	return out
}
