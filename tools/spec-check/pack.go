package main

import (
	"bytes"
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"maps"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"time"

	"github.com/santhosh-tekuri/jsonschema/v6"
)

// Checks for the data pack (docs/specs/data-pack.md sections 2, 3, 7 and 11): the golden
// signed pack of fixtures/pack verifies and its tampered copy does not, and the bundle in
// data/pack has a current manifest and parts that follow their schemas and rules. The same
// rules are the writer's in scraper/scraper/pack; this is the check that needs no Python.

const (
	packSchemaPath    = "docs/specs/data-pack/manifest.schema.json"
	loungesSchemaPath = "docs/specs/data-pack/lounges.schema.json"
	packExamplePath   = "docs/specs/data-pack/example-manifest.json"
	packFixtureDir    = "docs/specs/fixtures/pack"
	packTestKeyPath   = "docs/specs/fixtures/catalog/test-signing-key.json"
	packBundleDir     = "data/pack"
	productionPath    = "data/production-pack.json"
	packGradlePath    = "app/app/build.gradle.kts"

	maxSignedPack = 64 << 10
	maxAllParts   = 10 << 20
)

type packPart struct {
	name      string
	file      string
	formatKey string // empty: the version byte of the binary header-class file
	limit     int
	canonical bool // written by a generator, so its bytes are canonical JSON
}

// The parts, ascending by name.
var packPartList = []packPart{
	{"bank_senders", "bank_senders.json", "format", 64 << 10, true},
	{"catalog", "catalog.json", "schema_version", 8 << 20, true},
	{"fx_rates", "fx_rates.json", "format", 256 << 10, true},
	{"lounges", "lounges.json", "format", 1 << 20, true},
	{"mcc", "mcc.json", "format", 128 << 10, false},
	{"merchant_rules", "merchant_rules.json", "format", 256 << 10, false},
	{"parse_rules", "parse_rules.json", "format", 64 << 10, false},
	{"scrub_rules", "scrub_rules.json", "format_version", 64 << 10, false},
	{"sender_headers", "sender_headers.bin", "", 1 << 20, false},
	{"templates", "templates.json", "format", 1 << 20, true},
	{"wallets", "wallets.json", "format", 64 << 10, false},
}

type packEntry struct {
	Format int    `json:"format"`
	Name   string `json:"name"`
	SHA256 string `json:"sha256"`
	Size   int    `json:"size"`
}

type packManifest struct {
	CreatedAt string      `json:"created_at"`
	Format    int         `json:"format"`
	Parts     []packEntry `json:"parts"`
	Version   int64       `json:"version"`
}

type signedPack struct {
	Algorithm string `json:"algorithm"`
	Format    int    `json:"format"`
	KeyID     string `json:"key_id"`
	Manifest  string `json:"manifest"`
	Signature string `json:"signature"`
}

type packSchemas struct {
	manifest, signed *jsonschema.Schema
	part             map[string]*jsonschema.Schema
}

// loadPackSchemas compiles the manifest schema, which refers to the template schema by a
// relative reference, so both are registered under their own $id.
func loadPackSchemas(root string) (*packSchemas, error) {
	c := jsonschema.NewCompiler()
	ids := map[string]string{}
	for _, p := range []string{packSchemaPath, templateSchemaPath, catalogSchemaPath, scrubSchemaPath, loungesSchemaPath} {
		b, err := os.ReadFile(filepath.Join(root, p))
		if err != nil {
			return nil, err
		}
		doc, err := jsonschema.UnmarshalJSON(bytes.NewReader(b))
		if err != nil {
			return nil, fmt.Errorf("%s is not valid JSON: %w", p, err)
		}
		obj, _ := doc.(map[string]any)
		id, _ := obj["$id"].(string)
		if id == "" {
			id = "mem://schema/" + filepath.Base(p)
		}
		if err := c.AddResource(id, doc); err != nil {
			return nil, err
		}
		ids[p] = id
	}
	var firstErr error
	compile := func(ref string) *jsonschema.Schema {
		s, err := c.Compile(ref)
		if err != nil && firstErr == nil {
			firstErr = err
		}
		return s
	}
	m := ids[packSchemaPath]
	out := &packSchemas{
		manifest: compile(m),
		signed:   compile(m + "#/$defs/signed_pack"),
		part: map[string]*jsonschema.Schema{
			"catalog":     compile(ids[catalogSchemaPath]),
			"lounges":     compile(ids[loungesSchemaPath]),
			"scrub_rules": compile(ids[scrubSchemaPath]),
		},
	}
	for _, name := range []string{"bank_senders", "fx_rates", "mcc", "merchant_rules", "parse_rules", "templates", "wallets"} {
		out.part[name] = compile(m + "#/$defs/" + name)
	}
	return out, firstErr
}

