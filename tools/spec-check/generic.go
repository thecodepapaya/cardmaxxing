package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"
)

// Checks for the generated "any bank, any card" matrix in docs/specs/fixtures/generic
// (phone-data-model.md 8.5 and 8.6, "Conformance"): the files are what
// tools/sms-fixture-gen writes today, they have the agreed shape, every expected
// value is consistent with the header rules of template-format.md 5.1 and the
// field rules of sections 3, 4 and 7.1, every extracted value is literally in
// the message, and nothing in them looks like real data. Whether the phone's
// code gives these answers is asserted by the Kotlin tests, which run every case.

const (
	genericFixtures  = "docs/specs/fixtures/generic"
	genericGenerator = "tools/sms-fixture-gen/gen.py"
	genericSenders   = "db/seeds/templates/senders.json"
	genericSeed      = 20261225
	genericVersion   = 1
)

type genericHeader struct {
	Key      string  `json:"key"`
	Category *string `json:"category"`
}

type genericStructural struct {
	EventType     string         `json:"event_type"`
	Rail          *string        `json:"rail"`
	FundingSource string         `json:"funding_source"`
	Fields        map[string]any `json:"fields"`
}

type genericExpected struct {
	Header      *genericHeader     `json:"header"`
	Verdict     string             `json:"verdict"`
	Admitted    *bool              `json:"admitted"`
	LikelyEvent bool               `json:"likely_event"`
	Stored      bool               `json:"stored"`
	Structural  *genericStructural `json:"structural"`
}

type genericCase struct {
	ID         string          `json:"id"`
	Header     string          `json:"header"`
	Directory  string          `json:"directory"`
	ReceivedAt string          `json:"received_at"`
	Body       string          `json:"body"`
	Expected   genericExpected `json:"expected"`
}

type genericFile struct {
	FixtureFormat int `json:"fixture_format"`
	Generator     struct {
		Seed    int `json:"seed"`
		Version int `json:"version"`
	} `json:"generator"`
	Group string        `json:"group"`
	Cases []genericCase `json:"cases"`
}

var (
	genericIDRe     = regexp.MustCompile(`^[a-z0-9]+(?:-[a-z0-9]+)*$`)
	genericPrefixRe = regexp.MustCompile(`^[A-Z0-9]{2}-(.+)$`)
	genericSuffixRe = regexp.MustCompile(`^.+-([A-Z])$`)
	genericNumberRe = regexp.MustCompile(`[0-9]+(?:,[0-9]+)*(?:\.[0-9]+)?`)
	genericCentsRe  = regexp.MustCompile(`(?:^|[ ₹$€£¥])\.([0-9]{2})(?:[^0-9.,]|[.,]?(?: |$))`)
	genericDigitsRe = regexp.MustCompile(`[0-9]+`)
	genericAlnumRe  = regexp.MustCompile(`[A-Za-z0-9]+`)
	genericVPARe    = regexp.MustCompile(`[A-Za-z0-9][A-Za-z0-9._\-]*@[A-Za-z][A-Za-z0-9]*(?:\.[A-Za-z0-9]+)*`)
	genericLongRun  = regexp.MustCompile(`[0-9]{4,}`)
	genericLetterRe = regexp.MustCompile(`[A-Z]`)
	genericRunOn    = regexp.MustCompile(`[0-9]\.[A-Za-z]`)
	genericLead     = regexp.MustCompile(`^[A-Za-z]+:`)
)

// The date and time formats the structural extractor tries (phone-data-model.md 8.6).
var (
	genericDateFormats = []string{
		"dd-MM-yy", "dd-MM-yyyy", "dd/MM/yy", "dd/MM/yyyy", "dd-MMM-yy", "dd-MMM-yyyy", "dd MMM yyyy", "dd MMM yy",
		"ddMMMyy", "ddMMMyyyy", "yyyy-MM-dd", "dd.MM.yy", "dd.MM.yyyy", "dd MMM", "dd-MMM",
	}
	genericTimeFormats = []string{"HH:mm:ss", "HH:mm", "hh:mm a", "hh:mm:ss a", "HH.mm.ss"}
)

type genericTypeSpec struct {
	required []string
	optional []string
	oneTail  bool // exactly one of card_last4, account_suffix; otherwise at most one
	balance  bool // needs one of the three balance fields
	rail     bool // rail must be set
}

