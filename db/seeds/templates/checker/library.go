package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"time"

	"thecodepapaya.dev/cardmaxxing/db/seeds/templates/checker/tpl"
)

// Registry is senders.json.
type Registry struct {
	RegistryFormat   int             `json:"registry_format"`
	Updated          string          `json:"updated"`
	HeaderConvention json.RawMessage `json:"header_convention"`
	Issuers          []Issuer        `json:"issuers"`
	Senders          []Sender        `json:"senders"`
}

// Issuer is one issuer row the senders need.
type Issuer struct {
	ID        string  `json:"id"`
	Name      string  `json:"name"`
	ShortName string  `json:"short_name"`
	Website   *string `json:"website,omitempty"`
}

// Sender is one sender registry entry.
type Sender struct {
	ID          string   `json:"id"`
	IssuerID    string   `json:"issuer_id"`
	DisplayName string   `json:"display_name"`
	Kind        string   `json:"kind"`
	Confirmed   bool     `json:"confirmed"`
	SeenAs      []string `json:"seen_as"`
	Notes       string   `json:"notes"`
}

// Sample is one authored sample message.
type Sample struct {
	TemplateID  *string        `json:"template_id"`
	Sender      string         `json:"sender"`
	ReceivedAt  string         `json:"received_at"`
	SMS         string         `json:"sms"`
	Fields      map[string]any `json:"fields,omitempty"`
	Description string         `json:"description"`
	bank        string
	index       int
}

// Library is everything under db/seeds/templates.
type Library struct {
	Root      string
	Registry  Registry
	Templates []*tpl.Template            // in file order: bank files sorted by name
	Raw       map[string]json.RawMessage // template id -> raw JSON object
	Bank      map[string]string          // template id -> library file stem
	Samples   []*Sample
}

type problems []string

func (p *problems) add(format string, a ...any) { *p = append(*p, fmt.Sprintf(format, a...)) }

func decodeStrict(raw []byte, v any) error {
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.DisallowUnknownFields()
	return dec.Decode(v)
}