func validatePack(s *jsonschema.Schema, raw []byte) error {
	return (&Schema{s}).Validate(raw)
}

// canonicalJSON is data-pack.md section 3: no white space, keys sorted by byte, integers
// only, the fewest escapes, no newline.
func canonicalJSON(raw []byte) ([]byte, error) {
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.UseNumber()
	var v any
	if err := dec.Decode(&v); err != nil {
		return nil, err
	}
	var b bytes.Buffer
	if err := writeCanonical(&b, v); err != nil {
		return nil, err
	}
	return b.Bytes(), nil
}

func writeCanonical(b *bytes.Buffer, v any) error {
	switch x := v.(type) {
	case nil:
		b.WriteString("null")
	case bool:
		b.WriteString(strconv.FormatBool(x))
	case json.Number:
		n, err := strconv.ParseInt(x.String(), 10, 64)
		if err != nil || n > 1<<53-1 || n < -(1<<53-1) {
			return fmt.Errorf("number %s is not an integer in range", x)
		}
		b.WriteString(strconv.FormatInt(n, 10))
	case string:
		writeCanonicalString(b, x)
	case []any:
		b.WriteByte('[')
		for i, item := range x {
			if i > 0 {
				b.WriteByte(',')
			}
			if err := writeCanonical(b, item); err != nil {
				return err
			}
		}
		b.WriteByte(']')
	case map[string]any:
		keys := make([]string, 0, len(x))
		for k := range x {
			if strings.ContainsFunc(k, func(r rune) bool { return r > 127 }) {
				return fmt.Errorf("key %q is not ASCII", k)
			}
			keys = append(keys, k)
		}
		slices.Sort(keys)
		b.WriteByte('{')
		for i, k := range keys {
			if i > 0 {
				b.WriteByte(',')
			}
			writeCanonicalString(b, k)
			b.WriteByte(':')
			if err := writeCanonical(b, x[k]); err != nil {
				return err
			}
		}
		b.WriteByte('}')
	default:
		return fmt.Errorf("unexpected %T", v)
	}
	return nil
}

func writeCanonicalString(b *bytes.Buffer, s string) {
	short := map[rune]string{'"': `\"`, '\\': `\\`, '\b': `\b`, '\t': `\t`, '\n': `\n`, '\f': `\f`, '\r': `\r`}
	b.WriteByte('"')
	for _, r := range s {
		if esc, ok := short[r]; ok {
			b.WriteString(esc)
		} else if r < 0x20 {
			fmt.Fprintf(b, `\u%04x`, r)
		} else {
			b.WriteRune(r)
		}
	}
	b.WriteByte('"')
}

// verifySignedPack checks the signature over the manifest string and returns it.
func verifySignedPack(raw []byte, keyID string, key ed25519.PublicKey) (signedPack, error) {
	var s signedPack
	if err := json.Unmarshal(raw, &s); err != nil {
		return s, err
	}
	if s.Algorithm != "ed25519-sha256" || s.Format != 1 || s.KeyID != keyID {
		return s, errors.New("unknown algorithm, format or key id")
	}
	sig, err := base64.StdEncoding.DecodeString(s.Signature)
	if err != nil {
		return s, err
	}
	digest := sha256.Sum256([]byte(s.Manifest))
	if !ed25519.Verify(key, digest[:], sig) {
		return s, errors.New("the signature does not verify")
	}
	return s, nil
}

// headerKeyLimit is above the packed key of twelve Z, the longest header: 37^12.
const headerKeyLimit = 6582952005840035281

