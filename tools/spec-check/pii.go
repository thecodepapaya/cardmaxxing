package main

import (
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
)

// PII scan: fixtures and seeds must hold synthetic data only.

var (
	// A run of digit groups joined by single spaces, dashes or dots.
	digitRunRe = regexp.MustCompile(`[0-9]+(?:[ .\-][0-9]+)*`)
	emailRe    = regexp.MustCompile(`[A-Za-z0-9._%+\-]+@([A-Za-z0-9\-]+(?:\.[A-Za-z0-9\-]+)*\.[A-Za-z]{2,})`)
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

// UPI payment-app handles. In bank SMS a VPA is often glued to the next word
// ("to VPA shop01@ybl.Ref No ..."), which reads like an email address whose domain
// starts with the handle. Such a match is a VPA, not an email.
var upiHandles = map[string]bool{
	"ybl": true, "ibl": true, "axl": true, "okaxis": true, "okicici": true, "oksbi": true,
	"okhdfcbank": true, "paytm": true, "ptyes": true, "ptaxis": true, "pthdfc": true,
	"ptsbi": true, "upi": true, "apl": true, "yapl": true, "rapl": true, "icici": true,
	"axisbank": true, "hdfcbank": true, "sbi": true, "kotak": true, "fam": true,
	"jupiteraxis": true, "slc": true, "waicici": true, "wahdfcbank": true, "naviaxis": true,
}

func upiVPA(domain string) bool {
	first, rest, _ := strings.Cut(domain, ".")
	if !upiHandles[strings.ToLower(first)] {
		return false
	}
	// A real email domain ends in a lower-case TLD; a VPA glued to a sentence
	// word ("ybl.Ref", "ybl.Avl") does not.
	tld := rest[strings.LastIndex(rest, ".")+1:]
	return tld != strings.ToLower(tld)
}

// classifyDigits reports what a digit string (separators removed) looks like.
func classifyDigits(d string, plus, sep bool) string {
	switch {
	case len(d) == 16 && luhn(d):
		return "16-digit number passing the Luhn check (looks like a real card number): " + mask(d)
	case len(d) == 10 && d[0] >= '6' && d[0] <= '9' && !fakePhoneRe.MatchString(d):
		return "phone number: " + mask(d)
	case len(d) == 11 && d[0] == '0' && d[1] >= '6' && d[1] <= '9' && !fakePhoneRe.MatchString(d[1:]):
		return "phone number: " + mask(d)
	case len(d) == 12 && strings.HasPrefix(d, "91") && d[2] >= '6' && d[2] <= '9' && (plus || sep) && !fakePhoneRe.MatchString(d[2:]):
		return "phone number: " + mask(d)
	case plus && len(d) >= 10 && len(d) <= 15:
		if strings.HasPrefix(d, "91") && len(d) == 12 && fakePhoneRe.MatchString(d[2:]) {
			return ""
		}
		return "international phone number: " + mask(d)
	}
	return ""
}

func isAlnum(b byte) bool {
	return b >= '0' && b <= '9' || b >= 'a' && b <= 'z' || b >= 'A' && b <= 'Z'
}

// ScanPII returns one finding per suspicious value. The value is masked so the report
// itself does not spread it. Spaces, dashes and dots inside a digit run are ignored.
func ScanPII(text string) []string {
	var out []string
	for _, loc := range digitRunRe.FindAllStringIndex(text, -1) {
		start, end := loc[0], loc[1]
		if start > 0 && isAlnum(text[start-1]) || end < len(text) && isAlnum(text[end]) {
			continue
		}
		run := text[start:end]
		plus := start > 0 && text[start-1] == '+'
		if f := classifyDigits(digitsOnly(run), plus, len(run) != len(digitsOnly(run))); f != "" {
			out = append(out, f)
			continue
		}
		// "91 98765 43210"-style runs are handled above; otherwise look at each group alone
		// so that two unrelated numbers separated by one space are not merged.
		groups := regexp.MustCompile(`[ .\-]`).Split(run, -1)
		if len(groups) > 1 {
			for _, g := range groups {
				if f := classifyDigits(g, false, false); f != "" {
					out = append(out, f)
				}
			}
		}
	}
	for _, m := range emailRe.FindAllStringSubmatch(text, -1) {
		if upiVPA(m[1]) {
			continue
		}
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

// The data pack's hashes hold digit runs that look like phone numbers.
var sha256Re = regexp.MustCompile(`\b[0-9a-f]{64}\b`)

// The two parts `scraper pack-refresh` takes from production that quote banks' own published
// pages: a helpline or a lounge desk there is a published fact, so phone numbers alone are not
// reported in these files. Every other finding still is.
var publishedPhoneFiles = map[string]bool{
	"data/pack/catalog.json": true,
	"data/pack/lounges.json": true,
}

func isPhoneFinding(f string) bool {
	return strings.HasPrefix(f, "phone number: ") || strings.HasPrefix(f, "international phone number: ")
}

// CheckPII scans fixture, seed and data pack directories.
func CheckPII(rep *Report, root string) {
	dirs := []string{templateFixtures, catalogFixtures, benefitsFixtures, scrubFixtures, seedsDir, packFixtureDir, "data"}
	for _, d := range dirs {
		dir := filepath.Join(root, d)
		if !dirExists(dir) {
			rep.Note("%s not found, PII scan skipped for it", d)
			continue
		}
		// The callback never returns an error (read failures are reported as findings), so WalkDir cannot fail.
		_ = filepath.WalkDir(dir, func(p string, e os.DirEntry, err error) error {
			if err != nil || e.IsDir() || !textExts[strings.ToLower(filepath.Ext(p))] {
				return nil
			}
			b, rerr := os.ReadFile(p)
			if rerr != nil {
				rep.Fail("pii", rel(root, p), "%v", rerr)
				return nil
			}
			text := string(b)
			if d == "data" || d == packFixtureDir {
				text = sha256Re.ReplaceAllString(text, "")
			}
			finds := ScanPII(text)
			if publishedPhoneFiles[filepath.ToSlash(rel(root, p))] {
				finds = slices.DeleteFunc(finds, isPhoneFinding)
			}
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
