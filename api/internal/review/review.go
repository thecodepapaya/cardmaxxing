// Package review serves the owner's review page: server-rendered HTML on the
// internal listener and, when REVIEW_PUBLIC_PATH is set, under that path of the
// public one. It never publishes facts; decisions on facts are
// recorded here and applied by the nightly publish stage. The one exception to
// "the ledger is written by publish" is owner review of seeded lounge data
// (lounges.go, lounge_decisions.go), which has no fact to publish: those actions write their own
// change_ledger rows with reason owner_review (docs/specs/server-interfaces.md
// section 3.5). Cards and banks found on issuers' listing pages are confirmed on
// /discovered (discovered.go), which also only records decisions for publish;
// its edits of a card row write owner_review ledger rows too. Senders that
// template generation recorded are assigned or retired on /senders (senders.go).
// SMS templates are approved or withdrawn on /templates (templates.go).
// /banks (banks.go) only reads: every bank with its pages, cards and senders,
// and so does /banks/from-phones (from_phones.go), the templates phones' messages gave.
package review

import (
	"bytes"
	"context"
	"embed"
	"encoding/json"
	"errors"
	"fmt"
	"html/template"
	"log/slog"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
	_ "time/tzdata" // Asia/Kolkata must resolve on minimal images

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"github.com/jackc/pgx/v5/pgxpool"

	"thecodepapaya.dev/cardmaxxing/api/internal/platform"
)

//go:embed templates/*.html
var templateFS embed.FS

type server struct {
	base  string // "" on the internal listener, REVIEW_PUBLIC_PATH on the public one
	db    *pgxpool.Pool
	hosts map[string]bool // REVIEW_ALLOWED_HOSTS, lower-cased
	cfg   platform.Config
	log   *slog.Logger
	now   func() time.Time
	tmpl  *template.Template
	ist   *time.Location
	// examples are the seeded templates' messages, by template id.
	examples map[string]seedExample
	// problems remembers which templates fail their example (problemOf), by tplVersion.
	problems sync.Map
	// pages remembers what cards' stored pages say (cardpages.go).
	pages pageTexts
}

// Register mounts the review routes on m.Internal, where cmd/server wraps the
// whole listener in Protect, and, when REVIEW_PUBLIC_PATH is set, under that path
// of m.Public, wrapped in Protect here.
func Register(m platform.Muxes, d platform.Deps) error {
	if m.Internal == nil {
		return errors.New("review: internal mux is nil")
	}
	if d.DB == nil {
		return errors.New("review: database pool is nil")
	}
	internal, err := newServer("", d)
	if err != nil {
		return err
	}
	internal.routes(m.Internal)
	if d.Config.ReviewPublicPath == "" {
		return nil
	}
	if m.Public == nil {
		return errors.New("review: public mux is nil")
	}
	return mountPublic(m.Public, d)
}

// mountPublic serves the page under d.Config.ReviewPublicPath on pub. LoadConfig
// has already checked the password; it is checked again here because Protect
// lets everyone in when there is none.
func mountPublic(pub *http.ServeMux, d platform.Deps) error {
	if err := platform.CheckPublicReviewPassword(d.Config.ReviewPassword); err != nil {
		return fmt.Errorf("review: %w", err)
	}
	base := d.Config.ReviewPublicPath
	s, err := newServer(base, d)
	if err != nil {
		return err
	}
	inner := http.NewServeMux()
	s.routes(inner)
	site := http.NewServeMux()
	site.Handle(base+"/", http.StripPrefix(base, inner))
	// Without this ServeMux would answer the bare path itself, before the login.
	site.Handle(base, http.RedirectHandler(base+"/", http.StatusPermanentRedirect))
	h := Protect(d.Config, s.now, site) // one, so there is one budget of failed logins
	pub.Handle(base, h)
	pub.Handle(base+"/", h)
	return nil
}

