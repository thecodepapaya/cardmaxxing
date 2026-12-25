package review

import (
	"bytes"
	"fmt"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"net/url"
	"regexp"
	"strings"
	"testing"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

const (
	publicHost = "api.example.com"
	publicBase = "/review"
	// npmPeer is the reverse proxy on the Docker network.
	npmPeer = "172.18.0.4:5000"
)

func publicCfg() platform.Config {
	c := authCfg()
	c.ReviewPublicPath = publicBase
	c.ReviewAllowedHosts = []string{publicHost}
	c.ClientIPHeader = "Cf-Connecting-Ip"
	return c
}

func checkSecurityHeaders(t *testing.T, what string, h http.Header) {
	t.Helper()
	for name, want := range map[string]string{
		"Cache-Control":          "no-store",
		"X-Robots-Tag":           "noindex, nofollow",
		"X-Frame-Options":        "DENY",
		"X-Content-Type-Options": "nosniff",
		"Referrer-Policy":        "same-origin",
	} {
		if got := h.Get(name); got != want {
			t.Errorf("%s: %s = %q, want %q", what, name, got, want)
		}
	}
	csp := h.Get("Content-Security-Policy")
	for _, want := range []string{"default-src 'none'", "form-action 'self'", "base-uri 'none'", "frame-ancestors 'none'"} {
		if !strings.Contains(csp, want) {
			t.Errorf("%s: CSP %q lacks %q", what, csp, want)
		}
	}
	if strings.Contains(csp, "script-src") {
		t.Errorf("%s: CSP %q allows scripts", what, csp)
	}
}

// public sends a request to the public mux as the proxy would.
func (e *env) public(method, path string, form url.Values, hdr map[string]string) *httptest.ResponseRecorder {
	e.t.Helper()
	req := httptest.NewRequest(method, path, strings.NewReader(form.Encode()))
	req.Host = publicHost
	req.RemoteAddr = npmPeer
	req.Header.Set("CF-Connecting-IP", "198.51.100.1")
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	for k, v := range hdr {
		req.Header.Set(k, v)
	}
	rec := httptest.NewRecorder()
	e.mux.m.Public.ServeHTTP(rec, req)
	return rec
}

func signedIn(more map[string]string) map[string]string {
	h := map[string]string{"Authorization": basic("owner", testReviewPassword)}
	for k, v := range more {
		h[k] = v
	}
	return h
}

var localURL = regexp.MustCompile(`\b(?:href|action|formaction)="(/[^"]*)"`)

func TestPublicPathPages(t *testing.T) {
	e := newEnvWith(t, publicCfg())
	e.seedDiscovered()
	e.seedTemplates()
	e.seedLounges()
	e.addLoungeRule()
	e.dropPages("nw-gold") // a card on hold, and the links to it
	e.exec(`INSERT INTO senders (id, issuer_id, display_name, status) VALUES ('ZZTEST', NULL, 'ZZTEST', 'unverified')`)
	e.addTemplate(90, "ZZTEST", spendPattern, spendSample)
	c := e.addConflict(e.addFact(1, "benefit_rule", "fake:public-test", "rule", `{"v": 1}`, "conflict", "quoted"), nil, "needs_review")

	pages := []string{"/", "/conflicts", fmt.Sprintf("/conflicts/%d", c), "/templates", "/lounges", "/lounges?show=cards", "/lounges?show=gaps", "/lounges/lists/seed-pass",
		"/lounges/link?rule=example-gold%7Cexample-gold.dom-lounge", "/lounges/link?rule=example-gold%7Cexample-gold.dom-lounge&list=seed-pass", "/discovered",
		"/discovered?open=northwind", "/discovered?show=network", "/banks", "/banks/from-phones", "/senders", "/ledger", "/runs", "/signals", "/snapshots"}
	links := map[string]bool{}
	for _, p := range pages {
		rec := e.public("GET", publicBase+p, nil, signedIn(nil))
		if rec.Code != 200 {
			t.Fatalf("GET %s%s: %d", publicBase, p, rec.Code)
		}
		checkSecurityHeaders(t, p, rec.Header())
		found := localURL.FindAllStringSubmatch(rec.Body.String(), -1)
		if len(found) < 10 {
			t.Errorf("%s: only %d links found", p, len(found))
		}
		for _, m := range found {
			if !strings.HasPrefix(m[1], publicBase+"/") {
				t.Errorf("%s: link %q is outside %s", p, m[1], publicBase)
			}
			if strings.HasPrefix(m[0], "href=") {
				l, _, _ := strings.Cut(strings.ReplaceAll(m[1], "&amp;", "&"), "#") // a browser keeps the fragment
				links[l] = true
			}
		}
		// The internal listener serves the same page at the root.
		if in := e.get(p); in.Code != 200 || strings.Contains(in.Body, `"`+publicBase+"/") {
			t.Errorf("internal %s: %d, or it links to %s", p, in.Code, publicBase)
		}
	}
	for l := range links {
		if rec := e.public("GET", l, nil, signedIn(nil)); rec.Code != 200 {
			t.Errorf("link %s: %d", l, rec.Code)
		}
	}

	// A form action redirects to a page under the path, and works.
	same := map[string]string{"Origin": "https://" + publicHost, "Sec-Fetch-Site": "same-origin"}
	rec := e.public("POST", publicBase+"/senders/ZZTEST/retire", url.Values{}, signedIn(same))
	loc := rec.Header().Get("Location")
	if rec.Code != 303 || !strings.HasPrefix(loc, publicBase+"/senders?") {
		t.Fatalf("retire: %d, Location %q", rec.Code, loc)
	}
	checkSecurityHeaders(t, "redirect", rec.Header())
	if rec := e.public("GET", loc, nil, signedIn(nil)); rec.Code != 200 {
		t.Errorf("GET %s: %d", loc, rec.Code)
	}
	if got := e.str(`SELECT status FROM senders WHERE id = 'ZZTEST'`); got != "retired" {
		t.Errorf("sender is %s", got)
	}

	// So does the question a bulk action asks first: its form and its way back stay under the path.
	e.post(fmt.Sprintf("/lounges/rows/%d/confirm", e.plID("bom-t2-alpha")), nil)
	rec = e.public("POST", publicBase+"/lounges/lists/seed-pass/undo", url.Values{}, signedIn(same))
	if body := rec.Body.String(); rec.Code != 200 || !strings.Contains(body, `action="`+publicBase+`/lounges/lists/seed-pass/undo"`) ||
		!strings.Contains(body, `href="`+publicBase+`/lounges/lists/seed-pass">Cancel`) {
		t.Errorf("the question is not under %s: %d\n%s", publicBase, rec.Code, body)
	}

	// Errors carry the headers too.
	for path, want := range map[string]int{"/nope": 404, "/conflicts/999999": 404, "/status": 200, "/conflicts/1/resolve": 405} {
		rec := e.public("GET", publicBase+path, nil, signedIn(nil))
		if rec.Code != want {
			t.Errorf("GET %s: %d, want %d", path, rec.Code, want)
		}
		checkSecurityHeaders(t, path, rec.Header())
	}
}

func TestPublicPathLogin(t *testing.T) {
	e := newEnvWith(t, publicCfg())
	for _, path := range []string{"", "/", "/healthz", "/status", "/conflicts", "/nope", "//conflicts"} {
		rec := e.public("GET", publicBase+path, nil, nil)
		if path == "//conflicts" { // the mux cleans the path first, and says nothing else
			if rec.Code/100 != 3 || rec.Header().Get("Location") != publicBase+"/conflicts" {
				t.Errorf("GET %s: %d to %q", path, rec.Code, rec.Header().Get("Location"))
			}
			continue
		}
		if rec.Code != 401 || rec.Header().Get("WWW-Authenticate") != Realm {
			t.Errorf("GET %s without a login: %d", path, rec.Code)
		}
		checkSecurityHeaders(t, "401 "+path, rec.Header())
	}
	if rec := e.public("GET", publicBase, nil, signedIn(nil)); rec.Code != 308 || rec.Header().Get("Location") != publicBase+"/" {
		t.Errorf("bare path: %d to %q", rec.Code, rec.Header().Get("Location"))
	}
	if rec := e.public("GET", publicBase+"/", nil, signedIn(map[string]string{"X-App-Token": "x"})); rec.Code != 200 {
		t.Errorf("right password: %d", rec.Code)
	}

	// Ten wrong passwords lock the client out, across the bare path and the pages.
	bad := map[string]string{"Authorization": basic("owner", "guess-guess-guess")}
	for i := range authFailureBurst {
		path := publicBase + "/"
		if i%2 == 0 {
			path = publicBase
		}
		if rec := e.public("GET", path, nil, bad); rec.Code != 401 {
			t.Fatalf("wrong password %d: %d", i, rec.Code)
		}
	}
	rec := e.public("GET", publicBase+"/", nil, signedIn(nil))
	if rec.Code != 429 || rec.Header().Get("Retry-After") == "" {
		t.Errorf("locked out client: %d", rec.Code)
	}
	checkSecurityHeaders(t, "429", rec.Header())
	// Cloudflare's header, not a forged X-Forwarded-For, names the client.
	if rec := e.public("GET", publicBase+"/", nil, signedIn(map[string]string{"X-Forwarded-For": "192.0.2.77"})); rec.Code != 429 {
		t.Errorf("forged X-Forwarded-For escaped the lockout: %d", rec.Code)
	}
	if rec := e.public("GET", publicBase+"/", nil, signedIn(map[string]string{"CF-Connecting-IP": "198.51.100.2"})); rec.Code != 200 {
		t.Errorf("another client: %d", rec.Code)
	}
}

func TestPublicPathCSRF(t *testing.T) {
	e := newEnvWith(t, publicCfg())
	post := func(id string, hdr map[string]string) int {
		e.exec(`INSERT INTO senders (id, issuer_id, display_name, status) VALUES ($1, NULL, $1, 'unverified')`, id)
		return e.public("POST", publicBase+"/senders/"+id+"/retire", url.Values{}, signedIn(hdr)).Code
	}
	cases := []struct {
		name string
		hdr  map[string]string
		want int
	}{
		{"foreign origin", map[string]string{"Origin": "https://evil.example"}, 403},
		{"cross-site", map[string]string{"Sec-Fetch-Site": "cross-site"}, 403},
		{"sibling subdomain", map[string]string{"Origin": "https://other.example.com", "Sec-Fetch-Site": "same-site"}, 403},
		{"typed or bookmarked", map[string]string{"Sec-Fetch-Site": "none"}, 403},
		{"null origin, cross-site", map[string]string{"Origin": "null", "Sec-Fetch-Site": "cross-site"}, 403},
		{"null origin alone", map[string]string{"Origin": "null"}, 403},
		{"neither header", nil, 403},
		{"own form", map[string]string{"Origin": "https://" + publicHost, "Sec-Fetch-Site": "same-origin"}, 303},
		// NPM adds Referrer-Policy: no-referrer on the API's host, so browsers send Origin: null.
		{"own form behind no-referrer", map[string]string{"Origin": "null", "Sec-Fetch-Site": "same-origin"}, 303},
		{"own form, browser without Sec-Fetch-Site", map[string]string{"Origin": "https://" + publicHost}, 303},
	}
	for i, c := range cases {
		id := fmt.Sprintf("ZZCS%c", 'A'+i)
		if got := post(id, c.hdr); got != c.want {
			t.Errorf("%s: %d, want %d", c.name, got, c.want)
		}
		want := "unverified"
		if c.want == 303 {
			want = "retired"
		}
		if got := e.str(`SELECT status FROM senders WHERE id = $1`, id); got != want {
			t.Errorf("%s: sender is %s, want %s", c.name, got, want)
		}
	}
	// A name REVIEW_ALLOWED_HOSTS does not list gets nothing.
	req := httptest.NewRequest("GET", publicBase+"/", nil)
	req.Host = "attacker.example"
	req.Header.Set("Authorization", basic("owner", testReviewPassword))
	rec := httptest.NewRecorder()
	e.mux.m.Public.ServeHTTP(rec, req)
	if rec.Code != 403 {
		t.Errorf("unlisted host: %d", rec.Code)
	}
}

func TestPublicPathOnlyWhenSet(t *testing.T) {
	off := newEnvWith(t, authCfg())
	for _, p := range []string{"/", publicBase, publicBase + "/", "/conflicts"} {
		if rec := off.public("GET", p, nil, signedIn(nil)); rec.Code != 404 {
			t.Errorf("REVIEW_PUBLIC_PATH empty, public %s: %d", p, rec.Code)
		}
	}
	on := newEnvWith(t, publicCfg())
	for _, p := range []string{"/", "/conflicts", "/reviewer", "/status", "/v1/templates"} {
		if rec := on.public("GET", p, nil, signedIn(nil)); rec.Code != 404 {
			t.Errorf("public %s outside the path: %d", p, rec.Code)
		}
	}

	// Even past LoadConfig, no page is mounted without a private password.
	for _, pw := range []string{"", "short", "cardmaxxing-review-default", "local-dev-review"} {
		cfg := publicCfg()
		cfg.ReviewPassword = pw
		m := platform.NewMuxes()
		err := Register(m, platform.Deps{Config: cfg, DB: on.db})
		if err == nil {
			t.Errorf("password %q: mounted", pw)
		} else if pw != "" && strings.Contains(err.Error(), pw) {
			t.Errorf("error echoes the password: %v", err)
		}
		rec := httptest.NewRecorder()
		m.Public.ServeHTTP(rec, httptest.NewRequest("GET", publicBase+"/", nil))
		if rec.Code != 404 {
			t.Errorf("password %q: public path answers %d", pw, rec.Code)
		}
	}
}

func TestLoginNeverLogged(t *testing.T) {
	e := newEnvWith(t, publicCfg())
	var buf bytes.Buffer
	h := platform.AccessLog(slog.New(slog.NewJSONHandler(&buf, nil)), e.mux.m.Public)
	for _, pw := range []string{testReviewPassword, "wrong-password-123456"} {
		call(h, "GET", publicBase+"/templates?status=candidate", npmPeer, basic("owner", pw), nil)
		if strings.Contains(buf.String(), pw) || strings.Contains(buf.String(), strings.TrimPrefix(basic("owner", pw), "Basic ")) {
			t.Fatalf("log holds the login: %s", buf.String())
		}
	}
	if !strings.Contains(buf.String(), `"route":"/review/"`) || strings.Contains(buf.String(), "candidate") {
		t.Errorf("access log: %s", buf.String())
	}
}

func TestLoginKey(t *testing.T) {
	for in, want := range map[string]string{
		"203.0.113.7":        "203.0.113.7",
		"::ffff:203.0.113.7": "203.0.113.7",
		"2001:db8:1:2::1":    "2001:db8:1:2::/64",
		"2001:db8:1:2:ff::9": "2001:db8:1:2::/64",
		"2001:db8:1:3::1":    "2001:db8:1:3::/64",
		"not an address":     "not an address",
		"fe80::1%eth0":       "fe80::/64",
	} {
		if got := loginKey(in); got != want {
			t.Errorf("loginKey(%q) = %q, want %q", in, got, want)
		}
	}
}