// headerKeys reads the packed keys of a header-class file (phone-data-model.md 8.5).
func headerKeys(b []byte) (map[uint64]bool, error) {
	if len(b) < 13 || string(b[:4]) != "CMSH" || b[4] != 1 {
		return nil, errors.New("not a header-class file of format 1")
	}
	if day, err := time.Parse("20060102", strconv.Itoa(int(binary.BigEndian.Uint32(b[5:9])))); err != nil || day.Year() < 2000 {
		return nil, errors.New("no list date")
	}
	count := binary.BigEndian.Uint32(b[9:13])
	keys := map[uint64]bool{}
	var value uint64
	for rest := b[13:]; len(rest) > 0; {
		d, n := binary.Uvarint(rest)
		if n <= 0 || rest[n-1] == 0 {
			return nil, errors.New("cut short, a needless byte, or the keys are not ascending")
		}
		if d >= headerKeyLimit || value+d >= headerKeyLimit {
			return nil, errors.New("a key is longer than 12 characters")
		}
		value += d
		keys[value] = true
		rest = rest[n:]
	}
	if uint32(len(keys)) != count {
		return nil, errors.New("the count does not match")
	}
	return keys, nil
}

func packKey(header string) uint64 {
	var v uint64
	for _, c := range header {
		if c <= '9' {
			v = v*37 + uint64(c-47)
		} else {
			v = v*37 + uint64(c-54)
		}
	}
	return v
}

type mccEntry struct {
	Code     string  `json:"code"`
	From     string  `json:"from"`
	To       string  `json:"to"`
	Category *string `json:"category"`
	Main     bool    `json:"main"`
}

type mccTable struct {
	Codes  []mccEntry          `json:"codes"`
	Ranges []mccEntry          `json:"ranges"`
	Core   map[string][]string `json:"core"`
}

// mccProblems: codes and ranges ascending, each once, no range overlapping another, and
// no main code without a category; the core codes of a category ascending, each an entry
// of codes with that category (data-pack.md 9).
func mccProblems(t mccTable) []string {
	var out []string
	for i, c := range t.Codes {
		if i > 0 && t.Codes[i-1].Code >= c.Code {
			out = append(out, "codes are not ascending and unique at "+c.Code)
		}
	}
	end := ""
	for _, r := range t.Ranges {
		if r.To < r.From {
			out = append(out, "range "+r.From+"-"+r.To+" runs backwards")
		}
		if r.From <= end {
			out = append(out, "range "+r.From+"-"+r.To+" is out of order or overlaps the one before")
		}
		end = max(end, r.To)
	}
	for _, e := range append(slices.Clone(t.Codes), t.Ranges...) {
		if e.Main && e.Category == nil {
			out = append(out, e.Code+e.From+" is main without a category")
		}
	}
	categoryOf := map[string]string{}
	for _, c := range t.Codes {
		if c.Category != nil {
			categoryOf[c.Code] = *c.Category
		}
	}
	for _, category := range slices.Sorted(maps.Keys(t.Core)) {
		core := t.Core[category]
		for i, code := range core {
			if i > 0 && core[i-1] >= code {
				out = append(out, "core codes of "+category+" are not ascending and unique at "+code)
			}
			if categoryOf[code] != category {
				out = append(out, "core code "+code+" of "+category+" is not a code of that category")
			}
		}
	}
	return out
}

// mccOneEntryALine: the committed table has every entry on a line of its own, in order.
func mccOneEntryALine(raw []byte, t mccTable) bool {
	var lines []mccEntry
	for _, line := range strings.Split(string(raw), "\n") {
		text := strings.TrimRight(strings.TrimSpace(line), ",")
		var e mccEntry
		if strings.HasPrefix(text, "{") && strings.HasSuffix(text, "}") && json.Unmarshal([]byte(text), &e) == nil {
			lines = append(lines, e)
		}
	}
	same := func(a, b mccEntry) bool { return a.Code == b.Code && a.From == b.From && a.To == b.To }
	return slices.EqualFunc(lines, append(slices.Clone(t.Codes), t.Ranges...), same)
}

// partFormat is the number a part states about itself.
func partFormat(p packPart, raw []byte) (int, error) {
	if p.formatKey == "" {
		if len(raw) < 5 {
			return 0, errors.New("too short")
		}
		return int(raw[4]), nil
	}
	var doc map[string]json.RawMessage
	if err := json.Unmarshal(raw, &doc); err != nil {
		return 0, err
	}
	var n int
	if err := json.Unmarshal(doc[p.formatKey], &n); err != nil {
		return 0, fmt.Errorf("no integer %q", p.formatKey)
	}
	return n, nil
}

