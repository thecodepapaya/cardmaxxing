package main

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
)

// CheckDatabase follows the Migrate contract of server-interfaces.md 3.2: the top-level
// *.sql files of db/migrations, then the seed files, each in lexical order and each
// in its own transaction, applied here to an empty scratch schema of the given database
// that is dropped again afterwards.
//
// The API applies SEEDS_DIR/*.sql only, and the API image bakes in the top-level
// db/seeds/*.sql unchanged (deploy/api.Dockerfile, seeds stage); the subdirectories
// of db/seeds hold only inputs. So the seed files are the top-level ones, and a .sql
// file below the top level is a failure: it would never be applied.
func CheckDatabase(rep *Report, root, url string) {
	migs := topLevelSQL(filepath.Join(root, migrationsDir))
	if len(migs) == 0 {
		rep.Note("%s has no migrations, database check skipped", migrationsDir)
		return
	}
	if !dirExists(filepath.Join(root, seedsDir)) {
		rep.Note("%s not found, no seeds loaded", seedsDir)
	}
	seeds := topLevelSQL(filepath.Join(root, seedsDir))
	rep.Note("seed files taken from the top level of %s: %d file(s)", seedsDir, len(seeds))
	for _, f := range subdirSQL(filepath.Join(root, seedsDir)) {
		rep.Fail("database", rel(root, f), "seed file is below the top level of %s, which is all the API (and its image) applies, so it is never applied", seedsDir)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	cfg, err := pgx.ParseConfig(url)
	if err != nil {
		rep.Fail("database", "database url", "cannot parse: %v", err)
		return
	}
	var b [6]byte
	rand.Read(b[:])
	schema := "spec_check_" + hex.EncodeToString(b[:])
	if cfg.RuntimeParams == nil {
		cfg.RuntimeParams = map[string]string{}
	}
	cfg.RuntimeParams["search_path"] = schema
	conn, err := pgx.ConnectConfig(ctx, cfg)
	if err != nil {
		rep.Fail("database", "database url", "cannot connect: %v", err)
		return
	}
	defer func() { _ = conn.Close(context.Background()) }()
	if _, err := conn.Exec(ctx, "CREATE SCHEMA "+schema); err != nil {
		rep.Fail("database", "database url", "cannot create scratch schema: %v", err)
		return
	}
	defer func() {
		if _, err := conn.Exec(context.Background(), "DROP SCHEMA IF EXISTS "+schema+" CASCADE"); err != nil {
			rep.Note("could not drop scratch schema %s, drop it by hand: %v", schema, err)
		}
	}()
	apply := func(kind string, files []string) bool {
		for _, f := range files {
			sqlText, err := os.ReadFile(f)
			if err != nil {
				rep.Fail("database", rel(root, f), "%v", err)
				return false
			}
			if err := applyInTx(ctx, conn, string(sqlText)); err != nil {
				rep.Fail("database", rel(root, f), "%s does not apply to an empty database: %v", kind, err)
				return false
			}
			rep.Pass()
		}
		return true
	}
	if apply("migration", migs) {
		apply("seed", seeds)
	}
}

func applyInTx(ctx context.Context, conn *pgx.Conn, sqlText string) error {
	// Simple protocol so a file may hold several statements, as the API runner's Exec does.
	if _, err := conn.Exec(ctx, "BEGIN"); err != nil {
		return err
	}
	if _, err := conn.Exec(ctx, sqlText); err != nil {
		// Best effort: the original error is the one worth returning.
		_, _ = conn.Exec(context.Background(), "ROLLBACK")
		return err
	}
	_, err := conn.Exec(ctx, "COMMIT")
	return err
}

// topLevelSQL lists dir/*.sql (no recursion, no filtering), sorted lexically.
func topLevelSQL(dir string) []string {
	ents, err := os.ReadDir(dir)
	if err != nil {
		return nil
	}
	var out []string
	for _, e := range ents {
		if !e.IsDir() && strings.HasSuffix(e.Name(), ".sql") {
			out = append(out, filepath.Join(dir, e.Name()))
		}
	}
	sort.Strings(out)
	return out
}

func subdirSQL(dir string) []string {
	top := map[string]bool{}
	for _, f := range topLevelSQL(dir) {
		top[f] = true
	}
	var out []string
	for _, f := range walkFiles(dir, ".sql") {
		if !top[f] {
			out = append(out, f)
		}
	}
	return out
}
