package tpl

import (
	"regexp"
	"strings"
)

var (
	senderPrefix = regexp.MustCompile(`^[A-Z0-9]{2}-(.+)$`)
	senderSuffix = regexp.MustCompile(`^(.+)-[A-Z]$`)
	senderValid  = regexp.MustCompile(`^[A-Z0-9]{2,20}$`)
)

// NormaliseSender implements template-format.md 5.1: any single suffix letter
// is dropped as the category, then inner hyphens. ok is false when the sender
// is invalid.
func NormaliseSender(raw string) (string, bool) {
	s := strings.Trim(raw, " \t")
	s = asciiUpper(s)
	if m := senderPrefix.FindStringSubmatch(s); m != nil {
		s = m[1]
	}
	if m := senderSuffix.FindStringSubmatch(s); m != nil {
		s = m[1]
	}
	s = strings.ReplaceAll(s, "-", "") // step 4: inner hyphens
	if !senderValid.MatchString(s) {
		return "", false
	}
	return s, true
}

func asciiUpper(s string) string {
	b := []byte(s)
	for i, c := range b {
		if c >= 'a' && c <= 'z' {
			b[i] = c - 'a' + 'A'
		}
	}
	return string(b)
}

// IsW reports whether r is in the whitespace set W of template-format.md 5.2.
func IsW(r rune) bool {
	switch {
	case r >= 0x09 && r <= 0x0D, r == 0x20, r == 0x85, r == 0xA0, r == 0x1680,
		r >= 0x2000 && r <= 0x200A, r == 0x2028, r == 0x2029, r == 0x202F, r == 0x205F, r == 0x3000:
		return true
	}
	return false
}

// CanonicalText implements template-format.md 5.2.
func CanonicalText(body string) string {
	var sb strings.Builder
	inRun := false
	for _, r := range body {
		if IsW(r) {
			if !inRun {
				sb.WriteByte(' ')
				inRun = true
			}
			continue
		}
		inRun = false
		sb.WriteRune(r)
	}
	s := sb.String()
	s = strings.TrimPrefix(s, " ")
	s = strings.TrimSuffix(s, " ")
	return s
}