var genericMoneyOptional = []string{
	"card_last4", "account_suffix", "merchant", "vpa", "upi_ref", "txn_ref", "txn_date", "txn_time",
	"available_balance", "available_limit", "total_outstanding", "currency",
}

// A figure in another currency (phone-data-model.md 8.8) and the marks the fixtures write beside one.
var (
	genericForeignRe    = regexp.MustCompile(`(US\$|\$|€|£|[A-Z]{3}) ?([0-9]+(?:[.,][0-9]+)*|\.[0-9]{2})`)
	genericForeignAfter = regexp.MustCompile(`([0-9]+(?:[.,][0-9]+)*) ?([A-Z]{3})\b`)
	genericForeignParts = regexp.MustCompile(`^([0-9]{1,3}(?:[.,][0-9]{3})*)(?:[.,]([0-9]{2}))?$`)
	genericSymbols      = map[string]string{"US$": "USD", "$": "USD", "€": "EUR", "£": "GBP"}
)

// Fields the structural extractor may return for each of its six event types:
// template-format.md section 3. `currency` only for an amount that is not in rupees (8.8).
var genericTypes = map[string]genericTypeSpec{
	"spend":            {required: []string{"amount"}, optional: genericMoneyOptional, oneTail: true, rail: true},
	"refund":           {required: []string{"amount"}, optional: genericMoneyOptional, oneTail: true, rail: true},
	"payment_received": {required: []string{"amount"}, optional: genericMoneyOptional, oneTail: true, rail: true},
	"statement_generated": {
		required: []string{"total_due"},
		optional: []string{"card_last4", "account_suffix", "minimum_due", "due_date", "statement_date", "available_limit"},
	},
	"due_reminder": {
		required: []string{"due_date"},
		optional: []string{"card_last4", "account_suffix", "total_due", "minimum_due"},
	},
	"balance_update": {
		oneTail: true, balance: true,
		optional: []string{"card_last4", "account_suffix", "available_balance", "available_limit", "total_outstanding", "txn_date", "txn_time"},
	},
}

// Digit runs of four or more that the generator prints: the sample values of
// template-format.md 9.3 (and parts of them), the reserved synthetic phone
// numbers, and the years of the two sample dates. Anything else is not synthetic.
var genericAllowedRuns = map[string]bool{
	"4321": true, "9087": true, "5566": true, "65431": true, "12345": true, "1234": true, "2400": true,
	"600112345678": true, "700298765431": true, "18000000002": true,
	"9000000001": true, "919000000001": true, "919000000002": true, "2026": true, "2027": true,
}

// CheckGeneric covers docs/specs/fixtures/generic.
func CheckGeneric(rep *Report, root string) {
	dir := filepath.Join(root, genericFixtures)
	if !dirExists(dir) {
		rep.Note("%s not found, skipped", genericFixtures)
		return
	}
	checkGenericFiles(rep, root)
	checkGenericCurrent(rep, root)
}

// checkGenericCurrent runs the generator in --check mode: the checked-in files
// must be exactly what it writes, so nobody edits a case by hand.
func checkGenericCurrent(rep *Report, root string) {
	if _, err := os.Stat(filepath.Join(root, genericGenerator)); err != nil {
		rep.Fail("generic-current", genericGenerator, "the generator is missing, so the fixtures cannot be checked against it")
		return
	}
	python, err := exec.LookPath("python3")
	if err != nil {
		rep.Note("python3 not found: %s was not compared with a fresh run of %s", genericFixtures, genericGenerator)
		return
	}
	cmd := exec.Command(python, genericGenerator, "--check")
	cmd.Dir = root
	// No bytecode cache beside the script.
	cmd.Env = append(os.Environ(), "PYTHONDONTWRITEBYTECODE=1")
	out, err := cmd.CombinedOutput()
	if err != nil {
		rep.Fail("generic-current", genericFixtures, "python3 %s --check: %v: %s", genericGenerator, err, strings.TrimSpace(string(out)))
		return
	}
	rep.Pass()
}

