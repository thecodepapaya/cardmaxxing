package main

import (
	"encoding/json"
	"fmt"
	"os"
	"reflect"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"
)

// Matching engine of template-format.md sections 8 and 10, used to verify fixtures.

const retireAfter = 183 * 86400 * time.Second

var outcomeEnum = []string{"skipped_withdrawn", "skipped_retired", "no_pattern_match", "conversion_failed", "required_missing", "matched"}

// LocalState is the phone-side per-template state (section 10).
type LocalState struct {
	FirstSeenAt   time.Time
	LastMatchedAt *time.Time
}

type stateJSON struct {
	FirstSeenAt   string  `json:"first_seen_at"`
	LastMatchedAt *string `json:"last_matched_at"`
}

func parseState(js stateJSON) (LocalState, error) {
	f, err := time.Parse(time.RFC3339, js.FirstSeenAt)
	if err != nil {
		return LocalState{}, fmt.Errorf("first_seen_at: %v", err)
	}
	st := LocalState{FirstSeenAt: f}
	if js.LastMatchedAt != nil {
		l, err := time.Parse(time.RFC3339, *js.LastMatchedAt)
		if err != nil {
			return LocalState{}, fmt.Errorf("last_matched_at: %v", err)
		}
		st.LastMatchedAt = &l
	}
	return st, nil
}

func (s LocalState) retiredAt(t time.Time) bool {
	ref := s.FirstSeenAt
	if s.LastMatchedAt != nil {
		ref = *s.LastMatchedAt
	}
	return t.Sub(ref) > retireAfter
}

type Attempt struct{ TemplateID, Outcome string }

type MatchOutcome struct {
	Canon      string
	NormSender string
	Attempts   []Attempt
	Matched    *Template
	Fields     map[string]any
}

// requiredMissing applies the event-type table of section 3 to the extracted fields.
func requiredMissing(t Template, fields map[string]any) bool {
	spec, ok := eventSpecs[t.EventType]
	if !ok {
		return false
	}
	for _, f := range spec.required {
		if _, ok := fields[f]; !ok {
			return true
		}
	}
	for _, set := range spec.anyOf {
		any := false
		for _, f := range set {
			if _, ok := fields[f]; ok {
				any = true
			}
		}
		if !any {
			return true
		}
	}
	return false
}

// Match runs the order of trial (8.2).
func Match(tpls []Template, state map[string]LocalState, mode, sender string, recv time.Time, sms string) MatchOutcome {
	out := MatchOutcome{Canon: CanonicalText(sms), NormSender: NormalizeSender(sender)}
	if out.NormSender == "" || out.Canon == "" {
		return out
	}
	var cands []Template
	for _, t := range tpls {
		if containsStr(t.Senders, out.NormSender) {
			cands = append(cands, t)
		}
	}
	sort.SliceStable(cands, func(i, j int) bool {
		if cands[i].Priority != cands[j].Priority {
			return cands[i].Priority > cands[j].Priority
		}
		return cands[i].ID < cands[j].ID
	})
	for i := range cands {
		t := cands[i]
		add := func(o string) { out.Attempts = append(out.Attempts, Attempt{t.ID, o}) }
		if t.Status == "withdrawn" {
			add("skipped_withdrawn")
			continue
		}
		st, ok := state[t.ID]
		if !ok {
			st = LocalState{FirstSeenAt: recv}
		}
		if mode != "reparse" && st.retiredAt(recv) {
			add("skipped_retired")
			continue
		}
		re, err := regexpCompile(t.Pattern)
		if err != nil {
			add("no_pattern_match")
			continue
		}
		loc := re.FindStringSubmatchIndex(out.Canon)
		if loc == nil {
			add("no_pattern_match")
			continue
		}
		fields, _, cerr := extract(t, re, loc, out.Canon, recv)
		if cerr != nil {
			add("conversion_failed")
			continue
		}
		if requiredMissing(t, fields) {
			add("required_missing")
			continue
		}
		add("matched")
		out.Matched = &cands[i]
		out.Fields = fields
		return out
	}
	return out
}

