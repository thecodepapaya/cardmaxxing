package main

import (
	"fmt"
	"regexp"
	"strconv"
	"strings"
)

// Dialect checker for docs/specs/template-format.md section 6 (rule T02).

var groupNameRe = regexp.MustCompile(`^[a-z][a-zA-Z0-9]{0,31}$`)

const escapeOK = ".^$|?*+()[]{}\\-/"
const classEscapeOK = "[]\\-^&{}.$|?*+()/"

func isW(r rune) bool {
	switch {
	case r >= 0x09 && r <= 0x0D, r == 0x20, r == 0x85, r == 0xA0, r == 0x1680,
		r >= 0x2000 && r <= 0x200A, r == 0x2028, r == 0x2029, r == 0x202F, r == 0x205F, r == 0x3000:
		return true
	}
	return false
}

func badLiteral(r rune) bool {
	if r < 0x20 || r == 0x7F {
		return true
	}
	return isW(r) && r != ' '
}

type nodeInfo struct {
	unbounded bool // contains *, + or {n,} at any depth
	product   int  // product of upper bounds of nested counted quantifiers
}

type dparser struct {
	r     []rune
	i     int
	names map[string]bool
	err   error
}

func (p *dparser) fail(format string, a ...any) {
	if p.err == nil {
		p.err = fmt.Errorf("at offset %d: %s", p.i, fmt.Sprintf(format, a...))
	}
}

// CheckDialect returns nil when pattern conforms to the grammar and the extra static rules.
func CheckDialect(pattern string) error {
	p := &dparser{r: []rune(pattern), names: map[string]bool{}}
	if len(p.r) == 0 {
		return fmt.Errorf("empty pattern")
	}
	if p.r[0] == '^' {
		p.i = 1
	}
	info := p.alternation(0)
	if p.err != nil {
		return p.err
	}
	if p.i < len(p.r) {
		p.fail("unexpected %q", string(p.r[p.i]))
		return p.err
	}
	if info.product > 1000 {
		return fmt.Errorf("nested counted quantifier bound product %d exceeds 1000", info.product)
	}
	return nil
}

func (p *dparser) alternation(depth int) nodeInfo {
	info := nodeInfo{product: 1}
	for {
		s := p.sequence(depth)
		info.unbounded = info.unbounded || s.unbounded
		if s.product > info.product {
			info.product = s.product
		}
		if p.err != nil || p.i >= len(p.r) || p.r[p.i] != '|' {
			return info
		}
		p.i++
	}
}

func (p *dparser) sequence(depth int) nodeInfo {
	info := nodeInfo{product: 1}
	for p.err == nil && p.i < len(p.r) {
		c := p.r[p.i]
		if c == '|' || (c == ')' && depth > 0) {
			break
		}
		if c == '$' && depth == 0 && p.i == len(p.r)-1 {
			p.i++
			break
		}
		pi := p.piece(depth)
		info.unbounded = info.unbounded || pi.unbounded
		if pi.product > info.product {
			info.product = pi.product
		}
	}
	return info
}

func (p *dparser) piece(depth int) nodeInfo {
	c := p.r[p.i]
	var info nodeInfo
	isGroup := false
	switch {
	case c == '(':
		isGroup = true
		info = p.group(depth)
	case c == '[':
		info = nodeInfo{product: 1}
		p.class()
	case c == '\\':
		info = nodeInfo{product: 1}
		if p.i+1 >= len(p.r) || !contains(escapeOK, p.r[p.i+1]) {
			p.fail("illegal escape")
			return info
		}
		p.i += 2
	case c == '.':
		info = nodeInfo{product: 1}
		p.i++
	case c == '^' || c == '$':
		p.fail("%q is allowed only as the first or last character of the pattern", string(c))
	case c == ')' || c == '|' || c == '*' || c == '+' || c == '?' || c == '{' || c == '}' || c == ']':
		p.fail("unexpected metacharacter %q (escape it or add an atom before the quantifier)", string(c))
	case badLiteral(c):
		p.fail("illegal literal U+%04X", c)
	default:
		info = nodeInfo{product: 1}
		p.i++
	}
	if p.err != nil {
		return info
	}
	// quantifier
	if p.i >= len(p.r) {
		return info
	}
	q := p.r[p.i]
	repeats := false // quantifier of the kinds that make a group "repeated"
	unb := false
	upper := 1
	counted := false
	switch q {
	case '*', '+':
		p.i++
		repeats, unb = true, true
	case '?':
		p.i++
	case '{':
		qstart := p.i
		_, m, open := p.counted()
		if p.err != nil {
			return info
		}
		ranged := strings.ContainsRune(string(p.r[qstart:p.i]), ',')
		counted = true
		switch {
		case open:
			repeats, unb = true, true
		case m > 1 && ranged:
			// {n,m} with m > 1. A fixed count {n} does not make a group
			// "repeated" (6.2 rule 2), as in the Go validator and the Kotlin engine.
			repeats = true
			upper = m
		default:
			// An upper bound below 1 ({0}, {0,0}) counts as 1 in the product (rule 3).
			upper = max(m, 1)
		}
	default:
		return info
	}
	if p.i < len(p.r) && p.r[p.i] == '?' {
		p.i++
	}
	if isGroup && repeats && info.unbounded {
		p.fail("unbounded quantifier inside a repeated group (catastrophic backtracking)")
		return info
	}
	info.unbounded = info.unbounded || unb
	if counted && !unb {
		info.product *= upper
	}
	return info
}

