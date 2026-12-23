// Command checker validates, generates and loads the seed SMS template library
// in db/seeds/templates.
//
//	go run . check     validate senders.json and library/*.json against
//	                   template.schema.json and rules T02 to T11, run every
//	                   sample, verify fixtures/ and seed.sql are up to date,
//	                   and run the shared spec fixtures as an engine self-test
//	go run . generate  rewrite fixtures/ and seed.sql from the JSON sources
//	go run . jvm-cases print every sample as a case for JvmCheck.java, which
//	                   confirms java.util.regex captures the same groups
//	go run . load      apply seed.sql to DATABASE_URL (or -database-url) and
//	                   verify the rows; -pre applies migration files first
//
// Paths default to the layout of the repository, relative to this directory.
package main

import (
	"bytes"
	"context"
	"flag"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"

	"cccompare.app/db/seeds/templates/checker/tpl"
)

func main() {
	if len(os.Args) < 2 {
		usage()
	}
	cmd := os.Args[1]
	fs := flag.NewFlagSet(cmd, flag.ExitOnError)
	root := fs.String("root", "..", "the db/seeds/templates directory")
	specs := fs.String("specs", "../../../../docs/specs", "the docs/specs directory")
	dbURL := fs.String("database-url", os.Getenv("DATABASE_URL"), "Postgres URL for load")
	var pre multiFlag
	fs.Var(&pre, "pre", "SQL file to apply before the seed (repeatable), e.g. ../../../migrations/0001_init.sql")
	_ = fs.Parse(os.Args[2:])

	v, err := tpl.NewValidator(filepath.Join(*specs, "template.schema.json"))
	if err != nil {
		fatal("load schema: %v", err)
	}
	switch cmd {
	case "check":
		os.Exit(runCheck(*root, *specs, v))
	case "generate":
		os.Exit(runGenerate(*root, v))
	case "jvm-cases":
		os.Exit(runJVMCases(*root, v))
	case "load":
		if *dbURL == "" {
			fatal("load needs -database-url or DATABASE_URL")
		}
		lib, errs := LoadLibrary(*root, v)
		if len(errs) > 0 {
			report("library", errs)
			os.Exit(1)
		}
		if err := Load(context.Background(), *dbURL, pre, filepath.Join(*root, "seed.sql"), lib); err != nil {
			fatal("load: %v", err)
		}
	default:
		usage()
	}
}

type multiFlag []string

func (m *multiFlag) String() string     { return strings.Join(*m, ",") }
func (m *multiFlag) Set(s string) error { *m = append(*m, s); return nil }

func usage() {
	fmt.Fprintln(os.Stderr, "usage: checker check|generate|load [-root dir] [-specs dir] [-database-url url] [-pre file.sql]")
	os.Exit(2)
}

func fatal(format string, a ...any) {
	fmt.Fprintf(os.Stderr, "checker: "+format+"\n", a...)
	os.Exit(1)
}

func report(section string, errs problems) {
	for _, e := range errs {
		fmt.Printf("FAIL %s: %s\n", section, e)
	}
}

func runGenerate(root string, v *tpl.Validator) int {
	lib, errs := LoadLibrary(root, v)
	runs, serrs := RunSamples(lib)
	errs = append(errs, serrs...)
	if len(errs) > 0 {
		report("library", errs)
		fmt.Println("not generating: fix the library first")
		return 1
	}
	fixtures, err := BuildFixtures(lib, runs)
	if err != nil {
		fatal("%v", err)
	}
	dir := filepath.Join(root, "fixtures")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		fatal("%v", err)
	}
	old, _ := filepath.Glob(filepath.Join(dir, "*.json"))
	for _, f := range old {
		if _, keep := fixtures[filepath.Base(f)]; !keep {
			_ = os.Remove(f)
		}
	}
	for name, b := range fixtures {
		if err := os.WriteFile(filepath.Join(dir, name), b, 0o644); err != nil {
			fatal("%v", err)
		}
	}
	if err := os.WriteFile(filepath.Join(root, "seed.sql"), BuildSQL(lib), 0o644); err != nil {
		fatal("%v", err)
	}
	fmt.Printf("wrote %d fixtures and seed.sql (%d templates, %d senders)\n", len(fixtures), len(lib.Templates), len(lib.Registry.Senders))
	return 0
}

func runCheck(root, specs string, v *tpl.Validator) int {
	failed := false
	// 1. The engine itself must pass the shared conformance fixtures.
	n, cf := tpl.RunConformanceDir(v, filepath.Join(specs, "fixtures", "templates"))
	for _, f := range cf {
		fmt.Printf("FAIL spec fixture %s\n", f)
	}
	fmt.Printf("spec conformance fixtures: %d run, %d failed\n", n, len(cf))
	failed = failed || len(cf) > 0 || n == 0

	// 2. Registry and templates.
	lib, errs := LoadLibrary(root, v)
	report("library", errs)
	active, candidate := 0, 0
	for _, t := range lib.Templates {
		if t.Status == "active" {
			active++
		} else {
			candidate++
		}
	}
	fmt.Printf("registry: %d issuers, %d senders; templates: %d valid (%d active, %d candidate), %d problems\n",
		len(lib.Registry.Issuers), len(lib.Registry.Senders), len(lib.Templates), active, candidate, len(errs))
	failed = failed || len(errs) > 0

	// 3. Samples against the whole library.
	runs, serrs := RunSamples(lib)
	report("sample", serrs)
	pos, neg := 0, 0
	for _, r := range runs {
		if r.Sample.TemplateID == nil {
			neg++
		} else {
			pos++
		}
	}
	fmt.Printf("samples: %d positive, %d negative, %d problems\n", pos, neg, len(serrs))
	failed = failed || len(serrs) > 0

	// 4. Generated files must be current, and every fixture must run.
	if len(errs) == 0 && len(serrs) == 0 {
		fixtures, err := BuildFixtures(lib, runs)
		if err != nil {
			fatal("%v", err)
		}
		stale := 0
		names := make([]string, 0, len(fixtures))
		for name := range fixtures {
			names = append(names, name)
		}
		sort.Strings(names)
		for _, name := range names {
			disk, err := os.ReadFile(filepath.Join(root, "fixtures", name))
			if err != nil || !bytes.Equal(disk, fixtures[name]) {
				fmt.Printf("FAIL fixtures/%s is missing or stale; run: go run . generate\n", name)
				stale++
				continue
			}
			if err := tpl.RunFixture(v, disk); err != nil {
				fmt.Printf("FAIL fixtures/%s: %v\n", name, err)
				stale++
			}
		}
		onDisk, _ := filepath.Glob(filepath.Join(root, "fixtures", "*.json"))
		for _, f := range onDisk {
			if _, ok := fixtures[filepath.Base(f)]; !ok {
				fmt.Printf("FAIL fixtures/%s has no sample; run: go run . generate\n", filepath.Base(f))
				stale++
			}
		}
		fmt.Printf("seed fixtures: %d checked, %d problems\n", len(fixtures), stale)
		disk, err := os.ReadFile(filepath.Join(root, "seed.sql"))
		if err != nil || !bytes.Equal(disk, BuildSQL(lib)) {
			fmt.Println("FAIL seed.sql is missing or stale; run: go run . generate")
			stale++
		} else {
			fmt.Println("seed.sql: current")
		}
		failed = failed || stale > 0
	}
	if failed {
		fmt.Println("RESULT: FAIL")
		return 1
	}
	fmt.Println("RESULT: OK")
	return 0
}
