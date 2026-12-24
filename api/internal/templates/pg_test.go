package templates

import (
	"context"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

// Database tests run against TEST_DATABASE_URL when it is set (CI provides a
// service container), otherwise against a throwaway postgres container that
// TestMain starts on a random loopback port and removes at the end. Without
// either, database tests are skipped.

const testPostgresImage = "postgres:19"

var (
	adminURL    string // superuser URL of the server; each test gets its own database
	skipDBMsg   string
	dbCounter   atomic.Int64
	containerID string
)

func TestMain(m *testing.M) {
	adminURL = os.Getenv("TEST_DATABASE_URL")
	if adminURL == "" {
		if err := startContainer(); err != nil {
			skipDBMsg = "no TEST_DATABASE_URL and docker postgres unavailable: " + err.Error()
		}
	}
	if skipDBMsg != "" && (os.Getenv("CI") != "" || os.Getenv("REQUIRE_DB") != "") {
		fmt.Fprintln(os.Stderr, "database tests are required (CI or REQUIRE_DB set): "+skipDBMsg)
		os.Exit(1)
	}
	code := m.Run()
	if containerID != "" {
		_ = exec.Command("docker", "rm", "-f", "-v", containerID).Run()
	}
	os.Exit(code)
}

func startContainer() error {
	if _, err := exec.LookPath("docker"); err != nil {
		return err
	}
	out, err := exec.Command("docker", "run", "-d", "--rm",
		"-e", "POSTGRES_USER=test", "-e", "POSTGRES_PASSWORD=test", "-e", "POSTGRES_DB=postgres",
		"-p", "127.0.0.1::5432", testPostgresImage).Output()
	if err != nil {
		return fmt.Errorf("docker run: %w", err)
	}
	containerID = strings.TrimSpace(string(out))
	out, err = exec.Command("docker", "port", containerID, "5432/tcp").Output()
	if err != nil {
		return fmt.Errorf("docker port: %w", err)
	}
	hostPort := strings.TrimSpace(strings.Split(strings.TrimSpace(string(out)), "\n")[0])
	adminURL = fmt.Sprintf("postgres://test:test@%s/postgres?sslmode=disable", hostPort)

	deadline := time.Now().Add(60 * time.Second)
	for {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		conn, err := pgx.Connect(ctx, adminURL)
		if err == nil {
			err = conn.Ping(ctx)
			_ = conn.Close(ctx)
		}
		cancel()
		if err == nil {
			return nil
		}
		if time.Now().After(deadline) {
			return fmt.Errorf("postgres did not become ready: %w", err)
		}
		time.Sleep(500 * time.Millisecond)
	}
}

// newTestPool creates a fresh database for the test and returns a pool on it.
func newTestPool(t *testing.T) *pgxpool.Pool {
	t.Helper()
	if skipDBMsg != "" {
		t.Skip(skipDBMsg)
	}
	ctx := context.Background()
	name := fmt.Sprintf("templates_test_%d_%d", os.Getpid(), dbCounter.Add(1))

	admin, err := pgx.Connect(ctx, adminURL)
	if err != nil {
		t.Fatalf("connect admin: %v", err)
	}
	defer func() { _ = admin.Close(ctx) }()
	if _, err := admin.Exec(ctx, "CREATE DATABASE "+name); err != nil {
		t.Fatalf("create database: %v", err)
	}

	pool, err := platform.OpenPool(ctx, dbURL(t, name))
	if err != nil {
		t.Fatalf("open pool: %v", err)
	}
	applySchema(t, pool)
	if got := currentDatabase(t, pool); got != name {
		t.Fatalf("connected to %q, want %q", got, name)
	}
	t.Cleanup(func() {
		pool.Close()
		admin, err := pgx.Connect(context.Background(), adminURL)
		if err != nil {
			return
		}
		defer func() { _ = admin.Close(context.Background()) }()
		_, _ = admin.Exec(context.Background(), "DROP DATABASE IF EXISTS "+name+" WITH (FORCE)")
	})
	return pool
}

func currentDatabase(t *testing.T, pool *pgxpool.Pool) string {
	t.Helper()
	var name string
	if err := pool.QueryRow(context.Background(), "SELECT current_database()").Scan(&name); err != nil {
		t.Fatalf("current_database: %v", err)
	}
	return name
}

// dbURL returns a connection URL for the named database on the test server.
func dbURL(t *testing.T, database string) string {
	t.Helper()
	i := strings.LastIndex(adminURL, "/")
	q := strings.Index(adminURL[i:], "?")
	if q < 0 {
		return adminURL[:i+1] + database
	}
	return adminURL[:i+1] + database + adminURL[i+q:]
}

// applySchema runs the project's migrations, in order, against the fresh database.
func applySchema(t *testing.T, pool *pgxpool.Pool) {
	t.Helper()
	files, err := filepath.Glob("../../../db/migrations/*.sql")
	if err != nil || len(files) == 0 {
		t.Fatalf("no migrations found: %v", err)
	}
	for _, f := range files { // Glob sorts them
		sql, err := os.ReadFile(f)
		if err != nil {
			t.Fatalf("read migration: %v", err)
		}
		if _, err := pool.Exec(context.Background(), string(sql)); err != nil {
			t.Fatalf("apply %s: %v", filepath.Base(f), err)
		}
	}
}
