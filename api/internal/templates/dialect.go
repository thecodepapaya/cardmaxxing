package templates

import (
	"fmt"
	"regexp"
	"strings"
	"unicode/utf8"
)

// This file checks a pattern against the regex dialect of
// template-format.md section 6.1 and the static rules of 6.2.

var groupNameRe = regexp.MustCompile(`^[a-z][a-zA-Z0-9]{0,31}$`)

// isW reports whether r is in the whitespace set W of section 5.2.
func isW(r rune) bool {
	switch {
	case r >= 0x09 && r <= 0x0D, r == 0x20, r == 0x85, r == 0xA0, r == 0x1680,
		r >= 0x2000 && r <= 0x200A, r == 0x2028, r == 0x2029, r == 0x202F, r == 0x205F, r == 0x3000:
		return true
	}
	return false
}

type quant struct {
	present   bool
	min, max  int // max < 0 means unbounded
	counted   bool
	ranged    bool // written {n,m}
	unbounded bool
}

type node struct {
	group bool
	name  string
	alts  [][]*node
	q     quant
}

type parser struct {
	r      []rune
	pos    int
	names  []string
	seen   map[string]bool
	endPos int // index of the trailing "$", or len(r)
}

type dialectError string

func (e dialectError) Error() string { return string(e) }

func (p *parser) fail(format string, a ...any) {
	panic(dialectError(fmt.Sprintf(format, a...)))
}

func (p *parser) peek() (rune, bool) {
	if p.pos < len(p.r) {
		return p.r[p.pos], true
	}
	return 0, false
}

const metaChars = ".^$|?*+()[]{}\\"

func isLiteral(r rune) bool {
	if strings.ContainsRune(metaChars, r) {
		return false
	}
	if r < 0x20 || r == 0x7F {
		return false
	}
	if isW(r) && r != ' ' {
		return false
	}
	return true
}

// parseDialect returns the named groups in order of appearance and the parsed
// tree, or an error describing the first violation (rule T02).
func parseDialect(pattern string) (names []string, root *node, err error) {
	defer func() {
		if rec := recover(); rec != nil {
			if de, ok := rec.(dialectError); ok {
				names, root, err = nil, nil, de
				return
			}
			panic(rec)
		}
	}()
	if !utf8.ValidString(pattern) {
		return nil, nil, dialectError("pattern is not valid UTF-8")
	}
	p := &parser{r: []rune(pattern), seen: map[string]bool{}}
	p.endPos = len(p.r)
	if p.pos < len(p.r) && p.r[0] == '^' {
		p.pos++
	}
	if len(p.r) > p.pos && p.r[len(p.r)-1] == '$' && !p.escapedAt(len(p.r)-1) {
		p.endPos = len(p.r) - 1
	}
	root = &node{group: true, alts: p.parseAlt(0)}
	if p.pos != p.endPos {
		p.fail("unexpected %q at %d", p.r[p.pos], p.pos)
	}
	checkStatic(p, root, false, 1)
	return p.names, root, nil
}

// escapedAt reports whether the rune at i is preceded by an odd number of backslashes.
func (p *parser) escapedAt(i int) bool {
	n := 0
	for j := i - 1; j >= 0 && p.r[j] == '\\'; j-- {
		n++
	}
	return n%2 == 1
}

func (p *parser) atEnd() bool { return p.pos >= p.endPos }

func (p *parser) parseAlt(depth int) [][]*node {
	var alts [][]*node
	for {
		alts = append(alts, p.parseSeq(depth))
		if !p.atEnd() && p.r[p.pos] == '|' {
			p.pos++
			continue
		}
		return alts
	}
}

func (p *parser) parseSeq(depth int) []*node {
	var seq []*node
	for !p.atEnd() {
		c := p.r[p.pos]
		if c == '|' || (c == ')' && depth > 0) {
			break
		}
		seq = append(seq, p.parsePiece(depth))
	}
	return seq
}

func (p *parser) parsePiece(depth int) *node {
	n := p.parseAtom(depth)
	n.q = p.parseQuant()
	return n
}

func (p *parser) parseAtom(depth int) *node {
	c := p.r[p.pos]
	switch {
	case c == '(':
		return p.parseGroup(depth)
	case c == '[':
		p.parseClass()
		return &node{}
	case c == '\\':
		p.pos++
		if p.atEnd() {
			p.fail("dangling backslash")
		}
		e := p.r[p.pos]
		if !strings.ContainsRune(`.^$|?*+()[]{}\-/`, e) {
			p.fail("escape \\%c is not allowed", e)
		}
		p.pos++
		return &node{}
	case c == '.':
		p.pos++
		return &node{}
	case isLiteral(c):
		p.pos++
		return &node{}
	}
	p.fail("%q is not allowed here at %d", c, p.pos)
	return nil
}

func (p *parser) hasPrefix(s string) bool {
	rs := []rune(s)
	if p.pos+len(rs) > len(p.r) {
		return false
	}
	for i, r := range rs {
		if p.r[p.pos+i] != r {
			return false
		}
	}
	return true
}

