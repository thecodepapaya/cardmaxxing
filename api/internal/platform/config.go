// Package platform holds the pieces every feature package shares: configuration,
// the database pool, the migration runner, HTTP helpers and the LLM interface.
// It imports no other internal package.
package platform

import (
	"crypto/ed25519"
	"encoding/base64"
	"errors"
	"fmt"
	"io/fs"
	"log/slog"
	"net"
	"net/http"
	"net/url"
	"os"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"
)

// Config is the API's configuration, read from the environment variables of
// docs/specs/server-interfaces.md section 2.
type Config struct {
	DatabaseURL           string
	PublicAddr            string            // default ":8080"
	InternalAddr          string            // default "127.0.0.1:8081"
	AppToken              string            // required, len >= 32
	OpenRouterAPIKey      string            // may be empty
	OpenRouterBaseURL     string            // default "https://openrouter.ai/api/v1"
	OpenRouterModel       string            // default "openai/gpt-6-luna"
	SnapshotPublicKey     ed25519.PublicKey // decoded from SNAPSHOT_PUBLIC_KEY, required
	SnapshotKeyID         string            // SNAPSHOT_KEY_ID, required
	MigrationsDir         string            // default "db/migrations"
	SeedsDir              string            // default "db/seeds"
	TemplateRatePerMinute int               // default 6
	TemplateRateBurst     int               // default 3
	TemplateDailyCap      int               // default 200
	LogLevel              slog.Level        // default info
	ReviewUser            string            // REVIEW_USER, default "owner"
	ReviewPassword        string            // REVIEW_PASSWORD; empty = no review auth (loopback INTERNAL_ADDR only)
	ReviewAllowedHosts    []string          // REVIEW_ALLOWED_HOSTS, lower-cased host names
	ReviewPublicPath      string            // REVIEW_PUBLIC_PATH as "/review", no trailing slash; empty = not on the public listener
	ClientIPHeader        string            // CLIENT_IP_HEADER, canonical header name; empty = X-Forwarded-For rule only
	StatusMaxSnapshotAge  time.Duration     // STATUS_MAX_SNAPSHOT_AGE, default 36h
	ShutdownTimeout       time.Duration     // SHUTDOWN_TIMEOUT, default 10s
}

// Defaults for optional variables.
const (
	DefaultPublicAddr        = ":8080"
	DefaultInternalAddr      = "127.0.0.1:8081"
	DefaultOpenRouterBaseURL = "https://openrouter.ai/api/v1"
	DefaultOpenRouterModel   = "openai/gpt-6-luna"
	DefaultMigrationsDir     = "db/migrations"
	DefaultSeedsDir          = "db/seeds"
	DefaultTemplateRate      = 6
	DefaultTemplateBurst     = 3
	DefaultTemplateDailyCap  = 200
	DefaultReviewUser        = "owner"
	DefaultStatusMaxAge      = 36 * time.Hour
	DefaultShutdownTimeout   = 10 * time.Second

	// MinAppTokenLength is the shortest APP_TOKEN the API accepts.
	MinAppTokenLength = 32
	// MinReviewPasswordLength is the shortest REVIEW_PASSWORD the API accepts.
	MinReviewPasswordLength = 16
)

// publishedReviewPasswords are committed in this public repo, so everyone knows
// them: the old production default (deploy/scripts/lib.sh) and the dev stack's
// (dev/compose.yaml).
var publishedReviewPasswords = []string{"cardmaxxing-review-default", "local-dev-review"}

// CheckPublicReviewPassword reports why password may not guard the review page
// on the public listener (REVIEW_PUBLIC_PATH), or nil. Errors never echo it.
func CheckPublicReviewPassword(password string) error {
	switch {
	case password == "":
		return errors.New("REVIEW_PASSWORD is required when REVIEW_PUBLIC_PATH is set " +
			"(the review page would be public without a password)")
	case utf8.RuneCountInString(password) < MinReviewPasswordLength:
		return fmt.Errorf("REVIEW_PASSWORD must be at least %d characters when REVIEW_PUBLIC_PATH is set", MinReviewPasswordLength)
	case slices.Contains(publishedReviewPasswords, password):
		return errors.New("REVIEW_PASSWORD is a value published in the repo; REVIEW_PUBLIC_PATH needs a private one")
	}
	return nil
}