// newServer prepares the handlers for a page whose links start with base.
func newServer(base string, d platform.Deps) (*server, error) {
	ist, err := time.LoadLocation("Asia/Kolkata")
	if err != nil {
		return nil, fmt.Errorf("review: load Asia/Kolkata: %w", err)
	}
	s := &server{base: base, db: d.DB, log: d.Logger, now: d.Now, ist: ist, cfg: d.Config, hosts: map[string]bool{}}
	for _, h := range d.Config.ReviewAllowedHosts {
		s.hosts[strings.ToLower(h)] = true
	}
	if s.log == nil {
		s.log = slog.Default()
	}
	if s.now == nil {
		s.now = time.Now
	}
	if s.examples, err = loadSeedExamples(); err != nil {
		return nil, err
	}
	funcs := template.FuncMap{
		"ts": func(t time.Time) string {
			if t.IsZero() {
				return ""
			}
			return t.In(ist).Format("2006-01-02 15:04 IST")
		},
		"tsp": func(t *time.Time) string {
			if t == nil {
				return ""
			}
			return t.In(ist).Format("2006-01-02 15:04 IST")
		},
		"date": func(t *time.Time) string {
			if t == nil {
				return ""
			}
			return t.Format("2006-01-02")
		},
		"deref": func(p *string) string {
			if p == nil {
				return ""
			}
			return *p
		},
		"beeStep": func(step string) string { // fetch steps of the scraper (scrapingbee.py)
			if name, ok := map[string]string{"scrapingbee": "without JavaScript", "scrapingbee_js": "with JavaScript",
				"scrapingbee_premium": "premium without JavaScript", "scrapingbee_premium_js": "premium with JavaScript"}[step]; ok {
				return name
			}
			return step // one this page does not know yet
		},
		"msg":     messageText,
		"network": networkLabel,
		"base":    func() string { return base },
		"day":     func(t time.Time) string { return t.In(ist).Format("2 Jan 2006") },
		"title":   func(nav string) string { return pageTitles[nav] },
		"long":    func(s string) bool { return len([]rune(s)) > 140 },
		"short":   shortURL,
		"words":   func(s string) string { return strings.ReplaceAll(s, "_", " ") },
	}
	s.tmpl, err = template.New("").Funcs(funcs).ParseFS(templateFS, "templates/*.html")
	if err != nil {
		return nil, fmt.Errorf("review: parse templates: %w", err)
	}
	return s, nil
}

// routes registers every route on mux, without base.
func (s *server) routes(mux *http.ServeMux) {
	mux.Handle("GET /{$}", s.page(s.index))
	mux.Handle("GET /banks", s.page(s.banks))
	mux.Handle("GET /banks/from-phones", s.page(s.fromPhones))
	mux.Handle("GET /conflicts", s.page(s.conflicts))
	mux.Handle("GET /conflicts/{id}", s.page(s.conflict))
	mux.Handle("POST /conflicts/{id}/resolve", s.post(s.resolveConflict))
	mux.Handle("POST /conflicts/{id}/map-lounge", s.post(s.mapLounge))
	mux.Handle("GET /templates", s.page(s.templates))
	mux.Handle("POST /templates/{id}/activate", s.post(keepTemplates(s.setTemplateStatus("active"))))
	mux.Handle("POST /templates/{id}/withdraw", s.post(keepTemplates(s.setTemplateStatus("withdrawn"))))
	mux.Handle("POST /templates/{id}/senders", s.post(keepTemplates(s.setSenders)))
	mux.Handle("GET /lounges", s.page(s.lounges))
	mux.Handle("GET /lounges/lists/{list}", s.page(s.loungeList))
	mux.Handle("POST /lounges/lists/{list}/{action}", s.post(s.loungeListAction))
	mux.Handle("POST /lounges/rows/{id}/{action}", s.post(s.loungeRowAction))
	mux.Handle("POST /lounges/found/{id}/{action}", s.post(s.loungeFoundAction))
	mux.Handle("POST /lounges/rooms/{lounge}/undo", s.post(s.undoSameRoom))
	mux.Handle("GET /lounges/correct", s.page(s.loungeCorrect))
	mux.Handle("GET /lounges/link", s.page(s.loungeLink))
	mux.Handle("POST /lounges/link", s.post(s.setCardProgramme))
	mux.Handle("POST /lounges/links/{id}/{action}", s.post(s.cardRowAction))
	mux.Handle("GET /discovered", s.page(s.discovered))
	mux.Handle("POST /discovered/issuers/{id}/selected", s.post(keepPlace("", s.selectedCards)))
	mux.Handle("POST /discovered/issuers/{id}/{action}", s.post(keepPlace("", s.discoveredIssuerAction)))
	mux.Handle("POST /discovered/products/{id}/{action}", s.post(keepPlace("c-", s.discoveredProductAction)))
	mux.Handle("GET /senders", s.page(s.senders))
	mux.Handle("POST /senders/{id}/assign", s.post(keepSearch(s.assignSender)))
	mux.Handle("POST /senders/retire", s.post(keepSearch(s.retireSenders)))
	mux.Handle("POST /senders/{id}/retire", s.post(keepSearch(s.retireSender)))
	mux.Handle("POST /senders/{id}/restore", s.post(keepSearch(s.restoreSender)))
	mux.Handle("GET /ledger", s.page(s.ledger))
	mux.Handle("GET /runs", s.page(s.runs))
	mux.Handle("GET /signals", s.page(s.signals))
	mux.Handle("GET /snapshots", s.page(s.snapshots))
	mux.Handle("GET /status", http.HandlerFunc(s.status))
}

