package catalog

import (
	"bytes"
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"testing"

	"github.com/jackc/pgx/v5/pgxpool"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

const keyID = "test-key-1"

type fixture struct {
	srv  *httptest.Server
	pool *pgxpool.Pool
	pub  ed25519.PublicKey
	priv ed25519.PrivateKey
}

func newFixture(t *testing.T) *fixture {
	t.Helper()
	pool := newTestPool(t)
	pub, priv, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	mux := http.NewServeMux()
	deps := platform.Deps{Config: platform.Config{SnapshotPublicKey: pub, SnapshotKeyID: keyID}, DB: pool}
	if err := Register(platform.Muxes{Public: mux}, deps); err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(mux)
	t.Cleanup(srv.Close)
	return &fixture{srv: srv, pool: pool, pub: pub, priv: priv}
}

func (f *fixture) sign(content []byte) (sha, sig string) {
	d := sha256.Sum256(content)
	return hex.EncodeToString(d[:]), base64.StdEncoding.EncodeToString(ed25519.Sign(f.priv, d[:]))
}

// insert stores a snapshot signed with the fixture key.
func (f *fixture) insert(t *testing.T, version int64, content string, changelog string, rollbackOf *int64) (sha, sig string) {
	t.Helper()
	sha, sig = f.sign([]byte(content))
	f.insertRaw(t, version, content, sha, sig, keyID, changelog, rollbackOf)
	return sha, sig
}

func (f *fixture) insertRaw(t *testing.T, version int64, content, sha, sig, key, changelog string, rollbackOf *int64) {
	t.Helper()
	_, err := f.pool.Exec(context.Background(),
		`INSERT INTO catalog_snapshots (version, schema_version, content, size_bytes, sha256, signature, key_id, changelog, rollback_of)
		 VALUES ($1, 1, $2, $3, $4, $5, $6, $7::jsonb, $8)`,
		version, []byte(content), len(content), sha, sig, key, changelog, rollbackOf)
	if err != nil {
		t.Fatalf("insert snapshot %d: %v", version, err)
	}
}

func (f *fixture) get(t *testing.T, path string, headers ...string) (*http.Response, []byte) {
	t.Helper()
	req, _ := http.NewRequest("GET", f.srv.URL+path, nil)
	for i := 0; i+1 < len(headers); i += 2 {
		req.Header.Set(headers[i], headers[i+1])
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = resp.Body.Close() }()
	body, _ := io.ReadAll(resp.Body)
	return resp, body
}

func errorCode(t *testing.T, body []byte) string {
	t.Helper()
	var e struct {
		Error struct{ Code, Message string } `json:"error"`
	}
	if err := json.Unmarshal(body, &e); err != nil {
		t.Fatalf("not an error body: %s", body)
	}
	return e.Error.Code
}

func TestLatestWithNoSnapshotIs404(t *testing.T) {
	f := newFixture(t)
	resp, body := f.get(t, "/v1/catalog/latest")
	if resp.StatusCode != 404 || errorCode(t, body) != "not_found" {
		t.Fatalf("got %d %s", resp.StatusCode, body)
	}
}

func TestLatestReturnsHighestVersionEnvelope(t *testing.T) {
	f := newFixture(t)
	f.insert(t, 1, `{"a":1}`, `[]`, nil)
	f.insert(t, 2, `{"a":2}`, `[]`, nil)
	sha, sig := f.insert(t, 5, `{"a":5}`, `[]`, ptr(2))

	resp, body := f.get(t, "/v1/catalog/latest")
	if resp.StatusCode != 200 {
		t.Fatalf("status %d %s", resp.StatusCode, body)
	}
	if cc := resp.Header.Get("Cache-Control"); cc != "no-cache" {
		t.Errorf("Cache-Control = %q", cc)
	}
	var m Meta
	if err := json.Unmarshal(body, &m); err != nil {
		t.Fatal(err)
	}
	if m.Envelope != (Envelope{Format: 1, Algorithm: "ed25519-sha256", KeyID: keyID, SnapshotVersion: 5, SizeBytes: 7, SHA256: sha, Signature: sig}) ||
		m.URL != "/v1/catalog/5" || m.SchemaVersion != 1 || m.RollbackOf == nil || *m.RollbackOf != 2 {
		t.Fatalf("unexpected meta %+v", m)
	}
	var raw map[string]any
	_ = json.Unmarshal(body, &raw)
	if raw["published_at"] == "" || raw["published_at"] == nil {
		t.Error("published_at missing")
	}
	if len(raw) != 11 {
		t.Errorf("unexpected property set: %v", raw)
	}
}

func TestLatestRollbackOfIsNullWhenAbsent(t *testing.T) {
	f := newFixture(t)
	f.insert(t, 1, `{}`, `[]`, nil)
	_, body := f.get(t, "/v1/catalog/latest")
	var raw map[string]any
	_ = json.Unmarshal(body, &raw)
	if v, ok := raw["rollback_of"]; !ok || v != nil {
		t.Errorf("rollback_of = %v, present %v", v, ok)
	}
}

func TestSnapshotBytesServedUnchangedWithHeaders(t *testing.T) {
	f := newFixture(t)
	// Deliberately odd formatting: the API must not re-serialise.
	content := "{ \"b\" : 1,\n  \"a\":[1, 2,3] ,\"u\":\"\u20b9\" }\n"
	sha, sig := f.insert(t, 7, content, `[]`, nil)

	resp, body := f.get(t, "/v1/catalog/7")
	if resp.StatusCode != 200 {
		t.Fatalf("status %d %s", resp.StatusCode, body)
	}
	if string(body) != content {
		t.Fatalf("body changed:\n got %q\nwant %q", body, content)
	}
	h := resp.Header
	checks := map[string]string{
		"Content-Type": "application/json", "ETag": `"` + sha + `"`,
		"Cache-Control": "public, max-age=31536000, immutable", "X-Catalog-Version": "7",
		"X-Catalog-Sha256": sha, "X-Catalog-Signature": sig, "X-Catalog-Key-Id": keyID,
		"X-Catalog-Algorithm": "ed25519-sha256",
	}
	for k, v := range checks {
		if got := h.Get(k); got != v {
			t.Errorf("%s = %q, want %q", k, got, v)
		}
	}
}

func TestSnapshotConditionalRequests(t *testing.T) {
	f := newFixture(t)
	sha, _ := f.insert(t, 3, `{"x":1}`, `[]`, nil)
	etag := `"` + sha + `"`
	for name, inm := range map[string]string{
		"exact": etag, "weak": "W/" + etag, "list": `"other", ` + etag, "star": "*",
	} {
		resp, body := f.get(t, "/v1/catalog/3", "If-None-Match", inm)
		if resp.StatusCode != 304 || len(body) != 0 {
			t.Errorf("%s: status %d body %q", name, resp.StatusCode, body)
		}
		if resp.Header.Get("ETag") != etag {
			t.Errorf("%s: ETag missing on 304", name)
		}
	}
	resp, body := f.get(t, "/v1/catalog/3", "If-None-Match", `"different"`)
	if resp.StatusCode != 200 || string(body) != `{"x":1}` {
		t.Errorf("mismatching etag: %d %s", resp.StatusCode, body)
	}
}

func TestSnapshotUnknownAndMalformedVersion(t *testing.T) {
	f := newFixture(t)
	f.insert(t, 1, `{}`, `[]`, nil)
	for path, want := range map[string]int{
		"/v1/catalog/2": 404, "/v1/catalog/2/signature": 404,
		"/v1/catalog/abc": 400, "/v1/catalog/0": 400, "/v1/catalog/-3": 400,
		"/v1/catalog/1.5": 400, "/v1/catalog/99999999999999999999": 400,
		"/v1/catalog/abc/signature": 400,
	} {
		resp, body := f.get(t, path)
		if resp.StatusCode != want {
			t.Errorf("%s: status %d, want %d (%s)", path, resp.StatusCode, want, body)
			continue
		}
		code := map[int]string{404: "not_found", 400: "bad_request"}[want]
		if errorCode(t, body) != code {
			t.Errorf("%s: code %s", path, body)
		}
	}
}

func TestSignatureEndpoint(t *testing.T) {
	f := newFixture(t)
	sha, sig := f.insert(t, 4, `{"k":"v"}`, `[]`, nil)
	resp, body := f.get(t, "/v1/catalog/4/signature")
	if resp.StatusCode != 200 {
		t.Fatalf("status %d %s", resp.StatusCode, body)
	}
	var env Envelope
	dec := json.NewDecoder(bytesReader(body))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&env); err != nil {
		t.Fatal(err)
	}
	want := Envelope{Format: 1, Algorithm: "ed25519-sha256", KeyID: keyID, SnapshotVersion: 4, SizeBytes: 9, SHA256: sha, Signature: sig}
	if env != want {
		t.Errorf("got %+v want %+v", env, want)
	}
	if resp.Header.Get("Cache-Control") != "public, max-age=31536000, immutable" {
		t.Errorf("Cache-Control = %q", resp.Header.Get("Cache-Control"))
	}
}