// extract converts every mapped group that took part in the match. raws holds the
// trimmed captured text of each field.
func extract(t Template, re *regexp.Regexp, loc []int, text string, recv time.Time) (map[string]any, map[string]string, error) {
	out := map[string]any{}
	raws := map[string]string{}
	names := make([]string, 0, len(t.Fields))
	for n := range t.Fields {
		names = append(names, n)
	}
	sort.Strings(names)
	for _, name := range names {
		f := t.Fields[name]
		idx := re.SubexpIndex(f.Group)
		if idx < 0 || loc[2*idx] < 0 || loc[2*idx] == loc[2*idx+1] {
			continue
		}
		v, skip, err := Convert(name, f, text, loc[2*idx], loc[2*idx+1], recv)
		if err != nil {
			return nil, nil, fmt.Errorf("%s: %v", name, err)
		}
		if skip {
			continue
		}
		out[name] = v
		raws[name] = strings.TrimSpace(text[loc[2*idx]:loc[2*idx+1]])
	}
	return out, raws, nil
}

// ---- rehydration (9.3) ----

var rehydrationReceived = time.Date(2026, 12, 15, 12, 0, 0, 0, ist)

var sampleValues = map[string][2]string{
	"AMT":      {"1,234.56", "50"},
	"BAL":      {"98,765.43", "7,00,000.00"},
	"CARD4":    {"4321", "9087"},
	"ACCT":     {"5566", "778"},
	"REF":      {"600112345678", "700298765431"},
	"NAME":     {"TEST USER", "Sample Person"},
	"VPA":      {"merchant01@ybl", "sample.payee-2@oksbi"},
	"MERCHANT": {"ACME STORE", "Blue Kettle Cafe Pvt Ltd"},
	"NUM":      {"125", "2,400"},
	"PHONE":    {"9000000001", "18000000002"},
	"EMAIL":    {"user@example.com", "x.y@example.org"},
	"URL":      {"https://example.com/a1", "https://example.org/b/2"},
}

var placeholderRe = regexp.MustCompile(`\{([A-Z0-9]+)(?::([^{}]*))?\}`)

func renderDate(format string, y, m, d int) (string, error) {
	toks, err := tokenize(format, dateTokens, dateLiterals)
	if err != nil {
		return "", err
	}
	var sb strings.Builder
	for _, t := range toks {
		switch t.tok {
		case "":
			sb.WriteRune(t.lit)
		case "dd":
			fmt.Fprintf(&sb, "%02d", d)
		case "d":
			sb.WriteString(strconv.Itoa(d))
		case "MM":
			fmt.Fprintf(&sb, "%02d", m)
		case "M":
			sb.WriteString(strconv.Itoa(m))
		case "MMM":
			sb.WriteString(strings.ToUpper(months[m-1][:1]) + months[m-1][1:])
		case "MON":
			sb.WriteString(strings.ToUpper(months[m-1]))
		case "mon":
			sb.WriteString(months[m-1])
		case "MMMM":
			sb.WriteString(strings.ToUpper(monthFull[m-1][:1]) + monthFull[m-1][1:])
		case "MONTH":
			sb.WriteString(strings.ToUpper(monthFull[m-1]))
		case "yy":
			fmt.Fprintf(&sb, "%02d", y%100)
		case "yyyy":
			fmt.Fprintf(&sb, "%04d", y)
		}
	}
	return sb.String(), nil
}

