// Package pack serves the signed data pack (docs/specs/data-pack.md section 6).
// The API holds no signing key: the manifest and the parts reach the phone
// exactly as the scraper stored them.
package pack

import (
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"sync/atomic"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

var sha256Re = regexp.MustCompile(`^[0-9a-f]{64}$`)

type handler struct {
	db       *pgxpool.Pool
	log      *slog.Logger
	pub      ed25519.PublicKey
	keyID    string
	verified atomic.Int64 // the version whose signature was last found good
}

// Register mounts the pack routes on the public mux: no app token, no rate
// limit. A GET pattern also answers HEAD.
func Register(m platform.Muxes, d platform.Deps) error {
	if m.Public == nil {
		return errors.New("pack: public mux is nil")
	}
	if d.DB == nil {
		return errors.New("pack: database pool is nil")
	}
	if len(d.Config.SnapshotPublicKey) != ed25519.PublicKeySize {
		return errors.New("pack: the public key must be 32 bytes")
	}
	if d.Config.SnapshotKeyID == "" {
		return errors.New("pack: the key id is empty")
	}
	log := d.Logger
	if log == nil {
		log = slog.Default()
	}
	h := &handler{db: d.DB, log: log, pub: d.Config.SnapshotPublicKey, keyID: d.Config.SnapshotKeyID}
	m.Public.HandleFunc("GET /v1/pack/manifest", h.manifest)
	m.Public.HandleFunc("GET /v1/pack/parts/{sha256}", h.part)
	return nil
}

func (h *handler) manifest(w http.ResponseWriter, r *http.Request) {
	var version int64
	var signed []byte
	err := h.db.QueryRow(r.Context(),
		`SELECT version, signed FROM packs ORDER BY version DESC LIMIT 1`).Scan(&version, &signed)
	if err == nil && h.verified.Load() != version {
		if err = h.verify(signed); err != nil {
			err = fmt.Errorf("pack %d: %w", version, err)
		} else {
			h.verified.Store(version)
		}
	}
	if err != nil {
		h.fail(w, err, "no pack has been assembled")
		return
	}
	serve(w, r, signed, strconv.FormatInt(version, 10), "no-cache", "application/json")
}

func (h *handler) part(w http.ResponseWriter, r *http.Request) {
	sha := r.PathValue("sha256")
	if !sha256Re.MatchString(sha) {
		writeError(w, http.StatusBadRequest, platform.CodeBadRequest, "a part is named by 64 lower-case hex digits")
		return
	}
	var name string
	var content []byte
	if err := h.db.QueryRow(r.Context(),
		`SELECT name, content FROM pack_parts WHERE sha256 = $1`, sha).Scan(&name, &content); err != nil {
		h.fail(w, err, "no such part")
		return
	}
	contentType := "application/json"
	if name == "sender_headers" {
		contentType = "application/octet-stream"
	}
	serve(w, r, content, sha, "public, max-age=31536000, immutable", contentType)
}

// verify checks the key id and the signature of a signed file (data-pack.md
// section 3): Ed25519 over the SHA-256 of the manifest string.
func (h *handler) verify(signed []byte) error {
	var s struct {
		Algorithm string `json:"algorithm"`
		Format    int    `json:"format"`
		KeyID     string `json:"key_id"`
		Manifest  string `json:"manifest"`
		Signature string `json:"signature"`
	}
	if err := json.Unmarshal(signed, &s); err != nil {
		return fmt.Errorf("the signed file is not valid: %w", err)
	}
	if s.Format != 1 || s.Algorithm != "ed25519-sha256" {
		return fmt.Errorf("format %d with algorithm %q is not supported", s.Format, s.Algorithm)
	}
	if s.KeyID != h.keyID {
		return fmt.Errorf("signed with key %q, the configured key is %q", s.KeyID, h.keyID)
	}
	sig, err := base64.StdEncoding.DecodeString(s.Signature)
	if err != nil {
		return errors.New("the signature is not base64")
	}
	digest := sha256.Sum256([]byte(s.Manifest))
	if !ed25519.Verify(h.pub, digest[:], sig) {
		return errors.New("the signature does not verify")
	}
	return nil
}

func serve(w http.ResponseWriter, r *http.Request, body []byte, tag, cacheControl, contentType string) {
	etag := `"` + tag + `"`
	hd := w.Header()
	hd.Set("ETag", etag)
	hd.Set("Cache-Control", cacheControl)
	if etagMatches(r.Header.Values("If-None-Match"), etag) {
		w.WriteHeader(http.StatusNotModified)
		return
	}
	hd.Set("Content-Type", contentType)
	hd.Set("Content-Length", strconv.Itoa(len(body)))
	_, _ = w.Write(body) // net/http drops the body of a HEAD answer
}

// etagMatches is the weak comparison of If-None-Match (RFC 9110 13.1.2): a CDN
// that compresses an answer turns its ETag into a weak one.
func etagMatches(headers []string, etag string) bool {
	for part := range strings.SplitSeq(strings.Join(headers, ","), ",") {
		part = strings.TrimSpace(part)
		if part == "*" || strings.TrimPrefix(part, "W/") == etag {
			return true
		}
	}
	return false
}

func (h *handler) fail(w http.ResponseWriter, err error, notFound string) {
	if errors.Is(err, pgx.ErrNoRows) {
		writeError(w, http.StatusNotFound, platform.CodeNotFound, notFound)
		return
	}
	h.log.Error("pack: not served", "error", err)
	writeError(w, http.StatusInternalServerError, platform.CodeInternal, "internal error")
}

// writeError keeps every error answer out of caches.
func writeError(w http.ResponseWriter, status int, code, message string) {
	w.Header().Set("Cache-Control", "no-store")
	platform.WriteError(w, status, code, message)
}