func TestSignatureVerifiesWithPublicKey(t *testing.T) {
	// What a phone does with the served pieces.
	f := newFixture(t)
	content := `{"phone":"check"}`
	f.insert(t, 1, content, `[]`, nil)
	resp, body := f.get(t, "/v1/catalog/1")
	sum := sha256.Sum256(body)
	sig, _ := base64.StdEncoding.DecodeString(resp.Header.Get("X-Catalog-Signature"))
	if hex.EncodeToString(sum[:]) != resp.Header.Get("X-Catalog-Sha256") || !ed25519.Verify(f.pub, sum[:], sig) {
		t.Fatal("served bytes do not verify against the served signature")
	}
}

func TestBadSignatureIsRefused(t *testing.T) {
	f := newFixture(t)
	content := `{"tampered":false}`
	sha, _ := f.sign([]byte(content))
	// A well-formed signature made by some other key.
	_, other, _ := ed25519.GenerateKey(rand.Reader)
	d := sha256.Sum256([]byte(content))
	badSig := base64.StdEncoding.EncodeToString(ed25519.Sign(other, d[:]))
	f.insertRaw(t, 1, content, sha, badSig, keyID, `[]`, nil)
	for _, p := range []string{"/v1/catalog/1", "/v1/catalog/1/signature", "/v1/catalog/latest"} {
		resp, body := f.get(t, p)
		if resp.StatusCode != 500 || errorCode(t, body) != "internal" {
			t.Errorf("%s: %d %s", p, resp.StatusCode, body)
		}
		if resp.Header.Get("X-Catalog-Signature") != "" {
			t.Errorf("%s: signature header leaked on error", p)
		}
	}
}