func renderTime(format string, h, m, s int) (string, error) {
	toks, err := tokenize(format, timeTokens, ": .")
	if err != nil {
		return "", err
	}
	h12 := h % 12
	if h12 == 0 {
		h12 = 12
	}
	var sb strings.Builder
	for _, t := range toks {
		switch t.tok {
		case "":
			sb.WriteRune(t.lit)
		case "HH":
			fmt.Fprintf(&sb, "%02d", h)
		case "H":
			sb.WriteString(strconv.Itoa(h))
		case "hh":
			fmt.Fprintf(&sb, "%02d", h12)
		case "h":
			sb.WriteString(strconv.Itoa(h12))
		case "mm":
			fmt.Fprintf(&sb, "%02d", m)
		case "ss":
			fmt.Fprintf(&sb, "%02d", s)
		case "a":
			if h >= 12 {
				sb.WriteString("PM")
			} else {
				sb.WriteString("AM")
			}
		}
	}
	return sb.String(), nil
}

// Rehydrate replaces every placeholder with the sample value of set 0 (A) or 1 (B).
// It also returns the rendered value of each placeholder instance.
func Rehydrate(scrubbed string, set int) (string, []string, error) {
	var rendered []string
	var rerr error
	out := placeholderRe.ReplaceAllStringFunc(scrubbed, func(m string) string {
		sm := placeholderRe.FindStringSubmatch(m)
		var v string
		var err error
		switch sm[1] {
		case "DATE":
			if set == 0 {
				v, err = renderDate(sm[2], 2026, 11, 5)
			} else {
				v, err = renderDate(sm[2], 2027, 1, 28)
			}
		case "TIME":
			if set == 0 {
				v, err = renderTime(sm[2], 9, 5, 7)
			} else {
				v, err = renderTime(sm[2], 21, 47, 30)
			}
		default:
			sv, ok := sampleValues[sm[1]]
			if !ok {
				err = fmt.Errorf("unknown placeholder %s", m)
			}
			v = sv[set]
		}
		if err != nil && rerr == nil {
			rerr = err
		}
		rendered = append(rendered, v)
		return v
	})
	return out, rendered, rerr
}

// rehydrate runs one sample set through a single template (9.3 settings). It returns
// the canonical text, the extracted fields, and an error when the outcome is not matched.
func rehydrate(t Template, set int) (string, map[string]any, error) {
	text, rendered, err := Rehydrate(t.ScrubbedSample, set)
	if err != nil {
		return "", nil, err
	}
	sender := ""
	if len(t.Senders) > 0 {
		sender = t.Senders[0]
	}
	one := t
	one.Status = "active"
	o := Match([]Template{one}, nil, "new", sender, rehydrationReceived, text)
	name := string(rune('A' + set))
	if o.Matched == nil {
		outcome := "no outcome"
		if len(o.Attempts) > 0 {
			outcome = o.Attempts[0].Outcome
		}
		return o.Canon, nil, fmt.Errorf("sample set %s gives %s, not matched (text %q)", name, outcome, text)
	}
	re, _ := regexpCompile(t.Pattern)
	loc := re.FindStringSubmatchIndex(o.Canon)
	_, raws, _ := extract(t, re, loc, o.Canon, rehydrationReceived)
	for f, raw := range raws {
		if fieldType(f) == "currency" {
			continue
		}
		found := false
		for _, r := range rendered {
			if strings.TrimSpace(r) == raw {
				found = true
			}
		}
		if !found {
			return o.Canon, nil, fmt.Errorf("sample set %s: field %s captured %q, which is not a sample value (a copied literal?)", name, f, raw)
		}
	}
	return o.Canon, o.Fields, nil
}

func checkRehydration(t Template, re *regexp.Regexp) error {
	for set := 0; set < 2; set++ {
		if _, _, err := rehydrate(t, set); err != nil {
			return err
		}
	}
	return nil
}

// ---- fixture check ----