// checkGenericFiles checks shape, consistency and content of every file.
func checkGenericFiles(rep *Report, root string) {
	dir := filepath.Join(root, genericFixtures)
	files := jsonFiles(dir)
	if len(files) == 0 {
		rep.Fail("generic", genericFixtures, "no fixture files")
		return
	}
	realKeys, realNames := genericRealNames(rep, root)
	ids := map[string]string{}
	variants := map[string]genericVariant{}
	for _, path := range files {
		name := rel(root, path)
		raw, err := os.ReadFile(path)
		if err != nil {
			rep.Fail("generic", name, "%v", err)
			continue
		}
		before := len(rep.Fails)
		for _, f := range ScanPII(string(raw)) {
			rep.Fail("pii", name, "%s", f)
		}
		gf, problems := parseGenericFile(raw)
		for _, p := range problems {
			rep.Fail("generic", name, "%s", p)
		}
		if gf == nil {
			continue
		}
		if want := strings.TrimSuffix(filepath.Base(path), ".json"); gf.Group != want {
			rep.Fail("generic", name, "group is %q, the file name says %q", gf.Group, want)
		}
		for i := range gf.Cases {
			c := &gf.Cases[i]
			fail := func(format string, a ...any) {
				rep.Fail("generic", name, "case %s: %s", c.ID, fmt.Sprintf(format, a...))
			}
			if !genericIDRe.MatchString(c.ID) || !strings.HasPrefix(c.ID, gf.Group+"-") {
				fail("id must be lower-case words joined by '-' and start with the group name")
			}
			if other, dup := ids[c.ID]; dup {
				fail("id is also used in %s", other)
			}
			ids[c.ID] = name
			checkGenericCase(fail, c)
			checkGenericSynthetic(fail, c, realKeys, realNames)
			if gf.Group == "negatives" && (c.Expected.Stored || c.Expected.LikelyEvent || c.Expected.Structural != nil) {
				fail("a negative must store nothing and yield no event")
			}
			checkGenericVariant(fail, variants, c)
		}
		if len(rep.Fails) == before {
			rep.Pass()
		}
	}
}

// parseGenericFile decodes a file strictly: exactly the agreed keys, nothing missing.
func parseGenericFile(raw []byte) (*genericFile, []string) {
	var problems []string
	var top map[string]json.RawMessage
	if err := json.Unmarshal(raw, &top); err != nil {
		return nil, []string{"invalid JSON: " + err.Error()}
	}
	problems = append(problems, genericKeys("file", top, "fixture_format", "generator", "group", "cases")...)
	var cases []map[string]json.RawMessage
	if err := json.Unmarshal(top["cases"], &cases); err != nil {
		return nil, append(problems, "cases must be an array of objects")
	}
	for i, c := range cases {
		where := fmt.Sprintf("case %d", i+1)
		problems = append(problems, genericKeys(where, c, "id", "header", "directory", "received_at", "body", "expected")...)
		var exp map[string]json.RawMessage
		if err := json.Unmarshal(c["expected"], &exp); err != nil {
			problems = append(problems, where+": expected must be an object")
			continue
		}
		problems = append(problems, genericKeys(where+" expected", exp, "header", "verdict", "admitted", "likely_event", "stored", "structural")...)
		for _, sub := range []struct {
			key  string
			want []string
		}{
			{"header", []string{"key", "category"}},
			{"structural", []string{"event_type", "rail", "funding_source", "fields"}},
		} {
			var obj map[string]json.RawMessage
			if string(exp[sub.key]) == "null" || json.Unmarshal(exp[sub.key], &obj) != nil {
				continue
			}
			problems = append(problems, genericKeys(where+" expected."+sub.key, obj, sub.want...)...)
		}
	}
	if len(problems) > 0 {
		return nil, problems
	}
	var gf genericFile
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&gf); err != nil {
		return nil, []string{"does not have the fixture shape: " + err.Error()}
	}
	if gf.FixtureFormat != 1 {
		problems = append(problems, fmt.Sprintf("fixture_format is %d, want 1", gf.FixtureFormat))
	}
	if gf.Generator.Seed != genericSeed || gf.Generator.Version != genericVersion {
		problems = append(problems, fmt.Sprintf("generator is seed %d version %d, want seed %d version %d",
			gf.Generator.Seed, gf.Generator.Version, genericSeed, genericVersion))
	}
	if len(gf.Cases) == 0 {
		problems = append(problems, "no cases")
	}
	return &gf, problems
}

func genericKeys(where string, obj map[string]json.RawMessage, want ...string) []string {
	var problems []string
	for _, k := range want {
		if _, ok := obj[k]; !ok {
			problems = append(problems, fmt.Sprintf("%s: missing %q", where, k))
		}
	}
	var extra []string
	for k := range obj {
		if !containsStr(want, k) {
			extra = append(extra, k)
		}
	}
	sort.Strings(extra)
	for _, k := range extra {
		problems = append(problems, fmt.Sprintf("%s: unknown key %q", where, k))
	}
	return problems
}