// checkPackParts reads the parts of dir, checks each against its size limit, schema
// and rules, checks the rules across parts, and returns their manifest entries (nil when a
// part could not be read).
func checkPackParts(rep *Report, root, dir string, schemas *packSchemas) []packEntry {
	var entries []packEntry
	raws := map[string][]byte{}
	total := 0
	for _, p := range packPartList {
		name := filepath.ToSlash(filepath.Join(dir, p.file))
		raw, err := os.ReadFile(filepath.Join(root, name))
		if err != nil {
			rep.Fail("pack", name, "%v", err)
			continue
		}
		total += len(raw)
		sum := sha256.Sum256(raw)
		format, err := partFormat(p, raw)
		if err != nil {
			rep.Fail("pack", name, "%v", err)
			continue
		}
		entries = append(entries, packEntry{format, p.name, hex.EncodeToString(sum[:]), len(raw)})
		good := true
		bad := func(f string, a ...any) { good = false; rep.Fail("pack", name, f, a...) }
		if format != 1 {
			bad("format %d, expected 1", format)
		}
		if len(raw) == 0 || len(raw) > p.limit {
			bad("%d bytes, the limit is %d", len(raw), p.limit)
		}
		if s := schemas.part[p.name]; s != nil {
			if err := validatePack(s, raw); err != nil {
				bad("%v", err)
			}
		}
		if p.formatKey != "" {
			// A part shipped as committed holds only values canonical JSON can hold.
			if c, err := canonicalJSON(raw); err != nil {
				bad("%v", err)
			} else if p.canonical && !bytes.Equal(c, raw) {
				bad("not canonical JSON (data-pack.md 3)")
			}
		}
		if good {
			raws[p.name] = raw
			rep.Pass()
		}
	}
	if total > maxAllParts {
		rep.Fail("pack", dir, "all parts are %d bytes, the limit is %d", total, maxAllParts)
	}
	checkPackRules(rep, dir, raws)
	if len(entries) != len(packPartList) {
		return nil
	}
	return entries
}

