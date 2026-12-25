// Package privacy serves the app's privacy policy, a static page, on the
// public listener (docs/specs/server-interfaces.md section 3.4).
package privacy

import (
	"bytes"
	"crypto/sha256"
	_ "embed"
	"encoding/hex"
	"fmt"
	"html/template"
	"net/http"
	"time"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

// contactEmail is the address shown under "Contact" on the page.
//
// OWNER: PUT THE CONTACT EMAIL HERE. While it is empty the page leaves the
// email out and names only the public issue tracker.
const contactEmail = "hello@thecodepapaya.dev"

// Cloudflare rewrites addresses in pages it proxies into links that need its
// own script, which the page's CSP blocks. These comments opt an address out.
// They are values because html/template drops comments written in a template.
const (
	emailOff template.HTML = "<!--email_off-->"
	emailOn  template.HTML = "<!--/email_off-->"
)

// Path is the page's address. The Google Play listing links to it, so it must
// not change.
const Path = "/privacy-policy.html"

//go:embed privacy-policy.html
var pageSource string

var pageTemplate = template.Must(template.New("privacy-policy").Parse(pageSource))

// render fills the page. email "" leaves the email line out.
func render(email string) ([]byte, error) {
	var buf bytes.Buffer
	data := struct {
		ContactEmail      string
		EmailOff, EmailOn template.HTML
	}{email, emailOff, emailOn}
	if err := pageTemplate.Execute(&buf, data); err != nil {
		return nil, fmt.Errorf("render privacy policy: %w", err)
	}
	return buf.Bytes(), nil
}

// Register adds the page to the public listener: no app token, no rate limit,
// no database call. A GET pattern also answers HEAD.
func Register(m platform.Muxes, _ platform.Deps) error {
	page, err := render(contactEmail)
	if err != nil {
		return err
	}
	m.Public.Handle("GET "+Path, handler(page))
	m.Public.HandleFunc(Path, func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Allow", "GET, HEAD")
		w.Header().Set("Cache-Control", "no-store")
		platform.WriteError(w, http.StatusMethodNotAllowed, platform.CodeMethodNotAllowed, "only GET and HEAD are allowed")
	})
	return nil
}

func handler(page []byte) http.Handler {
	sum := sha256.Sum256(page)
	etag := `"` + hex.EncodeToString(sum[:]) + `"`
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		h := w.Header()
		h.Set("Content-Type", "text/html; charset=utf-8")
		h.Set("Cache-Control", "public, max-age=3600")
		h.Set("ETag", etag)
		h.Set("X-Content-Type-Options", "nosniff")
		h.Set("Referrer-Policy", "no-referrer")
		h.Set("Content-Security-Policy",
			"default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'")
		// ServeContent answers HEAD and If-None-Match.
		http.ServeContent(w, r, "", time.Time{}, bytes.NewReader(page))
	})
}