func TestUnexpectedKeyIDIsRefused(t *testing.T) {
	f := newFixture(t)
	content := `{"k":1}`
	sha, sig := f.sign([]byte(content))
	f.insertRaw(t, 1, content, sha, sig, "some-other-key", `[]`, nil)
	resp, body := f.get(t, "/v1/catalog/1")
	if resp.StatusCode != 500 {
		t.Fatalf("%d %s", resp.StatusCode, body)
	}
}

func TestChangelog(t *testing.T) {
	f := newFixture(t)
	f.insert(t, 1, `{}`, `[{"kind":"added","n":1}]`, nil)
	f.insert(t, 2, `{}`, `[]`, nil)
	f.insert(t, 3, `{}`, `[{"kind":"changed","n":3},{"kind":"added","n":4}]`, ptr(1))

	type resp struct {
		Since         int64  `json:"since"`
		LatestVersion *int64 `json:"latest_version"`
		HasMore       bool   `json:"has_more"`
		Entries       []struct {
			Version     int64             `json:"version"`
			PublishedAt string            `json:"published_at"`
			RollbackOf  *int64            `json:"rollback_of"`
			Changes     []json.RawMessage `json:"changes"`
		} `json:"entries"`
	}
	fetch := func(q string) resp {
		t.Helper()
		r, body := f.get(t, "/v1/catalog/changelog"+q)
		if r.StatusCode != 200 {
			t.Fatalf("%s: %d %s", q, r.StatusCode, body)
		}
		var out resp
		if err := json.Unmarshal(body, &out); err != nil {
			t.Fatal(err)
		}
		return out
	}

	all := fetch("")
	if all.Since != 0 || all.LatestVersion == nil || *all.LatestVersion != 3 || all.HasMore || len(all.Entries) != 3 {
		t.Fatalf("all: %+v", all)
	}
	for i, e := range all.Entries {
		if e.Version != int64(i+1) || e.PublishedAt == "" {
			t.Errorf("entry %d: %+v", i, e)
		}
	}
	if len(all.Entries[0].Changes) != 1 || len(all.Entries[1].Changes) != 0 || len(all.Entries[2].Changes) != 2 {
		t.Errorf("changes not passed through: %+v", all.Entries)
	}
	var first map[string]any
	_ = json.Unmarshal(all.Entries[2].Changes[0], &first)
	if first["kind"] != "changed" || first["n"] != float64(3) {
		t.Errorf("change object: %s", all.Entries[2].Changes[0])
	}
	if all.Entries[2].RollbackOf == nil || *all.Entries[2].RollbackOf != 1 || all.Entries[0].RollbackOf != nil {
		t.Errorf("rollback_of wrong: %+v", all.Entries)
	}

	since := fetch("?since=2")
	if since.Since != 2 || len(since.Entries) != 1 || since.Entries[0].Version != 3 || since.HasMore {
		t.Errorf("since=2: %+v", since)
	}
	paged := fetch("?limit=2")
	if len(paged.Entries) != 2 || !paged.HasMore || paged.Entries[1].Version != 2 {
		t.Errorf("limit=2: %+v", paged)
	}
	exact := fetch("?since=1&limit=2")
	if len(exact.Entries) != 2 || exact.HasMore {
		t.Errorf("exact page must not claim more: %+v", exact)
	}
	none := fetch("?since=3")
	if len(none.Entries) != 0 || none.HasMore || none.LatestVersion == nil || *none.LatestVersion != 3 {
		t.Errorf("since=3: %+v", none)
	}
	beyond := fetch("?since=40")
	if len(beyond.Entries) != 0 {
		t.Errorf("since=40: %+v", beyond)
	}
}

