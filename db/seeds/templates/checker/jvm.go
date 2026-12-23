package main

import (
	"encoding/base64"
	"fmt"
	"regexp"
	"strings"
	"time"

	"thecodepapaya.dev/cardmaxxing/db/seeds/templates/checker/tpl"
)

// runJVMCases prints one line per (sample, template tried): the pattern, the
// canonical text and the groups Go's regexp captured, so JvmCheck.java can
// confirm that java.util.regex (flags 0, Matcher.find) agrees exactly.
// Format: b64(pattern) TAB b64(text) TAB "nomatch" | name=b64(value)|name=- ...
func runJVMCases(root string, v *tpl.Validator) int {
	lib, errs := LoadLibrary(root, v)
	if len(errs) > 0 {
		report("library", errs)
		return 1
	}
	enc := base64.StdEncoding.EncodeToString
	byID := map[string]*tpl.Template{}
	for _, t := range lib.Templates {
		byID[t.ID] = t
	}
	e, _ := tpl.NewEngine(lib.Templates)
	for _, s := range lib.Samples {
		received, _ := time.Parse(time.RFC3339, s.ReceivedAt)
		out := e.Process(tpl.Input{Sender: s.Sender, Body: s.SMS, ReceivedAt: received}, nil)
		for _, a := range out.Attempts {
			t := byID[a.TemplateID]
			re := regexp.MustCompile(t.Pattern)
			loc := re.FindStringSubmatchIndex(out.CanonicalText)
			var groups []string
			if loc == nil {
				groups = []string{"nomatch"}
			} else {
				for i, name := range re.SubexpNames() {
					if name == "" {
						continue
					}
					if loc[2*i] < 0 {
						groups = append(groups, name+"=-")
					} else {
						groups = append(groups, name+"="+enc([]byte(out.CanonicalText[loc[2*i]:loc[2*i+1]])))
					}
				}
			}
			fmt.Printf("%s\t%s\t%s\n", enc([]byte(t.Pattern)), enc([]byte(out.CanonicalText)), strings.Join(groups, "|"))
		}
	}
	return 0
}