type templateFixture struct {
	Name          string               `json:"name"`
	Templates     []json.RawMessage    `json:"templates"`
	TemplateState map[string]stateJSON `json:"template_state"`
	Mode          string               `json:"mode"`
	Sender        string               `json:"sender"`
	ReceivedAt    string               `json:"received_at"`
	SMS           string               `json:"sms"`
	Expected      struct {
		CanonicalText    string  `json:"canonical_text"`
		NormalizedSender *string `json:"normalized_sender"`
		Attempts         []struct {
			TemplateID string `json:"template_id"`
			Outcome    string `json:"outcome"`
		} `json:"attempts"`
		Match  bool `json:"match"`
		Result *struct {
			TemplateID      string         `json:"template_id"`
			TemplateVersion int            `json:"template_version"`
			EventType       string         `json:"event_type"`
			Rail            *string        `json:"rail"`
			FundingSource   string         `json:"funding_source"`
			Fields          map[string]any `json:"fields"`
		} `json:"result"`
		StateAfter map[string]stateJSON `json:"template_state_after"`
	} `json:"expected"`
	Rehydration []struct {
		SampleSet      string         `json:"sample_set"`
		Text           string         `json:"text"`
		ExpectedFields map[string]any `json:"expected_fields"`
	} `json:"rehydration"`
}

func checkTemplateFixture(rep *Report, root string, ts *Schema, path string) {
	name := rel(root, path)
	raw, err := os.ReadFile(path)
	if err != nil {
		rep.Fail("template-fixture", name, "%v", err)
		return
	}
	var fx templateFixture
	if err := json.Unmarshal(raw, &fx); err != nil {
		rep.Fail("template-fixture", name, "invalid JSON: %v", err)
		return
	}
	var tpls []Template
	valid := true
	for i, rt := range fx.Templates {
		if vs := ValidateTemplate(ts, rt); len(vs) > 0 {
			valid = false
			for _, v := range vs {
				rep.Fail("template-valid", name, "templates[%d]: %s", i, v)
			}
			continue
		}
		var t Template
		json.Unmarshal(rt, &t)
		tpls = append(tpls, t)
	}
	if !valid {
		return
	}
	rep.Pass()
	if fx.SMS == "" {
		return
	}
	ok := true
	fail := func(f string, a ...any) { ok = false; rep.Fail("template-match", name, f, a...) }
	recv, err := time.Parse(time.RFC3339, fx.ReceivedAt)
	if err != nil {
		fail("received_at: %v", err)
		return
	}
	mode := fx.Mode
	if mode == "" {
		mode = "new"
	}
	if mode != "new" && mode != "reparse" {
		fail("unknown mode %q", mode)
		return
	}
	state := map[string]LocalState{}
	for id, js := range fx.TemplateState {
		st, err := parseState(js)
		if err != nil {
			fail("template_state[%s]: %v", id, err)
			return
		}
		state[id] = st
	}
	o := Match(tpls, state, mode, fx.Sender, recv, fx.SMS)
	if o.Canon != fx.Expected.CanonicalText {
		fail("canonical text is %q, fixture says %q", o.Canon, fx.Expected.CanonicalText)
	}
	var wantSender string
	if fx.Expected.NormalizedSender != nil {
		wantSender = *fx.Expected.NormalizedSender
	}
	if o.NormSender != wantSender {
		fail("normalised sender is %q, fixture says %q", o.NormSender, wantSender)
	}
	for _, a := range fx.Expected.Attempts {
		if !containsStr(outcomeEnum, a.Outcome) {
			fail("attempt %s has outcome %q, which is not one of %v", a.TemplateID, a.Outcome, outcomeEnum)
		}
	}
	var want []Attempt
	for _, a := range fx.Expected.Attempts {
		want = append(want, Attempt{a.TemplateID, a.Outcome})
	}
	if !reflect.DeepEqual(want, o.Attempts) && !(len(want) == 0 && len(o.Attempts) == 0) {
		fail("attempts differ: fixture says %v, derived %v (order of trial, section 8.2)", want, o.Attempts)
	}
	if fx.Expected.Match != (o.Matched != nil) {
		fail("fixture says match=%v but the derived result matched=%v", fx.Expected.Match, o.Matched != nil)
	}
	if o.Matched != nil && fx.Expected.Result != nil {
		r, m := fx.Expected.Result, o.Matched
		if r.TemplateID != m.ID {
			fail("result template is %s, matched template is %s", r.TemplateID, m.ID)
		}
		if r.TemplateVersion != m.Version {
			fail("result template_version is %d, template has %d", r.TemplateVersion, m.Version)
		}
		if r.EventType != m.EventType {
			fail("result event_type is %q, template has %q", r.EventType, m.EventType)
		}
		if r.FundingSource != m.FundingSource {
			fail("result funding_source is %q, template has %q", r.FundingSource, m.FundingSource)
		}
		if !reflect.DeepEqual(r.Rail, m.Rail) {
			fail("result rail differs from the template's rail")
		}
		compareFields(fail, "", r.Fields, o.Fields)
	}
	if o.Matched != nil && fx.Expected.Result == nil {
		fail("template %s matched but the fixture has no result", o.Matched.ID)
	}
	if fx.Expected.StateAfter != nil {
		after := map[string]LocalState{}
		for _, t := range tpls {
			st, has := state[t.ID]
			if !has {
				st = LocalState{FirstSeenAt: recv}
			}
			if o.Matched != nil && o.Matched.ID == t.ID && (st.LastMatchedAt == nil || recv.After(*st.LastMatchedAt)) {
				r := recv
				st.LastMatchedAt = &r
			}
			after[t.ID] = st
		}
		for id, js := range fx.Expected.StateAfter {
			want, err := parseState(js)
			if err != nil {
				fail("template_state_after[%s]: %v", id, err)
				continue
			}
			got, has := after[id]
			if !has || !got.FirstSeenAt.Equal(want.FirstSeenAt) || (got.LastMatchedAt == nil) != (want.LastMatchedAt == nil) ||
				(got.LastMatchedAt != nil && !got.LastMatchedAt.Equal(*want.LastMatchedAt)) {
				fail("template_state_after[%s] differs from the state derived by section 10", id)
			}
		}
	}
	for _, rh := range fx.Rehydration {
		checkRehydrationEntry(fail, tpls, rh.SampleSet, rh.Text, rh.ExpectedFields)
	}
	if ok {
		rep.Pass()
	}
}

