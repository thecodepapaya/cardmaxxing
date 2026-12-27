package pack

import (
	"bytes"
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"

	"github.com/jackc/pgx/v5/pgxpool"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

const (
	fixtures     = "../../../docs/specs/fixtures"
	manifestPath = "/v1/pack/manifest"
	partsPath    = "/v1/pack/parts/"
	immutable    = "public, max-age=31536000, immutable"
)

func read(t *testing.T, name string) []byte {
	t.Helper()
	b, err := os.ReadFile(filepath.Join(fixtures, name))
	if err != nil {
		t.Fatal(err)
	}
	return b
}

// testKey is the published test key pair the golden pack is signed with.
func testKey(t *testing.T) (ed25519.PrivateKey, string) {
	t.Helper()
	var k struct {
		KeyID string `json:"key_id"`
		Seed  string `json:"private_seed_base64"`
	}
	if err := json.Unmarshal(read(t, "catalog/test-signing-key.json"), &k); err != nil {
		t.Fatal(err)
	}
	seed, err := base64.StdEncoding.DecodeString(k.Seed)
	if err != nil {
		t.Fatal(err)
	}
	return ed25519.NewKeyFromSeed(seed), k.KeyID
}

type fixture struct {
	srv   *httptest.Server
	pool  *pgxpool.Pool
	priv  ed25519.PrivateKey
	keyID string
}

func newFixture(t *testing.T) *fixture {
	t.Helper()
	pool := newTestPool(t)
	priv, keyID := testKey(t)
	mux := http.NewServeMux()
	deps := platform.Deps{DB: pool, Config: platform.Config{
		SnapshotPublicKey: priv.Public().(ed25519.PublicKey), SnapshotKeyID: keyID}}
	if err := Register(platform.Muxes{Public: mux}, deps); err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(mux)
	t.Cleanup(srv.Close)
	return &fixture{srv: srv, pool: pool, priv: priv, keyID: keyID}
}

func (f *fixture) storePack(t *testing.T, version int64, signed []byte) {
	t.Helper()
	if _, err := f.pool.Exec(context.Background(),
		`INSERT INTO packs (version, signed, key_id) VALUES ($1, $2, 'any')`, version, signed); err != nil {
		t.Fatal(err)
	}
}

func (f *fixture) storePart(t *testing.T, name string, content []byte) string {
	t.Helper()
	sum := sha256.Sum256(content)
	sha := hex.EncodeToString(sum[:])
	if _, err := f.pool.Exec(context.Background(),
		`INSERT INTO pack_parts (sha256, name, content) VALUES ($1, $2, $3)`, sha, name, content); err != nil {
		t.Fatal(err)
	}
	return sha
}

// signedFile wraps manifest as the scraper does, signed with key.
func signedFile(manifest, keyID string, key ed25519.PrivateKey) []byte {
	digest := sha256.Sum256([]byte(manifest))
	b, _ := json.Marshal(map[string]any{"algorithm": "ed25519-sha256", "format": 1, "key_id": keyID,
		"manifest": manifest, "signature": base64.StdEncoding.EncodeToString(ed25519.Sign(key, digest[:]))})
	return b
}

func (f *fixture) do(t *testing.T, method, path, ifNoneMatch string) (*http.Response, []byte) {
	t.Helper()
	req, err := http.NewRequest(method, f.srv.URL+path, nil)
	if err != nil {
		t.Fatal(err)
	}
	if ifNoneMatch != "" {
		req.Header.Set("If-None-Match", ifNoneMatch)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = resp.Body.Close() }()
	body, err := io.ReadAll(resp.Body)
	if err != nil {
		t.Fatal(err)
	}
	return resp, body
}

// wantError checks the status and code, and that nothing may cache the answer.
func (f *fixture) wantError(t *testing.T, path string, status int, code string) {
	t.Helper()
	resp, body := f.do(t, "GET", path, "")
	var e struct{ Error struct{ Code string } }
	_ = json.Unmarshal(body, &e)
	if resp.StatusCode != status || e.Error.Code != code {
		t.Errorf("%s: %d %s, want %d %s", path, resp.StatusCode, body, status, code)
	}
	if cc := resp.Header.Get("Cache-Control"); cc != "no-store" || resp.Header.Get("ETag") != "" {
		t.Errorf("%s: Cache-Control %q, ETag %q on an error", path, cc, resp.Header.Get("ETag"))
	}
}

func TestGoldenPackIsServedByteForByte(t *testing.T) {
	f := newFixture(t)
	golden := read(t, "pack/pack.json")
	var file struct{ Manifest string }
	if err := json.Unmarshal(golden, &file); err != nil {
		t.Fatal(err)
	}
	var manifest struct {
		Version int64
		Parts   []struct {
			Name, SHA256 string
			Size         int
		}
	}
	if err := json.Unmarshal([]byte(file.Manifest), &manifest); err != nil {
		t.Fatal(err)
	}
	f.storePack(t, manifest.Version-1, signedFile(`{"version":1}`, f.keyID, f.priv)) // an older pack
	f.storePack(t, manifest.Version, golden)
	type route struct {
		path, etag, cacheControl, contentType string
		body                                  []byte
	}
	routes := []route{{manifestPath, `"` + strconv.FormatInt(manifest.Version, 10) + `"`, "no-cache", "application/json", golden}}
	files, _ := filepath.Glob(filepath.Join(fixtures, "pack/parts/*"))
	if len(files) != 10 || len(manifest.Parts) != 10 {
		t.Fatalf("%d part files, %d manifest entries, want 10", len(files), len(manifest.Parts))
	}
	for _, p := range manifest.Parts {
		ext, contentType := ".json", "application/json"
		if p.Name == "sender_headers" {
			ext, contentType = ".bin", "application/octet-stream"
		}
		content := read(t, "pack/parts/"+p.Name+ext)
		if sha := f.storePart(t, p.Name, content); sha != p.SHA256 || len(content) != p.Size {
			t.Fatalf("%s does not match its manifest entry", p.Name)
		}
		routes = append(routes, route{partsPath + p.SHA256, `"` + p.SHA256 + `"`, immutable, contentType, content})
	}
	for _, rt := range routes {
		for _, method := range []string{"GET", "HEAD"} {
			resp, body := f.do(t, method, rt.path, `"another"`)
			want := rt.body
			if method == "HEAD" {
				want = nil
			}
			if resp.StatusCode != 200 || !bytes.Equal(body, want) || resp.ContentLength != int64(len(rt.body)) {
				t.Errorf("%s %s: %d, %d bytes, Content-Length %d", method, rt.path, resp.StatusCode, len(body), resp.ContentLength)
			}
			for k, v := range map[string]string{"ETag": rt.etag, "Cache-Control": rt.cacheControl, "Content-Type": rt.contentType} {
				if got := resp.Header.Get(k); got != v {
					t.Errorf("%s %s: %s = %q, want %q", method, rt.path, k, got, v)
				}
			}
		}
		for _, inm := range []string{rt.etag, "W/" + rt.etag, `"x", W/` + rt.etag, "*"} {
			resp, body := f.do(t, "GET", rt.path, inm)
			if resp.StatusCode != 304 || len(body) != 0 || resp.Header.Get("ETag") != rt.etag {
				t.Errorf("%s If-None-Match %s: %d, %d bytes, ETag %q", rt.path, inm, resp.StatusCode, len(body), resp.Header.Get("ETag"))
			}
		}
	}
}

func TestMissingAndMalformed(t *testing.T) {
	f := newFixture(t)
	f.wantError(t, manifestPath, 404, "not_found")
	f.wantError(t, partsPath+strings.Repeat("a", 64), 404, "not_found")
	for _, bad := range []string{"abc", strings.Repeat("a", 63), strings.Repeat("a", 65), strings.Repeat("A", 64), strings.Repeat("g", 64)} {
		f.wantError(t, partsPath+bad, 400, "bad_request")
	}
}

func TestBadSignatureOrKeyIDIsNotServed(t *testing.T) {
	_, other, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	priv, keyID := testKey(t)
	const m = `{"version":5}`
	good := signedFile(m, keyID, priv)
	for name, signed := range map[string][]byte{
		"tampered golden pack": read(t, "pack/pack.tampered.json"),
		"another key":          signedFile(m, keyID, other),
		"unknown key id":       signedFile(m, "prod-2027-01", priv),
		"other algorithm":      bytes.Replace(good, []byte("ed25519-sha256"), []byte("ed25519"), 1),
		"other format":         bytes.Replace(good, []byte(`"format":1`), []byte(`"format":2`), 1),
		"signature cut":        bytes.Replace(good, []byte(`=="`), []byte(`"`), 1),
		"not json":             []byte("pack"),
	} {
		t.Run(name, func(t *testing.T) {
			f := newFixture(t)
			f.storePack(t, 4, signedFile(`{"version":4}`, keyID, priv))
			if resp, _ := f.do(t, "GET", manifestPath, ""); resp.StatusCode != 200 {
				t.Fatalf("good pack: %d", resp.StatusCode)
			}
			f.storePack(t, 5, signed)
			f.wantError(t, manifestPath, 500, "internal")
		})
	}
}

func TestRegisterRejectsMissingDependencies(t *testing.T) {
	priv, keyID := testKey(t)
	good := platform.Config{SnapshotPublicKey: priv.Public().(ed25519.PublicKey), SnapshotKeyID: keyID}
	pool := newTestPool(t)
	muxes := platform.Muxes{Public: http.NewServeMux()}
	for name, err := range map[string]error{
		"no mux":    Register(platform.Muxes{}, platform.Deps{DB: pool, Config: good}),
		"no pool":   Register(muxes, platform.Deps{Config: good}),
		"no key":    Register(muxes, platform.Deps{DB: pool, Config: platform.Config{SnapshotKeyID: keyID}}),
		"no key id": Register(muxes, platform.Deps{DB: pool, Config: platform.Config{SnapshotPublicKey: good.SnapshotPublicKey}}),
	} {
		if err == nil {
			t.Errorf("%s: accepted", name)
		}
	}
}