var (
	publicPathPattern = regexp.MustCompile(`^/[a-z0-9]+(-[a-z0-9]+)*$`)
	keyIDPattern      = regexp.MustCompile(`^[A-Za-z0-9._-]{1,64}$`)
	headerNamePattern = regexp.MustCompile("^[A-Za-z0-9!#$%&'*+.^_`|~-]+$")
	hostNamePattern   = regexp.MustCompile(`^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$`)
)

// secretVars may be given as NAME or as NAME_FILE (a file holding the value,
// e.g. a Docker Compose secret under /run/secrets).
var secretVars = []string{"APP_TOKEN", "OPENROUTER_API_KEY", "DATABASE_URL", "DATABASE_PASSWORD", "REVIEW_PASSWORD"}

// readSecretFile reads a NAME_FILE file. A package variable so tests can
// replace it; main uses os.ReadFile.
var readSecretFile = os.ReadFile

// resolveSecrets returns getenv with each secret variable replaced by the
// content of its NAME_FILE when that is set. Errors name the variable and the
// path, never the value.
func resolveSecrets(get func(string) string) (func(string) string, []error) {
	vals := map[string]string{}
	var errs []error
	for _, name := range secretVars {
		path := get(name + "_FILE")
		if path == "" {
			continue
		}
		if get(name) != "" {
			errs = append(errs, fmt.Errorf("%s and %s_FILE are both set; set only one", name, name))
			continue
		}
		raw, err := readSecretFile(path)
		if err != nil {
			reason := err
			var pe *fs.PathError
			if errors.As(err, &pe) {
				reason = pe.Err
			}
			errs = append(errs, fmt.Errorf("%s_FILE: cannot read %s: %v", name, path, reason))
			continue
		}
		v := strings.TrimRight(string(raw), " \t\r\n")
		if v == "" {
			errs = append(errs, fmt.Errorf("%s_FILE: %s is empty", name, path))
			continue
		}
		vals[name] = v
	}
	return func(name string) string {
		if v, ok := vals[name]; ok {
			return v
		}
		return get(name)
	}, errs
}

// withPassword returns rawURL with its password replaced. Errors never echo
// the URL.
func withPassword(rawURL, password string) (string, error) {
	u, err := url.Parse(rawURL)
	if err != nil || (u.Scheme != "postgres" && u.Scheme != "postgresql") {
		return "", errors.New("DATABASE_URL must be a postgres:// URL when DATABASE_PASSWORD is set")
	}
	if u.User == nil || u.User.Username() == "" {
		return "", errors.New("DATABASE_URL must name a user when DATABASE_PASSWORD is set")
	}
	u.User = url.UserPassword(u.User.Username(), password)
	return u.String(), nil
}

// IsLoopbackAddr reports whether a listen address host:port binds only to
// loopback: host "localhost" or a loopback IP. An empty host (":8081") or
// 0.0.0.0 binds every interface and is not loopback.
func IsLoopbackAddr(addr string) bool {
	host, _, err := net.SplitHostPort(addr)
	if err != nil {
		return false
	}
	if strings.EqualFold(host, "localhost") {
		return true
	}
	ip := net.ParseIP(host)
	return ip != nil && ip.IsLoopback()
}