func compareFields(fail func(string, ...any), prefix string, want, got map[string]any) {
	for k, w := range want {
		g, present := got[k]
		if !present {
			fail("%sfield %s expected but not extracted", prefix, k)
			continue
		}
		if !reflect.DeepEqual(g, w) {
			fail("%sfield %s extracted as %v, fixture says %v", prefix, k, g, w)
		}
	}
	for k := range got {
		if _, present := want[k]; !present {
			fail("%sextracted unexpected field %s", prefix, k)
		}
	}
}

// checkRehydrationEntry (rule T10): the fixture's text must equal the template's own
// scrubbed sample rehydrated with the named set, and must produce expected_fields.
func checkRehydrationEntry(fail func(string, ...any), tpls []Template, set, text string, want map[string]any) {
	var t *Template
	for i := range tpls {
		if tpls[i].ScrubbedSample != "" {
			t = &tpls[i]
		}
	}
	if t == nil {
		fail("rehydration entry %s but no template has a scrubbed_sample", set)
		return
	}
	idx := 0
	switch set {
	case "A":
	case "B":
		idx = 1
	default:
		fail("rehydration sample_set %q is not A or B", set)
		return
	}
	gen, _, err := Rehydrate(t.ScrubbedSample, idx)
	if err != nil {
		fail("rehydration %s: %v", set, err)
		return
	}
	if gen != text {
		fail("rehydration %s: fixture text %q differs from the scrubbed sample rehydrated per 9.3 (%q)", set, text, gen)
	}
	_, fields, err := rehydrate(*t, idx)
	if err != nil {
		fail("rehydration %s: %v", set, err)
		return
	}
	compareFields(fail, "rehydration "+set+": ", want, fields)
}
