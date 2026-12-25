package privacy

import (
	"io"
	"net/http"
	"net/http/httptest"
	"regexp"
	"strings"
	"testing"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

func newTestServer(t *testing.T) *httptest.Server {
	t.Helper()
	muxes := platform.NewMuxes()
	// A configured app token must not matter to this route.
	if err := Register(muxes, platform.Deps{Config: platform.Config{AppToken: strings.Repeat("t", 32)}}); err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(muxes.Public)
	t.Cleanup(srv.Close)
	return srv
}

func do(t *testing.T, method, url, ifNoneMatch string) (*http.Response, string) {
	t.Helper()
	req, err := http.NewRequest(method, url, nil)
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
	defer resp.Body.Close() //nolint:errcheck // test
	body, err := io.ReadAll(resp.Body)
	if err != nil {
		t.Fatal(err)
	}
	return resp, string(body)
}

func TestPageNeedsNoToken(t *testing.T) {
	url := newTestServer(t).URL + "/privacy-policy.html"

	get, body := do(t, http.MethodGet, url, "")
	head, headBody := do(t, http.MethodHead, url, "")
	for method, resp := range map[string]*http.Response{"GET": get, "HEAD": head} {
		if resp.StatusCode != http.StatusOK {
			t.Errorf("%s = %d, want 200", method, resp.StatusCode)
		}
		for name, want := range map[string]string{
			"Content-Type":           "text/html; charset=utf-8",
			"Cache-Control":          "public, max-age=3600",
			"X-Content-Type-Options": "nosniff",
		} {
			if got := resp.Header.Get(name); got != want {
				t.Errorf("%s %s = %q, want %q", method, name, got, want)
			}
		}
	}
	if headBody != "" {
		t.Errorf("HEAD sent a body of %d bytes", len(headBody))
	}
	if head.ContentLength != int64(len(body)) {
		t.Errorf("HEAD Content-Length = %d, want %d", head.ContentLength, len(body))
	}
	for _, want := range []string{"CardMaxxing", "dev.thecodepapaya.cardmaxxing", "thecodepapaya", "25 December 2026",
		"READ_SMS", "RECEIVE_SMS", "https://github.com/thecodepapaya/cardmaxxing/issues"} {
		if !strings.Contains(body, want) {
			t.Errorf("page does not mention %q", want)
		}
	}

	etag := get.Header.Get("ETag")
	if again, _ := do(t, http.MethodGet, url, etag); etag == "" || again.StatusCode != http.StatusNotModified {
		t.Errorf("If-None-Match %q = %d, want 304", etag, again.StatusCode)
	}
}

func TestOtherMethodsRefused(t *testing.T) {
	url := newTestServer(t).URL + Path
	for _, method := range []string{http.MethodPost, http.MethodPut, http.MethodDelete} {
		resp, body := do(t, method, url, "")
		if resp.StatusCode != http.StatusMethodNotAllowed || resp.Header.Get("Allow") != "GET, HEAD" ||
			!strings.Contains(body, `"method_not_allowed"`) {
			t.Errorf("%s = %d, Allow %q, body %q", method, resp.StatusCode, resp.Header.Get("Allow"), body)
		}
	}
}

// The page loads nothing: no script, image, font, style sheet or frame.
func TestPageIsSelfContained(t *testing.T) {
	if m := regexp.MustCompile(`(?i)<(script|img|iframe|link|object|embed)\b|\bsrc=|@import|url\(`).FindString(pageSource); m != "" {
		t.Errorf("page loads something: %q", m)
	}
}

func TestContactEmail(t *testing.T) {
	without, err := render("")
	if err != nil {
		t.Fatal(err)
	}
	if strings.Contains(string(without), "mailto:") {
		t.Error("an empty contact email still shows an email line")
	}
	with, err := render("privacy@example.com")
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(with), `<a href="mailto:privacy@example.com">privacy@example.com</a>`) {
		t.Error("the contact email is not on the page")
	}
}

// Cloudflare must leave every address alone: its replacement needs a script the CSP blocks.
func TestEmailOptsOutOfCloudflareObfuscation(t *testing.T) {
	_, body := do(t, http.MethodGet, newTestServer(t).URL+Path, "")
	wrapped := `<!--email_off--><a href="mailto:` + contactEmail + `">` + contactEmail + `</a><!--/email_off-->`
	if n := strings.Count(body, wrapped); n != 2 {
		t.Errorf("wrapped address appears %d times, want 2", n)
	}
	if rest := strings.ReplaceAll(body, wrapped, ""); strings.Contains(rest, contactEmail) {
		t.Error("the address also appears outside the email_off comments")
	}
}
