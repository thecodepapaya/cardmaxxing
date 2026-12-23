package engine

import (
	"fmt"
	"strconv"
)

// Regex dialect of template-format.md section 6: the grammar of 6.1 and the
// static rules 6.2.1 to 6.2.3. A recursive-descent parser over code points.

const (
	maxCount        = 100
	maxCountProduct = 1000
)

// isW reports whether r is in the whitespace set W of section 5.2.
func isW(r rune) bool {
	switch {
	case r >= 0x09 && r <= 0x0D, r == 0x20, r == 0x85, r == 0xA0, r == 0x1680,
		r >= 0x2000 && r <= 0x200A, r == 0x2028, r == 0x2029, r == 0x202F, r == 0x205F, r == 0x3000:
		return true
	}
	return false
}

func isControl(r rune) bool { return r <= 0x1F || r == 0x7F }

const (
	metaChars       = `.^$|?*+()[]{}\`
	escapableOut    = `.^$|?*+()[]{}\-/`
	classForbidden  = `[]\-^&{}`
	escapableInside = `[]\-^&{}.$|?*+()/`
)

func runeIn(r rune, set string) bool {
	for _, c := range set {
		if c == r {
			return true
		}
	}
	return false
}

type dialectParser struct {
	src   []rune
	pos   int
	names map[string]bool
	order []string
}

// nodeInfo summarises a parsed sub-pattern for rules 6.2.2 and 6.2.3.
type nodeInfo struct {
	unbounded  bool // contains *, + or {n,} at any depth
	maxProduct int  // largest product of counted upper bounds along any nesting path
}

type dialectError struct{ msg string }

func (e *dialectError) Error() string { return e.msg }

func (p *dialectParser) fail(format string, a ...any) {
	panic(&dialectError{fmt.Sprintf("at code point %d: ", p.pos) + fmt.Sprintf(format, a...)})
}

func (p *dialectParser) peek() (rune, bool) {
	if p.pos >= len(p.src) {
		return 0, false
	}
	return p.src[p.pos], true
}

func (p *dialectParser) atFinalDollar() bool {
	return p.pos == len(p.src)-1 && p.src[p.pos] == '$'
}

// checkDialect parses pattern against the grammar and returns the named
// groups in order of appearance, or an error describing the first violation.
func checkDialect(pattern string) (names []string, err error) {
	p := &dialectParser{src: []rune(pattern), names: map[string]bool{}}
	defer func() {
		if r := recover(); r != nil {
			de, ok := r.(*dialectError)
			if !ok {
				panic(r)
			}
			names, err = nil, de
		}
	}()
	if r, ok := p.peek(); ok && r == '^' {
		p.pos++
	}
	p.alternation(0)
	if p.atFinalDollar() {
		p.pos++
	}
	if p.pos != len(p.src) {
		r := p.src[p.pos]
		switch r {
		case ')':
			p.fail("unbalanced )")
		case '$':
			p.fail("$ is allowed only as the last character")
		default:
			p.fail("unexpected %q", r)
		}
	}
	return p.order, nil
}

func (p *dialectParser) alternation(depth int) nodeInfo {
	info := p.sequence(depth)
	for {
		r, ok := p.peek()
		if !ok || r != '|' {
			return info
		}
		p.pos++
		next := p.sequence(depth)
		info.unbounded = info.unbounded || next.unbounded
		info.maxProduct = max(info.maxProduct, next.maxProduct)
	}
}

func (p *dialectParser) sequence(depth int) nodeInfo {
	info := nodeInfo{maxProduct: 1}
	for {
		r, ok := p.peek()
		if !ok || r == '|' || r == ')' || p.atFinalDollar() {
			return info
		}
		piece := p.piece(depth)
		info.unbounded = info.unbounded || piece.unbounded
		info.maxProduct = max(info.maxProduct, piece.maxProduct)
	}
}

type quant struct {
	present   bool
	unbounded bool // *, + or {n,}
	repeats   bool // may repeat more than once: *, +, {n,}, {n,m} with m > 1
	counted   bool
	upper     int // upper bound of a counted quantifier
}

func (p *dialectParser) piece(depth int) nodeInfo {
	inner, isGroup := p.atom(depth)
	q := p.quantifier()
	if !q.present {
		return inner
	}
	if isGroup && q.repeats && inner.unbounded {
		p.fail("unbounded quantifier inside a repeated group")
	}
	info := inner
	if q.unbounded {
		info.unbounded = true
	}
	if q.counted {
		info.maxProduct = inner.maxProduct * q.upper
		if info.maxProduct > maxCountProduct {
			p.fail("nested counted quantifiers exceed %d repetitions", maxCountProduct)
		}
	}
	return info
}

func (p *dialectParser) atom(depth int) (nodeInfo, bool) {
	r, _ := p.peek()
	switch r {
	case '(':
		return p.group(depth), true
	case '[':
		p.class()
		return nodeInfo{maxProduct: 1}, false
	case '\\':
		p.pos++
		e, ok := p.peek()
		if !ok {
			p.fail("trailing backslash")
		}
		if !runeIn(e, escapableOut) {
			p.fail("escape \\%c is not allowed", e)
		}
		p.pos++
		return nodeInfo{maxProduct: 1}, false
	case '.':
		p.pos++
		return nodeInfo{maxProduct: 1}, false
	}
	switch {
	case r == '^':
		p.fail("^ is allowed only as the first character")
	case r == '$':
		p.fail("$ is allowed only as the last character")
	case r == '{' || r == '}':
		p.fail("literal braces must be escaped")
	case runeIn(r, metaChars):
		p.fail("unexpected %q", r)
	case isControl(r) || (isW(r) && r != ' '):
		p.fail("control or whitespace character U+%04X", r)
	}
	p.pos++
	return nodeInfo{maxProduct: 1}, false
}

func (p *dialectParser) group(depth int) nodeInfo {
	p.pos++ // (
	r, ok := p.peek()
	if !ok || r != '?' {
		p.fail("unnamed capturing group; use (?:...)")
	}
	p.pos++
	r, ok = p.peek()
	switch {
	case ok && r == ':':
		p.pos++
	case ok && r == '<':
		p.pos++
		start := p.pos
		for {
			c, ok := p.peek()
			if !ok {
				p.fail("unterminated group name")
			}
			if c == '>' {
				break
			}
			p.pos++
		}
		name := string(p.src[start:p.pos])
		if !reGroupName.MatchString(name) {
			p.fail("group name %q does not match ^[a-z][a-zA-Z0-9]{0,31}$", name)
		}
		if p.names[name] {
			p.fail("group name %q used twice", name)
		}
		p.names[name] = true
		p.order = append(p.order, name)
		p.pos++ // >
	default:
		p.fail("group construct (?%s is not allowed", string(r))
	}
	info := p.alternation(depth + 1)
	r, ok = p.peek()
	if !ok || r != ')' {
		p.fail("missing )")
	}
	p.pos++
	return info
}

func (p *dialectParser) classChar() rune {
	r, ok := p.peek()
	if !ok {
		p.fail("unterminated class")
	}
	if r == '\\' {
		p.pos++
		e, ok := p.peek()
		if !ok {
			p.fail("trailing backslash")
		}
		if !runeIn(e, escapableInside) {
			p.fail("escape \\%c is not allowed in a class", e)
		}
		p.pos++
		return e
	}
	if runeIn(r, classForbidden) {
		p.fail("%q must be escaped inside a class", r)
	}
	if isControl(r) || (isW(r) && r != ' ') {
		p.fail("control or whitespace character U+%04X in class", r)
	}
	p.pos++
	return r
}

func (p *dialectParser) class() {
	p.pos++ // [
	if r, ok := p.peek(); ok && r == '^' {
		p.pos++
	}
	items := 0
	for {
		r, ok := p.peek()
		if !ok {
			p.fail("unterminated class")
		}
		if r == ']' {
			if items == 0 {
				p.fail("empty class")
			}
			p.pos++
			return
		}
		lo := p.classChar()
		if r, ok := p.peek(); ok && r == '-' {
			p.pos++
			hi := p.classChar()
			if hi < lo {
				p.fail("class range out of order")
			}
		}
		items++
	}
}

func (p *dialectParser) number() int {
	start := p.pos
	for {
		r, ok := p.peek()
		if !ok || r < '0' || r > '9' {
			break
		}
		p.pos++
	}
	s := string(p.src[start:p.pos])
	if s == "" {
		p.fail("expected a number in a counted quantifier")
	}
	if len(s) > 1 && s[0] == '0' {
		p.fail("leading zero in a counted quantifier")
	}
	n, err := strconv.Atoi(s)
	if err != nil || n > maxCount {
		p.fail("counted quantifier bound above %d", maxCount)
	}
	return n
}

func (p *dialectParser) expect(r rune) {
	c, ok := p.peek()
	if !ok || c != r {
		p.fail("expected %q", r)
	}
	p.pos++
}

func (p *dialectParser) quantifier() quant {
	r, ok := p.peek()
	if !ok {
		return quant{}
	}
	var q quant
	switch r {
	case '*', '+':
		p.pos++
		q = quant{present: true, unbounded: true, repeats: true}
	case '?':
		p.pos++
		q = quant{present: true}
	case '{':
		p.pos++
		n := p.number()
		c, ok := p.peek()
		switch {
		case ok && c == '}':
			p.pos++
			q = quant{present: true, counted: true, upper: n, repeats: n > 1}
		case ok && c == ',':
			p.pos++
			if c2, ok := p.peek(); ok && c2 == '}' {
				p.pos++
				q = quant{present: true, unbounded: true, repeats: true}
			} else {
				m := p.number()
				if m < n {
					p.fail("counted quantifier {%d,%d} has m < n", n, m)
				}
				p.expect('}')
				q = quant{present: true, counted: true, upper: m, repeats: m > 1}
			}
		default:
			p.fail("malformed counted quantifier")
		}
	default:
		return quant{}
	}
	if c, ok := p.peek(); ok && c == '?' {
		p.pos++ // lazy
	}
	return q
}