// checkPackRules covers what the schemas cannot say. raws holds the parts that passed them.
func checkPackRules(rep *Report, dir string, raws map[string][]byte) {
	categories := map[string]bool{}
	var catalog struct {
		SpendCategories []struct {
			ID string `json:"id"`
		} `json:"spend_categories"`
	}
	haveCatalog := json.Unmarshal(raws["catalog"], &catalog) == nil
	for _, c := range catalog.SpendCategories {
		categories[c.ID] = true
	}
	known := func(part string, category *string) {
		if haveCatalog && category != nil && !categories[*category] {
			rep.Fail("pack", dir+"/"+part+".json", "category %q is not a spend category of the catalog", *category)
		}
	}

	var mcc mccTable
	if json.Unmarshal(raws["mcc"], &mcc) == nil {
		for _, problem := range mccProblems(mcc) {
			rep.Fail("pack", dir+"/mcc.json", "%s", problem)
		}
		for _, e := range append(slices.Clone(mcc.Codes), mcc.Ranges...) {
			known("mcc", e.Category)
		}
		for _, category := range slices.Sorted(maps.Keys(mcc.Core)) {
			known("mcc", &category)
		}
	}
	checkLounges(rep, dir, raws)

	var merchants struct {
		Merchants []struct {
			Category *string `json:"category"`
		} `json:"merchants"`
		Keywords []struct {
			Category *string `json:"category"`
		} `json:"keywords"`
	}
	if json.Unmarshal(raws["merchant_rules"], &merchants) == nil {
		for _, m := range append(merchants.Merchants, merchants.Keywords...) {
			known("merchant_rules", m.Category)
		}
	}

	var fx fxTable
	if json.Unmarshal(raws["fx_rates"], &fx) == nil {
		for _, problem := range fxProblems(fx) {
			rep.Fail("pack", dir+"/fx_rates.json", "%s", problem)
		}
	}

	var words parseRules
	if json.Unmarshal(raws["parse_rules"], &words) == nil {
		for _, problem := range parseRuleProblems(words) {
			rep.Fail("pack", dir+"/parse_rules.json", "%s", problem)
		}
	}

	var wallets walletList
	if json.Unmarshal(raws["wallets"], &wallets) == nil {
		for _, problem := range walletProblems(wallets) {
			rep.Fail("pack", dir+"/wallets.json", "%s", problem)
		}
	}

	var templates struct {
		Active []struct {
			ID string `json:"id"`
		} `json:"active"`
		Withdrawn []string `json:"withdrawn"`
	}
	if json.Unmarshal(raws["templates"], &templates) == nil {
		var ids []string
		for _, t := range templates.Active {
			ids = append(ids, t.ID)
		}
		for _, list := range [][]string{ids, templates.Withdrawn} {
			if !slices.IsSorted(list) || len(slices.Compact(slices.Clone(list))) != len(list) {
				rep.Fail("pack", dir+"/templates.json", "ids are not ascending and unique")
			}
		}
		for _, id := range ids {
			if slices.Contains(templates.Withdrawn, id) {
				rep.Fail("pack", dir+"/templates.json", "%s is both active and withdrawn", id)
			}
		}
	}

	var scrub struct {
		Rules []struct {
			ID      string `json:"id"`
			Pattern string `json:"pattern"`
		} `json:"rules"`
	}
	if json.Unmarshal(raws["scrub_rules"], &scrub) == nil {
		seen := map[string]bool{}
		for _, r := range scrub.Rules {
			if seen[r.ID] {
				rep.Fail("pack", dir+"/scrub_rules.json", "rule id %q is used twice", r.ID)
			}
			seen[r.ID] = true
			if r.Pattern == "" {
				continue
			}
			err := CheckDialect(r.Pattern)
			if err == nil {
				_, err = regexpCompile(r.Pattern)
			}
			if err != nil {
				rep.Fail("pack", dir+"/scrub_rules.json", "rule %s: pattern outside the dialect: %v", r.ID, err)
			}
		}
	}

	var banks struct {
		AsOn    string `json:"as_on"`
		Issuers []struct {
			ID      string   `json:"id"`
			Headers []string `json:"headers"`
		} `json:"issuers"`
	}
	if json.Unmarshal(raws["bank_senders"], &banks) != nil {
		return
	}
	if _, err := time.Parse(time.DateOnly, banks.AsOn); err != nil {
		rep.Fail("pack", dir+"/bank_senders.json", "as_on %q is not a day", banks.AsOn)
	}
	var others map[uint64]bool
	if raw, ok := raws["sender_headers"]; ok {
		var err error
		if others, err = headerKeys(raw); err != nil {
			rep.Fail("pack", dir+"/sender_headers.bin", "%v", err)
		}
	}
	seen := map[string]bool{}
	for i, issuer := range banks.Issuers {
		if i > 0 && banks.Issuers[i-1].ID >= issuer.ID {
			rep.Fail("pack", dir+"/bank_senders.json", "issuer ids are not ascending and unique at %s", issuer.ID)
		}
		if !slices.IsSorted(issuer.Headers) {
			rep.Fail("pack", dir+"/bank_senders.json", "headers of %s are not ascending", issuer.ID)
		}
		for _, h := range issuer.Headers {
			if seen[h] {
				rep.Fail("pack", dir+"/bank_senders.json", "header %s is listed twice", h)
			}
			seen[h] = true
			if others[packKey(h)] {
				rep.Fail("pack", dir+"/bank_senders.json", "header %s is in both sender parts", h)
			}
		}
	}
}

// fxTable is the part fx_rates (data-pack.md section 15).
type fxTable struct {
	Currencies []string `json:"currencies"`
	Days       []struct {
		Date  string   `json:"date"`
		Rates []*int64 `json:"rates"`
	} `json:"days"`
}

func fxProblems(t fxTable) []string {
	var out []string
	if !slices.IsSorted(t.Currencies) {
		out = append(out, "currencies are not ascending")
	}
	last := ""
	for _, d := range t.Days {
		if _, err := time.Parse(time.DateOnly, d.Date); err != nil {
			out = append(out, fmt.Sprintf("%q is not a day", d.Date))
		}
		if d.Date <= last {
			out = append(out, "days are not ascending and unique at "+d.Date)
		}
		if len(d.Rates) != len(t.Currencies) {
			out = append(out, fmt.Sprintf("%s has %d rates for %d currencies", d.Date, len(d.Rates), len(t.Currencies)))
		}
		last = d.Date
	}
	return out
}

// parseRules is the part parse_rules (data-pack.md section 17).
type parseRules struct {
	Lists map[string][]string `json:"lists"`
}