// genericCategory returns the suffix letter template-format.md 5.1 step 3 drops, or "".
func genericCategory(header string) string {
	s := strings.Map(func(r rune) rune {
		if r >= 'a' && r <= 'z' {
			return r - ('a' - 'A')
		}
		return r
	}, strings.Trim(header, " \t"))
	if m := genericPrefixRe.FindStringSubmatch(s); m != nil {
		s = m[1]
	}
	if m := genericSuffixRe.FindStringSubmatch(s); m != nil {
		return m[1]
	}
	return ""
}

// genericVerdict is the table of phone-data-model.md 8.5 for a key in the stated directory.
func genericVerdict(key, category, directory string) string {
	switch {
	case key == "" || !genericLetterRe.MatchString(key):
		return "rejected_unregistered"
	case category == "P":
		return "rejected_promotional"
	case directory == "listed" || directory == "template" || directory == "learned":
		return "known"
	case category == "G":
		return "rejected_unregistered"
	}
	return "unknown"
}

func checkGenericCase(fail func(string, ...any), c *genericCase) {
	e := &c.Expected
	if !containsStr([]string{"listed", "template", "learned", "none"}, c.Directory) {
		fail("directory %q is not listed, template, learned or none", c.Directory)
	}
	recv, err := time.Parse(time.RFC3339, c.ReceivedAt)
	if err != nil {
		fail("received_at is not an RFC 3339 instant: %v", err)
	}
	if c.Body == "" || c.Body != CanonicalText(c.Body) {
		fail("body must be non-empty canonical text (template-format.md 5.2)")
	}

	// Header and verdict follow from the header text and the directory alone.
	key, category := NormalizeSender(c.Header), ""
	if key != "" {
		category = genericCategory(c.Header)
	}
	switch {
	case key == "" && e.Header != nil:
		fail("header %q does not normalise, expected.header must be null", c.Header)
	case key != "" && e.Header == nil:
		fail("header %q normalises to %s, expected.header is null", c.Header, key)
	case key != "":
		got := ""
		if e.Header.Category != nil {
			got = *e.Header.Category
		}
		if e.Header.Key != key || got != category {
			fail("header %q is key %s category %q, expected.header says key %s category %q", c.Header, key, category, e.Header.Key, got)
		}
	}
	verdict := genericVerdict(key, category, c.Directory)
	if e.Verdict != verdict {
		fail("verdict is %q, the header and directory give %q", e.Verdict, verdict)
	}

	// Each later stage is reached only through the one before it (8.1).
	switch verdict {
	case "unknown":
		if e.Admitted == nil {
			fail("admitted must be true or false for an unknown sender")
		} else if e.LikelyEvent != *e.Admitted {
			fail("an unknown sender's message is a likely event exactly when the gate admits it")
		}
	default:
		if e.Admitted != nil {
			fail("admitted must be null unless the verdict is unknown: the gate is not asked")
		}
		if verdict != "known" && e.LikelyEvent {
			fail("a rejected message is never read, likely_event must be false")
		}
	}
	if e.Stored != e.LikelyEvent {
		fail("stored must equal likely_event: a message is stored exactly when the detector is reached and says yes")
	}
	if e.Structural == nil {
		return
	}
	if !e.Stored {
		fail("structural must be null for a message that is not stored")
	}
	checkGenericStructural(fail, c, e.Structural, recv)
}

