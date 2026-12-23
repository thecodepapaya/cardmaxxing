package tpl

import (
	"errors"
	"regexp"
	"sort"
	"time"
)

// Outcomes of trying one template (template-format.md 8.2).
const (
	OutcomeWithdrawn   = "skipped_withdrawn"
	OutcomeRetired     = "skipped_retired"
	OutcomeNoMatch     = "no_pattern_match"
	OutcomeConversion  = "conversion_failed"
	OutcomeRequired    = "required_missing"
	OutcomeMatched     = "matched"
	retirementSeconds  = 183 * 86400
	ModeNew            = "new"
	ModeReparse        = "reparse"
)

// State is a phone's local state for one template id (section 10).
type State struct {
	FirstSeenAt   time.Time
	LastMatchedAt *time.Time
}

// Attempt is one entry of the trial order.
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

// Outcome is everything one message produces.
type Outcome struct {
	CanonicalText    string
	NormalizedSender *string
	Attempts         []Attempt
	Result           *Result
	// Spans of each captured field in CanonicalText (byte offsets), for the matched template.
	Spans map[string][2]int
}

// Input is one message to process.
type Input struct {
	Sender     string
	Body       string
	ReceivedAt time.Time
	Mode       string // "new" (default) or "reparse"
}

// Engine holds compiled templates.
type Engine struct {
	templates []*Template
	compiled  map[string]*regexp.Regexp
}

// NewEngine compiles every template. Templates must already be valid.
func NewEngine(ts []*Template) (*Engine, error) {
	e := &Engine{compiled: map[string]*regexp.Regexp{}}
	for _, t := range ts {
		re, err := regexp.Compile(t.Pattern)
		if err != nil {
			return nil, err
		}
		e.compiled[t.ID] = re
		e.templates = append(e.templates, t)
	}
	return e, nil
}

// Retired reports whether a template is retired as of instant t.
func Retired(s State, t time.Time) bool {
	ref := s.FirstSeenAt
	if s.LastMatchedAt != nil {
		ref = *s.LastMatchedAt
	}
	return t.Sub(ref) > retirementSeconds*time.Second
}

// Process runs the order of trial. state may be nil (fresh state: first_seen_at
// = received_at); when non-nil it is updated after a match.
func (e *Engine) Process(in Input, state map[string]*State) Outcome {
	out := Outcome{CanonicalText: CanonicalText(in.Body)}
	id, ok := NormaliseSender(in.Sender)
	if !ok {
		return out
	}
	out.NormalizedSender = &id
	if out.CanonicalText == "" {
		return out
	}
	var cands []*Template
	for _, t := range e.templates {
		for _, s := range t.Senders {
			if s == id {
				cands = append(cands, t)
				break
			}
		}
	}
	sort.SliceStable(cands, func(i, j int) bool {
		if cands[i].Priority != cands[j].Priority {
			return cands[i].Priority > cands[j].Priority
		}
		return cands[i].ID < cands[j].ID
	})
	mode := in.Mode
	if mode == "" {
		mode = ModeNew
	}
	for _, t := range cands {
		if t.Status == "withdrawn" {
			out.Attempts = append(out.Attempts, Attempt{t.ID, OutcomeWithdrawn})
			continue
		}
		st := State{FirstSeenAt: in.ReceivedAt}
		if state != nil {
			if s, ok := state[t.ID]; ok {
				st = *s
			}
		}
		if mode == ModeNew && Retired(st, in.ReceivedAt) {
			out.Attempts = append(out.Attempts, Attempt{t.ID, OutcomeRetired})
			continue
		}
		fields, spans, outcome := e.apply(t, out.CanonicalText, in.ReceivedAt)
		out.Attempts = append(out.Attempts, Attempt{t.ID, outcome})
		if outcome != OutcomeMatched {
			continue
		}
		out.Result = &Result{TemplateID: t.ID, TemplateVersion: t.Version, EventType: t.EventType,
			Rail: t.Rail, FundingSource: t.FundingSource, Fields: fields}
		out.Spans = spans
		if state != nil {
			s, ok := state[t.ID]
			if !ok {
				s = &State{FirstSeenAt: in.ReceivedAt}
				state[t.ID] = s
			}
			if s.LastMatchedAt == nil || in.ReceivedAt.After(*s.LastMatchedAt) {
				ts := in.ReceivedAt
				s.LastMatchedAt = &ts
			}
		}
		break
	}
	return out
}

// apply runs one template against canonical text.
func (e *Engine) apply(t *Template, text string, received time.Time) (map[string]any, map[string][2]int, string) {
	re := e.compiled[t.ID]
	loc := re.FindStringSubmatchIndex(text)
	if loc == nil {
		return nil, nil, OutcomeNoMatch
	}
	names := re.SubexpNames()
	groupIdx := map[string]int{}
	for i, n := range names {
		if n != "" {
			groupIdx[n] = i
		}
	}
	fields := map[string]any{}
	spans := map[string][2]int{}
	for field, spec := range t.Fields {
		gi := groupIdx[spec.Group]
		s, en := loc[2*gi], loc[2*gi+1]
		if s < 0 || s == en {
			continue
		}
		if needsIsolation(FieldTypes[field]) && !DigitIsolated(text, s, en) {
			return nil, nil, OutcomeConversion
		}
		v, err := Convert(field, spec, text[s:en], received)
		if errors.Is(err, errAbsent) {
			continue
		}
		if err != nil {
			return nil, nil, OutcomeConversion
		}
		fields[field] = v
		spans[field] = [2]int{s, en}
	}
	rule := EventRules[t.EventType]
	for _, f := range rule.Required {
		if _, ok := fields[f]; !ok {
			return nil, nil, OutcomeRequired
		}
	}
	for _, set := range rule.RequiredSets {
		any := false
		for _, f := range set {
			if _, ok := fields[f]; ok {
				any = true
			}
		}
		if !any {
			return nil, nil, OutcomeRequired
		}
	}
	return fields, spans, OutcomeMatched
}