// LoadConfig reads the variables in section 2 through getenv (os.Getenv in main,
// a map lookup in tests) and validates them. All problems are reported at once.
// Error messages name the variable but never echo secret values.
//
// APP_TOKEN, OPENROUTER_API_KEY, DATABASE_URL, DATABASE_PASSWORD and
// REVIEW_PASSWORD may instead be read from the file named by NAME_FILE
// (trailing whitespace trimmed); setting both NAME and NAME_FILE is an error.
func LoadConfig(getenv func(string) string) (Config, error) {
	get, errs := resolveSecrets(func(name string) string { return strings.TrimSpace(getenv(name)) })
	or := func(name, def string) string {
		if v := get(name); v != "" {
			return v
		}
		return def
	}

	c := Config{
		DatabaseURL:       get("DATABASE_URL"),
		PublicAddr:        or("PUBLIC_ADDR", DefaultPublicAddr),
		InternalAddr:      or("INTERNAL_ADDR", DefaultInternalAddr),
		AppToken:          get("APP_TOKEN"),
		OpenRouterAPIKey:  get("OPENROUTER_API_KEY"),
		OpenRouterBaseURL: strings.TrimRight(or("OPENROUTER_BASE_URL", DefaultOpenRouterBaseURL), "/"),
		OpenRouterModel:   or("OPENROUTER_MODEL", DefaultOpenRouterModel),
		SnapshotKeyID:     get("SNAPSHOT_KEY_ID"),
		MigrationsDir:     or("MIGRATIONS_DIR", DefaultMigrationsDir),
		SeedsDir:          or("SEEDS_DIR", DefaultSeedsDir),
		ReviewUser:        or("REVIEW_USER", DefaultReviewUser),
		ReviewPassword:    get("REVIEW_PASSWORD"),
	}

	if c.DatabaseURL == "" {
		errs = append(errs, errors.New("DATABASE_URL is required"))
	} else if pw := get("DATABASE_PASSWORD"); pw != "" {
		if u, err := withPassword(c.DatabaseURL, pw); err != nil {
			errs = append(errs, err)
		} else {
			c.DatabaseURL = u
		}
	}

	for _, a := range []struct{ name, addr string }{{"PUBLIC_ADDR", c.PublicAddr}, {"INTERNAL_ADDR", c.InternalAddr}} {
		if _, _, err := net.SplitHostPort(a.addr); err != nil {
			errs = append(errs, fmt.Errorf("%s must be host:port or :port", a.name))
		}
	}

	if strings.ContainsAny(c.ReviewUser, ":\x00") || !utf8.ValidString(c.ReviewUser) {
		errs = append(errs, errors.New("REVIEW_USER must be valid UTF-8 without ':'"))
	}
	if c.ReviewPassword != "" && utf8.RuneCountInString(c.ReviewPassword) < MinReviewPasswordLength {
		errs = append(errs, fmt.Errorf("REVIEW_PASSWORD must be at least %d characters", MinReviewPasswordLength))
	}
	if c.ReviewPassword == "" && !IsLoopbackAddr(c.InternalAddr) {
		errs = append(errs, errors.New("REVIEW_PASSWORD is required when INTERNAL_ADDR is not loopback "+
			"(the review page would be reachable without a password)"))
	}
	if p := strings.TrimSuffix(get("REVIEW_PUBLIC_PATH"), "/"); get("REVIEW_PUBLIC_PATH") != "" {
		if !publicPathPattern.MatchString(p) || p == "/v1" || p == "/healthz" {
			errs = append(errs, errors.New("REVIEW_PUBLIC_PATH must be one path segment such as /review "+
				"(lower-case letters, digits, single hyphens), and not /v1 or /healthz"))
		}
		if err := CheckPublicReviewPassword(c.ReviewPassword); err != nil {
			errs = append(errs, err)
		}
		c.ReviewPublicPath = p
	}
	for _, h := range strings.Split(get("REVIEW_ALLOWED_HOSTS"), ",") {
		h = strings.TrimSuffix(strings.ToLower(strings.TrimSpace(h)), ".")
		if h == "" {
			continue
		}
		if !hostNamePattern.MatchString(h) {
			errs = append(errs, errors.New("REVIEW_ALLOWED_HOSTS must be comma-separated host names without scheme or port"))
			break
		}
		c.ReviewAllowedHosts = append(c.ReviewAllowedHosts, h)
	}
	if hdr := get("CLIENT_IP_HEADER"); hdr != "" {
		if !headerNamePattern.MatchString(hdr) {
			errs = append(errs, errors.New("CLIENT_IP_HEADER must be an HTTP header name"))
		} else {
			c.ClientIPHeader = http.CanonicalHeaderKey(hdr)
		}
	}
	posDuration := func(name string, def time.Duration, dst *time.Duration) {
		v := get(name)
		if v == "" {
			*dst = def
			return
		}
		d, err := time.ParseDuration(v)
		if err != nil || d <= 0 {
			errs = append(errs, fmt.Errorf("%s must be a positive Go duration such as 36h or 10s", name))
			return
		}
		*dst = d
	}
	posDuration("STATUS_MAX_SNAPSHOT_AGE", DefaultStatusMaxAge, &c.StatusMaxSnapshotAge)
	posDuration("SHUTDOWN_TIMEOUT", DefaultShutdownTimeout, &c.ShutdownTimeout)
	if c.AppToken == "" {
		errs = append(errs, errors.New("APP_TOKEN is required"))
	} else if len(c.AppToken) < MinAppTokenLength {
		errs = append(errs, fmt.Errorf("APP_TOKEN must be at least %d characters", MinAppTokenLength))
	}

	if c.SnapshotKeyID == "" {
		errs = append(errs, errors.New("SNAPSHOT_KEY_ID is required"))
	} else if !keyIDPattern.MatchString(c.SnapshotKeyID) {
		errs = append(errs, errors.New("SNAPSHOT_KEY_ID must match ^[A-Za-z0-9._-]{1,64}$"))
	}

	if pk := get("SNAPSHOT_PUBLIC_KEY"); pk == "" {
		errs = append(errs, errors.New("SNAPSHOT_PUBLIC_KEY is required"))
	} else if raw, err := base64.StdEncoding.DecodeString(pk); err != nil {
		errs = append(errs, errors.New("SNAPSHOT_PUBLIC_KEY is not valid standard base64"))
	} else if len(raw) != ed25519.PublicKeySize {
		errs = append(errs, fmt.Errorf("SNAPSHOT_PUBLIC_KEY must decode to %d bytes, got %d", ed25519.PublicKeySize, len(raw)))
	} else {
		c.SnapshotPublicKey = ed25519.PublicKey(raw)
	}

	posInt := func(name string, def int, dst *int) {
		v := get(name)
		if v == "" {
			*dst = def
			return
		}
		n, err := strconv.Atoi(v)
		if err != nil || n <= 0 {
			errs = append(errs, fmt.Errorf("%s must be a positive integer", name))
			return
		}
		*dst = n
	}
	posInt("TEMPLATE_RATE_PER_MINUTE", DefaultTemplateRate, &c.TemplateRatePerMinute)
	posInt("TEMPLATE_RATE_BURST", DefaultTemplateBurst, &c.TemplateRateBurst)
	posInt("TEMPLATE_DAILY_CAP", DefaultTemplateDailyCap, &c.TemplateDailyCap)

	lvl, err := ParseLogLevel(get("LOG_LEVEL"))
	if err != nil {
		errs = append(errs, err)
	}
	c.LogLevel = lvl

	if err := errors.Join(errs...); err != nil {
		return Config{}, fmt.Errorf("config: %w", err)
	}
	return c, nil
}

// ParseLogLevel maps debug, info, warn and error (case-insensitive) to a
// slog.Level. Empty means info.
func ParseLogLevel(s string) (slog.Level, error) {
	switch strings.ToLower(strings.TrimSpace(s)) {
	case "", "info":
		return slog.LevelInfo, nil
	case "debug":
		return slog.LevelDebug, nil
	case "warn", "warning":
		return slog.LevelWarn, nil
	case "error":
		return slog.LevelError, nil
	default:
		return slog.LevelInfo, errors.New("LOG_LEVEL must be one of debug, info, warn, error")
	}
}
