package main

import (
	"flag"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
)

var reIssuerID = regexp.MustCompile(`^[a-z0-9][a-z0-9._-]{0,79}$`)

// SQLFile is the generated seed, relative to the library root.
const SQLFile = "templates-more-cards.sql"

func main() {
	root := flag.String("root", "..", "library root (db/seeds/templates-more/cards)")
	write := flag.Bool("write", false, "regenerate fixtures/ and "+SQLFile)
	flag.Parse()

	lib, err := LoadLibrary(*root)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(2)
	}
	problems := lib.Check()
	for _, p := range problems {
		fmt.Fprintln(os.Stderr, p)
	}
	if len(problems) > 0 {
		fmt.Fprintf(os.Stderr, "%d problem(s)\n", len(problems))
		os.Exit(1)
	}
	fmt.Printf("ok: %d senders, %d templates, %d samples\n",
		len(lib.Registry.Senders), len(lib.Templates), len(lib.Samples))
	if !*write {
		return
	}
	fx, err := lib.Fixtures()
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(2)
	}
	if err := os.RemoveAll(filepath.Join(*root, "fixtures")); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(2)
	}
	for rel, b := range fx {
		p := filepath.Join(*root, rel)
		if err := os.MkdirAll(filepath.Dir(p), 0o755); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(2)
		}
		if err := os.WriteFile(p, b, 0o644); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(2)
		}
	}
	sql, err := lib.SQL()
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(2)
	}
	if err := os.WriteFile(filepath.Join(*root, SQLFile), []byte(sql), 0o644); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(2)
	}
	fmt.Printf("wrote %d fixtures and %s\n", len(fx), SQLFile)
}