// httpError is a handler failure that is the caller's fault or a known state.
type httpError struct {
	status int
	text   string
}

func (e *httpError) Error() string { return e.text }

func badRequest(format string, a ...any) error {
	return &httpError{http.StatusBadRequest, fmt.Sprintf(format, a...)}
}
func notFound(what string) error { return &httpError{http.StatusNotFound, what + " not found"} }
func conflictErr(format string, a ...any) error {
	return &httpError{http.StatusConflict, fmt.Sprintf(format, a...)}
}

type pageFunc func(r *http.Request) (name string, data any, err error)

// pageTitles are the browser tab titles, by navigation entry.
var pageTitles = map[string]string{
	"home": "Overview", "banks": "Banks", "discovered": "Cards", "senders": "Senders", "lounges": "Lounges",
	"conflicts": "Conflicts", "templates": "Templates", "ledger": "Changes", "runs": "Nightly runs",
	"signals": "Community", "snapshots": "Snapshots",
}

// waitingCounts are what waits for the owner; the navigation shows them on every page.
type waitingCounts struct{ Discovered, Senders, Lounges, Conflicts, Templates int }

func (s *server) waiting(ctx context.Context) (c waitingCounts, err error) {
	if err = s.db.QueryRow(ctx, `
SELECT (SELECT count(*) FROM conflicts c JOIN extracted_facts f ON f.id = c.fact_id
        WHERE c.status = 'open' AND NOT `+discoveryConflictSQL+` AND NOT `+loungeConflictSQL+`),
       (SELECT count(*) FROM sms_templates WHERE status = 'candidate')`).Scan(&c.Conflicts, &c.Templates); err != nil {
		return c, err
	}
	if c.Lounges, err = countLoungesWaiting(ctx, s.db); err != nil {
		return c, err
	}
	if c.Discovered, err = countDiscoveredWaiting(ctx, s.db); err != nil {
		return c, err
	}
	c.Senders, err = countUnverifiedSenders(ctx, s.db)
	return c, err
}

// page renders a GET page.
func (s *server) page(f pageFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !s.allowedHost(r) {
			s.fail(w, r, &httpError{http.StatusForbidden, "unexpected host name"})
			return
		}
		name, data, err := f(r)
		if err != nil {
			s.fail(w, r, err)
			return
		}
		if m, ok := data.(map[string]any); ok {
			if m["Counts"], err = s.waiting(r.Context()); err != nil {
				s.fail(w, r, err)
				return
			}
		}
		s.render(w, r, http.StatusOK, name, data)
	})
}

type postFunc func(r *http.Request) (redirect string, err error)

// post runs a form action behind the CSRF check, then redirects (303) to the
// path f returns, under s.base.
func (s *server) post(f postFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !s.allowedHost(r) || !s.sameOrigin(r) {
			s.fail(w, r, &httpError{http.StatusForbidden, "cross-site request rejected"})
			return
		}
		r.Body = http.MaxBytesReader(w, r.Body, 64<<10)
		if err := r.ParseForm(); err != nil {
			s.fail(w, r, badRequest("unreadable form"))
			return
		}
		to, err := f(r)
		if err != nil {
			if !s.ask(w, r, err) {
				s.fail(w, r, err)
			}
			return
		}
		http.Redirect(w, r, s.base+to, http.StatusSeeOther)
	})
}

