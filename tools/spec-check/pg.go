package main

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
)

// CheckDatabase applies db/migrations in order to an empty scratch schema of the given
// database, then loads db/seeds/**/*.sql, and drops the schema again.
func CheckDatabase(rep *Report, root, url string) {
	migs := sqlFiles(filepath.Join(root, migrationsDir), true)
	if len(migs) == 0 {
		rep.Note("%s has no migrations, database check skipped", migrationsDir)
		return
	}
	seeds := sqlFiles(filepath.Join(root, seedsDir), false)
	if !dirExists(filepath.Join(root, seedsDir)) {
		rep.Note("%s not found, no seeds loaded", seedsDir)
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
		conn.Exec(context.Background(), "DROP SCHEMA IF EXISTS "+schema+" CASCADE")
	}()
	for _, f := range append(migs, seeds...) {
		sqlText, err := os.ReadFile(f)
		if err != nil {
			rep.Fail("database", rel(root, f), "%v", err)
			return
		}
		kind := "migration"
		if strings.Contains(f, string(filepath.Separator)+"seeds"+string(filepath.Separator)) {
			kind = "seed"
		}
		if _, err := conn.Exec(ctx, string(sqlText)); err != nil {
			rep.Fail("database", rel(root, f), "%s does not apply to an empty database: %v", kind, err)
			return
		}
		rep.Pass()
	}
}

func sqlFiles(dir string, skipDown bool) []string {
	var out []string
	for _, f := range walkFiles(dir, ".sql") {
		base := filepath.Base(f)
		if skipDown && (strings.Contains(base, ".down.") || strings.HasSuffix(base, "_down.sql")) {
			continue
		}
		out = append(out, f)
	}
	sort.Strings(out)
	return out
}

var _ = fmt.Sprintf