func (p *parser) parseGroup(depth int) *node {
	g := &node{group: true}
	switch {
	case p.hasPrefix("(?:"):
		p.pos += 3
	case p.hasPrefix("(?<"):
		p.pos += 3
		start := p.pos
		for p.pos < len(p.r) && p.r[p.pos] != '>' {
			p.pos++
		}
		if p.pos >= len(p.r) {
			p.fail("unterminated group name")
		}
		name := string(p.r[start:p.pos])
		p.pos++
		if !groupNameRe.MatchString(name) {
			p.fail("group name %q is not allowed", name)
		}
		if p.seen[name] {
			p.fail("group name %q is used twice", name)
		}
		p.seen[name] = true
		p.names = append(p.names, name)
		g.name = name
	default:
		p.fail("only (?: and (?<name> groups are allowed, at %d", p.pos)
	}
	g.alts = p.parseAlt(depth + 1)
	if p.atEnd() || p.r[p.pos] != ')' {
		p.fail("unterminated group")
	}
	p.pos++
	return g
}

func (p *parser) parseClass() {
	p.pos++ // [
	if !p.atEnd() && p.r[p.pos] == '^' {
		p.pos++
	}
	items := 0
	for {
		if p.atEnd() {
			p.fail("unterminated class")
		}
		if p.r[p.pos] == ']' {
			p.pos++
			break
		}
		lo := p.classChar()
		items++
		if !p.atEnd() && p.r[p.pos] == '-' {
			p.pos++
			if p.atEnd() || p.r[p.pos] == ']' {
				p.fail("a - in a class must be escaped or form a range")
			}
			hi := p.classChar()
			if lo > hi {
				p.fail("class range %q-%q is reversed", lo, hi)
			}
		}
	}
	if items == 0 {
		p.fail("empty class")
	}
}

func (p *parser) classChar() rune {
	if p.atEnd() {
		p.fail("unterminated class")
	}
	c := p.r[p.pos]
	if c == '\\' {
		p.pos++
		if p.atEnd() {
			p.fail("dangling backslash")
		}
		e := p.r[p.pos]
		if !strings.ContainsRune(`[]\-^&{}.$|?*+()/`, e) {
			p.fail("escape \\%c is not allowed in a class", e)
		}
		p.pos++
		return e
	}
	if strings.ContainsRune(`[]-^&{}`, c) || c < 0x20 || c == 0x7F || (isW(c) && c != ' ') {
		p.fail("%q must be escaped in a class", c)
	}
	p.pos++
	return c
}

func (p *parser) parseQuant() quant {
	if p.atEnd() {
		return quant{}
	}
	var q quant
	switch p.r[p.pos] {
	case '*':
		q = quant{present: true, min: 0, max: -1, unbounded: true}
		p.pos++
	case '+':
		q = quant{present: true, min: 1, max: -1, unbounded: true}
		p.pos++
	case '?':
		q = quant{present: true, min: 0, max: 1}
		p.pos++
	case '{':
		p.pos++
		n, ok := p.number()
		if !ok {
			p.fail("quantifier needs a lower bound")
		}
		q = quant{present: true, min: n, max: n, counted: true}
		if !p.atEnd() && p.r[p.pos] == ',' {
			p.pos++
			if !p.atEnd() && p.r[p.pos] == '}' {
				q.max, q.unbounded = -1, true
			} else {
				m, ok := p.number()
				if !ok {
					p.fail("bad quantifier upper bound")
				}
				if m < n {
					p.fail("quantifier {%d,%d} is reversed", n, m)
				}
				q.max = m
				q.ranged = true
			}
		}
		if p.atEnd() || p.r[p.pos] != '}' {
			p.fail("unterminated quantifier")
		}
		p.pos++
	default:
		return quant{}
	}
	if !p.atEnd() && p.r[p.pos] == '?' {
		p.pos++
	}
	return q
}

func (p *parser) number() (int, bool) {
	start := p.pos
	n := 0
	for !p.atEnd() && p.r[p.pos] >= '0' && p.r[p.pos] <= '9' {
		n = n*10 + int(p.r[p.pos]-'0')
		if n > 100 {
			p.fail("quantifier bound above 100")
		}
		p.pos++
	}
	if p.pos == start {
		return 0, false
	}
	if p.r[start] == '0' && p.pos-start > 1 {
		p.fail("quantifier bound has a leading zero")
	}
	return n, true
}

// checkStatic applies rules 2 and 3 of section 6.2. insideLoop is true inside
// a group quantified with *, +, {n,} or {n,m} (m > 1); product is the product
// of the upper bounds of the enclosing counted quantifiers.
func checkStatic(p *parser, n *node, insideLoop bool, product int) {
	if n.q.present && n.q.unbounded && insideLoop {
		p.fail("unbounded quantifier inside a repeated group")
	}
	if n.q.counted && n.q.max > 1 {
		product *= n.q.max
		if product > 1000 {
			p.fail("nested counted quantifiers multiply to more than 1000")
		}
	}
	if !n.group {
		return
	}
	loop := insideLoop
	if n.q.present && (n.q.unbounded || (n.q.ranged && n.q.max > 1)) {
		loop = true
	}
	for _, alt := range n.alts {
		for _, c := range alt {
			checkStatic(p, c, loop, product)
		}
	}
}
