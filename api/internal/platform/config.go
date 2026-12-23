// Package platform holds the pieces every feature package shares: configuration,
// the database pool, the migration runner, HTTP helpers and the LLM interface.
// It imports no other internal package.
package platform

import (
	"crypto/ed25519"
	"encoding/base64"
	"errors"
	"fmt"
	"log/slog"
	"regexp"
	"strconv"
	"strings"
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

	// MinAppTokenLength is the shortest APP_TOKEN the API accepts.
	MinAppTokenLength = 32
)

var keyIDPattern = regexp.MustCompile(`^[A-Za-z0-9._-]{1,64}$`)

// LoadConfig reads the variables in section 2 through getenv (os.Getenv in main,
// a map lookup in tests) and validates them. All problems are reported at once.
// Error messages name the variable but never echo secret values.
func LoadConfig(getenv func(string) string) (Config, error) {
	get := func(name string) string { return strings.TrimSpace(getenv(name)) }
	or := func(name, def string) string {
		if v := get(name); v != "" {
			return v
		}
		return def
	}

	var errs []error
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
	}

	if c.DatabaseURL == "" {
		errs = append(errs, errors.New("DATABASE_URL is required"))
	}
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