func (p *dparser) counted() (n, m int, open bool) {
	p.i++ // {
	n, ok := p.number()
	if !ok {
		p.fail("bad counted quantifier")
		return
	}
	m = n
	if p.i < len(p.r) && p.r[p.i] == ',' {
		p.i++
		if p.i < len(p.r) && p.r[p.i] == '}' {
			open = true
		} else {
			m, ok = p.number()
			if !ok {
				p.fail("bad counted quantifier")
				return
			}
		}
	}
	if p.i >= len(p.r) || p.r[p.i] != '}' {
		p.fail("unterminated counted quantifier")
		return
	}
	p.i++
	if n > 100 || m > 100 || n > m {
		p.fail("counted quantifier bounds must satisfy 0 <= n <= m <= 100")
	}
	return
}

func (p *dparser) number() (int, bool) {
	start := p.i
	for p.i < len(p.r) && p.r[p.i] >= '0' && p.r[p.i] <= '9' {
		p.i++
	}
	if start == p.i {
		return 0, false
	}
	s := string(p.r[start:p.i])
	if len(s) > 1 && s[0] == '0' {
		p.fail("leading zero in quantifier")
		return 0, false
	}
	v, err := strconv.Atoi(s)
	if err != nil || v > 1000000 {
		p.fail("quantifier number too large")
		return 0, false
	}
	return v, true
}

func (p *dparser) group(depth int) nodeInfo {
	rest := string(p.r[p.i:])
	switch {
	case len(rest) >= 3 && rest[:3] == "(?:":
		p.i += 3
	case len(rest) >= 3 && rest[:3] == "(?<":
		p.i += 3
		start := p.i
		for p.i < len(p.r) && p.r[p.i] != '>' {
			p.i++
		}
		if p.i >= len(p.r) {
			p.fail("unterminated group name")
			return nodeInfo{}
		}
		name := string(p.r[start:p.i])
		p.i++
		if !groupNameRe.MatchString(name) {
			p.fail("group name %q must match ^[a-z][a-zA-Z0-9]{0,31}$ (lookbehind and other (?< forms are forbidden)", name)
			return nodeInfo{}
		}
		if p.names[name] {
			p.fail("duplicate group name %q", name)
			return nodeInfo{}
		}
		p.names[name] = true
	case len(rest) >= 2 && rest[:2] == "(?":
		p.fail("group construct %q is forbidden", rest[:min(len(rest), 3)])
		return nodeInfo{}
	default:
		p.fail("unnamed capturing group is forbidden")
		return nodeInfo{}
	}
	info := p.alternation(depth + 1)
	if p.err != nil {
		return info
	}
	if p.i >= len(p.r) || p.r[p.i] != ')' {
		p.fail("unterminated group")
		return info
	}
	p.i++
	return info
}

func (p *dparser) classChar() (rune, bool) {
	c := p.r[p.i]
	if c == '\\' {
		if p.i+1 >= len(p.r) || !contains(classEscapeOK, p.r[p.i+1]) {
			p.fail("illegal escape in class")
			return 0, false
		}
		v := p.r[p.i+1]
		p.i += 2
		return v, true
	}
	if contains("[]-^&{}", c) || badLiteral(c) {
		p.fail("character %q must be escaped or is illegal inside a class", string(c))
		return 0, false
	}
	p.i++
	return c, true
}

func (p *dparser) class() {
	p.i++ // [
	if p.i < len(p.r) && p.r[p.i] == '^' {
		p.i++
	}
	items := 0
	for p.i < len(p.r) && p.r[p.i] != ']' {
		lo, ok := p.classChar()
		if !ok {
			return
		}
		items++
		if p.i+1 < len(p.r) && p.r[p.i] == '-' && p.r[p.i+1] != ']' {
			p.i++
			hi, ok := p.classChar()
			if !ok {
				return
			}
			if lo > hi {
				p.fail("class range out of order")
				return
			}
		}
	}
	if p.i >= len(p.r) {
		p.fail("unterminated class")
		return
	}
	if items == 0 {
		p.fail("empty class")
		return
	}
	p.i++
}

func contains(set string, r rune) bool {
	for _, c := range set {
		if c == r {
			return true
		}
	}
	return false
}
