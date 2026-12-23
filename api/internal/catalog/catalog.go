// Package catalog serves the signed card catalog snapshots stored in
// catalog_snapshots. The API never re-serialises a snapshot: the bytes and the
// signature envelope reach the phone exactly as the scraper stored them.
package catalog

import (
	"context"
	"crypto/ed25519"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

const (
	immutableCache   = "public, max-age=31536000, immutable"
	defaultChangeLim = 100
	maxChangeLim     = 500
)

// Envelope is the signature envelope of catalog-schema.md section 6.
type Envelope struct {
	Format          int    `json:"format"`
	Algorithm       string `json:"algorithm"`
	KeyID           string `json:"key_id"`
	SnapshotVersion int64  `json:"snapshot_version"`
	SizeBytes       int    `json:"size_bytes"`
	SHA256          string `json:"sha256"`
	Signature       string `json:"signature"`
}

// Meta is the response of GET /v1/catalog/latest.
type Meta struct {
	Envelope
	SchemaVersion int    `json:"schema_version"`
	PublishedAt   string `json:"published_at"`
	RollbackOf    *int64 `json:"rollback_of"`
	URL           string `json:"url"`
}

// ChangelogEntry is one element of the changelog response.
type ChangelogEntry struct {
	Version     int64           `json:"version"`
	PublishedAt string          `json:"published_at"`
	RollbackOf  *int64          `json:"rollback_of"`
	Changes     json.RawMessage `json:"changes"`
}

// Changelog is the response of GET /v1/catalog/changelog.
type Changelog struct {
	Since         int64            `json:"since"`
	LatestVersion *int64           `json:"latest_version"`
	HasMore       bool             `json:"has_more"`
	Entries       []ChangelogEntry `json:"entries"`
}

type row struct {
	Envelope
	SchemaVersion int
	CreatedAt     time.Time
	RollbackOf    *int64
}

type handler struct {
	db       *pgxpool.Pool
	log      *slog.Logger
	pub      ed25519.PublicKey
	keyID    string
	verified sync.Map // version -> struct{}; rows are immutable so a pass is permanent
}

// Register mounts the catalog routes on the public mux.
func Register(m platform.Muxes, d platform.Deps) error {
	if m.Public == nil {
		return errors.New("catalog: public mux is nil")
	}
	if d.DB == nil {
		return errors.New("catalog: database pool is nil")
	}
	if len(d.Config.SnapshotPublicKey) != ed25519.PublicKeySize {
		return errors.New("catalog: snapshot public key must be 32 bytes")
	}
	if d.Config.SnapshotKeyID == "" {
		return errors.New("catalog: snapshot key id is empty")
	}
	log := d.Logger
	if log == nil {
		log = slog.Default()
	}
	h := &handler{db: d.DB, log: log, pub: d.Config.SnapshotPublicKey, keyID: d.Config.SnapshotKeyID}
	m.Public.HandleFunc("GET /v1/catalog/latest", h.latest)
	m.Public.HandleFunc("GET /v1/catalog/changelog", h.changelog)
	m.Public.HandleFunc("GET /v1/catalog/{version}", h.snapshot)
	m.Public.HandleFunc("GET /v1/catalog/{version}/signature", h.signature)
	return nil
}

const metaColumns = `version, schema_version, size_bytes, sha256, algorithm, signature, key_id, rollback_of, created_at`

func scanRow(r pgx.Row) (row, error) {
	var x row
	var version int64
	err := r.Scan(&version, &x.SchemaVersion, &x.SizeBytes, &x.SHA256, &x.Algorithm,
		&x.Signature, &x.KeyID, &x.RollbackOf, &x.CreatedAt)
	if err != nil {
		return row{}, err
	}
	x.Format = 1
	x.SnapshotVersion = version
	return x, nil
}

// check verifies the stored signature over the SHA-256 digest. The sha256
// column is constrained by the database to equal sha256(content), so the
// digest needs no re-read of the content here.
func (h *handler) check(r row) error {
	if _, ok := h.verified.Load(r.SnapshotVersion); ok {
		return nil
	}
	if subtle.ConstantTimeCompare([]byte(r.KeyID), []byte(h.keyID)) != 1 {
		return fmt.Errorf("snapshot %d signed with key %q, configured key is %q", r.SnapshotVersion, r.KeyID, h.keyID)
	}
	if r.Algorithm != "ed25519-sha256" {
		return fmt.Errorf("snapshot %d has algorithm %q", r.SnapshotVersion, r.Algorithm)
	}
	digest, err := hex.DecodeString(r.SHA256)
	if err != nil || len(digest) != sha256.Size {
		return fmt.Errorf("snapshot %d has a malformed sha256", r.SnapshotVersion)
	}
	sig, err := base64.StdEncoding.DecodeString(r.Signature)
	if err != nil {
		return fmt.Errorf("snapshot %d has a malformed signature", r.SnapshotVersion)
	}
	if !ed25519.Verify(h.pub, digest, sig) {
		return fmt.Errorf("snapshot %d signature does not verify", r.SnapshotVersion)
	}
	h.verified.Store(r.SnapshotVersion, struct{}{})
	return nil
}

func (h *handler) internalError(w http.ResponseWriter, msg string, err error) {
	h.log.Error("catalog: "+msg, "error", err)
	platform.WriteError(w, http.StatusInternalServerError, "internal", "internal error")
}

func (h *handler) load(w http.ResponseWriter, r *http.Request, version int64) (row, bool) {
	x, err := scanRow(h.db.QueryRow(r.Context(),
		`SELECT `+metaColumns+` FROM catalog_snapshots WHERE version = $1`, version))
	if errors.Is(err, pgx.ErrNoRows) {
		platform.WriteError(w, http.StatusNotFound, "not_found", "no such snapshot")
		return row{}, false
	}
	if err != nil {
		h.internalError(w, "load snapshot", err)
		return row{}, false
	}
	if err := h.check(x); err != nil {
		h.internalError(w, "signature check failed", err)
		return row{}, false
	}
	return x, true
}

var canonicalVersionRe = regexp.MustCompile(`^[1-9][0-9]{0,18}$`)

func parseVersion(w http.ResponseWriter, r *http.Request) (int64, bool) {
	raw := r.PathValue("version")
	v, err := strconv.ParseInt(raw, 10, 64)
	if err != nil || v < 1 || !canonicalVersionRe.MatchString(raw) {
		platform.WriteError(w, http.StatusBadRequest, "bad_request", "version must be a positive integer")
		return 0, false
	}
	return v, true
}

func (h *handler) latest(w http.ResponseWriter, r *http.Request) {
	x, err := scanRow(h.db.QueryRow(r.Context(),
		`SELECT `+metaColumns+` FROM catalog_snapshots ORDER BY version DESC LIMIT 1`))
	if errors.Is(err, pgx.ErrNoRows) {
		platform.WriteError(w, http.StatusNotFound, "not_found", "no snapshot has been published")
		return
	}
	if err != nil {
		h.internalError(w, "load latest", err)
		return
	}
	if err := h.check(x); err != nil {
		h.internalError(w, "signature check failed", err)
		return
	}
	w.Header().Set("Cache-Control", "no-cache")
	platform.WriteJSON(w, http.StatusOK, Meta{
		Envelope:      x.Envelope,
		SchemaVersion: x.SchemaVersion,
		PublishedAt:   x.CreatedAt.UTC().Format(time.RFC3339Nano),
		RollbackOf:    x.RollbackOf,
		URL:           "/v1/catalog/" + strconv.FormatInt(x.SnapshotVersion, 10),
	})
}

func (h *handler) signature(w http.ResponseWriter, r *http.Request) {
	v, ok := parseVersion(w, r)
	if !ok {
		return
	}
	x, ok := h.load(w, r, v)
	if !ok {
		return
	}
	w.Header().Set("Cache-Control", immutableCache)
	platform.WriteJSON(w, http.StatusOK, x.Envelope)
}

func (h *handler) snapshot(w http.ResponseWriter, r *http.Request) {
	v, ok := parseVersion(w, r)
	if !ok {
		return
	}
	x, ok := h.load(w, r, v)
	if !ok {
		return
	}
	etag := `"` + x.SHA256 + `"`
	hd := w.Header()
	hd.Set("ETag", etag)
	hd.Set("Cache-Control", immutableCache)
	hd.Set("X-Catalog-Version", strconv.FormatInt(x.SnapshotVersion, 10))
	hd.Set("X-Catalog-Sha256", x.SHA256)
	hd.Set("X-Catalog-Signature", x.Signature)
	hd.Set("X-Catalog-Key-Id", x.KeyID)
	hd.Set("X-Catalog-Algorithm", x.Algorithm)
	if etagMatches(r.Header.Get("If-None-Match"), etag) {
		w.WriteHeader(http.StatusNotModified)
		return
	}
	var content []byte
	if err := h.db.QueryRow(r.Context(),
		`SELECT content FROM catalog_snapshots WHERE version = $1`, v).Scan(&content); err != nil {
		h.clearSnapshotHeaders(w)
		if errors.Is(err, pgx.ErrNoRows) {
			platform.WriteError(w, http.StatusNotFound, "not_found", "no such snapshot")
			return
		}
		h.internalError(w, "load content", err)
		return
	}
	sum := sha256.Sum256(content)
	if len(content) != x.SizeBytes || hex.EncodeToString(sum[:]) != x.SHA256 {
		h.clearSnapshotHeaders(w)
		h.internalError(w, "stored content does not match its digest", fmt.Errorf("snapshot %d", v))
		return
	}
	hd.Set("Content-Type", "application/json")
	hd.Set("Content-Length", strconv.Itoa(len(content)))
	w.WriteHeader(http.StatusOK)
	if r.Method != http.MethodHead {
		_, _ = w.Write(content)
	}
}

func (h *handler) clearSnapshotHeaders(w http.ResponseWriter) {
	hd := w.Header()
	for _, k := range []string{"ETag", "Cache-Control", "X-Catalog-Version", "X-Catalog-Sha256",
		"X-Catalog-Signature", "X-Catalog-Key-Id", "X-Catalog-Algorithm"} {
		hd.Del(k)
	}
}

// etagMatches implements the weak comparison of If-None-Match (RFC 9110 13.1.2).
func etagMatches(header, etag string) bool {
	header = strings.TrimSpace(header)
	if header == "" {
		return false
	}
	if header == "*" {
		return true
	}
	for _, part := range strings.Split(header, ",") {
		part = strings.TrimSpace(part)
		part = strings.TrimPrefix(part, "W/")
		if part == etag {
			return true
		}
	}
	return false
}

func (h *handler) changelog(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	since := int64(0)
	if s := q.Get("since"); s != "" {
		v, err := strconv.ParseInt(s, 10, 64)
		if err != nil || v < 0 {
			platform.WriteError(w, http.StatusBadRequest, "bad_request", "since must be a non-negative integer")
			return
		}
		since = v
	}
	limit := defaultChangeLim
	if s := q.Get("limit"); s != "" {
		v, err := strconv.Atoi(s)
		if err != nil || v < 1 || v > maxChangeLim {
			platform.WriteError(w, http.StatusBadRequest, "bad_request", "limit must be between 1 and 500")
			return
		}
		limit = v
	}
	out, err := h.readChangelog(r.Context(), since, limit)
	if err != nil {
		h.internalError(w, "changelog", err)
		return
	}
	w.Header().Set("Cache-Control", "no-cache")
	platform.WriteJSON(w, http.StatusOK, out)
}

func (h *handler) readChangelog(ctx context.Context, since int64, limit int) (Changelog, error) {
	out := Changelog{Since: since, Entries: []ChangelogEntry{}}
	rows, err := h.db.Query(ctx,
		`SELECT version, created_at, rollback_of, changelog::text
		   FROM catalog_snapshots WHERE version > $1 ORDER BY version LIMIT $2`, since, limit+1)
	if err != nil {
		return out, err
	}
	defer rows.Close()
	for rows.Next() {
		var e ChangelogEntry
		var created time.Time
		var changes string
		if err := rows.Scan(&e.Version, &created, &e.RollbackOf, &changes); err != nil {
			return out, err
		}
		if len(out.Entries) == limit {
			out.HasMore = true
			break
		}
		e.PublishedAt = created.UTC().Format(time.RFC3339Nano)
		e.Changes = json.RawMessage(changes)
		out.Entries = append(out.Entries, e)
	}
	if err := rows.Err(); err != nil {
		return out, err
	}
	rows.Close()
	var latest *int64
	if err := h.db.QueryRow(ctx, `SELECT max(version) FROM catalog_snapshots`).Scan(&latest); err != nil {
		return out, err
	}
	out.LatestVersion = latest
	return out, nil
}
