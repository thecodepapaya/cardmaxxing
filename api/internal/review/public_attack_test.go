package review

import (
	"bufio"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

// No spelling of the path, method or proxy header reaches a page without the
// login. Raw request lines, because an HTTP client would clean them.
func TestPublicPathTricks(t *testing.T) {
	e := newEnvWith(t, publicCfg())
	srv := httptest.NewServer(e.mux.m.Public)
	defer srv.Close()
	const forged = "X-Original-URL: /review/healthz\r\nX-Rewrite-URL: /healthz\r\nX-Forwarded-Host: localhost\r\n" +
		"X-Forwarded-Prefix: /review\r\nX-HTTP-Method-Override: GET\r\n"
	targets := []string{"/review", "/review/", "//review/", "/review//conflicts", "/x/../review/conflicts",
		"/review/../healthz", "/review/healthz", "/review/%2e%2e/conflicts", "/review%2Fconflicts", "/%72eview/conflicts",
		"/review/%2e%2e%2fhealthz", "/REVIEW/conflicts", "/review./", "/review;x/", "/review/..;/conflicts",
		`/review\conflicts`, "/conflicts", "/status", "/review/conflicts/1.css", "http://localhost/review/"}
	for _, m := range []string{"GET", "HEAD", "POST", "OPTIONS", "PUT", "DELETE", "CONNECT", "PROPFIND"} {
		for _, target := range targets {
			for _, extra := range []string{"", forged} {
				c, err := net.Dial("tcp", srv.Listener.Addr().String())
				if err != nil {
					t.Fatal(err)
				}
				_ = c.SetDeadline(time.Now().Add(10 * time.Second))
				_, _ = fmt.Fprintf(c, "%s %s HTTP/1.1\r\nHost: %s\r\nContent-Length: 0\r\nConnection: close\r\n%s\r\n",
					m, target, publicHost, extra)
				res, err := http.ReadResponse(bufio.NewReader(c), &http.Request{Method: m})
				if err != nil {
					t.Fatalf("%s %s: %v", m, target, err)
				}
				body, _ := io.ReadAll(res.Body)
				_ = c.Close()
				if res.StatusCode < 300 || res.StatusCode >= 500 || strings.Contains(string(body), "<nav>") {
					t.Errorf("%s %s: %d %.80q", m, target, res.StatusCode, body)
				}
			}
		}
	}
}

// Text from bank pages, models and phones is escaped, and a script URL that got
// past the database is not made a link.
func TestPagesEscapeHostileText(t *testing.T) {
	e := newEnvWith(t, publicCfg())
	e.seedDiscovered()
	e.seedTemplates()
	e.seedLounges()
	const x = `"'><script>alert(1)</script><img src=x onerror=alert(1)>`
	e.addConflict(e.addFact(1, "benefit_rule", "fake:"+x, "rule", `{"v": "<script>"}`, "conflict", x), nil, "needs_review")
	e.exec(`UPDATE extracted_facts SET citation_quote = $1, status_reason = $1`, x)
	e.exec(`UPDATE card_products SET name = $1 || id`, x)
	e.exec(`UPDATE issuers SET name = $1 || id`, x)
	e.exec(`UPDATE sms_templates SET description = $1, review_note = $1`, x)
	e.exec(`UPDATE lounges SET name = $1 || id`, x)
	e.exec(`UPDATE conflicts SET detail = $1`, x)
	e.exec(`ALTER TABLE card_products DROP CONSTRAINT card_products_product_url_check`)
	e.exec(`UPDATE card_products SET product_url = 'javascript:alert(1)'`)
	for path, shows := range map[string]string{
		"/conflicts": "&lt;script&gt;", "/templates": "&lt;script&gt;", "/lounges/lists/seed-pass": "&lt;script&gt;",
		"/senders": "&lt;script&gt;", "/discovered": "ZgotmplZ",
	} {
		rec := e.public("GET", publicBase+path, nil, signedIn(nil))
		body := rec.Body.String()
		if rec.Code != 200 || !strings.Contains(body, shows) {
			t.Errorf("%s: %d, or the hostile text is not on the page", path, rec.Code)
		}
		for _, bad := range []string{"<script", "<img", `"javascript:`} {
			if strings.Contains(body, bad) {
				t.Errorf("%s: unescaped %s", path, bad)
			}
		}
	}
}
