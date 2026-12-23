package main

import (
	"fmt"
	"io"
	"sort"
)

// Report collects the outcome of every check.
type Report struct {
	Fails  []string
	Notes  []string
	Passed int
}

func (r *Report) Fail(check, file, format string, a ...any) {
	r.Fails = append(r.Fails, fmt.Sprintf("FAIL [%s] %s: %s", check, file, fmt.Sprintf(format, a...)))
}

func (r *Report) Note(format string, a ...any) {
	r.Notes = append(r.Notes, fmt.Sprintf(format, a...))
}

func (r *Report) Pass() { r.Passed++ }

// Print writes notices, failures and a summary.
func (r *Report) Print(w io.Writer) {
	for _, n := range r.Notes {
		_, _ = fmt.Fprintln(w, "NOTICE:", n)
	}
	sort.Strings(r.Fails)
	for _, f := range r.Fails {
		_, _ = fmt.Fprintln(w, f)
	}
	if len(r.Fails) == 0 {
		_, _ = fmt.Fprintf(w, "spec-check: OK (%d checks passed)\n", r.Passed)
	} else {
		_, _ = fmt.Fprintf(w, "spec-check: CONTRACT DRIFT DETECTED: %d failure(s), %d check(s) passed\n", len(r.Fails), r.Passed)
	}
}