// parseRuleProblems: words that say which way the money went say it one way only, and never
// that a payment was not made. The schema has the rest.
func parseRuleProblems(t parseRules) []string {
	notMade := []string{"failed", "scheduled", "initiated_words", "not_made", "wallet_failed", "wallet_pending"}
	var out []string
	for _, group := range [][]string{{"money_out", "money_in", "money_back", "back_nouns"}, {"wallet_out", "wallet_in", "wallet_back"}} {
		for i, a := range group {
			for _, b := range slices.Concat(group[i+1:], notMade) {
				for _, w := range t.Lists[a] {
					if slices.Contains(t.Lists[b], w) {
						out = append(out, fmt.Sprintf("%q is in %s and in %s", w, a, b))
					}
				}
			}
		}
	}
	return out
}

// walletList is the part wallets (data-pack.md section 16).
type walletList struct {
	Providers []struct {
		ID      string   `json:"id"`
		Headers []string `json:"headers"`
		Phrases []string `json:"phrases"`
	} `json:"providers"`
}

// walletProblems: ids, headers and phrases ascending, and no provider's phrase within
// another's. The schema has the rest, repeated entries included.
func walletProblems(t walletList) []string {
	var out []string
	for i, p := range t.Providers {
		if i > 0 && t.Providers[i-1].ID >= p.ID {
			out = append(out, "provider ids are not ascending and unique at "+p.ID)
		}
		if !slices.IsSorted(p.Headers) || !slices.IsSorted(p.Phrases) {
			out = append(out, "headers or phrases of "+p.ID+" are not ascending")
		}
		for j, other := range t.Providers {
			for _, phrase := range p.Phrases {
				within := func(o string) bool { return strings.Contains(" "+o+" ", " "+phrase+" ") }
				if i != j && slices.ContainsFunc(other.Phrases, within) {
					out = append(out, fmt.Sprintf("phrase %q of %s is in one of %s", phrase, p.ID, other.ID))
				}
			}
		}
	}
	return out
}

// CheckPack covers the golden fixture pack and the bundle.
func CheckPack(rep *Report, root string) {
	if _, err := os.Stat(filepath.Join(root, packSchemaPath)); err != nil {
		rep.Note("%s not found, data pack checks skipped", packSchemaPath)
		return
	}
	schemas, err := loadPackSchemas(root)
	if err != nil {
		rep.Fail("pack", packSchemaPath, "%v", err)
		return
	}
	checkGoldenPack(rep, root, schemas)
	checkBundle(rep, root, schemas)
	checkReleaseList(rep, root)
}

// checkReleaseList: checkReleasePack has a list of the bundle's files of its own, and only a
// release build runs it.
func checkReleaseList(rep *Report, root string) {
	raw, err := os.ReadFile(filepath.Join(root, packGradlePath))
	if err != nil {
		rep.Fail("pack", packGradlePath, "%v", err)
		return
	}
	files := make([]string, len(packPartList))
	for i, p := range packPartList {
		files[i] = strconv.Quote(p.file)
	}
	if want := "val PARTS = listOf(" + strings.Join(files, ", ") + ")"; !bytes.Contains(raw, []byte(want)) {
		rep.Fail("pack", packGradlePath, "checkReleasePack does not list the pack's files: want %s", want)
		return
	}
	rep.Pass()
}