// LoadLibrary reads and validates the registry, templates and samples.
func LoadLibrary(root string, v *tpl.Validator) (*Library, problems) {
	var errs problems
	lib := &Library{Root: root, Raw: map[string]json.RawMessage{}, Bank: map[string]string{}}

	raw, err := os.ReadFile(filepath.Join(root, "senders.json"))
	if err != nil {
		errs.add("senders.json: %v", err)
		return lib, errs
	}
	if err := decodeStrict(raw, &lib.Registry); err != nil {
		errs.add("senders.json: %v", err)
		return lib, errs
	}
	checkRegistry(&lib.Registry, &errs)
	senderIDs := map[string]bool{}
	for _, s := range lib.Registry.Senders {
		senderIDs[s.ID] = true
	}

	files, _ := filepath.Glob(filepath.Join(root, "library", "*.json"))
	sort.Strings(files)
	seenVersion := map[int64]string{}
	seenPattern := map[string]string{}
	for _, f := range files {
		bank := strings.TrimSuffix(filepath.Base(f), ".json")
		raw, err := os.ReadFile(f)
		if err != nil {
			errs.add("%s: %v", f, err)
			continue
		}
		var file struct {
			LibraryFormat int               `json:"library_format"`
			Templates     []json.RawMessage `json:"templates"`
		}
		if err := decodeStrict(raw, &file); err != nil {
			errs.add("library/%s.json: %v", bank, err)
			continue
		}
		if file.LibraryFormat != 1 {
			errs.add("library/%s.json: library_format must be 1", bank)
		}
		for i, rt := range file.Templates {
			t, vi := v.Validate(rt)
			if vi != nil {
				id := fmt.Sprintf("#%d", i)
				if t != nil {
					id = t.ID
				}
				errs.add("library/%s.json %s: %v", bank, id, vi)
				continue
			}
			if _, dup := lib.Raw[t.ID]; dup {
				errs.add("template id %s defined twice", t.ID)
				continue
			}
			if other, dup := seenVersion[t.Version]; dup {
				errs.add("%s: version %d already used by %s", t.ID, t.Version, other)
			}
			seenVersion[t.Version] = t.ID
			key := t.EventType + "\x00" + t.Pattern
			if other, dup := seenPattern[key]; dup {
				errs.add("%s: same event type and pattern as %s (sms_templates_pattern_uq)", t.ID, other)
			}
			seenPattern[key] = t.ID
			if t.Origin != "curated" || t.ScrubbedSample != "" {
				errs.add("%s: seed templates are origin curated, without scrubbed_sample", t.ID)
			}
			if t.Status == "withdrawn" {
				errs.add("%s: a seed template is active or candidate", t.ID)
			}
			if !strings.HasPrefix(t.Pattern, "^") {
				errs.add("%s: curated patterns start with ^ (template-format.md 6.3)", t.ID)
			}
			for _, s := range t.Senders {
				if !senderIDs[s] {
					errs.add("%s: sender %s is not in senders.json", t.ID, s)
				}
			}
			lib.Templates = append(lib.Templates, t)
			lib.Raw[t.ID] = rt
			lib.Bank[t.ID] = bank
		}
	}

	files, _ = filepath.Glob(filepath.Join(root, "samples", "*.json"))
	sort.Strings(files)
	for _, f := range files {
		bank := strings.TrimSuffix(filepath.Base(f), ".json")
		raw, err := os.ReadFile(f)
		if err != nil {
			errs.add("%s: %v", f, err)
			continue
		}
		var file struct {
			SamplesFormat int       `json:"samples_format"`
			Samples       []*Sample `json:"samples"`
		}
		if err := decodeStrict(raw, &file); err != nil {
			errs.add("samples/%s.json: %v", bank, err)
			continue
		}
		for i, s := range file.Samples {
			s.bank, s.index = bank, i+1
			checkSampleText(s, &errs)
			lib.Samples = append(lib.Samples, s)
		}
	}
	return lib, errs
}

var (
	issuerIDRe = regexp.MustCompile(`^[a-z0-9][a-z0-9._-]{0,79}$`)
	senderIDRe = regexp.MustCompile(`^[A-Z0-9]{2,20}$`)
	urlRe      = regexp.MustCompile(`https?://([^/ ]+)`)
)

func checkRegistry(r *Registry, errs *problems) {
	if r.RegistryFormat != 1 {
		errs.add("senders.json: registry_format must be 1")
	}
	issuers := map[string]bool{}
	names := map[string]bool{}
	for _, is := range r.Issuers {
		if !issuerIDRe.MatchString(is.ID) {
			errs.add("issuer %q: bad id", is.ID)
		}
		if issuers[is.ID] || names[strings.ToLower(is.Name)] {
			errs.add("issuer %q: duplicate id or name", is.ID)
		}
		issuers[is.ID], names[strings.ToLower(is.Name)] = true, true
		if strings.TrimSpace(is.Name) == "" || len([]rune(is.ShortName)) < 1 || len([]rune(is.ShortName)) > 24 {
			errs.add("issuer %q: name required, short_name 1 to 24 characters", is.ID)
		}
		if is.Website != nil && !strings.HasPrefix(*is.Website, "http") {
			errs.add("issuer %q: website must start with http", is.ID)
		}
	}
	seen := map[string]bool{}
	for _, s := range r.Senders {
		if !senderIDRe.MatchString(s.ID) {
			errs.add("sender %q: id must match ^[A-Z0-9]{2,20}$", s.ID)
		}
		if seen[s.ID] {
			errs.add("sender %q: duplicate", s.ID)
		}
		seen[s.ID] = true
		if !issuers[s.IssuerID] {
			errs.add("sender %q: issuer %q not in issuers", s.ID, s.IssuerID)
		}
		switch s.Kind {
		case "transactional", "service", "promotional":
		default:
			errs.add("sender %q: bad kind %q", s.ID, s.Kind)
		}
		if strings.TrimSpace(s.DisplayName) == "" {
			errs.add("sender %q: display_name required", s.ID)
		}
		for _, raw := range s.SeenAs {
			if n, ok := tpl.NormaliseSender(raw); !ok || n != s.ID {
				errs.add("sender %q: seen_as %q normalises to %q", s.ID, raw, n)
			}
		}
	}
}

