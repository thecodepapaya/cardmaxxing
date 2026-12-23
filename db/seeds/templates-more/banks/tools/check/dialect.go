package main

// Static checks of the regex dialect, template-format.md section 6.1 and 6.2
// (rule T02), plus the placeholder rule T09.

import (
	"fmt"
	"regexp"
	"strings"
)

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

func isControl(r rune) bool { return r <= 0x1F || r == 0x7F }

type dialectParser struct {
	src   []rune
	pos   int
	names []string
}

// info describes a parsed sub-expression for the nesting rules of 6.2.
type info struct {
	unbounded bool // contains *, + or {n,} at any depth
	maxProd   int  // largest product of nested counted upper bounds (1 if none)
}

func validateDialect(pattern string) (names []string, err error) {
	rs := []rune(pattern)
	if len(rs) == 0 {
		return nil, fmt.Errorf("empty pattern")
	}
	start, end := 0, len(rs)
	if rs[0] == '^' {
		start = 1
	}
	if end > start && rs[end-1] == '$' {
		// A trailing $ is the anchor unless it is escaped by an odd run of backslashes.
		bs := 0
		for i := end - 2; i >= start && rs[i] == '\\'; i-- {
			bs++
		}
		if bs%2 == 0 {
			end--
		}
	}
	p := &dialectParser{src: rs[start:end]}
	if _, err := p.alternation(0); err != nil {
		return nil, err
	}
	if p.pos != len(p.src) {
		return nil, fmt.Errorf("unexpected %q at %d", p.src[p.pos], p.pos+start)
	}
	return p.names, nil
}

func (p *dialectParser) peek() (rune, bool) {
	if p.pos >= len(p.src) {
		return 0, false
	}
	return p.src[p.pos], true
}

func (p *dialectParser) alternation(depth int) (info, error) {
	out := info{maxProd: 1}
	for {
		in, err := p.sequence(depth)
		if err != nil {
			return out, err
		}
		out.unbounded = out.unbounded || in.unbounded
		if in.maxProd > out.maxProd {
			out.maxProd = in.maxProd
		}
		r, ok := p.peek()
		if !ok || r != '|' {
			return out, nil
		}
		p.pos++
	}
}

func (p *dialectParser) sequence(depth int) (info, error) {
	out := info{maxProd: 1}
	for {
		r, ok := p.peek()
		if !ok || r == '|' || r == ')' {
			return out, nil
		}
		in, err := p.piece(depth)
		if err != nil {
			return out, err
		}
		out.unbounded = out.unbounded || in.unbounded
		if in.maxProd > out.maxProd {
			out.maxProd = in.maxProd
		}
	}
}

const metachars = ".^$|?*+()[]{}\\"

func (p *dialectParser) piece(depth int) (info, error) {
	atom, isGroup, err := p.atom(depth)
	if err != nil {
		return atom, err
	}
	q, ok, err := p.quantifier()
	if err != nil || !ok {
		return atom, err
	}
	out := atom
	switch {
	case q.unbounded:
		if isGroup && atom.unbounded {
			return out, fmt.Errorf("unbounded quantifier inside a group quantified with an unbounded quantifier")
		}
		out.unbounded = true
	case q.counted:
		if isGroup && q.max > 1 && atom.unbounded {
			return out, fmt.Errorf("unbounded quantifier inside a group quantified with {n,m}")
		}
		prod := q.max * atom.maxProd
		if prod > 1000 {
			return out, fmt.Errorf("nested counted quantifiers exceed 1000")
		}
		out.maxProd = prod
	}
	return out, nil
}

type quant struct {
	unbounded bool // * + {n,}
	counted   bool // {n} {n,m}
	max       int
}

func (p *dialectParser) quantifier() (quant, bool, error) {
	r, ok := p.peek()
	if !ok {
		return quant{}, false, nil
	}
	var q quant
	switch r {
	case '*', '+':
		p.pos++
		q.unbounded = true
	case '?':
		p.pos++
	case '{':
		p.pos++
		n, err := p.number()
		if err != nil {
			return q, false, err
		}
		r, ok := p.peek()
		if !ok {
			return q, false, fmt.Errorf("unterminated counted quantifier")
		}
		switch r {
		case '}':
			p.pos++
			q.counted, q.max = true, n
		case ',':
			p.pos++
			if r2, ok := p.peek(); ok && r2 == '}' {
				p.pos++
				q.unbounded = true
			} else {
				m, err := p.number()
				if err != nil {
					return q, false, err
				}
				if m < n {
					return q, false, fmt.Errorf("counted quantifier with m < n")
				}
				if r3, ok := p.peek(); !ok || r3 != '}' {
					return q, false, fmt.Errorf("unterminated counted quantifier")
				}
				p.pos++
				q.counted, q.max = true, m
			}
		default:
			return q, false, fmt.Errorf("bad counted quantifier")
		}
	default:
		return quant{}, false, nil
	}
	if r, ok := p.peek(); ok && r == '?' {
		p.pos++
	}
	return q, true, nil
}

