package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"regexp"
	"sort"
	"strings"
	"unicode/utf8"
)

// Violation is one failed validator rule (template-format.md section 12).
type Violation struct {
	Rule string
	Msg  string
}

func (v Violation) String() string { return v.Rule + ": " + v.Msg }

// ---------------------------------------------------------------- T02 dialect

type dialect struct {
	rs    []rune
	pos   int
	end   int
	names map[string]bool
}

type pieceInfo struct {
	unbounded bool // contains *, + or {n,} at any depth
	prod      int  // largest product of counted upper bounds along one nesting path
}

var reGroupName = regexp.MustCompile(`^[a-z][a-zA-Z0-9]{0,31}$`)

const escapable = `.^$|?*+()[]{}\-/`
const classEscapable = `[]\-^&{}.$|?*+()/`
const classForbidden = `[]\-^&{}`
const metachars = `.^$|?*+()[]{}\`

func isControl(r rune) bool { return r < 0x20 || r == 0x7F }

// CheckDialect checks a pattern against the grammar of 6.1 and the static
// rules 1 to 3 of 6.2. It returns the named groups in order.
func CheckDialect(pattern string) ([]string, error) {
	d := &dialect{rs: []rune(pattern), names: map[string]bool{}}
	if len(d.rs) > 0 && d.rs[0] == '^' {
		d.pos = 1
	}
	d.end = len(d.rs)
	if d.end > d.pos && d.rs[d.end-1] == '$' && !escapedAt(d.rs, d.end-1) {
		d.end--
	}
	var order []string
	d.names = map[string]bool{}
	if _, err := d.alternation(&order); err != nil {
		return nil, err
	}
	if d.pos != d.end {
		return nil, fmt.Errorf("unexpected %q at %d", d.rs[d.pos], d.pos)
	}
	return order, nil
}

func escapedAt(rs []rune, i int) bool {
	n := 0
	for j := i - 1; j >= 0 && rs[j] == '\\'; j-- {
		n++
	}
	return n%2 == 1
}

func (d *dialect) peek() (rune, bool) {
	if d.pos >= d.end {
		return 0, false
	}
	return d.rs[d.pos], true
}

func (d *dialect) alternation(order *[]string) (pieceInfo, error) {
	info := pieceInfo{prod: 1}
	for {
		si, err := d.sequence(order)
		if err != nil {
			return info, err
		}
		info.unbounded = info.unbounded || si.unbounded
		if si.prod > info.prod {
			info.prod = si.prod
		}
		if r, ok := d.peek(); ok && r == '|' {
			d.pos++
			continue
		}
		return info, nil
	}
}

func (d *dialect) sequence(order *[]string) (pieceInfo, error) {
	info := pieceInfo{prod: 1}
	for {
		r, ok := d.peek()
		if !ok || r == '|' || r == ')' {
			return info, nil
		}
		pi, err := d.piece(order)
		if err != nil {
			return info, err
		}
		info.unbounded = info.unbounded || pi.unbounded
		if pi.prod > info.prod {
			info.prod = pi.prod
		}
	}
}

func (d *dialect) piece(order *[]string) (pieceInfo, error) {
	start := d.pos
	ai, isGroup, err := d.atom(order)
	if err != nil {
		return ai, err
	}
	r, ok := d.peek()
	if !ok {
		return ai, nil
	}
	var qUnbounded, qCounted, qMulti bool
	upper := 1
	switch r {
	case '*', '+':
		d.pos++
		qUnbounded, qMulti = true, true
	case '?':
		d.pos++
	case '{':
		n, m, hasComma, hasM, err := d.braces()
		if err != nil {
			return ai, err
		}
		if !hasComma {
			qCounted, upper = true, n
			qMulti = n > 1
		} else if !hasM {
			qUnbounded, qMulti = true, true
		} else {
			qCounted, upper = true, m
			qMulti = m > 1
		}
	default:
		return ai, nil
	}
	if r2, ok := d.peek(); ok && r2 == '?' {
		d.pos++ // lazy
	}
	if r3, ok := d.peek(); ok && strings.ContainsRune("*+?{", r3) {
		return ai, fmt.Errorf("stacked or possessive quantifier at %d", d.pos)
	}
	if isGroup && qMulti && ai.unbounded {
		return ai, fmt.Errorf("unbounded quantifier inside a repeated group at %d (rule 6.2.2)", start)
	}
	out := pieceInfo{unbounded: ai.unbounded || qUnbounded, prod: ai.prod}
	if qCounted {
		out.prod = ai.prod * upper
	}
	if out.prod > 1000 {
		return out, fmt.Errorf("nested counted quantifiers exceed 1000 at %d (rule 6.2.3)", start)
	}
	return out, nil
}

func (d *dialect) number() (int, bool) {
	s := d.pos
	for d.pos < d.end && d.rs[d.pos] >= '0' && d.rs[d.pos] <= '9' {
		d.pos++
	}
	if d.pos == s {
		return 0, false
	}
	txt := string(d.rs[s:d.pos])
	if len(txt) > 1 && txt[0] == '0' {
		return 0, false
	}
	n := 0
	for _, c := range txt {
		n = n*10 + int(c-'0')
		if n > 100 {
			return n, false
		}
	}
	return n, true
}

func (d *dialect) braces() (n, m int, hasComma, hasM bool, err error) {
	open := d.pos
	d.pos++ // {
	var ok bool
	if n, ok = d.number(); !ok {
		return 0, 0, false, false, fmt.Errorf("unescaped '{' or bad count at %d", open)
	}
	if r, okp := d.peek(); okp && r == ',' {
		hasComma = true
		d.pos++
		if r2, okp := d.peek(); okp && r2 != '}' {
			if m, ok = d.number(); !ok {
				return 0, 0, false, false, fmt.Errorf("bad upper bound at %d", open)
			}
			hasM = true
			if m < n {
				return 0, 0, false, false, fmt.Errorf("upper bound below lower bound at %d", open)
			}
		}
	}
	if r, okp := d.peek(); !okp || r != '}' {
		return 0, 0, false, false, fmt.Errorf("unterminated count at %d", open)
	}
	d.pos++
	return n, m, hasComma, hasM, nil
}

func (d *dialect) atom(order *[]string) (pieceInfo, bool, error) {
	info := pieceInfo{prod: 1}
	r := d.rs[d.pos]
	switch r {
	case '(':
		rest := string(d.rs[d.pos:d.end])
		switch {
		case strings.HasPrefix(rest, "(?:"):
			d.pos += 3
		case strings.HasPrefix(rest, "(?<") && !strings.HasPrefix(rest, "(?<=") && !strings.HasPrefix(rest, "(?<!"):
			gt := strings.IndexRune(rest, '>')
			if gt < 0 {
				return info, false, fmt.Errorf("unterminated group name at %d", d.pos)
			}
			name := rest[3:gt]
			if !reGroupName.MatchString(name) {
				return info, false, fmt.Errorf("bad group name %q", name)
			}
			if d.names[name] {
				return info, false, fmt.Errorf("duplicate group name %q", name)
			}
			d.names[name] = true
			*order = append(*order, name)
			d.pos += 3 + utf8.RuneCountInString(name) + 1
		default:
			return info, false, fmt.Errorf("forbidden group construct at %d", d.pos)
		}
		gi, err := d.alternation(order)
		if err != nil {
			return info, false, err
		}
		if r, ok := d.peek(); !ok || r != ')' {
			return info, false, fmt.Errorf("unclosed group")
		}
		d.pos++
		return gi, true, nil
	case '[':
		return info, false, d.class()
	case '\\':
		if d.pos+1 >= d.end || !strings.ContainsRune(escapable, d.rs[d.pos+1]) {
			return info, false, fmt.Errorf("forbidden escape at %d", d.pos)
		}
		d.pos += 2
		return info, false, nil
	case '.':
		d.pos++
		return info, false, nil
	}
	if strings.ContainsRune(metachars, r) {
		return info, false, fmt.Errorf("unexpected %q at %d", r, d.pos)
	}
	if isControl(r) || (isW(r) && r != ' ') {
		return info, false, fmt.Errorf("forbidden literal U+%04X at %d", r, d.pos)
	}
	d.pos++
	return info, false, nil
}

func (d *dialect) classChar() (rune, error) {
	if d.pos >= d.end {
		return 0, fmt.Errorf("unterminated class")
	}
	r := d.rs[d.pos]
	if r == '\\' {
		if d.pos+1 >= d.end || !strings.ContainsRune(classEscapable, d.rs[d.pos+1]) {
			return 0, fmt.Errorf("forbidden escape in class at %d", d.pos)
		}
		d.pos += 2
		return d.rs[d.pos-1], nil
	}
	if strings.ContainsRune(classForbidden, r) || isControl(r) || (isW(r) && r != ' ') {
		return 0, fmt.Errorf("character %q must be escaped in a class at %d", r, d.pos)
	}
	d.pos++
	return r, nil
}

func (d *dialect) class() error {
	open := d.pos
	d.pos++
	if r, ok := d.peek(); ok && r == '^' {
		d.pos++
	}
	items := 0
	for {
		r, ok := d.peek()
		if !ok {
			return fmt.Errorf("unterminated class at %d", open)
		}
		if r == ']' {
			d.pos++
			break
		}
		lo, err := d.classChar()
		if err != nil {
			return err
		}
		if r, ok := d.peek(); ok && r == '-' {
			d.pos++
			hi, err := d.classChar()
			if err != nil {
				return fmt.Errorf("bad range in class at %d: %v", open, err)
			}
			if hi < lo {
				return fmt.Errorf("reversed range in class at %d", open)
			}
		}
		items++
	}
	if items == 0 {
		return fmt.Errorf("empty class at %d", open)
	}
	return nil
}

// ---------------------------------------------------------------- T01 structure

var (
	reID       = regexp.MustCompile(`^[a-z0-9][a-z0-9-]{2,63}$`)
	reDateFmt  = regexp.MustCompile(`^[dMyONTHmon \-/.,']{1,24}$`)
	reTimeFmt  = regexp.MustCompile(`^[Hhmsa:. ]{1,16}$`)
	enumEvent  = map[string]bool{}
	enumRail   = map[string]bool{"card": true, "upi": true, "bank_transfer": true, "atm": true, "other": true}
	enumFund   = map[string]bool{"credit_card": true, "bank_account": true}
	enumStatus = map[string]bool{"candidate": true, "active": true, "withdrawn": true}
	enumOrigin = map[string]bool{"curated": true, "generated": true}
	topKeys    = []string{"format_version", "id", "version", "senders", "event_type", "rail", "funding_source",
		"pattern", "fields", "priority", "status", "origin"}
	optKeys = []string{"description", "scrubbed_sample"}
)