// checkSampleText enforces the anonymisation rules every sample must meet.
func checkSampleText(s *Sample, errs *problems) {
	name := fmt.Sprintf("samples/%s.json #%d", s.bank, s.index)
	if _, err := time.Parse(time.RFC3339, s.ReceivedAt); err != nil {
		errs.add("%s: received_at: %v", name, err)
	}
	for _, m := range urlRe.FindAllStringSubmatch(s.SMS, -1) {
		host := m[1]
		if !(host == "example.invalid" || strings.HasSuffix(host, ".example.invalid") || host == "example.com" || host == "example.org") {
			errs.add("%s: link to %s; samples may only link to example.invalid", name, host)
		}
	}
	// Ten-digit and longer numbers are phone numbers, helplines or account
	// numbers; samples use only obviously fake ones.
	for _, run := range regexp.MustCompile(`[0-9]{10,}`).FindAllString(s.SMS, -1) {
		if !fakeNumber(run) {
			errs.add("%s: number %s does not look synthetic (use 18000000000, 9000000000, or a reference 6123456789NN or 600000NNNNNN)", name, run)
		}
	}
	// Card and account digits, masked in the text or captured as fields, come
	// only from the approved fake list, so digits copied from a real message
	// (or someone else's test data) cannot slip in.
	for _, m := range maskedDigitsRe.FindAllStringSubmatch(s.SMS, -1) {
		if !fakeDigits(m[1]) {
			errs.add("%s: masked digits %s are not on the approved fake list (%s)", name, m[0], fakeDigitsHelp)
		}
	}
	for _, k := range []string{"card_last4", "account_suffix"} {
		if v, ok := s.Fields[k].(string); ok && !fakeDigits(v) {
			errs.add("%s: %s %q is not on the approved fake list (%s)", name, k, v, fakeDigitsHelp)
		}
	}
	if s.TemplateID == nil && s.Fields != nil {
		errs.add("%s: a negative sample has no fields", name)
	}
	if s.TemplateID != nil && len(s.Fields) == 0 {
		errs.add("%s: a positive sample lists its expected fields", name)
	}
}

// fakeNumber accepts only explicit synthetic shapes: helplines and phones
// that are a digit followed by zeros, and 12-digit references of the form
// 6123456789NN or 600000NNNNNN. Real UPI RRNs also start with 6, so "starts
// with 6" alone is not evidence of a fake.
func fakeNumber(s string) bool {
	t := strings.TrimPrefix(s, "1")
	if strings.Trim(t[1:], "0") == "" {
		return true
	}
	if s == "08000000000" {
		return true
	}
	return fakeRefRe.MatchString(s)
}

var (
	fakeRefRe      = regexp.MustCompile(`^(?:6123456789[0-9]{2}|600000[0-9]{6})$`)
	maskedDigitsRe = regexp.MustCompile(`[xX*]+([0-9]{2,})`)
	// fakeDigitList is the approved list of card and account digit runs that
	// are not simply a run of "1234567890".
	fakeDigitList = map[string]bool{
		"001": true, "042": true, "111": true, "321": true, "0042": true, "1111": true, "2222": true,
		"3333": true, "9999": true, "2468": true, "4321": true, "4821": true, "7788": true,
	}
)

const fakeDigitsHelp = "a run of 1234567890 such as 1234 or 5678, or one of 001 042 111 321 0042 1111 2222 3333 9999 2468 4321 4821 7788"

// fakeDigits reports whether a card or account digit run is an approved fake.
func fakeDigits(s string) bool {
	if len(s) < 2 || len(s) > 6 {
		return false
	}
	return fakeDigitList[s] || strings.Contains("1234567890", s)
}
