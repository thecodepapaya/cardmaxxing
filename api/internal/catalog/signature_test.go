package catalog

import (
	"crypto/ed25519"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"strconv"
	"testing"
)

// TestSignatureVariantsRefused: only an Ed25519 signature by the configured
// key over the SHA-256 digest of the exact stored bytes is served. Each
// variant below is well-formed enough to pass the database constraints.
func TestSignatureVariantsRefused(t *testing.T) {
	f := newFixture(t)
	content := []byte(`{"snapshot":"synthetic","n":1}`)
	digest := sha256.Sum256(content)
	sha := hex.EncodeToString(digest[:])
	good := ed25519.Sign(f.priv, digest[:])
	enc := base64.StdEncoding.EncodeToString

	otherDigest := sha256.Sum256([]byte(`{"snapshot":"synthetic","n":2}`))
	flipped := append([]byte(nil), good...)
	flipped[10] ^= 0x01
	doubleHash := sha256.Sum256([]byte(sha))

	variants := []struct {
		name string
		sig  string
	}{
		{"over the raw content, not the digest", enc(ed25519.Sign(f.priv, content))},
		{"over another document", enc(ed25519.Sign(f.priv, otherDigest[:]))},
		{"one bit flipped", enc(flipped)},
		{"over the hex digest text", enc(ed25519.Sign(f.priv, []byte(sha)))},
		{"over sha256 of the hex digest", enc(ed25519.Sign(f.priv, doubleHash[:]))},
		{"all zero", enc(make([]byte, ed25519.SignatureSize))},
	}
	for i, v := range variants {
		version := int64(i + 1)
		f.insertRaw(t, version, string(content), sha, v.sig, keyID, `[]`, nil)
		for _, p := range []string{"/v1/catalog/" + itoa(version), "/v1/catalog/" + itoa(version) + "/signature"} {
			resp, body := f.get(t, p)
			if resp.StatusCode != 500 || errorCode(t, body) != "internal" {
				t.Errorf("%s: %s served with %d %s", v.name, p, resp.StatusCode, body)
			}
			if resp.Header.Get("X-Catalog-Signature") != "" || resp.Header.Get("ETag") != "" {
				t.Errorf("%s: snapshot headers leaked on refusal", v.name)
			}
		}
	}
	// A failure is not remembered as a pass: asking again still refuses.
	if resp, _ := f.get(t, "/v1/catalog/1"); resp.StatusCode != 500 {
		t.Fatalf("second request served a bad snapshot: %d", resp.StatusCode)
	}
	// The good signature, stored as the next version, is served, and the bad
	// versions around it stay refused.
	next := int64(len(variants) + 1)
	f.insertRaw(t, next, string(content), sha, enc(good), keyID, `[]`, nil)
	resp, body := f.get(t, "/v1/catalog/"+itoa(next))
	if resp.StatusCode != 200 || string(body) != string(content) {
		t.Fatalf("good snapshot: %d %s", resp.StatusCode, body)
	}
	if resp, _ := f.get(t, "/v1/catalog/1/signature"); resp.StatusCode != 500 {
		t.Fatalf("bad version served after a good one: %d", resp.StatusCode)
	}
}

// TestKeyIDMustMatchExactly: key ids differing only in case or by a suffix
// are different keys.
func TestKeyIDMustMatchExactly(t *testing.T) {
	f := newFixture(t)
	content := `{"k":"synthetic"}`
	sha, sig := f.sign([]byte(content))
	for i, k := range []string{"TEST-KEY-1", keyID + "0", "test-key-"} {
		v := int64(i + 1)
		f.insertRaw(t, v, content, sha, sig, k, `[]`, nil)
		if resp, body := f.get(t, "/v1/catalog/"+itoa(v)); resp.StatusCode != 500 {
			t.Errorf("key id %q accepted: %d %s", k, resp.StatusCode, body)
		}
	}
}

func itoa(v int64) string { return strconv.FormatInt(v, 10) }