func TestChangelogEmptyDatabase(t *testing.T) {
	f := newFixture(t)
	_, body := f.get(t, "/v1/catalog/changelog")
	var raw map[string]json.RawMessage
	if err := json.Unmarshal(body, &raw); err != nil {
		t.Fatal(err)
	}
	if string(raw["entries"]) != "[]" || string(raw["latest_version"]) != "null" || string(raw["has_more"]) != "false" {
		t.Errorf("body %s", body)
	}
}

func TestChangelogBadParameters(t *testing.T) {
	f := newFixture(t)
	for _, q := range []string{"?since=-1", "?since=x", "?limit=0", "?limit=501", "?limit=abc", "?since=1.5"} {
		resp, body := f.get(t, "/v1/catalog/changelog"+q)
		if resp.StatusCode != 400 || errorCode(t, body) != "bad_request" {
			t.Errorf("%s: %d %s", q, resp.StatusCode, body)
		}
	}
}

func TestFixtureSnapshotServedByteForByte(t *testing.T) {
	dir := "../../../docs/specs/fixtures/catalog/"
	content, err := os.ReadFile(dir + "sample-snapshot.json")
	if err != nil {
		t.Skip("fixture not present")
	}
	var env Envelope
	sigBytes, _ := os.ReadFile(dir + "sample-snapshot.sig.json")
	if err := json.Unmarshal(sigBytes, &env); err != nil {
		t.Fatal(err)
	}
	var key struct {
		Public string `json:"public_key_base64"`
	}
	keyBytes, _ := os.ReadFile(dir + "test-signing-key.json")
	if err := json.Unmarshal(keyBytes, &key); err != nil {
		t.Fatal(err)
	}
	pub, err := base64.StdEncoding.DecodeString(key.Public)
	if err != nil {
		t.Fatal(err)
	}

	pool := newTestPool(t)
	_, err = pool.Exec(context.Background(),
		`INSERT INTO catalog_snapshots (version, schema_version, content, size_bytes, sha256, signature, key_id)
		 VALUES ($1, 1, $2, $3, $4, $5, $6)`,
		env.SnapshotVersion, content, env.SizeBytes, env.SHA256, env.Signature, env.KeyID)
	if err != nil {
		t.Fatal(err)
	}
	mux := http.NewServeMux()
	deps := platform.Deps{Config: platform.Config{SnapshotPublicKey: ed25519.PublicKey(pub), SnapshotKeyID: env.KeyID}, DB: pool}
	if err := Register(platform.Muxes{Public: mux}, deps); err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(mux)
	defer srv.Close()

	r, err := http.Get(fmt.Sprintf("%s/v1/catalog/%d", srv.URL, env.SnapshotVersion))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = r.Body.Close() }()
	got, _ := io.ReadAll(r.Body)
	if r.StatusCode != 200 || string(got) != string(content) {
		t.Fatalf("status %d, bytes equal: %v", r.StatusCode, string(got) == string(content))
	}
}