// allowedHost rejects requests whose Host is neither a loopback name or
// address nor one of REVIEW_ALLOWED_HOSTS (the name a reverse proxy serves the
// page under), so a DNS-rebinding page (attacker name resolving to the
// listener) cannot reach it even though its Origin and Host match.
func (s *server) allowedHost(r *http.Request) bool {
	h := hostName(r.Host)
	return localName(h) || s.hosts[h]
}

// hostName is the lower-cased host part of a Host header, without port,
// IPv6 brackets or a trailing dot.
func hostName(host string) string {
	if hh, _, err := net.SplitHostPort(host); err == nil {
		host = hh
	}
	return strings.TrimSuffix(strings.Trim(strings.ToLower(host), "[]"), ".")
}

// localName reports whether h is "localhost" or a loopback IP.
func localName(h string) bool {
	if h == "localhost" {
		return true
	}
	ip := net.ParseIP(h)
	return ip != nil && ip.IsLoopback()
}

// sameOrigin is the CSRF check: Origin, when present, must name the request
// host (host and port only; the scheme is ignored because a TLS-terminating
// proxy turns https into http), and Sec-Fetch-Site, when present, must be
// same-origin. Basic auth credentials are sent by the browser on cross-site
// requests too, so this check stays when a password is set.
//
// "Origin: null" is what a browser sends with the page's own forms when a proxy
// adds Referrer-Policy: no-referrer (the API's proxy host does), so it passes
// when Sec-Fetch-Site, which no page can forge, says same-origin. On the public
// path a request with neither header is refused as well.
func (s *server) sameOrigin(r *http.Request) bool {
	o, sfs := r.Header.Get("Origin"), r.Header.Get("Sec-Fetch-Site")
	if o == "" && sfs == "" {
		return s.base == ""
	}
	if o != "" && (o != "null" || sfs != "same-origin") {
		u, err := url.Parse(o)
		if err != nil || u.Host == "" || !strings.EqualFold(u.Host, r.Host) {
			return false
		}
	}
	return sfs == "" || sfs == "same-origin"
}

func (s *server) fail(w http.ResponseWriter, r *http.Request, err error) {
	var he *httpError
	var pe *pgconn.PgError
	status, text := http.StatusInternalServerError, "internal error"
	switch {
	case errors.As(err, &he):
		status, text = he.status, he.text
	case errors.As(err, &pe) && (pe.Code == "55P03" || pe.Code == "40P01"): // lock_timeout, deadlock
		status, text = http.StatusConflict, "the nightly run is working on this right now; try again in a minute"
	default:
		s.log.Error("review handler failed", "route", r.Pattern, "err", err)
	}
	s.render(w, r, status, "error", map[string]any{"Nav": "", "Status": status, "Text": text})
}