func init() {
	for k := range eventRules {
		enumEvent[k] = true
	}
}

// checkStructure covers the template.schema.json rules (T01). The Python
// schema check in schema_check.py runs the schema itself as well.
func checkStructure(raw json.RawMessage) ([]Violation, *Template) {
	var v []Violation
	bad := func(f string, a ...any) { v = append(v, Violation{"T01", fmt.Sprintf(f, a...)}) }
	var m map[string]json.RawMessage
	if err := json.Unmarshal(raw, &m); err != nil {
		bad("not an object: %v", err)
		return v, nil
	}
	for _, k := range topKeys {
		if _, ok := m[k]; !ok {
			bad("missing %s", k)
		}
	}
	for k := range m {
		known := false
		for _, kk := range append(append([]string{}, topKeys...), optKeys...) {
			if k == kk {
				known = true
			}
		}
		if !known {
			bad("unknown property %s", k)
		}
	}
	var t Template
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&t); err != nil {
		bad("decode: %v", err)
		return v, nil
	}
	if t.FormatVersion != 1 {
		bad("format_version must be 1")
	}
	if !reID.MatchString(t.ID) {
		bad("bad id %q", t.ID)
	}
	if t.Version < 1 {
		bad("version must be >= 1")
	}
	if len(t.Senders) < 1 || len(t.Senders) > 50 {
		bad("senders must have 1 to 50 items")
	}
	seen := map[string]bool{}
	for _, s := range t.Senders {
		if !reSenderID.MatchString(s) {
			bad("bad sender %q", s)
		}
		if seen[s] {
			bad("duplicate sender %q", s)
		}
		seen[s] = true
	}
	if !enumEvent[t.EventType] {
		bad("bad event_type %q", t.EventType)
	}
	if t.Rail != nil && !enumRail[*t.Rail] {
		bad("bad rail %q", *t.Rail)
	}
	if !enumFund[t.FundingSource] {
		bad("bad funding_source %q", t.FundingSource)
	}
	if n := utf8.RuneCountInString(t.Pattern); n < 1 || n > 1000 {
		bad("pattern length %d", n)
	}
	if len(t.Fields) < 1 {
		bad("fields must not be empty")
	}
	for name, f := range t.Fields {
		typ, ok := fieldTypes[name]
		if !ok {
			bad("unknown field %q", name)
			continue
		}
		if !reGroupName.MatchString(f.Group) {
			bad("bad group name %q", f.Group)
		}
		switch typ {
		case tDate:
			if !reDateFmt.MatchString(f.Format) {
				bad("field %s needs a date format", name)
			}
		case tTime:
			if !reTimeFmt.MatchString(f.Format) {
				bad("field %s needs a time format", name)
			}
		default:
			if f.Format != "" {
				bad("field %s must not have a format", name)
			}
		}
	}
	if t.Priority < 0 || t.Priority > 1000 {
		bad("priority out of range")
	}
	if !enumStatus[t.Status] {
		bad("bad status %q", t.Status)
	}
	if !enumOrigin[t.Origin] {
		bad("bad origin %q", t.Origin)
	}
	if utf8.RuneCountInString(t.Description) > 500 {
		bad("description too long")
	}
	if _, ok := m["scrubbed_sample"]; ok {
		if n := utf8.RuneCountInString(t.ScrubbedSample); n < 1 || n > 2000 {
			bad("scrubbed_sample length")
		}
	}
	return v, &t
}

