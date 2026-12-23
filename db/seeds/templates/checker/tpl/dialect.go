package tpl

import (
	"fmt"
	"regexp"
	"strconv"
)

// The regex dialect of template-format.md 6.1 and 6.2, checked by a small
// recursive-descent parser over code points.

var groupNameRe = regexp.MustCompile(`^[a-z][a-zA-Z0-9]{0,31}$`)

type dialectParser struct {
	p     []rune
	i     int
	names map[string]bool
	order []string
}

// groupInfo summarises what a parsed sub-expression contains.
type groupInfo struct {
	hasUnbounded bool // contains *, + or {n,} at any depth
	maxCounted   int  // largest product of nested counted upper bounds (1 if none)
}

const metachars = ".^$|?*+()[]{}\\"
const escapable = ".^$|?*+()[]{}\\-/"
const classSpecial = "[]\\-^&{}"
const classEscapable = "[]\\-^&{}.$|?*+()/"

func contains(set string, r rune) bool {
	for _, c := range set {
		if c == r {
			return true
		}
	}
	return false
}

func forbiddenControl(r rune) bool {
	return r <= 0x1F || r == 0x7F || (IsW(r) && r != ' ')
}

// CheckDialect returns the named groups in order, or an error describing the
// first violation of rule T02.
func CheckDialect(pattern string) ([]string, error) {
	d := &dialectParser{p: []rune(pattern), names: map[string]bool{}}
	if d.peek() == '^' {
		d.i++
	}
	if _, err := d.alternation(0); err != nil {
		return nil, err
	}
	if d.i < len(d.p) && d.p[d.i] == '$' && d.i == len(d.p)-1 {
		d.i++
	}
	if d.i != len(d.p) {
		return nil, d.errf("unexpected %q", d.p[d.i])
	}
	return d.order, nil
}

func (d *dialectParser) peek() rune {
	if d.i < len(d.p) {
		return d.p[d.i]
	}
	return -1
}

func (d *dialectParser) errf(format string, a ...any) error {
	return fmt.Errorf("at code point %d: %s", d.i, fmt.Sprintf(format, a...))
}

func (d *dialectParser) alternation(depth int) (groupInfo, error) {
	info := groupInfo{maxCounted: 1}
	for {
		si, err := d.sequence(depth)
		if err != nil {
			return info, err
		}
		info.hasUnbounded = info.hasUnbounded || si.hasUnbounded
		if si.maxCounted > info.maxCounted {
			info.maxCounted = si.maxCounted
		}
		if d.peek() == '|' {
			d.i++
			continue
		}
		return info, nil
	}
}

func (d *dialectParser) sequence(depth int) (groupInfo, error) {
	info := groupInfo{maxCounted: 1}
	for {
		r := d.peek()
		if r == -1 || r == '|' || r == ')' {
			return info, nil
		}
		if r == '$' && depth == 0 && d.i == len(d.p)-1 {
			return info, nil
		}
		pi, err := d.piece(depth)
		if err != nil {
			return info, err
		}
		info.hasUnbounded = info.hasUnbounded || pi.hasUnbounded
		if pi.maxCounted > info.maxCounted {
			info.maxCounted = pi.maxCounted
		}
	}
}

func (d *dialectParser) piece(depth int) (groupInfo, error) {
	inner, isGroup, err := d.atom(depth)
	if err != nil {
		return inner, err
	}
	q, ok, err := d.quantifier()
	if err != nil {
		return inner, err
	}
	if !ok {
		return inner, nil
	}
	out := inner
	switch {
	case q.unbounded:
		if isGroup && inner.hasUnbounded {
			return out, d.errf("unbounded quantifier inside a repeated group (rule 6.2.2)")
		}
		out.hasUnbounded = true
	case q.max > 1:
		if isGroup && inner.hasUnbounded {
			return out, d.errf("unbounded quantifier inside a repeated group (rule 6.2.2)")
		}
	}
	if q.counted {
		prod := q.max * inner.maxCounted
		if prod > 1000 {
			return out, d.errf("nested counted quantifiers exceed 1000 (rule 6.2.3)")
		}
		out.maxCounted = prod
	}
	return out, nil
}

type quant struct {
	unbounded bool // *, +, {n,}
	counted   bool // {n} or {n,m}
	max       int  // upper bound for counted and ?
}

