package main

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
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
// The API applies SEEDS_DIR/*.sql only, while db/seeds keeps its SQL in per-topic
// subdirectories that the API image flattens (deploy/api.Dockerfile, seeds stage).
// The seed files are taken in that same flattened order, read from the Dockerfile,
// and a seed file the flattening would leave out is a failure.
func CheckDatabase(rep *Report, root, url string) {
	migs := topLevelSQL(filepath.Join(root, migrationsDir))
	if len(migs) == 0 {
		rep.Note("%s has no migrations, database check skipped", migrationsDir)
		return
	}
	if !dirExists(filepath.Join(root, seedsDir)) {
		rep.Note("%s not found, no seeds loaded", seedsDir)
	}
	seeds, missed, how := flattenedSeeds(root)
	rep.Note("seed files taken %s: %d file(s)", how, len(seeds))
	for _, f := range missed {
		rep.Fail("database", rel(root, f), "seed file is below the top level of %s and not in a directory the API image flattens (%s), so it is never applied", seedsDir, apiDockerfile)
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
	defer conn.Close(context.Background())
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

const apiDockerfile = "deploy/api.Dockerfile"

// seedDirsRe reads the subdirectory list of the seeds stage:
//
//	for d in catalog lounges templates ...; do
var seedDirsRe = regexp.MustCompile(`(?m)for d in ([A-Za-z0-9_./ \-]+); do`)

// flattenedSeeds returns the seed files in the order the API image applies them:
// for each subdirectory listed in deploy/api.Dockerfile, its own *.sql files (not
// recursive), named <10*(i+1)>_<dir with / as ->_<file>, then the top-level files;
// all sorted by that flattened name as the runner does. missed lists subdirectory
// seed files that list does not cover. Without the Dockerfile only top-level files
// are taken, as the bare runner would.
func flattenedSeeds(root string) (files, missed []string, how string) {
	sd := filepath.Join(root, seedsDir)
	type item struct{ name, path string }
	var items []item
	covered := map[string]bool{}
	how = "from the top level of " + seedsDir + " only (" + apiDockerfile + " not found or has no seeds stage)"
	if b, err := os.ReadFile(filepath.Join(root, apiDockerfile)); err == nil {
		if m := seedDirsRe.FindSubmatch(b); m != nil {
			how = "in the order " + apiDockerfile + " flattens them"
			for i, d := range strings.Fields(string(m[1])) {
				for _, f := range topLevelSQL(filepath.Join(sd, filepath.FromSlash(d))) {
					covered[f] = true
					items = append(items, item{fmt.Sprintf("%d_%s_%s", 10*(i+1), strings.ReplaceAll(d, "/", "-"), filepath.Base(f)), f})
				}
			}
		}
	}
	for _, f := range topLevelSQL(sd) {
		covered[f] = true
		items = append(items, item{filepath.Base(f), f})
	}
	sort.SliceStable(items, func(i, j int) bool { return items[i].name < items[j].name })
	for _, it := range items {
		files = append(files, it.path)
	}
	for _, f := range subdirSQL(sd) {
		if !covered[f] {
			missed = append(missed, f)
		}
	}
	return files, missed, how
}

func applyInTx(ctx context.Context, conn *pgx.Conn, sqlText string) error {
	// Simple protocol so a file may hold several statements, as the API runner's Exec does.
	if _, err := conn.Exec(ctx, "BEGIN"); err != nil {
		return err
	}
	if _, err := conn.Exec(ctx, sqlText); err != nil {
		conn.Exec(context.Background(), "ROLLBACK")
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