func (s *server) render(w http.ResponseWriter, r *http.Request, status int, name string, data any) {
	var buf bytes.Buffer
	if err := s.tmpl.ExecuteTemplate(&buf, name, data); err != nil {
		s.log.Error("review render failed", "template", name, "err", err)
		http.Error(w, "internal error", http.StatusInternalServerError)
		return
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.WriteHeader(status)
	_, _ = w.Write(buf.Bytes())
}

// Flash messages travel as short codes in the query string, never as free text.
var messages = map[string]string{
	"resolved":       "Conflict resolved. The decision takes effect at the next nightly publish.",
	"mapped":         "Lounge alias added and conflict resolved.",
	"activated":      "Approved. Phones get it with their next update.",
	"withdrawn":      "Withdrawn. Phones stop using it with their next update.",
	"tpl_rejected":   "Rejected. It is kept under Withdrawn.",
	"senders":        "Senders saved.",
	"confirmed":      "Lounge confirmed. Phones get it with the next data pack.",
	"rejected":       "Lounge rejected. It does not reach phones.",
	"undone":         "Decision taken back. The lounge waits again.",
	"bulk_confirm":   "Every waiting lounge of this list is confirmed. Phones get them with the next data pack.",
	"bulk_undo":      "Every decision of yours on this list is taken back.",
	"card_set":       "Card linked to the list. Phones get it with the next nightly snapshot.",
	"cards_set":      "Cards linked to the list. Phones get them with the next nightly snapshot.",
	"link_confirmed": "Link confirmed. Phones get it with the next nightly snapshot.",
	"link_rejected":  "Link rejected. The next nightly snapshot leaves it out.",
	"link_undone":    "Decision taken back. The link waits again, and the next nightly snapshot leaves it out.",
	"unchanged":      "Nothing to change.",

	"found_confirmed":    "Confirmed. The next nightly run publishes it, once its list is confirmed too.",
	"found_rejected":     "Marked as not right. It comes back only when the document says it in other words.",
	"found_undone":       "Decision taken back. It waits again.",
	"doc_row_rejected":   "Marked as not right. It leaves phones with the next data pack, and comes back only when the document says it in other words and you agree.",
	"doc_row_undone":     "Taken back. The document counts again, from the next data pack on.",
	"list_confirmed":     "List confirmed. The next nightly run adds it. Its lounges still wait for you.",
	"list_all_confirmed": "List and lounges confirmed. The next nightly run adds them.",
	"list_rejected":      "List rejected, with everything read of it.",
	"list_undone":        "Decision taken back. The list waits again.",
	"list_same":          "Recorded as the same list. What was read of it is here now.",
	"cards_confirmed":    "Card links confirmed. The next nightly run publishes them.",
	"renamed":            "Renamed. Phones get the new name with the next data pack.",
	"rename_undone":      "The former name is back.",
	"room_same":          "Recorded as the same lounge. Its other names and its lists are here now.",
	"room_split":         "Taken back. They are two lounges again.",

	"owner_kept":     "Owner decision kept; the fact does not change the row.",
	"owner_replaced": "Fact applied to the row; the owner decision is cleared. The next nightly snapshot follows.",

	"disc_issuer_confirm": "Bank confirmed. It is published by the next nightly run.",
	"disc_issuer_reject":  "Bank rejected. It stays out of the catalog.",
	"disc_issuer_undone":  "Decision taken back. The bank waits again.",
	"disc_undone":         "Decision taken back. The card waits again.",
	"disc_confirmed":      "Card confirmed. The next nightly run lists it and puts it in the snapshot.",
	"disc_name_seen":      "Reading confirmed. The card keeps its name.",
	"disc_rejected":       "Card rejected. It is kept under Rejected, so it is not proposed again.",
	"disc_edited":         "Card updated.",
	"disc_same":           "Recorded as the same card: the candidate is rejected and its name is now an alias.",
	"disc_name_ok":        "The name is settled. It can be confirmed now.",
	"disc_distinct":       "Recorded as a different card. It can be confirmed now.",
	"disc_discontinued":   "Card marked discontinued. The next nightly snapshot follows.",
	"disc_kept":           "Card kept as it is.",
	"bulk_discovered":     "Bulk confirm done.",
	"sender_assigned":     "Sender assigned and active. The next nightly snapshot carries it if its issuer is in the catalog.",
	"sender_retired":      "Sender retired. No template request for it is accepted any more, and the next nightly snapshot leaves it out.",
	"senders_retired":     "Selected senders retired.",
	"sender_restored":     "Sender active again. The next nightly snapshot carries it if its issuer is in the catalog.",
	"sender_unretired":    "Sender unverified again. Assign it to a bank to put it in the snapshot.",
}

func messageText(code string) string { return messages[code] }

func pathID(r *http.Request) (int64, error) {
	id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if err != nil || id < 1 {
		return 0, notFound("record")
	}
	return id, nil
}

// compactJSON renders a jsonb value on one line.
func compactJSON(raw []byte) string {
	var b bytes.Buffer
	if err := json.Compact(&b, raw); err != nil {
		return string(raw)
	}
	return b.String()
}

// indentJSON renders a jsonb value over several lines.
func indentJSON(raw []byte) string {
	var b bytes.Buffer
	if err := json.Indent(&b, raw, "", "  "); err != nil {
		return string(raw)
	}
	return b.String()
}

func clip(s string, n int) string {
	r := []rune(s)
	if len(r) <= n {
		return s
	}
	return string(r[:n]) + "..."
}

func trimNote(s string) *string {
	s = strings.TrimSpace(s)
	if s == "" {
		return nil
	}
	return &s
}

func noRows(err error) bool { return errors.Is(err, pgx.ErrNoRows) }