func (d *dialectParser) quantifier() (quant, bool, error) {
	var q quant
	switch d.peek() {
	case '*', '+':
		d.i++
		q.unbounded = true
	case '?':
		d.i++
		q.max = 1
	case '{':
		d.i++
		n, ok := d.number()
		if !ok {
			return q, false, d.errf("bad counted quantifier")
		}
		switch d.peek() {
		case '}':
			d.i++
			q.counted, q.max = true, n
		case ',':
			d.i++
			if d.peek() == '}' {
				d.i++
				q.unbounded = true
			} else {
				m, ok := d.number()
				if !ok || d.peek() != '}' {
					return q, false, d.errf("bad counted quantifier")
				}
				d.i++
				if m < n {
					return q, false, d.errf("quantifier {n,m} with m < n")
				}
				q.counted, q.max = true, m
			}
		default:
			return q, false, d.errf("bad counted quantifier")
		}
	default:
		return q, false, nil
	}
	if d.peek() == '?' {
		d.i++ // lazy
	}
	return q, true, nil
}

func (d *dialectParser) number() (int, bool) {
	start := d.i
	for d.i < len(d.p) && d.p[d.i] >= '0' && d.p[d.i] <= '9' {
		d.i++
	}
	s := string(d.p[start:d.i])
	if s == "" || (len(s) > 1 && s[0] == '0') {
		return 0, false
	}
	n, err := strconv.Atoi(s)
	if err != nil || n > 100 {
		return 0, false
	}
	return n, true
}

// atom parses one atom; isGroup reports whether it was a group.
func (d *dialectParser) atom(depth int) (groupInfo, bool, error) {
	info := groupInfo{maxCounted: 1}
	r := d.peek()
	switch {
	case r == '(':
		gi, err := d.group(depth)
		return gi, true, err
	case r == '[':
		return info, false, d.class()
	case r == '\\':
		d.i++
		e := d.peek()
		if e == -1 || !contains(escapable, e) {
			return info, false, d.errf("escape \\%c not allowed", e)
		}
		d.i++
		return info, false, nil
	case r == '.':
		d.i++
		return info, false, nil
	case contains(metachars, r):
		return info, false, d.errf("unexpected metacharacter %q", r)
	case forbiddenControl(r):
		return info, false, d.errf("control or whitespace character U+%04X", r)
	default:
		d.i++
		return info, false, nil
	}
}

func (d *dialectParser) group(depth int) (groupInfo, error) {
	d.i++ // (
	if d.peek() != '?' {
		return groupInfo{}, d.errf("unnamed capturing group")
	}
	d.i++
	switch d.peek() {
	case ':':
		d.i++
	case '<':
		d.i++
		start := d.i
		for d.i < len(d.p) && d.p[d.i] != '>' {
			d.i++
		}
		if d.i >= len(d.p) {
			return groupInfo{}, d.errf("unterminated group name")
		}
		name := string(d.p[start:d.i])
		if !groupNameRe.MatchString(name) {
			return groupInfo{}, d.errf("bad group name %q (lookbehind or invalid name)", name)
		}
		if d.names[name] {
			return groupInfo{}, d.errf("duplicate group name %q", name)
		}
		d.names[name] = true
		d.order = append(d.order, name)
		d.i++
	default:
		return groupInfo{}, d.errf("group construct (?%c not allowed", d.peek())
	}
	info, err := d.alternation(depth + 1)
	if err != nil {
		return info, err
	}
	if d.peek() != ')' {
		return info, d.errf("missing )")
	}
	d.i++
	return info, nil
}

func (d *dialectParser) class() error {
	d.i++ // [
	if d.peek() == '^' {
		d.i++
	}
	items := 0
	for {
		r := d.peek()
		if r == -1 {
			return d.errf("unterminated class")
		}
		if r == ']' {
			if items == 0 {
				return d.errf("empty class")
			}
			d.i++
			return nil
		}
		first, err := d.classChar()
		if err != nil {
			return err
		}
		if d.peek() == '-' {
			d.i++
			if d.peek() == ']' {
				return d.errf("unescaped - in class")
			}
			second, err := d.classChar()
			if err != nil {
				return err
			}
			if second < first {
				return d.errf("bad range in class")
			}
		}
		items++
	}
}

func (d *dialectParser) classChar() (rune, error) {
	r := d.peek()
	if r == '\\' {
		d.i++
		e := d.peek()
		if e == -1 || !contains(classEscapable, e) {
			return 0, d.errf("escape \\%c not allowed in class", e)
		}
		d.i++
		return e, nil
	}
	if contains(classSpecial, r) {
		return 0, d.errf("%q must be escaped in a class", r)
	}
	if forbiddenControl(r) {
		return 0, d.errf("control or whitespace character U+%04X in class", r)
	}
	d.i++
	return r, nil
}
