package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"strings"
)

// The files derived from the operators' list of SMS headers (decisions.md D102):
// the phone's header-class file and bank-sender file (D104), and the issuers'
// headers the seeds load. They are what tools/sender-headers/gen.py writes from the
// list, so nobody edits one by hand. The list is not in the repository; without it
// the generator checks the files against each other, says so and passes.

const (
	senderHeadersGenerator = "tools/sender-headers/gen.py"
	senderHeadersAsset     = "app/core-parsing/src/main/resources/sender-headers.bin"
)

// CheckSenderHeaders runs the generator in --check mode.
func CheckSenderHeaders(rep *Report, root string) {
	if _, err := os.Stat(filepath.Join(root, senderHeadersGenerator)); err != nil {
		if _, err := os.Stat(filepath.Join(root, senderHeadersAsset)); err != nil {
			rep.Note("%s not found, skipped", senderHeadersGenerator)
			return
		}
		rep.Fail("sender-headers-current", senderHeadersGenerator, "the generator is missing, so %s cannot be checked against it", senderHeadersAsset)
		return
	}
	python, err := exec.LookPath("python3")
	if err != nil {
		rep.Note("python3 not found: %s was not compared with a fresh run of %s", senderHeadersAsset, senderHeadersGenerator)
		return
	}
	cmd := exec.Command(python, senderHeadersGenerator, "--check")
	cmd.Dir = root
	cmd.Env = append(os.Environ(), "PYTHONDONTWRITEBYTECODE=1")
	out, err := cmd.CombinedOutput()
	if err != nil {
		rep.Fail("sender-headers-current", senderHeadersAsset, "python3 %s --check: %v: %s", senderHeadersGenerator, err, strings.TrimSpace(string(out)))
		return
	}
	if strings.Contains(string(out), "is absent") {
		rep.Note("%s", strings.TrimSpace(strings.TrimPrefix(string(out), "gen.py: ")))
	}
	rep.Pass()
}