func checkGoldenPack(rep *Report, root string, schemas *packSchemas) {
	read := func(p string) []byte {
		b, err := os.ReadFile(filepath.Join(root, p))
		if err != nil {
			rep.Fail("pack-fixture", p, "%v", err)
		}
		return b
	}
	var testKey struct {
		KeyID  string `json:"key_id"`
		Public []byte `json:"public_key_base64"`
	}
	signedPath := packFixtureDir + "/pack.json"
	tamperedPath := packFixtureDir + "/pack.tampered.json"
	signed, tampered := read(signedPath), read(tamperedPath)
	keyRaw, example := read(packTestKeyPath), read(packExamplePath)
	if signed == nil || tampered == nil || keyRaw == nil || example == nil {
		return
	}
	if err := json.Unmarshal(keyRaw, &testKey); err != nil || len(testKey.Public) != ed25519.PublicKeySize {
		rep.Fail("pack-fixture", packTestKeyPath, "no public key: %v", err)
		return
	}
	for _, f := range [][2]any{{signedPath, signed}, {tamperedPath, tampered}} {
		if err := validatePack(schemas.signed, f[1].([]byte)); err != nil {
			rep.Fail("pack-fixture", f[0].(string), "%v", err)
		}
	}
	if _, err := verifySignedPack(tampered, testKey.KeyID, testKey.Public); err == nil {
		rep.Fail("pack-fixture", tamperedPath, "the tampered copy verifies")
	} else {
		rep.Pass()
	}
	s, err := verifySignedPack(signed, testKey.KeyID, testKey.Public)
	if err != nil {
		rep.Fail("pack-fixture", signedPath, "%v", err)
		return
	}
	rep.Pass()
	if len(signed) > maxSignedPack {
		rep.Fail("pack-fixture", signedPath, "larger than %d bytes", maxSignedPack)
	}
	if c, err := canonicalJSON(signed); err != nil || !bytes.Equal(c, signed) {
		rep.Fail("pack-fixture", signedPath, "not canonical JSON")
	}
	if s.Manifest != string(example) {
		rep.Fail("pack-fixture", packExamplePath, "differs from the manifest string of %s", signedPath)
	}
	if err := validatePack(schemas.manifest, []byte(s.Manifest)); err != nil {
		rep.Fail("pack-fixture", signedPath, "manifest: %v", err)
		return
	}
	var m packManifest
	if err := json.Unmarshal([]byte(s.Manifest), &m); err != nil {
		rep.Fail("pack-fixture", signedPath, "manifest: %v", err)
		return
	}
	entries := checkPackParts(rep, root, packFixtureDir+"/parts", schemas)
	if entries != nil && !slices.Equal(entries, m.Parts) {
		rep.Fail("pack-fixture", signedPath, "the sizes or hashes of the parts are not the manifest's")
	}
}

func checkBundle(rep *Report, root string, schemas *packSchemas) {
	if !dirExists(filepath.Join(root, packBundleDir)) {
		rep.Note("%s not found, bundle checks skipped", packBundleDir)
		return
	}
	entries := checkPackParts(rep, root, packBundleDir, schemas)
	checkBundleTable(rep, root)

	// The version and time of the bundle are production's, once it has signed one.
	want := packManifest{CreatedAt: "2026-01-01T00:00:00Z", Format: 1, Parts: entries, Version: 1}
	if raw, err := os.ReadFile(filepath.Join(root, productionPath)); err == nil {
		var s signedPack
		var m packManifest
		if err := validatePack(schemas.signed, raw); err != nil {
			rep.Fail("pack", productionPath, "%v", err)
			return
		}
		if err := errors.Join(json.Unmarshal(raw, &s), json.Unmarshal([]byte(s.Manifest), &m)); err != nil {
			rep.Fail("pack", productionPath, "%v", err)
			return
		}
		want.CreatedAt, want.Version = m.CreatedAt, m.Version
	} else if !errors.Is(err, fs.ErrNotExist) {
		rep.Fail("pack", productionPath, "%v", err)
		return
	} else {
		rep.Note("%s not there yet: the bundle's catalog, lounges and templates are not proven to be production's (data-pack.md 12)", productionPath)
	}

	manifestPath := packBundleDir + "/manifest.json"
	raw, err := os.ReadFile(filepath.Join(root, manifestPath))
	if err != nil {
		rep.Fail("pack", manifestPath, "%v", err)
		return
	}
	if err := validatePack(schemas.manifest, raw); err != nil {
		rep.Fail("pack", manifestPath, "%v", err)
		return
	}
	if entries == nil {
		return
	}
	encoded, err := json.Marshal(want)
	if err == nil {
		encoded, err = canonicalJSON(encoded)
	}
	if err != nil || !bytes.Equal(encoded, raw) {
		rep.Fail("pack", manifestPath, "stale: run `uv run scraper pack-bundle` in scraper/")
		return
	}
	rep.Pass()
}

// checkBundleTable: the committed code table has one entry a line.
func checkBundleTable(rep *Report, root string) {
	raw, err := os.ReadFile(filepath.Join(root, packBundleDir, "mcc.json"))
	if err != nil {
		return // reported by checkPackParts
	}
	var t mccTable
	if json.Unmarshal(raw, &t) == nil && !mccOneEntryALine(raw, t) {
		rep.Fail("pack", packBundleDir+"/mcc.json", "write every entry of codes and ranges on a line of its own")
	}
}
