package engine

import (
	"bytes"
	"encoding/json"
	"fmt"
	"math/big"
	"regexp"
	"unicode/utf8"
)

// Structural rules of template.schema.json (rule T01), hand-coded so the
// module needs no JSON Schema library. Keep in step with the schema file; the
// conformance tests run every fixture through this code.

var (
	reID          = regexp.MustCompile(`^[a-z0-9][a-z0-9-]{2,63}$`)
	reSender      = regexp.MustCompile(`^[A-Z0-9]{2,20}$`)
	reGroupName   = regexp.MustCompile(`^[a-z][a-zA-Z0-9]{0,31}$`)
	reDateFormatS = regexp.MustCompile(`^[dMyONTHmon \-/.,']{1,24}$`)
	reTimeFormatS = regexp.MustCompile(`^[Hhmsa:. ]{1,16}$`)
)

var requiredProps = []string{"format_version", "id", "version", "senders", "event_type", "rail",
	"funding_source", "pattern", "fields", "priority", "status", "origin"}

var knownProps = map[string]bool{
	"format_version": true, "id": true, "version": true, "senders": true, "event_type": true, "rail": true,
	"funding_source": true, "pattern": true, "fields": true, "priority": true, "status": true, "origin": true,
	"description": true, "scrubbed_sample": true,
}

func schemaErr(format string, a ...any) *RuleError {
	return &RuleError{Code: "T01", Detail: fmt.Sprintf(format, a...)}
}

// checkSchema validates raw template JSON against template.schema.json.
func checkSchema(raw []byte) *RuleError {
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.UseNumber()
	var v any
	if err := dec.Decode(&v); err != nil {
		return schemaErr("not valid JSON")
	}
	if dec.More() {
		return schemaErr("trailing data after the template object")
	}
	obj, ok := v.(map[string]any)
	if !ok {
		return schemaErr("template is not an object")
	}
	for k := range obj {
		if !knownProps[k] {
			return schemaErr("unknown property %q", k)
		}
	}
	for _, k := range requiredProps {
		if _, ok := obj[k]; !ok {
			return schemaErr("missing property %q", k)
		}
	}

	if n, ok := asInteger(obj["format_version"]); !ok || n.Cmp(big.NewInt(1)) != 0 {
		return schemaErr("format_version must be 1")
	}
	if s, ok := obj["id"].(string); !ok || !reID.MatchString(s) {
		return schemaErr("id does not match ^[a-z0-9][a-z0-9-]{2,63}$")
	}
	if n, ok := asInteger(obj["version"]); !ok || n.Cmp(big.NewInt(1)) < 0 || n.Cmp(big.NewInt(9007199254740991)) > 0 {
		return schemaErr("version must be an integer from 1 to 2^53-1")
	}
	senders, ok := obj["senders"].([]any)
	if !ok || len(senders) < 1 || len(senders) > 50 {
		return schemaErr("senders must be an array of 1 to 50 items")
	}
	seen := map[string]bool{}
	for _, s := range senders {
		str, ok := s.(string)
		if !ok || !reSender.MatchString(str) {
			return schemaErr("sender does not match ^[A-Z0-9]{2,20}$")
		}
		if seen[str] {
			return schemaErr("senders must be unique")
		}
		seen[str] = true
	}
	if s, ok := obj["event_type"].(string); !ok || !contains(EventTypes, s) {
		return schemaErr("unknown event_type")
	}
	if r := obj["rail"]; r != nil {
		if s, ok := r.(string); !ok || !contains(Rails, s) {
			return schemaErr("unknown rail")
		}
	}
	if s, ok := obj["funding_source"].(string); !ok || !contains(FundingSources, s) {
		return schemaErr("unknown funding_source")
	}
	if s, ok := obj["pattern"].(string); !ok || utf8.RuneCountInString(s) < 1 || utf8.RuneCountInString(s) > 1000 {
		return schemaErr("pattern must be a string of 1 to 1000 code points")
	}
	if e := checkFieldsSchema(obj["fields"]); e != nil {
		return e
	}
	if n, ok := asInteger(obj["priority"]); !ok || n.Sign() < 0 || n.Cmp(big.NewInt(1000)) > 0 {
		return schemaErr("priority must be an integer from 0 to 1000")
	}
	if s, ok := obj["status"].(string); !ok || !contains([]string{"candidate", "active", "withdrawn"}, s) {
		return schemaErr("unknown status")
	}
	if s, ok := obj["origin"].(string); !ok || !contains([]string{"curated", "generated"}, s) {
		return schemaErr("unknown origin")
	}
	if d, present := obj["description"]; present {
		if s, ok := d.(string); !ok || utf8.RuneCountInString(s) > 500 {
			return schemaErr("description must be a string of at most 500 code points")
		}
	}
	if d, present := obj["scrubbed_sample"]; present {
		if s, ok := d.(string); !ok || utf8.RuneCountInString(s) < 1 || utf8.RuneCountInString(s) > 2000 {
			return schemaErr("scrubbed_sample must be a string of 1 to 2000 code points")
		}
	}
	return nil
}

func checkFieldsSchema(v any) *RuleError {
	fields, ok := v.(map[string]any)
	if !ok || len(fields) < 1 {
		return schemaErr("fields must be a non-empty object")
	}
	for name, spec := range fields {
		typ, known := fieldTypes[name]
		if !known {
			return schemaErr("unknown field %q", name)
		}
		obj, ok := spec.(map[string]any)
		if !ok {
			return schemaErr("field %q must be an object", name)
		}
		wantFormat := typ == typeDate || typ == typeTime
		for k := range obj {
			if k != "group" && !(k == "format" && wantFormat) {
				return schemaErr("field %q has unknown property %q", name, k)
			}
		}
		g, ok := obj["group"].(string)
		if !ok || !reGroupName.MatchString(g) {
			return schemaErr("field %q: group must match ^[a-z][a-zA-Z0-9]{0,31}$", name)
		}
		if wantFormat {
			f, ok := obj["format"].(string)
			if !ok {
				return schemaErr("field %q: format is required", name)
			}
			re := reDateFormatS
			if typ == typeTime {
				re = reTimeFormatS
			}
			if !re.MatchString(f) {
				return schemaErr("field %q: format has characters outside the allowed set", name)
			}
		}
	}
	return nil
}

// asInteger reports whether v is a JSON number with no fractional part.
func asInteger(v any) (*big.Int, bool) {
	n, ok := v.(json.Number)
	if !ok {
		return nil, false
	}
	r, ok := new(big.Rat).SetString(string(n))
	if !ok || !r.IsInt() {
		return nil, false
	}
	return r.Num(), true
}