func checkGenericStructural(fail func(string, ...any), c *genericCase, st *genericStructural, recv time.Time) {
	spec, ok := genericTypes[st.EventType]
	if !ok {
		fail("event_type %q is not one the structural extractor handles", st.EventType)
		return
	}
	has := func(name string) bool { _, ok := st.Fields[name]; return ok }
	for _, name := range spec.required {
		if !has(name) {
			fail("%s needs field %s", st.EventType, name)
		}
	}
	names := make([]string, 0, len(st.Fields))
	for name := range st.Fields {
		names = append(names, name)
	}
	sort.Strings(names)
	for _, name := range names {
		if !containsStr(spec.required, name) && !containsStr(spec.optional, name) {
			fail("%s does not take field %s", st.EventType, name)
		}
	}
	tails := 0
	for _, name := range []string{"card_last4", "account_suffix"} {
		if has(name) {
			tails++
		}
	}
	if tails > 1 || (spec.oneTail && tails != 1) {
		fail("%s needs exactly one of card_last4 and account_suffix (at most one for a bill)", st.EventType)
	}
	if spec.balance && !has("available_balance") && !has("available_limit") && !has("total_outstanding") {
		fail("balance_update needs a balance, limit or outstanding")
	}

	// template-format.md section 4.
	rail := ""
	if st.Rail != nil {
		rail = *st.Rail
	}
	switch {
	case spec.rail && !containsStr([]string{"card", "upi", "bank_transfer", "atm", "other"}, rail):
		fail("rail %q is not valid for %s", rail, st.EventType)
	case !spec.rail && st.Rail != nil:
		fail("rail must be null for %s", st.EventType)
	}
	switch st.FundingSource {
	case "credit_card":
		for _, name := range []string{"account_suffix", "available_balance"} {
			if has(name) {
				fail("funding_source credit_card must not carry %s", name)
			}
		}
	case "bank_account":
		for _, name := range []string{"available_limit", "total_outstanding", "total_due", "minimum_due", "statement_date", "due_date"} {
			if has(name) {
				fail("funding_source bank_account must not carry %s", name)
			}
		}
	default:
		fail("funding_source %q is not credit_card or bank_account", st.FundingSource)
	}
	if rail == "atm" && (st.EventType != "spend" || st.FundingSource != "bank_account") {
		fail("rail atm is only for a spend from a bank account")
	}

	// Literal presence (template-format.md 8.4): each value is the conversion of text that is in the message.
	currency, foreign := st.Fields["currency"]
	if foreign && !genericForeign(c.Body, st.Fields["amount"], currency) {
		fail("fields amount = %v and currency = %v are not one figure in another currency in the body (8.8)", st.Fields["amount"], currency)
	}
	for _, name := range names {
		if foreign && (name == "amount" || name == "currency") {
			continue
		}
		if !genericLiteral(c.Body, name, st.Fields[name], recv) {
			fail("field %s = %v is not the conversion (template-format.md 7.1) of any literal, digit-isolated text in the body", name, st.Fields[name])
		}
	}
}

// genericForeign reports whether the body has the amount, in hundredths, written beside a mark of the currency.
func genericForeign(body string, amount, currency any) bool {
	// Looked for one after the other: in "A/c 011-223***-778 USD 50.00" the ending must not take the mark from the figure.
	var figures [][2]string
	for _, m := range genericForeignRe.FindAllStringSubmatch(body, -1) {
		figures = append(figures, [2]string{m[1], m[2]})
	}
	for _, m := range genericForeignAfter.FindAllStringSubmatch(body, -1) {
		figures = append(figures, [2]string{m[2], m[1]})
	}
	for _, figure := range figures {
		mark, number := figure[0], figure[1]
		if iso, ok := genericSymbols[mark]; ok {
			mark = iso
		}
		number = genericCents(number)
		parts := genericForeignParts.FindStringSubmatch(number)
		if parts == nil || mark == "INR" || mark != currency {
			continue
		}
		minor := parts[2]
		if minor == "" {
			minor = "00"
		}
		value, err := strconv.ParseInt(strings.NewReplacer(".", "", ",", "").Replace(parts[1])+minor, 10, 64)
		if err == nil && fmt.Sprint(value) == fmt.Sprint(amount) {
			return true
		}
	}
	return false
}

// genericCents writes ".99", cents with no digit before the point (template-format.md 8.4), as "0.99".
func genericCents(number string) string {
	if strings.HasPrefix(number, ".") {
		return "0" + number
	}
	return number
}

// genericLiteral reports whether some span of the body converts to want as field name.
func genericLiteral(body, name string, want any, recv time.Time) bool {
	try := func(re *regexp.Regexp) bool {
		for _, loc := range re.FindAllStringIndex(body, -1) {
			if got, skip, err := Convert(name, TemplateField{}, body, loc[0], loc[1], recv); err == nil && !skip && got == want {
				return true
			}
		}
		return false
	}
	switch fieldType(name) {
	case "amount":
		if try(genericNumberRe) {
			return true
		}
		for _, m := range genericCentsRe.FindAllStringSubmatch(body, -1) {
			if cents, err := strconv.ParseInt(m[1], 10, 64); err == nil && fmt.Sprint(cents) == fmt.Sprint(want) {
				return true
			}
		}
		return false
	case "last4", "account_suffix":
		return try(genericDigitsRe)
	case "ref":
		return try(genericAlnumRe)
	case "vpa":
		return try(genericVPARe)
	case "text":
		s, ok := want.(string)
		return ok && s != "" && s == strings.Trim(s, " ") && strings.Contains(body, s)
	case "date":
		return genericWindow(body, name, want, recv, genericDateFormats, 3)
	case "time":
		return genericWindow(body, name, want, recv, genericTimeFormats, 2)
	}
	return false
}