var rePlaceholder = regexp.MustCompile(`\{(?:AMT|BAL|CARD4|ACCT|REF|DATE|TIME|NAME|VPA|MERCHANT|NUM|PHONE|EMAIL|URL)[}:]`)

// Validate runs rules T01 to T09 and T11 on one raw template and returns
// all violations sorted by rule code (the first is the one to report).
func Validate(raw json.RawMessage) ([]Violation, *Template) {
	v, t := checkStructure(raw)
	if t == nil {
		return v, nil
	}
	add := func(rule, f string, a ...any) { v = append(v, Violation{rule, fmt.Sprintf(f, a...)}) }

	groups, err := CheckDialect(t.Pattern)
	if err != nil {
		add("T02", "%v", err)
	}
	re, cerr := regexp.Compile(t.Pattern)
	if cerr != nil {
		add("T03", "%v", cerr)
	}
	if err == nil {
		used := map[string]int{}
		for name, f := range t.Fields {
			found := false
			for _, g := range groups {
				if g == f.Group {
					found = true
				}
			}
			if !found {
				add("T04", "field %s uses missing group %s", name, f.Group)
			}
			used[f.Group]++
		}
		for _, g := range groups {
			if used[g] != 1 {
				add("T05", "group %s used %d times", g, used[g])
			}
		}
	}
	if rule, ok := eventRules[t.EventType]; ok {
		for name := range t.Fields {
			if _, known := fieldTypes[name]; known && !rule.allowed(name) {
				add("T06", "field %s not allowed for %s", name, t.EventType)
			}
		}
		for _, f := range rule.required {
			if _, ok := t.Fields[f]; !ok {
				add("T06", "required field %s not mapped", f)
			}
		}
		for _, set := range rule.sets {
			found := false
			for _, f := range set {
				if _, ok := t.Fields[f]; ok {
					found = true
				}
			}
			if !found {
				add("T06", "none of %v mapped", set)
			}
		}
	}
	railNeeded := t.EventType == "spend" || t.EventType == "refund" || t.EventType == "payment_received"
	if railNeeded && t.Rail == nil {
		add("T07", "rail required for %s", t.EventType)
	}
	if !railNeeded && t.Rail != nil {
		add("T07", "rail must be null for %s", t.EventType)
	}
	if t.Rail != nil && *t.Rail == "atm" && (t.EventType != "spend" || t.FundingSource != "bank_account") {
		add("T07", "rail atm only for bank_account spend")
	}
	if t.FundingSource == "credit_card" {
		for _, f := range []string{"account_suffix", "available_balance"} {
			if _, ok := t.Fields[f]; ok {
				add("T07", "credit_card template maps %s", f)
			}
		}
	}
	if t.FundingSource == "bank_account" {
		for _, f := range []string{"available_limit", "total_outstanding", "total_due", "minimum_due", "statement_date", "due_date"} {
			if _, ok := t.Fields[f]; ok {
				add("T07", "bank_account template maps %s", f)
			}
		}
	}
	for name, f := range t.Fields {
		switch fieldTypes[name] {
		case tDate:
			if err := ValidateDateFormat(f.Format); err != nil {
				add("T08", "%s: %v", name, err)
			}
		case tTime:
			if err := ValidateTimeFormat(f.Format); err != nil {
				add("T08", "%s: %v", name, err)
			}
		}
	}
	if rePlaceholder.MatchString(strings.ReplaceAll(t.Pattern, `\`, "")) {
		add("T09", "pattern contains a placeholder")
	}
	if re != nil && re.MatchString("") {
		add("T11", "pattern matches the empty string")
	}
	sort.SliceStable(v, func(i, j int) bool { return v[i].Rule < v[j].Rule })
	return v, t
}
