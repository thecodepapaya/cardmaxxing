package main

import (
	"os"
	"path/filepath"
	"regexp"
	"strings"
)

// PII scan: fixtures and seeds must hold synthetic data only.

var (
	cardRe  = regexp.MustCompile(`(?:^|[^0-9A-Za-z.])([0-9]{4}[ -]?[0-9]{4}[ -]?[0-9]{4}[ -]?[0-9]{4})(?:$|[^0-9A-Za-z])`)
	phoneRe = regexp.MustCompile(`(?:^|[^0-9A-Za-z.])((?:\+91[ -]?|91[ -]?|0)?[6-9][0-9]{9})(?:$|[^0-9A-Za-z])`)
	intlRe  = regexp.MustCompile(`(?:^|[^0-9A-Za-z.])(\+[1-9][0-9]{9,13})(?:$|[^0-9A-Za-z])`)
	emailRe = regexp.MustCompile(`[A-Za-z0-9._%+\-]+@([A-Za-z0-9\-]+(?:\.[A-Za-z0-9\-]+)*\.[A-Za-z]{2,})`)
	// Reserved synthetic mobile range: first digit, then four zeros (9000000000, 9000012345).
	fakePhoneRe = regexp.MustCompile(`^[6-9]0{4}[0-9]{5}$`)
)

func luhn(digits string) bool {
	sum, alt := 0, false
	for i := len(digits) - 1; i >= 0; i-- {
		d := int(digits[i] - '0')
		if alt {
			d *= 2
			if d > 9 {
				d -= 9
			}
		}
		sum += d
		alt = !alt
	}
	return sum%10 == 0
}

func allowedEmailDomain(d string) bool {
	d = strings.ToLower(d)
	for _, s := range []string{"example.com", "example.org", "example.net"} {
		if d == s || strings.HasSuffix(d, "."+s) {
			return true
		}
	}
	for _, tld := range []string{".invalid", ".test", ".example", ".localhost"} {
		if strings.HasSuffix(d, tld) {
			return true
		}
	}
	return false
}

// ScanPII returns one finding per suspicious value. The value is masked so the report
// itself does not spread it.
func ScanPII(text string) []string {
	var out []string
	for _, m := range cardRe.FindAllStringSubmatch(text, -1) {
		digits := strings.NewReplacer(" ", "", "-", "").Replace(m[1])
		if luhn(digits) {
			out = append(out, "16-digit number passing the Luhn check (looks like a real card number): "+mask(digits))
		}
	}
	for _, m := range phoneRe.FindAllStringSubmatch(text, -1) {
		d := digitsOnly(m[1])
		d = d[len(d)-10:]
		if !fakePhoneRe.MatchString(d) {
			out = append(out, "phone number: "+mask(d))
		}
	}
	for _, m := range intlRe.FindAllStringSubmatch(text, -1) {
		d := digitsOnly(m[1])
		if strings.HasPrefix(d, "91") && len(d) == 12 && fakePhoneRe.MatchString(d[2:]) {
			continue
		}
		out = append(out, "international phone number: "+mask(d))
	}
	for _, m := range emailRe.FindAllStringSubmatch(text, -1) {
		if !allowedEmailDomain(m[1]) {
			out = append(out, "email address at non-reserved domain "+m[1])
		}
	}
	return out
}

func digitsOnly(s string) string {
	var sb strings.Builder
	for _, r := range s {
		if r >= '0' && r <= '9' {
			sb.WriteRune(r)
		}
	}
	return sb.String()
}

func mask(d string) string {
	if len(d) <= 4 {
		return strings.Repeat("*", len(d))
	}
	return strings.Repeat("*", len(d)-4) + d[len(d)-4:]
}

var textExts = map[string]bool{".json": true, ".sql": true, ".csv": true, ".txt": true, ".yaml": true, ".yml": true, ".md": true, ".tsv": true}

// CheckPII scans fixture and seed directories.
func CheckPII(rep *Report, root string) {
	dirs := []string{templateFixtures, catalogFixtures, benefitsFixtures, seedsDir}
	for _, d := range dirs {
		dir := filepath.Join(root, d)
		if !dirExists(dir) {
			rep.Note("%s not found, PII scan skipped for it", d)
			continue
		}
		filepath.WalkDir(dir, func(p string, e os.DirEntry, err error) error {
			if err != nil || e.IsDir() || !textExts[strings.ToLower(filepath.Ext(p))] {
				return nil
			}
			b, rerr := os.ReadFile(p)
			if rerr != nil {
				rep.Fail("pii", rel(root, p), "%v", rerr)
				return nil
			}
			finds := ScanPII(string(b))
			for _, f := range finds {
				rep.Fail("pii", rel(root, p), "%s", f)
			}
			if len(finds) == 0 {
				rep.Pass()
			}
			return nil
		})
	}
}