func TestRegisterRejectsBadConfiguration(t *testing.T) {
	pool := newTestPool(t)
	pub, _, _ := ed25519.GenerateKey(rand.Reader)
	good := platform.Deps{Config: platform.Config{SnapshotPublicKey: pub, SnapshotKeyID: keyID}, DB: pool}
	if err := Register(platform.Muxes{Public: http.NewServeMux()}, good); err != nil {
		t.Fatalf("good config: %v", err)
	}
	cases := map[string]func(d *platform.Deps){
		"no db":     func(d *platform.Deps) { d.DB = nil },
		"short key": func(d *platform.Deps) { d.Config.SnapshotPublicKey = pub[:10] },
		"no key id": func(d *platform.Deps) { d.Config.SnapshotKeyID = "" },
	}
	for name, mutate := range cases {
		d := good
		mutate(&d)
		if err := Register(platform.Muxes{Public: http.NewServeMux()}, d); err == nil {
			t.Errorf("%s: expected an error", name)
		}
	}
	if err := Register(platform.Muxes{}, good); err == nil {
		t.Error("nil mux: expected an error")
	}
}

func TestEtagMatches(t *testing.T) {
	e := `"abc"`
	for in, want := range map[string]bool{
		"": false, `"abc"`: true, `W/"abc"`: true, `"x","abc"`: true, `"x"`: false, "*": true, `abc`: false,
	} {
		if got := etagMatches(in, e); got != want {
			t.Errorf("etagMatches(%q) = %v", in, got)
		}
	}
}

func ptr(v int64) *int64 { return &v }

func bytesReader(b []byte) io.Reader { return bytes.NewReader(b) }

func TestNonCanonicalVersionPathsRejected(t *testing.T) {
	f := newFixture(t)
	f.insert(t, 7, `{"a":1}`, `[]`, nil)
	for _, p := range []string{"/v1/catalog/+7", "/v1/catalog/007", "/v1/catalog/0", "/v1/catalog/-7"} {
		resp, body := f.get(t, p)
		if resp.StatusCode != 400 {
			t.Errorf("%s: status %d %s", p, resp.StatusCode, body)
		}
	}
	if resp, _ := f.get(t, "/v1/catalog/7"); resp.StatusCode != 200 {
		t.Errorf("canonical: %d", resp.StatusCode)
	}
}
