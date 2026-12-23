package main

import (
	"bytes"
	"fmt"
	"os"
	"strings"

	"github.com/santhosh-tekuri/jsonschema/v6"
	"golang.org/x/text/language"
	"golang.org/x/text/message"
)

var messagePrinter = message.NewPrinter(language.English)

// Schema wraps a compiled JSON Schema.
type Schema struct{ s *jsonschema.Schema }

func LoadSchema(path string) (*Schema, error) { return LoadSchemaRef(path, "") }

// LoadSchemaRef compiles the sub-schema at fragment (such as "#/$defs/x") of the schema file at path.
func LoadSchemaRef(path, fragment string) (*Schema, error) {
	b, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	doc, err := jsonschema.UnmarshalJSON(bytes.NewReader(b))
	if err != nil {
		return nil, fmt.Errorf("%s is not valid JSON: %w", path, err)
	}
	c := jsonschema.NewCompiler()
	const url = "mem://schema/main.json"
	if err := c.AddResource(url, doc); err != nil {
		return nil, err
	}
	s, err := c.Compile(url + fragment)
	if err != nil {
		return nil, fmt.Errorf("%s does not compile as a JSON Schema: %w", path, err)
	}
	return &Schema{s}, nil
}

// Validate checks raw JSON bytes; the error text lists every violation.
func (s *Schema) Validate(raw []byte) error {
	inst, err := jsonschema.UnmarshalJSON(bytes.NewReader(raw))
	if err != nil {
		return fmt.Errorf("invalid JSON: %w", err)
	}
	if err := s.s.Validate(inst); err != nil {
		var sb strings.Builder
		if ve, ok := err.(*jsonschema.ValidationError); ok {
			collectLeaves(ve, &sb)
		} else {
			sb.WriteString(err.Error())
		}
		return fmt.Errorf("%s", strings.TrimSpace(sb.String()))
	}
	return nil
}

func collectLeaves(ve *jsonschema.ValidationError, sb *strings.Builder) {
	if len(ve.Causes) == 0 {
		fmt.Fprintf(sb, "at /%s: %v; ", strings.Join(ve.InstanceLocation, "/"), ve.ErrorKind.LocalizedString(messagePrinter))
		return
	}
	for _, c := range ve.Causes {
		collectLeaves(c, sb)
	}
}
