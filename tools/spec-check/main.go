// Command spec-check fails with a clear message on any drift between the written
// contracts in docs/specs and the fixtures, seeds, migrations and API description
// that implement them.
package main

import (
	"flag"
	"os"
	"path/filepath"
)

// Run executes every check against the repository at root.
func Run(root, dbURL string) *Report {
	rep := &Report{}
	ts := loadSchemaOpt(rep, root, templateSchemaPath)
	cs := loadSchemaOpt(rep, root, catalogSchemaPath)
	CheckTemplates(rep, root, ts)
	CheckCatalog(rep, root, cs)
	CheckBenefits(rep, root, cs)
	CheckScrub(rep, root)
	CheckGeneric(rep, root)
	CheckSenderHeaders(rep, root)
	CheckPack(rep, root)
	CheckOpenAPI(rep, root)
	CheckPII(rep, root)
	if dbURL != "" {
		CheckDatabase(rep, root, dbURL)
	} else {
		rep.Note("no database URL given (-db or SPEC_CHECK_DATABASE_URL): migrations and seeds were not applied")
	}
	return rep
}

func findRoot() string {
	dir, _ := os.Getwd()
	for d := dir; ; d = filepath.Dir(d) {
		if dirExists(filepath.Join(d, "docs", "specs")) {
			return d
		}
		if filepath.Dir(d) == d {
			return dir
		}
	}
}

func main() {
	root := flag.String("root", "", "repository root (default: nearest parent containing docs/specs)")
	db := flag.String("db", os.Getenv("SPEC_CHECK_DATABASE_URL"), "Postgres URL; when set, migrations and seeds are applied to a scratch schema")
	flag.Parse()
	if *root == "" {
		*root = findRoot()
	}
	rep := Run(*root, *db)
	rep.Print(os.Stdout)
	if len(rep.Fails) > 0 {
		os.Exit(1)
	}
}
