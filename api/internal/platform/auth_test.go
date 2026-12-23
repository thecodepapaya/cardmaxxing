package platform

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

// TestRequireAppTokenEdgeCases covers tokens that differ only in case,
// whitespace, length or header placement, and an unconfigured token, which
// must refuse everything rather than accept an empty header.
func TestRequireAppTokenEdgeCases(t *testing.T) {
	token := "Synthetic-App-Token-0123456789-abcdefXYZ"
	next := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(http.StatusNoContent) })
	cases := []struct {
		name       string
		configured string
		headers    map[string][]string
		want       int
	}{
		{"exact", token, map[string][]string{AppTokenHeader: {token}}, 204},
		{"header name case-insensitive", token, map[string][]string{"x-app-token": {token}}, 204},
		{"lower-cased value", token, map[string][]string{AppTokenHeader: {strings.ToLower(token)}}, 401},
		{"trailing space", token, map[string][]string{AppTokenHeader: {token + " "}}, 401},
		{"longer", token, map[string][]string{AppTokenHeader: {token + "0"}}, 401},
		{"shorter", token, map[string][]string{AppTokenHeader: {token[1:]}}, 401},
		{"bearer instead", token, map[string][]string{"Authorization": {"Bearer " + token}}, 401},
		{"in another header", token, map[string][]string{"X-Api-Key": {token}}, 401},
		{"wrong first of two", token, map[string][]string{AppTokenHeader: {"nope", token}}, 401},
		{"unconfigured, empty header", "", map[string][]string{AppTokenHeader: {""}}, 401},
		{"unconfigured, no header", "", nil, 401},
		{"unconfigured, any value", "", map[string][]string{AppTokenHeader: {"x"}}, 401},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			h := RequireAppToken(c.configured, next)
			req := httptest.NewRequest(http.MethodPost, "/x", nil)
			for k, vs := range c.headers {
				for _, v := range vs {
					req.Header.Add(k, v)
				}
			}
			rec := httptest.NewRecorder()
			h.ServeHTTP(rec, req)
			if rec.Code != c.want {
				t.Fatalf("status = %d, want %d", rec.Code, c.want)
			}
			if c.want == 401 {
				e := decodeError(t, rec.Body.Bytes())
				if e.Code != CodeUnauthorized {
					t.Errorf("code = %q", e.Code)
				}
				if cc := rec.Header().Get("Cache-Control"); cc != "no-store" {
					t.Errorf("401 Cache-Control = %q", cc)
				}
				if c.configured != "" && strings.Contains(rec.Body.String(), c.configured) {
					t.Error("401 body echoes the token")
				}
			}
		})
	}
}

// TestRequireAppTokenDoesNotReadBody: a refused request is answered without
// consuming its body, so an unauthenticated client cannot make the server
// buffer an upload.
func TestRequireAppTokenDoesNotReadBody(t *testing.T) {
	called := false
	h := RequireAppToken(strings.Repeat("k", 40), http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { called = true }))
	body := &countingReader{r: strings.NewReader(strings.Repeat("a", 1<<20))}
	req := httptest.NewRequest(http.MethodPost, "/x", body)
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != 401 || called {
		t.Fatalf("status %d called %v", rec.Code, called)
	}
	if body.n != 0 {
		t.Fatalf("read %d body bytes before refusing", body.n)
	}
}

type countingReader struct {
	r interface{ Read([]byte) (int, error) }
	n int
}

func (c *countingReader) Read(p []byte) (int, error) {
	n, err := c.r.Read(p)
	c.n += n
	return n, err
}