func (p *dialectParser) number() (int, error) {
	start := p.pos
	for p.pos < len(p.src) && p.src[p.pos] >= '0' && p.src[p.pos] <= '9' {
		p.pos++
	}
	s := string(p.src[start:p.pos])
	if s == "" {
		return 0, fmt.Errorf("missing number in counted quantifier")
	}
	if len(s) > 1 && s[0] == '0' {
		return 0, fmt.Errorf("leading zero in counted quantifier")
	}
	n := 0
	for _, c := range s {
		n = n*10 + int(c-'0')
		if n > 100 {
			return 0, fmt.Errorf("counted quantifier bound over 100")
		}
	}
	return n, nil
}

func (p *dialectParser) atom(depth int) (info, bool, error) {
	r, ok := p.peek()
	if !ok {
		return info{}, false, fmt.Errorf("missing atom")
	}
	base := info{maxProd: 1}
	switch r {
	case '.':
		p.pos++
		return base, false, nil
	case '\\':
		p.pos++
		e, ok := p.peek()
		if !ok || !strings.ContainsRune(".^$|?*+()[]{}\\-/", e) {
			return base, false, fmt.Errorf("escape \\%c not allowed", e)
		}
		p.pos++
		return base, false, nil
	case '[':
		return base, false, p.class()
	case '(':
		p.pos++
		if !p.consume("?") {
			return base, false, fmt.Errorf("unnamed capturing group")
		}
		if p.consume(":") {
		} else if p.consume("<") {
			start := p.pos
			for p.pos < len(p.src) && p.src[p.pos] != '>' {
				p.pos++
			}
			if p.pos >= len(p.src) {
				return base, false, fmt.Errorf("unterminated group name")
			}
			name := string(p.src[start:p.pos])
			p.pos++
			if !groupNameRe.MatchString(name) {
				return base, false, fmt.Errorf("bad group name %q", name)
			}
			for _, n := range p.names {
				if n == name {
					return base, false, fmt.Errorf("duplicate group name %q", name)
				}
			}
			p.names = append(p.names, name)
		} else {
			return base, false, fmt.Errorf("group kind not allowed")
		}
		in, err := p.alternation(depth + 1)
		if err != nil {
			return in, true, err
		}
		if !p.consume(")") {
			return in, true, fmt.Errorf("unterminated group")
		}
		return in, true, nil
	}
	if strings.ContainsRune(metachars, r) || isControl(r) || (isW(r) && r != ' ') {
		return base, false, fmt.Errorf("literal %q not allowed", r)
	}
	p.pos++
	return base, false, nil
}

func (p *dialectParser) consume(s string) bool {
	rs := []rune(s)
	if p.pos+len(rs) > len(p.src) {
		return false
	}
	for i, r := range rs {
		if p.src[p.pos+i] != r {
			return false
		}
	}
	p.pos += len(rs)
	return true
}

func (p *dialectParser) classChar() (rune, error) {
	r, ok := p.peek()
	if !ok {
		return 0, fmt.Errorf("unterminated class")
	}
	if r == '\\' {
		p.pos++
		e, ok := p.peek()
		if !ok || !strings.ContainsRune("[]\\-^&{}.$|?*+()/", e) {
			return 0, fmt.Errorf("class escape \\%c not allowed", e)
		}
		p.pos++
		return e, nil
	}
	if strings.ContainsRune("[]\\-^&{}", r) || isControl(r) || (isW(r) && r != ' ') {
		return 0, fmt.Errorf("class char %q must be escaped or is not allowed", r)
	}
	p.pos++
	return r, nil
}

func (p *dialectParser) class() error {
	p.pos++ // [
	p.consume("^")
	items := 0
	for {
		r, ok := p.peek()
		if !ok {
			return fmt.Errorf("unterminated class")
		}
		if r == ']' {
			if items == 0 {
				return fmt.Errorf("empty class")
			}
			p.pos++
			return nil
		}
		lo, err := p.classChar()
		if err != nil {
			return err
		}
		if r, ok := p.peek(); ok && r == '-' {
			p.pos++
			hi, err := p.classChar()
			if err != nil {
				return err
			}
			if hi < lo {
				return fmt.Errorf("class range out of order")
			}
		}
		items++
	}
}

var placeholderNames = []string{"AMT", "BAL", "CARD4", "ACCT", "REF", "DATE", "TIME", "NAME", "VPA", "MERCHANT", "NUM", "PHONE", "EMAIL", "URL"}

// containsPlaceholder implements rule T09.
func containsPlaceholder(pattern string) bool {
	s := strings.ReplaceAll(pattern, "\\", "")
	for _, n := range placeholderNames {
		if strings.Contains(s, "{"+n+"}") || strings.Contains(s, "{"+n+":") {
			return true
		}
	}
	return false
}
