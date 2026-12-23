package platform

import (
	"context"
	"errors"
	"fmt"
	"io/fs"
	"log/slog"
	"os"
	"path/filepath"
	"sort"
	"strings"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

const (
	migrationLockSQL   = `SELECT pg_advisory_lock(hashtext('schema_migrations'))`
	migrationUnlockSQL = `SELECT pg_advisory_unlock(hashtext('schema_migrations'))`
	migrationTableSQL  = `CREATE TABLE IF NOT EXISTS schema_migrations (
    name       text PRIMARY KEY,
    applied_at timestamptz NOT NULL DEFAULT now()
)`
	// SeedPrefix marks seed rows in schema_migrations.
	SeedPrefix = "seed:"
)

// Migrate applies every migrationsDir/*.sql not yet recorded in
// schema_migrations, in lexical filename order, then every seedsDir/*.sql the
// same way (recorded as "seed:<name>"). Each file and its record commit in one
// transaction. A session advisory lock serialises concurrent runners. A
// missing seeds directory is not an error; a missing migrations directory is.
func Migrate(ctx context.Context, db *pgxpool.Pool, migrationsDir, seedsDir string, log *slog.Logger) error {
	if log == nil {
		log = slog.New(slog.DiscardHandler)
	}
	migrations, err := listSQLFiles(migrationsDir)
	if err != nil {
		return fmt.Errorf("migrations: read %s: %w", migrationsDir, err)
	}
	seeds, err := listSQLFiles(seedsDir)
	if err != nil {
		if !errors.Is(err, fs.ErrNotExist) {
			return fmt.Errorf("migrations: read seeds %s: %w", seedsDir, err)
		}
		seeds = nil
	}

	conn, err := db.Acquire(ctx)
	if err != nil {
		return fmt.Errorf("migrations: acquire connection: %w", err)
	}
	defer conn.Release()

	if _, err := conn.Exec(ctx, migrationLockSQL); err != nil {
		return fmt.Errorf("migrations: take advisory lock: %w", err)
	}
	defer func() {
		// Use a fresh context so the lock is released even if ctx was cancelled.
		if _, err := conn.Exec(context.WithoutCancel(ctx), migrationUnlockSQL); err != nil {
			log.Error("migrations: release advisory lock", "err", err)
			// Do not return a connection that may still hold the lock.
			_ = conn.Conn().Close(context.WithoutCancel(ctx))
		}
	}()

	if _, err := conn.Exec(ctx, migrationTableSQL); err != nil {
		return fmt.Errorf("migrations: create schema_migrations: %w", err)
	}

	applied, err := appliedNames(ctx, conn.Conn())
	if err != nil {
		return err
	}

	run := func(dir, prefix string, files []string) error {
		for _, file := range files {
			name := prefix + strings.TrimSuffix(file, ".sql")
			if applied[name] {
				continue
			}
			body, err := os.ReadFile(filepath.Join(dir, file))
			if err != nil {
				return fmt.Errorf("migrations: read %s: %w", file, err)
			}
			if err := applyOne(ctx, conn.Conn(), name, string(body)); err != nil {
				return err
			}
			applied[name] = true
			log.Info("migration applied", "name", name)
		}
		return nil
	}
	if err := run(migrationsDir, "", migrations); err != nil {
		return err
	}
	return run(seedsDir, SeedPrefix, seeds)
}

// applyOne runs body and records name in one transaction. Exec without
// arguments uses the simple query protocol, so a file may hold many statements.
func applyOne(ctx context.Context, conn *pgx.Conn, name, body string) error {
	tx, err := conn.Begin(ctx)
	if err != nil {
		return fmt.Errorf("migrations: begin %s: %w", name, err)
	}
	defer tx.Rollback(context.WithoutCancel(ctx)) //nolint:errcheck // no-op after commit

	if strings.TrimSpace(body) != "" {
		if _, err := tx.Exec(ctx, body); err != nil {
			return fmt.Errorf("migrations: apply %s: %w", name, err)
		}
	}
	if _, err := tx.Exec(ctx, `INSERT INTO schema_migrations (name) VALUES ($1)`, name); err != nil {
		return fmt.Errorf("migrations: record %s: %w", name, err)
	}
	if err := tx.Commit(ctx); err != nil {
		return fmt.Errorf("migrations: commit %s: %w", name, err)
	}
	return nil
}

func appliedNames(ctx context.Context, conn *pgx.Conn) (map[string]bool, error) {
	rows, err := conn.Query(ctx, `SELECT name FROM schema_migrations`)
	if err != nil {
		return nil, fmt.Errorf("migrations: list applied: %w", err)
	}
	names, err := pgx.CollectRows(rows, pgx.RowTo[string])
	if err != nil {
		return nil, fmt.Errorf("migrations: list applied: %w", err)
	}
	out := make(map[string]bool, len(names))
	for _, n := range names {
		out[n] = true
	}
	return out, nil
}

// listSQLFiles returns the regular *.sql file names in dir, sorted lexically.
func listSQLFiles(dir string) ([]string, error) {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil, err
	}
	var out []string
	for _, e := range entries {
		if !e.Type().IsRegular() || !strings.HasSuffix(e.Name(), ".sql") {
			continue
		}
		out = append(out, e.Name())
	}
	sort.Strings(out)
	return out, nil
}