// genericWindow tries every run of up to max words, less trailing punctuation, against the formats.
func genericWindow(body, name string, want any, recv time.Time, formats []string, max int) bool {
	words := strings.Split(body, " ")
	for i := range words {
		for n := 1; n <= max && i+n <= len(words); n++ {
			raw := strings.Join(words[i:i+n], " ")
			// "on 05-11-26.UPI Ref": the sentence ended without a space (8.5).
			if at := genericRunOn.FindStringIndex(raw); at != nil {
				raw = raw[:at[0]+1]
			}
			// "as on yesterday:04-NOV-26": the word's colon touches the date (8.6).
			raw = strings.TrimRight(genericLead.ReplaceAllString(raw, ""), ".,:;")
			for _, format := range formats {
				if got, skip, err := Convert(name, TemplateField{Format: format}, raw, 0, len(raw), recv); err == nil && !skip && got == want {
					return true
				}
			}
		}
	}
	return false
}

// genericRealNames reads the seeded sender registry: real sender ids and bank
// names, which a synthetic fixture must not contain.
func genericRealNames(rep *Report, root string) (keys map[string]bool, names []string) {
	raw, err := os.ReadFile(filepath.Join(root, genericSenders))
	if err != nil {
		rep.Note("%s not found: generic fixtures were not compared with the real sender registry", genericSenders)
		return nil, nil
	}
	var reg struct {
		Issuers []struct {
			ShortName string `json:"short_name"`
		} `json:"issuers"`
		Senders []struct {
			ID string `json:"id"`
		} `json:"senders"`
	}
	if err := json.Unmarshal(raw, &reg); err != nil {
		rep.Fail("generic", genericSenders, "invalid JSON: %v", err)
		return nil, nil
	}
	keys = map[string]bool{}
	for _, s := range reg.Senders {
		keys[s.ID] = true
	}
	for _, i := range reg.Issuers {
		if n := strings.ToLower(strings.TrimSpace(i.ShortName)); len(n) >= 4 {
			names = append(names, n)
		}
	}
	return keys, names
}

// checkGenericSynthetic refuses anything that is not plainly made up.
func checkGenericSynthetic(fail func(string, ...any), c *genericCase, realKeys map[string]bool, realNames []string) {
	for _, run := range genericLongRun.FindAllString(c.Header+" "+c.Body, -1) {
		if !genericAllowedRuns[run] {
			fail("digit run %s is not one of the sample values of template-format.md 9.3 or the synthetic phone range", mask(run))
		}
	}
	if key := NormalizeSender(c.Header); key != "" && realKeys[key] {
		fail("header %q is a real sender id from %s; use an invented one", c.Header, genericSenders)
	}
	body := strings.ToLower(c.Body)
	for _, n := range realNames {
		if strings.Contains(body, n) {
			fail("the body names a real bank (%q); use an invented one", n)
		}
	}
}

type genericVariant struct {
	id       string
	expected string
}

// checkGenericVariant enforces "the same text under any header variant of one key
// gives the same result": cases that share key, directory, text and time and are
// not turned away by their suffix must expect the same.
func checkGenericVariant(fail func(string, ...any), seen map[string]genericVariant, c *genericCase) {
	e := c.Expected
	if e.Header == nil || strings.HasPrefix(e.Verdict, "rejected") {
		return
	}
	key := e.Header.Key
	e.Header = nil
	b, _ := json.Marshal(e) // plain data, cannot fail
	k := strings.Join([]string{key, c.Directory, c.ReceivedAt, c.Body}, "\x00")
	if first, ok := seen[k]; !ok {
		seen[k] = genericVariant{c.ID, string(b)}
	} else if first.expected != string(b) {
		fail("expects something else than %s, which is the same text from the same sender under another header variant", first.id)
	}
}
