# Server interfaces

Last updated: 2026-12-25

Binding contract for the Go API (`api/`), the Python scraper (`scraper/`), and the Postgres schema they share (`db/migrations/0001_init.sql`). The public HTTP API is specified in [api/openapi.yaml](../../api/openapi.yaml). Shapes owned by other specs:

- Catalog snapshot body and changelog entries: [catalog-schema.md](catalog-schema.md) and [catalog.schema.json](catalog.schema.json).
- The data pack (manifest, parts, signature, how it is assembled and served): [data-pack.md](data-pack.md). What phones download is this pack and nothing else.
- The template object (one `sms_templates` column per property), event types, sender normalisation, validator rules T01 to T11 and the placeholder vocabulary of scrubbed text: [template-format.md](template-format.md) and [template.schema.json](template.schema.json).

Where this file and one of those specs disagree about a shape they own, that spec wins. Where they disagree about a table, column, route or env var, this file wins.

## 1. Product rules the server enforces

1. The server stores no personal data. No accounts, no device ids. Request bodies, scrubbed text, client addresses and the app token are never logged.
2. The only SMS-derived input is scrubbed text on `POST /v1/templates/generate`. Text that fails the shared scrubbed-text check ([scrub-check.md](scrub-check.md); among others, any run of 4 or more digits) is rejected (HTTP 422) and never sent to the model; the database repeats the digit-run check as a CHECK constraint.
3. Tier 4 (community) sources are a "something changed" signal only. They never produce facts (enforced by CHECK and trigger).
4. A fact publishes automatically only when it is tier 1, its citation is verified, and reconcile found no conflict. Everything else waits for review. That includes the facts that say an issuer or a card exists (`identity`, 4.4): they come from tier 2 listing pages, so the owner confirms them, in bulk, on `/discovered` (3.5), a card only once a page or document of its own has been read (P63).
7. **Issuers are curated; cards never are (P37).** The issuer registry is a seed, checked against the regulator's published list. No card product, and no source for one, is typed by hand any more: the `discover` stage finds them on the issuers' own listing pages, and a card's existence is a cited fact like any other. The model never supplies an id, a URL or a network that is not on the page.
8. **A sender nobody has verified may ask for a template (P38)**, under rule 2 unchanged. The server records the sender's public header and nothing about who asked. Such a sender is in no snapshot, and its templates reach other phones only after the owner activates them.
9. **Snapshots stay readable by the app (P39).** No release is protected yet (D117): the catalog's format may change in place, together with the app and the snapshot of what it reads. Once a release has users, a new property or enum value in the catalog is a new format of its part ([data-pack.md](data-pack.md) section 4).
5. The scraper assembles and signs the data pack. The API verifies the signature and serves the stored bytes unchanged.
6. No LLM is involved in anything the phone treats as a rule. The LLM fills facts (which must cite literal text) and writes SMS templates (which the phone tests locally).

## 2. Environment variables

| Name | Used by | Required | Default | Meaning |
|---|---|---|---|---|
| `DATABASE_URL` | api, scraper | yes | | Postgres URL, e.g. `postgres://app:pw@db:5432/catalog?sslmode=disable`. Never logged |
| `DATABASE_PASSWORD` | api, scraper | no | | When set, replaces the password in `DATABASE_URL` (so Compose can pass a password-less URL plus a password file). `DATABASE_URL` must then be a `postgres://` or `postgresql://` URL naming a user; otherwise the API (and the scraper) refuses to start |
| `PUBLIC_ADDR` | api | no | `:8080` | Public listener, `host:port` or `:port` |
| `INTERNAL_ADDR` | api | no | `127.0.0.1:8081` | Review page listener, `host:port` or `:port`. A host other than a loopback address or `localhost` (`:8081` and `0.0.0.0:8081` included) requires `REVIEW_PASSWORD`. See section 3.6 for Docker |
| `APP_TOKEN` | api | yes | | Shared token the app sends as `X-App-Token` on `POST /v1/templates/generate`. At least 32 characters; the API refuses to start otherwise |
| `OPENROUTER_API_KEY` | api, scraper | api: no; scraper: yes | | Empty on the API disables generation (503 `llm_unavailable`) |
| `OPENROUTER_BASE_URL` | api, scraper | no | `https://openrouter.ai/api/v1` | Tests point this at a fake server |
| `OPENROUTER_MODEL` | api, scraper | no | `openai/gpt-6-luna` | |
| `SNAPSHOT_SIGNING_KEY` | scraper | yes for `run`, `pack`, `rollback` | | Base64 (standard, padded) of the 32-byte Ed25519 seed (private key). Never given to the API container |
| `SNAPSHOT_KEY_ID` | scraper, api | api: yes; scraper: with `SNAPSHOT_SIGNING_KEY` | | Label of the key pair, `^[A-Za-z0-9._-]{1,64}$`, e.g. `prod-2027-01`. Written into each signed pack; a new id gives a new pack. The app ships the public key under this label |
| `SNAPSHOT_PUBLIC_KEY` | api | yes | | Base64 of the raw 32-byte Ed25519 public key. The same key is built into the app |
| `MIGRATIONS_DIR` | api | no | `db/migrations` | Directory of `NNNN_name.sql` files. The Docker image copies `db/migrations` to `/app/db/migrations` and sets this |
| `SEEDS_DIR` | api | no | `db/seeds` | Directory of seed `.sql` files; may be absent |
| `PACK_DIR` | scraper | no | `data/pack` of the repo | Directory with the committed parts of the data pack (D105), `Settings.pack_dir`: the `pack` stage reads them all, extract `mcc.json`; each fails without its files. The image copies `data/pack` and sets this |
| `FX_RATES_URL` | scraper | no | the ECB's 90-day file | Exchange rates for the pack part `fx_rates`, asked once by `scraper run` ([data-pack.md](data-pack.md) section 15); what came of it is `stats.fx_rates`, shown on `/runs`. Tests point this at a local file |
| `TEMPLATE_RATE_PER_MINUTE` | api | no | `6` | Per-client token bucket refill for generation |
| `TEMPLATE_RATE_BURST` | api | no | `3` | Per-client bucket size |
| `TEMPLATE_DAILY_CAP` | api | no | `200` | Model calls per India-time day, across all clients |
| `LOG_LEVEL` | api, scraper | no | `info` | `debug`, `info`, `warn`, `error` |
| `REVIEW_USER` | api | no | `owner` | HTTP Basic user name of the review page; no `:` |
| `REVIEW_PASSWORD` | api | when `INTERNAL_ADDR` is not loopback or `REVIEW_PUBLIC_PATH` is set | | HTTP Basic password of the review page, at least 16 characters. Empty means no auth, which the API allows only on a loopback `INTERNAL_ADDR` (it refuses to start otherwise) |
| `REVIEW_ALLOWED_HOSTS` | api | no | | Comma-separated host names (no scheme or port; case-insensitive) the review page answers to besides loopback names, e.g. the hostname a reverse proxy serves it under. With `REVIEW_PUBLIC_PATH` it must name the API's public hostname |
| `REVIEW_PUBLIC_PATH` | api | no | empty (off) | Path under which the review page is also served on the public listener, e.g. `/review` (D103). One segment of lower-case letters, digits and single hyphens, a trailing `/` allowed; not `/v1` or `/healthz`. When set, the API refuses to start without a `REVIEW_PASSWORD`, and with one committed in this public repo (the old default, the dev stack's) |
| `CLIENT_IP_HEADER` | api | no | | Header holding the client address set by the edge, e.g. `CF-Connecting-IP`. Trusted only from a loopback or private peer and only when it holds exactly one valid IP; see `ClientKeyFunc` in 3.4 |
| `STATUS_MAX_SNAPSHOT_AGE` | api | no | `36h` | Go duration; `GET /status` reports `stale` when the catalog was last proven current longer ago |
| `SHUTDOWN_TIMEOUT` | api | no | `10s` | Go duration; how long SIGTERM/SIGINT waits for in-flight requests |
| `<NAME>_FILE` | api, scraper | no | | API: `APP_TOKEN`, `OPENROUTER_API_KEY`, `DATABASE_URL`, `DATABASE_PASSWORD`, `REVIEW_PASSWORD`. Scraper: `DATABASE_URL`, `DATABASE_PASSWORD`, `OPENROUTER_API_KEY`, `SNAPSHOT_SIGNING_KEY`, `SCRAPINGBEE_API_KEY`. Each one is read from this file (e.g. a Compose secret under `/run/secrets/`), trailing whitespace and newlines trimmed. Setting both `NAME` and `NAME_FILE`, an unreadable file or an empty file is a startup error naming the variable (and the path), never the value. An empty `SCRAPINGBEE_API_KEY_FILE` alone means "no key" (Compose mounts `/dev/null`) |
| `SCRAPER_USER_AGENT` | scraper | no | `cardmaxxing-scraper/1.0` | Generic; never contains personal contact details |
| `SCRAPER_ENABLE_PLAYWRIGHT` | scraper | no | empty (off) | `1`, `true` or `yes` lets fetch render HTML through Playwright when that optional package is installed (it is not a declared dependency); otherwise fetch uses plain HTTP |
| `FETCH_MAX_REQUESTS` | scraper | no | `800` | HTTP requests a night, all hosts, robots.txt requests included. Reaching it leaves the rest for the next night |
| `FETCH_MAX_PER_HOST` | scraper | no | `60` | HTTP requests a night to one host |
| `FETCH_HOST_DELAY_S` | scraper | no | `5` | Seconds between two requests to one host |
| `FETCH_OBEY_ROBOTS` | scraper | no | `false` | `false` (the owner's decision, D100): a URL is requested whatever the site's robots.txt says, and when robots.txt cannot be read; only its Crawl-delay is honoured. `true`: a URL robots.txt disallows is never requested (4.4, fetch). Accepts `true`/`false`, `1`/`0`, `yes`/`no`, `on`/`off`; anything else is a configuration error |
| `FETCH_MAX_STORE_MB` | scraper | no | `100` | MB (2^20 bytes) of new documents fetch may store in one night, counted as downloaded: the database compresses them. Checked before each source, so the last one may pass it |
| `DATABASE_MAX_MB` | scraper | no | `800` | Size of the whole database (`pg_database_size`) at which fetch and discover add nothing more and the run is partial. Stored documents are never deleted, and the VM's disk is small |
| `DISCOVER_MAX_CALLS` | scraper | no | `30` | Model calls a night for listing pages. Its own allowance, so benefits never starve discovery |
| `DISCOVER_MAX_SOURCES_PER_PRODUCT` | scraper | no | `6` | Sources `discover` may add for one card |
| `SITEMAP_MAX_REQUESTS` | scraper | no | `80` | Requests a night for banks' sitemaps (4.4, "Sitemaps"), `0` for none (else 20 or more, so that one bank's walk fits). Kept back from `FETCH_MAX_REQUESTS`, never more than a quarter of it |
| `SITEMAP_MAX_PAGES_PER_ISSUER` | scraper | no | `8` | Pages known only from one bank's sitemap that fetch asks for in a night |
| `SITEMAP_MAX_PAGES` | scraper | no | `80` | The same over all banks |
| `SCRAPINGBEE_API_KEY` | scraper | no | | Key of the paid fetch steps (4.4, "Stepped fetch"). Empty: they do not exist. Sent only as an `Authorization` header; never logged, stored or put in a URL |
| `SCRAPINGBEE_BASE_URL` | scraper | no | `https://app.scrapingbee.com/api/v1` | Tests point it at a fake |
| `SCRAPINGBEE_MAX_CREDITS` | scraper | no | `0` | Credits one night may spend, every pass counted. `0` means no cap: until the account has none left (D110). Compose sets `300` when `deploy/.env` does not name it (D112) |
| `SCRAPINGBEE_PREMIUM` | scraper | no | `true` | `false` leaves out the premium proxy steps, 10 and 25 credits (4.4, D112). Accepts what `FETCH_OBEY_ROBOTS` does |
| `SCRAPINGBEE_MONTHDAY` | scraper | no | empty | The one night of the month with paid steps: a day 1 to 28 (every month has it), of the run's date in Asia/Kolkata; anything else is a configuration error. Empty: every night. Compose sets `1` when `deploy/.env` does not name it (D119) |
| `EXTRACT_MAX_CALLS` | scraper | no | `150` | Model calls a night for extract |
| `LLM_MAX_COST_USD` | scraper | no | `2.00` | Cost a night over discover and extract, summed from the `cost` OpenRouter reports per reply; a reply that states none counts at a high estimate from its tokens (`estimated_cost_usd`). Reaching it ends the stage as partial. A placeholder until production figures are read (`pipeline_runs.stats`) |
| `HEADER_LIST_REFRESH` | scraper | no | `false` | `true` has the `headers` stage look at the operators' list of SMS headers every night (4.4, headers; D111). Compose sets `true`; off by default so that a run elsewhere does not download 76 MB |
| `HEADER_LIST_URL` | scraper | no | `https://www.ucc-bsnl.co.in/header_link_doc/` | Where that list is. Redirects are not followed |
| `HEADER_LIST_TOLERANCE_PCT` | scraper | no | `10` | How far the counts of a new list may be from the last one's, in percent, before it is refused |
| `RUN_TIME_LIMIT_S` | scraper | no | `10800` | Seconds a run may take in all, `0` for no limit; how the stages share it: 4.3. `deploy/scripts/nightly.sh` sets it from `NIGHTLY_TIMEOUT` |

Signing follows data-pack.md section 3: algorithm `ed25519-sha256`, i.e. Ed25519 (RFC 8032, pure) over the 32-byte SHA-256 digest of the exact bytes of the manifest string, signature encoded base64 standard padded (88 chars). `scraper keygen --key-id LABEL` prints a fresh pair in these formats. The test key in `fixtures/catalog/test-signing-key.json` is for tests only.

"Night" and "today" always mean the calendar date in `Asia/Kolkata`.

## 3. Go API

### 3.1 Module and layout

- Module path `thecodepapaya.dev/cardmaxxing/api`, `go 1.27`, in `api/go.mod`. Every Go module in the repo also pins `toolchain go1.27.5`, raised by hand together with the `golang` images ([.github/AUTOMATION.md](../../.github/AUTOMATION.md) "Dependency upkeep").
- Dependencies: standard library (`net/http` with method-and-wildcard `ServeMux` patterns, `log/slog`, `crypto/ed25519`), `github.com/jackc/pgx/v5` (`pgxpool`). No router or ORM.

```
api/
  openapi.yaml
  cmd/server/main.go           config, pool, migrations, Deps, Register calls, two http.Servers, graceful shutdown
  internal/platform/           config, db pool, migration runner, http helpers, LLM interface, health
  internal/pack/               GET /v1/pack/*, the signed data pack      (public)
  internal/templates/          template Store and validator              (library, no routes)
  internal/templating/         POST /v1/templates/generate               (public)
  internal/privacy/            GET /privacy-policy.html, embedded page   (public)
  internal/openrouter/         OpenRouter client implementing platform.LLM (library, no routes)
  internal/ratelimit/          in-memory token buckets                   (library, no routes)
  internal/review/             review page       (internal listener; public under REVIEW_PUBLIC_PATH)
```

Import rule: `platform` imports no other internal package. Feature packages import `platform`; `templating` and `review` also import `templates`; `templating` and `review` import `ratelimit`. `cmd/server` imports everything. No cycles.

### 3.2 package platform

```go
package platform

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
    ReviewUser            string            // default "owner"
    ReviewPassword        string            // empty = no review auth (loopback INTERNAL_ADDR only)
    ReviewAllowedHosts    []string          // lower-cased host names
    ReviewPublicPath      string            // "/review" form, no trailing slash; empty = not on the public listener
    ClientIPHeader        string            // canonical header name; empty = X-Forwarded-For rule only
    StatusMaxSnapshotAge  time.Duration     // default 36h
    ShutdownTimeout       time.Duration     // default 10s
}

// LoadConfig reads the variables in section 2 through getenv (os.Getenv in main,
// a map lookup in tests) and validates them. NAME_FILE variables are read
// with os.ReadFile; DATABASE_PASSWORD is already merged into DatabaseURL.
func LoadConfig(getenv func(string) string) (Config, error)

// IsLoopbackAddr reports whether a listen address binds only to loopback.
func IsLoopbackAddr(addr string) bool

// CheckPublicReviewPassword is what REVIEW_PUBLIC_PATH demands of REVIEW_PASSWORD:
// set, long enough and not a value committed in this repo.
func CheckPublicReviewPassword(password string) error

// NoStore sets Cache-Control: no-store before calling next.
func NoStore(next http.Handler) http.Handler

// Deps is the single dependency bundle every feature package receives.
type Deps struct {
    Config Config
    DB     *pgxpool.Pool
    Logger *slog.Logger
    Now    func() time.Time // time.Now in main; fixed clocks in tests
    LLM    LLM              // nil when OPENROUTER_API_KEY is empty
}

// Muxes are the two listeners' routers.
type Muxes struct {
    Public   *http.ServeMux // PUBLIC_ADDR
    Internal *http.ServeMux // INTERNAL_ADDR, review page only
}

// LLM is the only way server code talks to a model.
type ChatMessage struct {
    Role    string // "system" | "user" | "assistant"
    Content string
}
type ChatRequest struct {
    Messages    []ChatMessage
    SchemaName  string          // name for response_format json_schema; empty = free text
    JSONSchema  json.RawMessage // strict JSON schema the reply must satisfy; nil = free text
    MaxTokens   int
    Temperature float64
}
type ChatResponse struct {
    Content          string // the assistant message text (JSON when JSONSchema was set)
    Model            string // model id reported by the provider
    PromptTokens     int
    CompletionTokens int
}
type LLM interface {
    Chat(ctx context.Context, req ChatRequest) (ChatResponse, error)
}
var ErrLLMUnavailable = errors.New("llm unavailable") // transport failure, 5xx, 429 from provider

// Database and migrations.
func OpenPool(ctx context.Context, databaseURL string) (*pgxpool.Pool, error)
func Migrate(ctx context.Context, db *pgxpool.Pool, migrationsDir, seedsDir string, log *slog.Logger) error

// HTTP helpers. Every JSON error body is {"error":{"code":..., "message":...}}
// with codes from openapi.yaml components.schemas.Error.
func WriteJSON(w http.ResponseWriter, status int, v any)
func WriteError(w http.ResponseWriter, status int, code, message string)
func RequireAppToken(token string, next http.Handler) http.Handler // constant-time; 401 "unauthorized"
func LimitBody(maxBytes int64, next http.Handler) http.Handler     // 413 "body_too_large"
func Recover(log *slog.Logger, next http.Handler) http.Handler      // panic -> 500 "internal"
func AccessLog(log *slog.Logger, next http.Handler) http.Handler    // method, route pattern, status, duration; no IP, no body, no query values
func HealthHandler(db *pgxpool.Pool) http.Handler                   // GET /healthz per openapi Health
```

Migration runner (`Migrate`):

1. Takes `pg_advisory_lock(hashtext('schema_migrations'))` for the duration.
2. Creates `schema_migrations (name text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now())` if missing. This table is the runner's, not part of `0001_init.sql`.
3. Applies each `MIGRATIONS_DIR/*.sql` not yet recorded, in lexical filename order, each file plus its `schema_migrations` row in one transaction. `name` is the filename without `.sql` (e.g. `0001_init`).
4. Then applies each `SEEDS_DIR/*.sql` not yet recorded, the same way, recorded as `seed:<filename without .sql>`. A missing seeds directory is not an error. Seeds run once; later edits need a new seed file.
5. Never edits an applied migration. A checksum mismatch is not checked in v1.

### 3.3 Feature package contract

Every feature package (`pack`, `templating`, `privacy`, `review`) exports exactly this entry point, called once by `cmd/server`:

```go
func Register(m platform.Muxes, d platform.Deps) error
```

- Routes use Go `ServeMux` patterns with method and wildcards, e.g. `m.Public.Handle("GET /v1/pack/parts/{sha256}", h)`.
- A package registers only the routes listed for it below. Public packages never touch `m.Internal`; `review` touches `m.Public` only to mount itself under `REVIEW_PUBLIC_PATH` when that is set (3.5).
- A package wraps its own handlers with the middleware it needs (`RequireAppToken`, `LimitBody`, rate limiting). `cmd/server` wraps each whole mux with `Recover` and `AccessLog`, and registers `GET /healthz` on both muxes with `platform.HealthHandler`. On the public mux it also answers `GET /` (the root path only, `GET /{$}`) with 200 `{"status":"ok"}`, `Cache-Control: no-store`, with no token, rate limit or database call; every other unknown public route answers 404 with the `Error` body.
- `Register` returns an error for bad configuration; it does no I/O beyond preparing handlers.

`cmd/server` order: `LoadConfig` → `OpenPool` → `Migrate` → build `Deps` (`LLM = openrouter.New(...)` when the key is set, else nil) → `pack.Register`, `templating.Register`, `privacy.Register`, `review.Register` → serve both listeners (the internal one wrapped in `review.Protect`) → on SIGINT/SIGTERM log `shutting down`, drain in-flight requests within `SHUTDOWN_TIMEOUT` (default 10 s), log `stopped`. Server timeouts: ReadHeader 5 s, Read 15 s, Write 60 s (generation waits on the model), Idle 60 s.

### 3.4 Public packages

**pack** — `GET /v1/pack/manifest`, `GET /v1/pack/parts/{sha256}` ([data-pack.md](data-pack.md) section 6). No app token and no rate limit; `HEAD` works.
- Reads `packs` and `pack_parts` only. The manifest is the `signed` bytes of the highest `version`, a part is its `content`, both verbatim.
- Before a manifest is served, its `key_id` must be `Config.SnapshotKeyID` and its signature must verify with `Config.SnapshotPublicKey`; a failure logs an error and returns 500 `internal`. A pass is remembered per version.
- `If-None-Match` is compared weakly (`W/` ignored, lists and `*` understood). Every error carries `Cache-Control: no-store`.

**templates** — no routes: the Store and the validator used by `templating` and `review`. Phones get active templates and the ids of withdrawn ones in the pack's `templates` part:

```go
package templates

// Template is the template object of template-format.md section 2; JSON tags
// are its property names. Absent optional properties are omitted.
type Template struct {
    FormatVersion  int             `json:"format_version"`
    ID             string          `json:"id"`
    Version        int64           `json:"version"`
    Senders        []string        `json:"senders"`
    EventType      string          `json:"event_type"`
    Rail           *string         `json:"rail"`            // null allowed, always present
    FundingSource  string          `json:"funding_source"`
    Pattern        string          `json:"pattern"`
    Fields         json.RawMessage `json:"fields"`
    Priority       int             `json:"priority"`
    Status         string          `json:"status"`          // candidate | active | withdrawn
    Origin         string          `json:"origin"`          // curated | generated
    Description    string          `json:"description,omitempty"`
    ScrubbedSample string          `json:"scrubbed_sample,omitempty"`
}

type Store struct{ /* *pgxpool.Pool */ }
func NewStore(db *pgxpool.Pool) *Store
// InsertCandidate inserts t (Version and Status ignored; status 'candidate').
// If a row with the same event_type and pattern exists it returns that row and existed=true;
// when that row's senders lack t.Senders[0], it appends it in the same transaction (the
// trigger gives the row a new version) and returns the updated row, unless the row is not a
// candidate and the sender is unverified: then nothing is written (3.4 step 9).
func (s *Store) InsertCandidate(ctx context.Context, t Template) (tpl Template, existed bool, err error)
func (s *Store) Get(ctx context.Context, id string) (Template, error)
func (s *Store) ListByStatus(ctx context.Context, status string, limit int) ([]Template, error)
// SetStatus moves a template to active or withdrawn; the DB trigger assigns a new version.
func (s *Store) SetStatus(ctx context.Context, id, status, note string) (Template, error)

// Validate applies template-format.md rules T01..T11 (T10 only when
// ScrubbedSample is set) and returns the lowest failing rule.
type RuleError struct{ Code, Detail string } // Code "T01".."T11"; implements error
func Validate(t Template) error

var ErrNotFound = errors.New("template not found")
```

The versioning trigger serialises version assignment with an advisory lock, so versions become visible in commit order. Validation is shared with the conformance fixtures in `fixtures/templates/`; the Go tests run them.

**templating** — `POST /v1/templates/generate`. Handler order:

1. `NoStore` (every response, errors included, carries `Cache-Control: no-store` for the CDN) → `RequireAppToken` (401) → rate limit by `ClientKeyFunc(CLIENT_IP_HEADER)` (429 `rate_limited`, `Retry-After`) → `LimitBody(8 KiB)` (413) → decode JSON, unknown fields and a `scrub_rules` that is not 64 lower-case hex digits rejected (400).
2. `sender_id` must match `^[A-Z0-9]{2,20}$`, hold at least one letter and no run of 7 or more digits (it would be, or contain, a phone number, which the server never stores), and must not be a `retired` or `promotional` row of `senders` (422 `unknown_sender` otherwise). It need not be in `senders` at all (P38): a bank nobody has listed gets a template like any other. Then the shared scrubbed-text check of [scrub-check.md](scrub-check.md) (`internal/scrubcheck`): rule `too_long` (over 2000 code points) → 422 `text_too_long`; any other rule (empty, digit run, non-canonical space, amount, e-mail or UPI id, link) → 422 `unscrubbed_text`. The optional `scrub_rules` is the SHA-256 of the rule file the phone checked with (D107; never stored or logged with the request). It is looked at only when the text breaks a rule: missing or not the SHA-256 of the embedded rule file → 409 `scrub_rules_outdated` in place of the 422 (data-pack.md section 8). Step 6's prompt asks for `currency` whenever a currency other than INR stands beside the amount (template-format.md 7.1).
3. Cache: if an earlier `succeeded` request has the same `sender_id` and `scrubbed_sha256` (sha256 of the UTF-8 text) and its template is not `withdrawn`, insert a request row with `served_from_cache = true`, `status = 'succeeded'`, and return that template with `cached: true`.
4. Daily cap: count of rows today (Asia/Kolkata) with `served_from_cache = false` ≥ `TemplateDailyCap` → 429 `daily_cap_reached`.
5. `Deps.LLM == nil` → 503 `llm_unavailable`.
6. A `sender_id` with no `senders` row gets one now, in the transaction that inserts the request row: `issuer_id` NULL, `display_name` = the id, `kind` `transactional`, `status` `unverified`. It is created only here, after the rate limit and the daily cap, so at most `TemplateDailyCap` rows a day can appear, and never more than 500 `unverified` rows in all: one more takes the place of the oldest one with no succeeded request, no request today and no template naming it (its row and its failed requests are deleted); when there is none, the request is refused with 429 `daily_cap_reached` and nothing is written. Nothing else is recorded about it. Insert request row `pending`; call `LLM.Chat` with no temperature (`Temperature` 0, which is not sent) and a JSON schema asking only for `event_type`, `rail`, `funding_source`, `pattern`, `fields` and `description`. Never send anything but the scrubbed text, sender id, event type hint and fixed instructions (the template-format rules, the placeholder vocabulary and sub-patterns of 9.2).
7. The server fills the rest: `format_version = 1`, `id = "gen-" + first 16 hex of sha256(event_type + "\n" + pattern)`, `senders = [sender_id]`, `priority = 90` (below the usual 100 of curated templates, so a curated template wins when both match), `status = 'candidate'`, `origin = 'generated'`, `scrubbed_sample` = the request text.
8. `templates.Validate` fails → mark request `failed` with the rule code, 502 `invalid_model_output`. `ErrLLMUnavailable` → `failed`, 503.
9. `Store.InsertCandidate`; mark request `succeeded` with `template_id`, token counts, latency; return 200 `cached: false` with the stored row (an existing row if the same pattern was already stored). `sender_id` is added to an existing row's senders, which gives it a new version (and every phone the wider list with the next pack, if it is active), only when the row is still a `candidate` or the sender is not `unverified`: a template the owner has decided on is widened to an unverified sender by the owner alone. The answer to the phone that asked names `sender_id` in `senders` either way, here and from the cache (step 3), so its D43 test can match (unless the row already has 50 senders). If that existing row is `withdrawn`, mark the request `failed` and return 502 `invalid_model_output` instead: a withdrawn template is never handed out.

An `unverified` sender changes nothing else in this handler: the same checks, cache, cap and validation, and the template is a `candidate` like any generated one. The phone that asked uses it at once (D55). Other phones get it only with the first pack made after the owner activates it (3.5), and the sender enters a snapshot only when the owner assigns it to an issuer.

Rate limiting (`internal/ratelimit`):

```go
package ratelimit
type Limiter struct{ /* token buckets keyed by string, in memory */ }
func New(perMinute, burst int, now func() time.Time) *Limiter
func NewPer(n int, period time.Duration, burst int, now func() time.Time) *Limiter // n tokens per period
func (l *Limiter) Allow(key string) (ok bool, retryAfter time.Duration)
func (l *Limiter) Peek(key string) (ok bool, retryAfter time.Duration) // takes nothing, creates no bucket
func (l *Limiter) Middleware(key func(*http.Request) string, next http.Handler) http.Handler // 429 + Retry-After + no-store
func ClientKeyFunc(header string) func(*http.Request) string
func ClientKey(r *http.Request) string // = ClientKeyFunc("")
func RetryAfterSeconds(d time.Duration) string
```

Keys live only in memory, idle buckets are evicted after 10 minutes or once they have refilled, whichever is later, and keys are never logged or stored.

`ClientKeyFunc(header)` picks the client address. A public direct peer (host part of `r.RemoteAddr`) is always the key and every header is ignored, so a client cannot choose its bucket. From a loopback or private peer (a reverse proxy on the host or the Docker network): the IP in `header` (`CLIENT_IP_HEADER`, e.g. `CF-Connecting-IP`) when the request carries that header once with exactly one valid IP; else the last `X-Forwarded-For` entry (the one the nearest proxy appends) when it is a valid IP; else the peer. Production is client → Cloudflare → Nginx Proxy Manager → API, where the last `X-Forwarded-For` entry is a Cloudflare edge address, so `CLIENT_IP_HEADER=CF-Connecting-IP` is what separates clients. The header is only as trustworthy as the proxy: it must accept traffic from Cloudflare only (or overwrite the header), or a client reaching it directly could pick its own key.

**privacy** — `GET /privacy-policy.html` (and HEAD), the app's privacy policy and the address the Google Play listing links to.
- One self-contained HTML page embedded in the binary, `internal/privacy/privacy-policy.html`: `text/html; charset=utf-8`, `Cache-Control: public, max-age=3600`, an ETag (`If-None-Match` → 304), `nosniff`, `Referrer-Policy: no-referrer` and a CSP that allows only its inline style.
- No app token, rate limit or database call. Any other method → 405 `method_not_allowed` with `Allow: GET, HEAD`.
- The constant `contactEmail` in `privacy.go` is the contact address; while it is empty the page leaves it out. A change to what the app reads, sends or stores, or to what the server keeps, changes the page and its date in the same commit.

**openrouter** — library:

```go
package openrouter
type Client struct{ /* … */ }
func New(apiKey, baseURL, model string, hc *http.Client) *Client // hc nil -> 60 s timeout client
func (c *Client) Chat(ctx context.Context, req platform.ChatRequest) (platform.ChatResponse, error)
```

`POST {baseURL}/chat/completions`, `Authorization: Bearer <key>`, body `{model, messages, max_tokens}`, plus `response_format: {type: "json_schema", json_schema: {name, strict: true, schema}}` and `provider: {require_parameters: true}` when a schema is set. `temperature` is sent only when `ChatRequest.Temperature` is not 0. With `require_parameters` OpenRouter answers 404 when no endpoint of the model supports every parameter sent, so send only what the model's `supported_parameters` list (`https://openrouter.ai/api/v1/models/<id>/endpoints`); the GPT-6 models take no `temperature`. Transport errors, 429 and 5xx map to `platform.ErrLLMUnavailable`. No identifying headers beyond the key. Tests use `httptest.Server`; nothing calls the real service.

### 3.5 Internal review package

`review.Register` mounts server-rendered HTML (`html/template`, no JavaScript needed) on `m.Internal`, and, when `REVIEW_PUBLIC_PATH` is set, the same routes under that path on `m.Public` (Access, below):

Layout: one inline style sheet, light and dark (`prefers-color-scheme`), no script, font or image, so the Content-Security-Policy stays `default-src 'none'; style-src 'unsafe-inline'`. The navigation is on every page and shows what waits: Banks, Cards (`/discovered`), Senders, Lounges (`/lounges`), Conflicts, Templates, then the records Changes (`/ledger`), Runs, Community (`/signals`), Snapshots. Tables become stacked cards below 760 px. Long quotes are clamped and open on a click.

| Route | Does | Reads | Writes |
|---|---|---|---|
| `GET /` | Counts: open conflicts, staging facts awaiting review, candidate templates, seeded lounge rows awaiting owner review, card links and lounge lists that wait, cards and banks waiting, unverified senders; latest snapshot, last run | all below | — |
| `GET /banks` | Read only: every issuer of the registry (below) | `issuers`, `sources` (role `index`, and a count of role `sitemap`), `issuer_sitemaps`, `source_fetches`, `card_products`, `extracted_facts`, `conflicts`, `senders`, `sms_templates`, `programme_lounges`, `catalog_snapshots` (the latest, `content` included), `pipeline_runs` | — |
| `GET /banks/from-phones` | Read only: the templates written from messages phones sent in (**Templates from phones**, below). `?show=all` (default)`\|waiting\|phones\|withdrawn\|failing`; any other value → 400. `?q=` searches, `?page=` | `sms_templates`, `template_generation_requests`, `senders`, `issuers` | — |
| `GET /conflicts` | Open conflicts, newest first | `conflicts`, `extracted_facts`, `sources` | — |
| `GET /conflicts/{id}` | Both facts side by side with citations and document page text | `conflicts`, `extracted_facts`, `raw_document_pages`, `sources` | — |
| `POST /conflicts/{id}/resolve` | Form `resolution=accept_new\|keep_existing`, `note`. Sets the conflict resolved and the new fact's `review_decision` (`approved` / `rejected`), `reviewed_at`, `review_note`. `accept_new` of a `benefit_rule` with a quota → 409, nothing changed, while another quota series of the same product and `benefit_type` is published, or approved and waiting, for an overlapping period that is not over (catalog rule 4: the snapshot would fail) | | `conflicts`, `extracted_facts` |
| `POST /conflicts/{id}/resolve` for kind `owner_review_disagrees` | `keep_existing` resolves the conflict and changes nothing else (the owner decision stands, the fact keeps its status). `accept_new` applies the published fact to the link row named by the detail prefix `<table>:<row id>;` now: its dates, `fact_id` and, for `card_programmes`, its `rule_series`; clears the owner decision; writes an `owner_cleared` ledger row. A period that would overlap another row of the same link → 409 | `conflicts`, `extracted_facts`, link row | `conflicts`, `programme_lounges` or `card_programmes`, `change_ledger` |
| `POST /conflicts/{id}/map-lounge` | For `lounge_match_ambiguous`: form `lounge_id`. Inserts a `manual` alias and resolves the conflict | `lounges` | `lounge_aliases`, `conflicts` |
| `GET /templates` | "Message templates" (**Templates**, below): one example message per template with the captured parts marked, by bank and sender. `?show=waiting` (default)`\|phones\|withdrawn\|problems`; any other value → 400. `?status=candidate\|active\|withdrawn` means the first three. `?q=` searches, `?page=` | `sms_templates`, `template_generation_requests`, `senders`, `issuers` | — |
| `POST /templates/{id}/activate`, `POST /templates/{id}/withdraw` | `templates.Store.SetStatus` to `active` / `withdrawn`, form `note`. Activating a template that fails its example → 409 (P61). Withdrawing an `active` template needs `confirm` in the form (400 otherwise): every phone stops using it | | `sms_templates` |
| `POST /templates/{id}/senders` | Form `senders` (comma separated, each in the registry): extends or edits the senders list, which bumps the version | `senders` | `sms_templates` |
| `GET /lounges` | Read only (**Lounges**, below). `?show=lists` (default): the lists found and waiting, then every lounge list by publisher, with its sources and when each was read, its lounges by zone, its cards, and how many of its lounges are waiting, confirmed, rejected or from a document. `?show=cards`: every published lounge rule by bank (`?open=<issuer>`) with its lists. `?show=gaps`: what is missing. Any other value → 400 | `lounge_programmes`, `programme_lounges`, `lounges`, `lounge_aliases`, `sources`, `source_fetches`, `seed_documents`, `card_programmes`, `extracted_facts`, `card_products`, `issuers` | — |
| `GET /lounges/lists/{list}` | One list: publisher, sources, cards, then its lounges under Domestic, International, Domestic and international, Railway, by place, each with what the list says; those with nothing to cite are marked | as above | — |
| `POST /lounges/rows/{id}/confirm\|reject\|undo` | One `programme_lounges` row (`confirm` with a `fact_id` → 409: its document vouches for it; `reject` is then "Not right"; a closed lounge → 409): sets `owner_decision` (`confirmed` / `rejected`, or NULL for undo), `owner_decided_at`, `owner_decided_by = 'owner-review'`; form `note`. No change → no ledger row | | `programme_lounges`, `change_ledger` |
| `POST /lounges/lists/{list}/confirm\|undo` | Bulk: confirm every unreviewed row of the list with `fact_id` NULL and every waiting room found for it that can be confirmed as it is, or clear every owner decision on the rows. One ledger row per changed row. `undo` always asks first, `confirm` above 5 rows or when form `seen` is not what waits now (**Asking first**, below). `confirm` of a list that itself waits or is rejected → 409 | `extracted_facts` | `programme_lounges`, `extracted_facts`, `conflicts`, `change_ledger` |
| `POST /lounges/lists/{list}/confirm-list\|reject-list\|undo-list` | A list the nightly run found (`lifecycle` `candidate`): its `identity` fact becomes `approved`; with form `with=rooms` so do its waiting rooms that can be confirmed as they are (asks first above 5, or when form `seen` is not what waits now, and names those left). `reject-list` → fact `rejected`, `lifecycle` `rejected`. `undo-list` → waits again, with the rooms confirmed by the same click; after a "same list as" everything it moved goes back. 409: no staged identity, `confirm-list` of a rejected list, or a run has published (used) it | `extracted_facts` | `extracted_facts`, `conflicts`, `lounge_programmes`, `change_ledger` |
| `POST /lounges/lists/{list}/confirm-cards` | Approves every card link found for the list that can be confirmed as it is; asks first above 5, or when form `seen` is not what waits now | as above | `extracted_facts`, `conflicts`, `change_ledger` |
| `POST /lounges/lists/{list}/same-list` | Form `as` = a `listed` list (400 otherwise). The found list is that one (**Lounges**, below). Asks first when more than 5 rooms and links move | as above | `extracted_facts`, `conflicts`, `lounge_programmes`, `change_ledger` |
| `POST /lounges/lists/{list}/rename\|undo-rename` | Form `name` (1 to 120 characters, with a letter or digit; 400 otherwise, 409 when another list has it). The old name goes into `aliases`, `label` stays | `change_ledger` | `lounge_programmes`, `change_ledger` |
| `POST /lounges/found/{fact}/confirm\|reject\|undo\|same-room` | One room or card link that a document states and no run has published: `review_decision` on every waiting reading of it, conflicts resolved or opened again; form `note`. `confirm` → 409 with the reason when no row could be made of it (place, zone, card or rule not known) or its quote is not in the document. `same-room` (rooms only; form `room`) inserts a `manual` alias, or makes the one of that name `manual`, and approves; its quote must be in the document. `undo` and `reject` put the alias back. 409 when published | `extracted_facts`, `lounges` | `extracted_facts`, `conflicts`, `lounge_aliases`, `change_ledger` |
| `GET /lounges/correct` | `?row=<programme_lounges id>` or `?found=<fact id>`: the forms *Same room as…* (rooms at the same place first), *Rename* and *Not right* with a note | as above | — |
| `POST /lounges/rows/{id}/same-room\|rename\|undo-rename` | `same-room`, form `room`: the lounge of this row is that `active` one. Asks first when place, terminal or zone differ (saying so) or more than 5 rows of lists change; an airport and a station → 409. `rename`, form `name`: the lounge's `name` only | `lounges` | `lounges`, `lounge_aliases`, `programme_lounges`, `card_programmes`, `change_ledger` |
| `POST /lounges/rooms/{lounge}/undo` | Takes a "same room as" back: exactly what its ledger row lists, unless decided again since; form `list` = the page to return to | `change_ledger` | as above |
| `GET /lounges/link` | The form that gives a rule its list, in two steps: `?rule=<product_id>\|<series>` asks for the list (the bank's own first, then its network's), `&list=` then for zones, exceptions, and the bank's other cards with the same kind of visits. 404 when the rule is not published or the list is not `listed` | as above | — |
| `POST /lounges/link` | Form `rule` = `<product_id>\|<series>` (a published `benefit_rule` fact of that product whose `benefit_type` is a lounge type; 400 otherwise), repeated for several cards of one bank (400 for two banks); `programme` (a `listed` list); `zones` (where these visits work: empty for every room of the rule's kind, or `domestic`, `international`, `abroad`, `abroad,international`; 400 when empty for an international rule or set for a railway one, because the snapshot would leave the link out, catalog-schema.md rule 9); `except` (repeated: lounge ids of that list, 400 otherwise); `note`. Inserts a confirmed `card_programmes` row (open dates), or re-confirms the one existing row of that series with no fact with these zones and exceptions; 409 when a fact-backed or several rows of it exist. All cards or none; above 5 it asks first | `extracted_facts`, `card_products`, `lounge_programmes`, `programme_lounges` | `card_programmes`, `change_ledger` |
| `POST /lounges/links/{id}/confirm\|reject\|undo` | As for lounge rows, on a `card_programmes` row | | `card_programmes`, `change_ledger` |
| `GET /discovered` | "Found on banks' sites" (P37): per issuer (`<details>`, `?open=<issuer>`), whether the bank itself is confirmed, then its cards waiting: name, kind, network ("not stated" when NULL; else where it comes from: the literal line that states it with its page or document, the card's name, or the owner), co-brand, the quote and a link to the page it is on, a link to each page and document of its own with its kind (page or PDF) and, when it does not count yet, why (**The card's own pages**, below), and flags (`network_unknown`, `possible_duplicate_product` with the card it resembles, `not_listed` for a published card the listing no longer shows). A card known only from the sitemap (its fact has `sitemap_url` and no `listing_url`, P47) says "found in the bank's sitemap" with the sitemap file, and that the bank may no longer sell it; one whose fact has `name_check` says why its name needs a look. Variants of one card (P45: same bank and kind, same name but for a network's name, or an id made from the other's) stand together under a heading that also names the ones already listed. Counts per issuer: waiting, confirmed, rejected. Issuers with nothing waiting are folded into one line. `?show=ready\|terms\|network\|check` lists only the waiting cards that can be confirmed as they are, that are on hold with no page or document of their own read, that need a network, or that need a closer look (possible duplicate, off the listing page, name not settled, known only from the sitemap, or no reading; this one wins over a missing network). A card on hold for want of a page is counted under `terms` and also under `network` or `check` when that applies, and its row states every reason; `confirmed` lists the cards and banks confirmed and not published yet, `rejected` the rejected ones and the refused new names of listed cards; any other value → 400. `?q=` searches (**Search**, below) and narrows the filter, its counts and the bulk buttons. The page's forms carry the filter in their address, and the redirect returns to it, at the card's own row (`#c-<id>`). Confirm is not offered while no page or document of the card's own has been read, nor while a duplicate or `not_listed` flag or a `name_check` would make it a 409: "The same card" / "A different card", "Keep" / "Discontinued", or "One card, the name is right" (or a new name) comes first, then Confirm | `issuers`, `card_products`, `extracted_facts` (`identity`), `conflicts`, `sources` | — |
| `POST /discovered/issuers/{id}/confirm\|reject` | The issuer's staged `issuer.identity` fact: `review_decision` `approved` / `rejected`, its conflict resolved; form `note` | | `extracted_facts`, `conflicts` |
| `POST /discovered/products/{id}/confirm\|reject` | A `candidate` card and its staged `card_product.identity` fact. `confirm` → fact `approved`; its form may carry `network` (one of the schema's five, else 400), which is set first exactly as `edit` sets it, or not at all when the confirm is refused (409, naming every reason, while no page or document of its own has been read, `network` is NULL or a `possible_duplicate_product` or `not_listed` flag is open, or a waiting fact has `name_check`). For a `listed` card the page prints under another name, confirming accepts the reading and renames nothing; the page says so and offers the printed name through `edit`. `reject` → fact `rejected` and `card_products.lifecycle = 'rejected'`; the row is kept so the id is never minted again | | `extracted_facts`, `conflicts`, `card_products` |
| `POST /discovered/products/{id}/undo`, `POST /discovered/issuers/{id}/undo` | Takes back a decision publish has not turned into a listed card, so the card or bank waits again (**Undo**, below). 409 for a card whose confirmation was published | `change_ledger` | `extracted_facts`, `conflicts`, `card_products`, `change_ledger` |
| `POST /discovered/issuers/{id}/selected` | Several cards of one bank (**Several cards at once**, below). Form `do` = `confirm`, `reject`, `network` (with `set_network`) or `undo`; `card` (repeated ids) or `all=1` = every card listed under the filter and search of the address; `seen` = the highest identity fact id the page was made from; `note`. Nothing ticked, no `seen` or a bad value (an unknown `show` in the address too) → 400 | as the single actions | as the single actions |
| `POST /discovered/products/{id}/edit` | Form `name`, `short_name`, `network`, `same_as` (an existing product id). A new name moves the old one into `aliases`. Setting `network` clears `network_unknown` on the card's waiting identity facts. `same_as` marks the candidate `rejected` and adds its name to that product's `aliases`. `not_duplicate` resolves an open `possible_duplicate_product` flag and changes nothing else (no ledger row), so the card can then be confirmed. `name_ok` removes `name_check` from the card's waiting facts and changes nothing else (no ledger row); a new `name` removes it too. Each change writes an `owner_review` ledger row (`entity_type` `card_product`, `field` `identity`) | `card_products` | `card_products`, `conflicts`, `change_ledger` |
| `POST /discovered/issuers/{id}/confirm-all` | Bulk. Form `fact` (repeated): the ids of the waiting identity facts the page showed, the issuer's and those of its cards that have a page or document of their own read, a network, no open flag and no `name_check` and that a listing page shows (a card known only from the sitemap may be withdrawn, so it is confirmed on its own row only); none or a bad id → 400. Confirms those that are still undecided and still pass that test, never a fact staged since the page was loaded. Cards it skips stay listed. Above 5 cards it asks first | | as the single actions |
| `POST /discovered/products/{id}/discontinue` | For a `not_listed` flag: sets `card_products.status = 'discontinued'`, resolves the flag, ledger row; it cannot be undone here, so it asks first. `keep` resolves it and changes nothing | | `card_products`, `conflicts`, `change_ledger` |
| `GET /senders` | Senders nobody has verified (P38), 100 a page (`?page=`, a value out of range is brought into it) with the total and the range shown, `?q=` searches all of them: the header, how many template requests named it and when last, its candidate templates, and the `active` templates its requests returned that do not name it (3.4 step 9). Then the active registry by issuer (`<details>`, `?open=<issuer>`), and the retired senders | `senders`, `template_generation_requests`, `sms_templates`, `issuers` | — |
| `POST /senders/{id}/assign` | Form `issuer_id` (an existing issuer; 400 otherwise), `kind`, `display_name`: sets them and `status = 'active'`. The next snapshot carries the sender if its issuer is in it | `issuers` | `senders`, `change_ledger` |
| `POST /senders/{id}/retire` | `status = 'retired'`: no template request for it is accepted any more, and the next snapshot leaves it out, so phones stop knowing the header. For an `active` sender the form must hold `confirm` (400 otherwise) | | `senders`, `change_ledger` |
| `POST /senders/retire` | Form `id` (repeated): retires those that are `unverified`, skips the rest. Above 5 it asks first | | `senders`, `change_ledger` |
| `POST /senders/{id}/restore` | A `retired` sender: `active` again when it has an issuer, else `unverified` | | `senders`, `change_ledger` |
| `GET /ledger?night=YYYY-MM-DD` | Change ledger for a night (default latest) | `change_ledger`, `sources` | — |
| `GET /runs` | Recent pipeline runs, their fetch outcomes, what ScrapingBee did (requests, credits by step, premium ones included, pages read, credits left), and how many pages wait for its monthly night | `pipeline_runs`, `source_fetches` | — |
| `GET /signals` | Tier 4 sources whose content changed recently | `source_fetches`, `sources` | — |
| `GET /snapshots` | Snapshot list, rollback lineage | `catalog_snapshots` (not `content`) | — |
| `GET /status` | JSON freshness summary for monitors and `server status` (below) | `catalog_snapshots` (not `content`), `pipeline_runs` | — |
| `GET /healthz` | Registered by main; the only route without review auth | | |

Review decisions on facts take effect at the next nightly `publish` stage; the review page never publishes facts, so publishing logic lives in one place.

**Found on banks' sites (P37).** `identity` facts and their conflicts are shown on `/discovered` only; `/conflicts` and its count on `/` leave them out, and `/` counts them as "cards and banks waiting". A confirmed card becomes `listed` when `publish` publishes its fact, and is in the next snapshot. Nothing on this page publishes at once. `GET /` also counts unverified senders. `POST /templates/{id}/senders` accepts any `senders` row that is not `retired`; activating a template that names an unverified sender is allowed and is how a format for an unlisted bank is shared.

**The card's own pages (P63).** The order is: card found, its own page and the terms, fees and benefits documents linked from it fetched and read, their links shown on its row, and only then confirmed. The rule (`cardpages.go`):

- A card's sources are the `product` and `document` sources tied to it or whose URL is its `product_url`; for a network variant (`<id>-<network>`, P45) those of the card it was made from count too.
- One counts when text of its current document is stored (`raw_document_pages`) and that text is about the card. No model decides; the words are folded to lower-case letters and digits first. It does not count, and the row says which, when
  - it is the same text as one of the bank's listing pages, where a dead address often leads ("shows only the bank's listing page");
  - its first 600 characters say that the page is missing, blocked or closed ("says the page is not there");
  - it does not print the card's name or one of its aliases: every word of it but the bank's name, the networks and "credit", "debit", "card" ("does not name this card"). A document linked from an own page that does name the card need not, because a bank's terms are often one paper for all its cards. A card renamed under Edit keeps its old name as an alias, and either will do;
  - it has fewer than 400 letters and digits ("has too little text");
  - it speaks of fewer than two of the subjects a card's terms have, such as fees, charges, rewards, benefits, interest, lounge, insurance, limits ("states no fees, benefits or terms").
- A stored text never changes, so the server remembers what each says and reads only new ones for a page view.
- A `candidate` with none that counts is on hold: "no terms or benefits page yet". There is no Confirm button on its row, the bulk actions and the bank's button leave it out, and a confirm sent anyway is a 409. A card with no address of its own on the listing page waits until the bank's sitemap or a later reading gives one. There is no override; reject, edit and set network still work.
- No extracted fact is needed: extract reads a card's sources only once it is listed (4.4).

**Undo.** A rejected card is a `card_products` row with `lifecycle = 'rejected'` whose identity facts have `review_decision = 'rejected'` (and, after the next publish, `status = 'rejected'`, `review_rejected`). Undo, in one transaction:

1. clears the decision on those facts and opens again the conflict that decision had closed (same fact, same time), so a possible duplicate is asked again; a fact with an open conflict is `conflict`, else `staging`, and the next reconcile sends it to review as usual;
2. sets the card `candidate`. Its id, name and network are untouched, so the next discover run matches it by name and mints nothing; a page of its own that came from the bank's sitemap, which discover stops reading for a rejected card (P47), is `active` again, and one found while the card was rejected becomes its `product_url` if it has none; the documents discover found for it are `active` again too, except what fetch switched off;
3. after "The same card" (`same_as`), takes the name out of the other card's `aliases` again, if that decision put it there, with a ledger row for that card;
4. writes an `owner_cleared` ledger row (`entity_type` `card_product` or `issuer`, `field` `identity`, values with `review_decision`). `old_value` also has the decision's `reviewed_at` and `review_note`, and the row's `note` says them in words ("taken back on the review page: rejected 2026-12-25 14:23 IST"), because the decision itself wrote no row.

It also takes back a confirmation that no nightly run has published yet, a bank's decision, and the refusal of a listed card's new name (the latest decision only; of approvals always all, since one left would still publish the card). **A published card is not taken back here:** publish is the only stage that changes published facts, and a card that leaves the snapshot leaves every phone that holds it, with its benefits, and asks its owner "Which card is it?" again. A card the bank dropped is marked discontinued instead.

Confirm and reject write no ledger row themselves, as before: publish records a confirmation, and a rejection changes nothing a phone has.

**During the nightly run.** "Published" is judged from the locked card and fact rows, which publish changes in one transaction, not from the snapshot: from publish's commit on, undo is a 409, even before the snapshot is built. An action on `/discovered` waits at most 500 ms for a lock (`lock_timeout`, below Postgres' 1 s deadlock check), then changes nothing and answers 409 "the nightly run is working on this right now", so that a click never stops the run.

**Several cards at once (`/selected`).** Each card goes through the single action, in a savepoint of one transaction, in id order. A card that cannot be decided is skipped, never forced, and the page says which and why: no page or document of its own read, a possible duplicate, gone from the listing page, a name that is not settled, known only from the bank's sitemap, no network, found or changed since the page was loaded (an identity fact above `seen`), rejected, not found on a page yet, already in the catalog, nothing to change; for `network` also a card that has one already, and one whose name is taken on that network. Whether a card may be confirmed in bulk is decided in one function, `inBulk` (no open flag, nothing the card is on hold for (`holds`), and not a card known only from the sitemap), shared with the bank's confirm button. The redirect carries the counts and up to 12 `skip=<reason>:<id>`; the page prints only reasons it knows and cards it has loaded.

**Asking first.** No script can run, so an action that needs a yes answers the POST with a page (200, nothing changed) that lists exactly what would be done and what would be skipped, worked out by doing it in the transaction and rolling back. Its form repeats the request with `sure=<number of rows>-<digest of the action and the listed rows>`; the rows are worked out again from the database, and if they are not the ones listed, even when they are as many, it says so and asks again. More than 3 cards left for one reason are a number and a fold. It is used for a bulk action over more than 5 rows, and for the two that cannot be undone: "Undo all decisions" of a lounge programme, and "Discontinued". A single reject, or the retirement of an unverified sender, is not asked about: it is one click to take back, and the message after a decision on a card carries an Undo button. What takes something off every phone at once needs a tick in its own form: retiring an active sender, withdrawing an active template.

**Search (`?q=`)** on `/discovered` (card name, short name, id, bank), `/banks` (bank name, id, website, and its cards), `/senders` (header, name shown, bank) and `/templates` and `/banks/from-phones` (bank, sender, kind of message, description, id). A GET form; every word must be found, in any order, case ignored. Control characters are dropped and it is cut to 80 characters. It is compared in Go or passed as a query parameter (`strpos`, so `%` and `_` mean themselves). It combines with the filter, the order and `open`; folds with matches are open; the page's forms carry it in their address, and the redirect rebuilds it from there.

**Templates (`GET /templates`).** The owner decides one thing: does this template read this kind of message correctly?

- Filters, each with its count: Waiting for you (`candidate`), On phones (`active`), Withdrawn, and Problems: templates not withdrawn that fail their example or name a sender that is `unverified` or `retired`. 50 a page, in an order that does not depend on the status: by bank, those of unassigned senders last, then sender and kind. Banks are folds, open except under On phones and Withdrawn when those list more than 10.
- Each row says in words what kind of message it is, its state (a withdrawn template that was never active is "rejected"), who wrote it and when, and how many template requests it answered. A curated candidate says that its wording is from memory. The pattern, field map, id, note and senders are in a fold.
- **The example.** A generated template keeps the scrubbed text (`scrubbed_sample`); its placeholders are filled with sample set A of template-format.md 9.3. A seeded one has no sample in the database, so the page has its first synthetic one from `db/seeds`, copied by `db/seeds/build.py` into `api/internal/review/template_examples.json` and built into the API. A `scrubbed_sample` that does not pass the scrubbed-text rules is not shown, nor is the pattern written from it, and the template counts as failing.
- **Marks and values** come from the reference matcher (`templates.Match`) and the same pattern on the same canonical text. A template "fails its example" when it does not match it, or when `templates.Validate`, the check of `POST /v1/templates/generate` (T10 included), refuses it. "Reads its example" means that the pattern fits and every value converts, for a generated one also that each number, code and date came from a fitting placeholder; whether it is the right value is for the owner to see, and the page says so. A captured part inside another is listed as "inside" it. Only this template is run: one with a higher priority may read the same message first on a phone.
- **Action offered:** Approve, or for an unassigned sender a link to it on `/senders` (approving anyway is in the fold, P38), or for a failing template only Reject: activating one that fails its example → 409, nothing changed (P61).
- The forms carry the filter, search and page in their address; the redirect returns there with `at=<id>`, at that template or, when it has left the view, at the next one, or at the last when there is none after it. There is no way back to `candidate`: a rejected template can be approved, an approved one withdrawn.

**Banks (`GET /banks`).** A listing page read by a paid fetch step says "through ScrapingBee". One never read that waits for the paid night says "waits for the monthly ScrapingBee night". A fixed number of queries, whatever the number of banks. `?sort=attention` (default: banks with something waiting, then banks with no card, then the rest), `name` or `cards`; any other value → 400. `?open=<issuer>` opens one bank.

- Totals (left out while searching, so that the matches come first): banks known, those with a card in the latest snapshot and those waiting themselves; cards in that snapshot, listed, waiting (and how many of those are already listed), confirmed for the next run, rejected; cards waiting plus banks waiting is the number on the Cards entry of the navigation; listing pages by state; senders `active` and `unverified`; templates `active` and `candidate`; templates from phones, new in the last 7 days and waiting, linked to their page; published `benefit_rule` facts; lounge rows with no fact the owner confirmed, and those to confirm (as `/lounges` counts them); the snapshot and the last run.
- Per bank: website, kind (`issuer_type`), its listing pages, cards listed, waiting (what `/discovered` counts, a listed card with an open question included), confirmed and rejected, cards on hold with no page or document of their own read (also in the totals), networks known and not stated (rejected cards left out), active senders, templates that name one of its senders, published benefit rules, and how many of its cards the snapshot has ("name only" when it has the bank and no card). Folded below: each listing page with its state, last answer and latest error, and each card with its kind, network, state and that hold.
- State of a listing page, first match: `fetch_state` `blocked` or `disallowed` → refuses us; not `active` → switched off; `needs_render` → needs a full browser; `consecutive_errors` > 0 → last fetch failed; never fetched; `discovered_text_sha256` NULL → fetched, not read yet; else read.
- Sitemap (P47), one line apart from the listing pages and in none of their counts: card pages the last walk found and how many wait to be read; no sitemap; could not be read; or not used (`rules.off`). Nothing before the first walk.
- A bank with no card says why, from those states.

**Templates from phones (`GET /banks/from-phones`, P81).** What `POST /v1/templates/generate` wrote, reached from its count on `/banks`. No form but the search: decisions stay on `/templates`.

- A template came from a phone exactly when `sms_templates.origin` is `generated`; every hand-written one is `curated`. The origin cannot change after the insert. A phone's message whose pattern was already stored adds a request to that template and no new one, so a curated template never appears here.
- Nothing is stored for this page. A template holds the scrubbed text that passed the shared check (3.4 step 2), and the table of requests has no column for a device, address or person. The page says that the sender of a message is not stored.
- Totals (left out while searching): all, new in the last 7 and 30 days (`created_at`, counted back from now), banks with one, and templates whose senders have no bank. The filters carry the count per state; "Fail their example" is those not withdrawn that fail it (Templates, above).
- Folds by bank, the bank with the newest template first and its newest first, with the bank's count; those with no bank are one fold. 50 a page; the folds are open when the view has at most 10 or is a search.
- Each row: kind of message, and whether it is on a credit card or a bank account when the kind does not say; each sender header and whether it is assigned (to which bank), unassigned or retired; the example, marks and values of `/templates`, from the same code; state, date, how many template requests it answered (`template_generation_requests`, a total of requests and not of phones; how often a template matched on phones is not known), and a link to it on `/templates`.
- With none, the page says so, says how one gets here, and how many requests there were when some were made without giving a new template.
- Only the rows on the page have their example read and marked. Which templates fail it, needed for the counts here and on `/templates`, is worked out once per template version and remembered by the API process.

**Sender decisions.** Every change on `/senders` writes one `owner_review` ledger row in the same transaction: `entity_type` `sender`, `entity_id` the header, `field` `status`, `change_kind` `owner_confirmed` (now active), `owner_rejected` (retired) or `owner_cleared` (unverified again), `old_value` / `new_value` `{status, issuer_id, kind, display_name, decided_by}`. The next nightly `snapshot` therefore builds and explains the change (4.4).

**What waits on this page, and what does not (P34 to P38).** A phone reads, parses and tracks a card from any bank without it: sender admission, the structural extractor and cards added by hand need nothing from the server. The owner's review is what turns that into shared knowledge: a bank's name in the "Which bank is it from?" list and on cards found from its messages (issuer confirmed, sender assigned), a card in "Which card is it?" (card confirmed), its benefits (facts reviewed or tier 1), and a template for other phones (template activated).

**Lounges (D108, P83).** The overview has no lounge rows, so it stays the same size however long the lists are; each list has a page of its own.

- **What a link opens** is counted as the phone counts it (lounges-and-benefits.md section 8): the list's active lounges of the rule's kind that match its zones, less its exceptions; confirmed or backed by a fact in the figure, waiting ones beside it. A `lounge_guest_visit` rule opens none by itself.
- **What is missing:** rules with no list; links that open no confirmed lounge; links the snapshot leaves out, with the reason (rule not published, zones not said, list not `listed`); lounges their list no longer names (`missing_since`); lounges with nothing to cite; lists with no lounges; lists no card uses.
- **Where a list was read from:** tier 1 "Bank document", tier 2 "Bank page"; of tier 3, "<bank>'s copy of the list" when the page is on a bank's own domain (`issuers.domains`), else "The network's own list" (`network_page`) or the lounge programme's own page. A bank's undated copy of a network's list is tier 3, so a listing read from it waits for the owner.
- **A closed lounge** stands on its lists' pages, marked, and is in no count and no bulk confirm.
- **The overview `/`** counts the lounges to confirm and, in words beside them, card links with no decision and `candidate` lists. On `/banks` a bank with a published lounge rule leads to its cards here.
- **One lounge on several lists is decided on each,** because each list is a statement of its own.
- **What was found and is not published** (`lounge_listing` and `card_programme` facts, `staging` or `conflict`) stands on its list's page between the rows, one line for all readings of the same room or link, with its quote, its document and why it cannot be confirmed when it cannot. It is left out when the list already has that room (place, terminal, zone and name, or an alias) or link. These facts are decided here and are neither in `/conflicts` nor in its count (`/conflicts/{id}/resolve` → 409), but for those that disagree with another fact or whose quote was not found: their line leads to the conflict.
- **Same list as.** Every waiting, approved or refused fact of the found list gets the other list's id in its `entity_id`; the ids are in the ledger row (`new_value.moved`). The names the owner gave its lines move too (`new_value.aliases`). `lounge_programmes.same_as` is what extract follows.
- **Same room as.** `new_value` of the ledger row (`entity_type` `lounge`, `field` `same_as`) lists the aliases, rows, decisions and links it changed. Card links whose exceptions changed get a ledger row each, so the next snapshot has them.
- **A found list with more than 20 lounges** shows its zones folded; `?open=<zone>` opens one, and an answer returns there.
- **Rejected lists** are folded at the end of `?show=lists`, and are in no count and no gap.
- What the actions mean, and the gaps: [lounges-and-benefits.md](lounges-and-benefits.md) section 6.

**Owner review of seeded rows (D70).** Seeded `programme_lounges` rows, and card programme mappings no document states, have no fact to publish, so the owner decides on the row itself and the review page writes the change ledger for it: `reason = 'owner_review'`, `change_kind` `owner_confirmed` / `owner_rejected` / `owner_cleared`, `entity_type` `programme_lounge` (`entity_id` `<programme_id>:<lounge_id>`, `field` `membership`) or `card_programme` (`<product_id>:<programme_id>`, `rule_series`), `old_value` / `new_value` `{owner_decision, decided_by, effective_from, effective_to[, rule_series, zones, except]}`, `night` = today in Asia/Kolkata, no run, fact, source or citation, `note` = the form note or a default. A decision on a card link makes the next nightly `snapshot` build a new version (4.4); one on a lounge changes only the pack's part `lounges`, which the next pack has (at once with `scraper pack`). A fact-backed row is governed by its citation and takes only a rejection ("Not right"), and its undo. Found lists, rooms and links write their decisions too (`entity_type` `lounge_programme`, `lounge_listing`, `card_programme` with `field` `link`; `review_decision` in the values), as do names (`field` `name`) and `lounge` / `same_as`. Template activation and withdrawal are immediate (the version bump makes them reach phones on their next daily sync). Withdrawing a candidate puts it in the shared feed as `withdrawn`, which phones store and never use.

**Access (owner decisions 2026-12-23 and 2026-12-25, D103).** The page is served in two places, with the same routes, login and checks:

- **Its own listener,** `INTERNAL_ADDR`, at the root: local runs, `server status`, the tests, and a second hostname if anyone wants one.
- **The public listener,** under `REVIEW_PUBLIC_PATH` (off when empty; `/review` in production), so the owner opens `https://<API hostname>/review/` with no second hostname. Every link, form action and redirect carries the path. The bare path redirects to the one with a slash, after login. There is no login-free route under it: `/review/healthz` needs the password too. The routes of 3.4, their app token and their rate limits are not touched, and no public answer mentions the path. The access log records only the pattern (`/review/`) for these requests.

What protects both:

- `review.Protect(cfg, now, next)` wraps the whole internal listener, and a second instance wraps the public path. With `REVIEW_PASSWORD` set, every request except `GET`/`HEAD /healthz` needs HTTP Basic auth as `REVIEW_USER` / `REVIEW_PASSWORD`; user and password are compared in constant time over SHA-256 digests. Otherwise 401 with `WWW-Authenticate: Basic realm="review", charset="UTF-8"` and `Cache-Control: no-store`.
- Failed logins are rate limited per client (key from `ClientKeyFunc(CLIENT_IP_HEADER)`): 10 failures, refilling 10 per 15 minutes (one every 90 s). An IPv6 client is its /64, because one subscriber holds a whole /64. A client with no budget left gets 429 with `Retry-After` and `Cache-Control: no-store` before its credentials are checked, so even the right password waits. Successful requests and requests without credentials (a browser's first visit) use no budget.
- With `REVIEW_PASSWORD` empty, `Protect` only sets the headers below; `LoadConfig` allows that only when `INTERNAL_ADDR` is loopback (local runs, tests, e2e) and `REVIEW_PUBLIC_PATH` is empty; `Register` checks the password again before it mounts the public path.
- Every page, POST and `/status` answers 403 unless the `Host` header's host name is `localhost`, a loopback IP or one of `REVIEW_ALLOWED_HOSTS` (against DNS rebinding). The proxy must pass the original `Host` through (Nginx Proxy Manager does).
- POST handlers reject requests whose `Origin` header is present and does not name the request host (host and port compared case-insensitively; the scheme is ignored, since TLS ends at the proxy), or whose `Sec-Fetch-Site` is present and not `same-origin` (403). `Origin: null` passes only together with `Sec-Fetch-Site: same-origin`: browsers send it on the page's own forms when a proxy adds `Referrer-Policy: no-referrer`, as the API's proxy host does. On the public path a POST with neither header is refused too. This CSRF check stays with auth on, because browsers send Basic credentials on cross-site requests too.
- Every response, errors and 401/429 included, carries `Cache-Control: no-store`, `X-Robots-Tag: noindex, nofollow`, `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: same-origin` and `Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'` (no script at all).
- The `Authorization` header is never logged.

**`GET /status`** answers 200 with `Cache-Control: no-store` whenever the database answers (500 `internal` otherwise); the verdict is in the body:

```json
{"status": "ok|stale|failed|empty", "now": "RFC 3339",
 "snapshot": {"version": 12, "created_at": "RFC 3339", "age_seconds": 3600} | null,
 "pack": {"version": 1798234805, "created_at": "RFC 3339"} | null,
 "last_run": {"run_date": "YYYY-MM-DD", "status": "running|succeeded|partial|failed", "started_at": "RFC 3339", "finished_at": "RFC 3339" | null} | null,
 "fresh_as_of": "RFC 3339" | null, "fresh_age_seconds": 3600 | null,
 "max_snapshot_age_seconds": 129600}
```

`pack` is the newest data pack; it does not change `status`. `last_run` is the latest run by `run_date`, whatever its status. `status` is `empty` when no snapshot exists; else `failed` when the latest finished run failed; else `stale` when `fresh_age_seconds` exceeds `STATUS_MAX_SNAPSHOT_AGE`; else `ok`. Freshness (`fresh_as_of`) is the later of the latest snapshot's `created_at` and the latest succeeded run's `finished_at`, because a night with no catalog change writes no snapshot (4.4, snapshot stage) and a succeeded run still proves the catalog current. A `partial` run (4.3) is not a failure, and does not prove the catalog current either.

### 3.6 Listeners and Docker

- Bare process: `INTERNAL_ADDR=127.0.0.1:8081` keeps the review page on the machine; no password is required there.
- In Compose, a container's loopback is not the VM's, so the API needs `INTERNAL_ADDR=:8081`, which is not loopback, so `REVIEW_PASSWORD` (or `REVIEW_PASSWORD_FILE`) is required or the API refuses to start. The deploy component always supplies one: `deploy/scripts/init-secrets.sh` writes a random password (user `owner`) to the `review_password` secret unless the operator gives `REVIEW_PASSWORD`, and `deploy/scripts/deploy.sh` refuses the old committed default (decisions.md D82, P27). The API itself has no default password. The reverse proxy (Nginx Proxy Manager on a shared Docker network) serves the review page on the API's hostname when `REVIEW_PUBLIC_PATH` is set (`deploy/.env`; off by default), or on a hostname of its own from `:8081`; list the hostname in `REVIEW_ALLOWED_HOSTS` (Compose passes `API_HOST` and `REVIEW_HOST`), and set `CLIENT_IP_HEADER=CF-Connecting-IP` when Cloudflare is in front. Secrets can be Compose secrets via the `_FILE` variables. The deploy component owns this.
- The runtime image is distroless (no shell or curl), so the binary has probes:
  - `/app/server healthcheck`: GET `http://127.0.0.1:<port of PUBLIC_ADDR>/healthz` (a specific non-wildcard host in `PUBLIC_ADDR` is used as is), 3 s timeout, exit 0 on 200 else 1. Reads only `PUBLIC_ADDR` (default `:8080`), so it needs no secrets; suitable for the Compose `healthcheck`.
  - `/app/server status`: loads the full configuration (so `_FILE` secrets work), GETs `/status` on `INTERNAL_ADDR` the same way, with Basic auth when `REVIEW_PASSWORD` is set, 10 s timeout, prints the JSON body to stdout and exits 0 when `status` is `ok`, else 1 (also on any error, reported on stderr).

## 4. Python scraper

### 4.1 Project and layout

One uv project at `scraper/`, Python 3.15, package `scraper`, console script `scraper = scraper.core.cli:main`. Libraries: `psycopg[binary]` 3, `httpx`, `cryptography` (Ed25519), `pypdf` or `pdfplumber` for PDF text, `selectolax` or `beautifulsoup4` for HTML. Tests with `pytest` under `scraper/tests/<area>/`; database tests use a throwaway Postgres with `db/migrations/*.sql` applied; LLM and HTTP are always fakes.

```
scraper/
  pyproject.toml
  scraper/core/config.py     Settings, load_settings
  scraper/core/db.py         connect, require_schema, transaction helpers
  scraper/core/runs.py       start_run, finish_run
  scraper/core/models.py     dataclasses below
  scraper/core/llm.py        LLMClient protocol, OpenRouterClient
  scraper/core/cli.py        main(), subcommands
  scraper/fetch/             fetch_sources, robots, budgets, back-off
  scraper/discover/          discover_products (listing pages to candidate cards and sources)
  scraper/extract/           extract_documents, verify_citation
  scraper/reconcile/         reconcile
  scraper/publish/           publish, build_snapshot, rollback_snapshot
  scraper/lounges/           merge_lounges, normalise_lounge_name
  scraper/pack/              assemble_pack; the canonical form, checks and signature of a pack
  scraper/headers/           refresh_headers, parts_in_force; lists.py is shared with tools/sender-headers/gen.py
  scraper/tests/<area>/
```

### 4.2 Core types and signatures

```python
# scraper/core/config.py
@dataclass(frozen=True)
class Settings:
    database_url: str
    openrouter_api_key: str
    openrouter_base_url: str = "https://openrouter.ai/api/v1"
    openrouter_model: str = "openai/gpt-6-luna"
    snapshot_signing_key: str | None = None  # base64 32-byte seed
    snapshot_key_id: str | None = None       # SNAPSHOT_KEY_ID
    pack_dir: Path = DEFAULT_PACK_DIR        # PACK_DIR; <repo>/data/pack
    user_agent: str = "cardmaxxing-scraper/1.0"
    log_level: str = "info"
    fx_rates_url: str = DEFAULT_FX_RATES_URL # FX_RATES_URL; data-pack.md 15
    fetch_max_requests: int = 800            # section 2, and below likewise
    fetch_max_per_host: int = 60
    fetch_host_delay_s: float = 5.0
    fetch_obey_robots: bool = False          # FETCH_OBEY_ROBOTS (D100)
    discover_max_calls: int = 30
    discover_max_sources_per_product: int = 6
    extract_max_calls: int = 150
    llm_max_cost_usd: float = 2.00
    fetch_max_store_mb: int = 100
    database_max_mb: int = 800
    run_time_limit_s: int = 10800

def load_settings(env: Mapping[str, str] = os.environ) -> Settings: ...

# scraper/core/db.py
def connect(settings: Settings) -> psycopg.Connection: ...           # autocommit off, dict rows
def require_schema(conn: psycopg.Connection, migrations: Sequence[str] = ("0001_init",)) -> None:
    """Raise unless schema_migrations contains every one of `migrations` (the API applies them)."""

# scraper/core/runs.py
def start_run(conn, run_date: date) -> Run: ...   # upsert pipeline_runs row for the night; status 'running'
def finish_run(conn, run: Run, *, status: Literal["succeeded", "partial", "failed"], stats: dict, error: str | None = None) -> None: ...

# scraper/core/models.py
@dataclass(frozen=True)
class Run:
    id: int
    run_date: date            # the night, Asia/Kolkata

@dataclass(frozen=True)
class ChangedDocument:
    source_id: int
    sha256: str
    tier: int

@dataclass(frozen=True)
class Citation:
    document_sha256: str
    page: int | None
    quote: str

@dataclass(frozen=True)
class ExtractedFact:
    entity_type: str
    entity_id: str
    field: str
    value: Any                 # JSON-serialisable; shape per catalog-schema.md
    effective_from: date | None
    effective_to: date | None
    citation: Citation

# Stage results are frozen dataclasses of counts plus the ids later stages need:
# FetchResult(changed: list[ChangedDocument], unchanged: int, errors: int, skipped: int, signals: int);
#   fetch returns a subclass that adds disallowed, backed_off, blocked, needs_render, requests, budget_reached: str | None,
#   stored_bytes, robots_unreadable: str | None (host names), partial_reason: str | None, robots_ignored, sitemaps_walked,
#   sitemaps_failed, sitemaps_left, sitemap_pages_added, sitemap_pages_left
#   and waiting_pages_left
# DiscoverResult(pages: int, candidates: int, matched_existing: int, possible_duplicates: int, not_listed: int,
#                issuer_identities: int, sources_added: int, calls: int, partial_reason: str | None, model_usage: LLMUsage)
# ExtractResult(fact_ids: list[int], dropped_uncited: int, unverified: int); extract returns a subclass that adds
#   extracted_documents, failed_documents, deferred_documents, given_up_documents and partial_reason: str | None, among others
#   (zero_fact_documents, closed_facts and model_usage: LLMUsage too)
# ReconcileResult(auto_publishable: int, conflicts: int, unchanged: int,
#                 duplicate_benefits: int, released_conflicts: int, rekeyed_lounges: int)
# PublishResult(published: int, superseded: int, rejected: int, ledger_ids: list[int], withdrawn: int)
# LoungeMergeResult(lounges_added: int, aliases_added: int, ambiguous: int, unlinked_card_programmes: int)
# HeadersResult(outcome: str, reason: str | None, as_on: str | None, rows, downloaded_bytes, bank_headers, other_headers: int,
#               bank_senders_changed, sender_headers_changed: bool, senders_added: int)
# SnapshotResult(version: int, sha256: str, not_benefits: int)
# PackResult(version: int, key_id: str)

# scraper/core/llm.py
@dataclass(frozen=True)
class LLMResult:
    content: dict              # parsed JSON reply
    model: str
    prompt_tokens: int
    completion_tokens: int

@dataclass
class LLMUsage:                # running totals, replies thrown away and asked for again included
    calls: int; prompt_tokens: int; completion_tokens: int   # completion includes reasoning
    reasoning_tokens: int; cost_usd: float | None            # None when no reply stated a cost
    estimated_cost_usd: float      # for the replies that stated none; spend_usd = both, what the cap counts

class LLMClient(Protocol):
    usage: LLMUsage
    def complete_json(self, *, system: str, user: str, schema: dict, schema_name: str) -> LLMResult: ...

class OpenRouterClient:        # implements LLMClient against Settings.openrouter_*
    def __init__(self, settings: Settings, http: httpx.Client | None = None) -> None: ...

# scraper/extract/state.py
def pending_documents(conn) -> list[ChangedDocument]: ...   # what extract still has to do (4.4, extract)
def requeue(conn, source_ids: Sequence[int], *, dry_run: bool = False) -> list[dict]: ...   # 4.4, extract
```

`OpenRouterClient` sends `model`, `messages`, `max_tokens`, `response_format` (strict JSON schema) and `provider: {require_parameters: true}`, and nothing else; the rule on supported parameters in 3.4 applies. `max_tokens` is 32,000; a reply cut off at the limit is asked for once more with 128,000. `LLMError.scope` says how far a failure reaches: `stop` (401, 402, 403, 404: every request would fail), `outage` (408, 409, 425, 429, 5xx, connection errors, after retries) or `input` (this request only: another 4xx, moderation, a cut-off or malformed reply, no reply in time). `tools/fake-openrouter` answers 404 to an unsupported parameter the way OpenRouter does.

### 4.3 Pipeline stages

Every stage takes an open connection and commits its own work in one transaction, so a failed stage leaves the database as it was before that stage. Extract is the exception: it commits per document (4.4). All stages are idempotent for a given run.

| Stage | Signature | Reads | Writes |
|---|---|---|---|
| fetch | `fetch_sources(conn, run: Run, *, http: httpx.Client, now: datetime, scrapingbee: httpx.Client \| None = None, retry_failed: bool = False, paid: bool = False) -> FetchResult` | `sources`, `raw_documents`, `source_fetches` (this run), `issuers`, `issuer_sitemaps`, `card_products` (`product_url`) | `raw_documents`, `source_fetches`, `sources.last_fetched_at / last_changed_at / last_sha256 / last_text_sha256` (0002), `sources` (inserts with `role = 'sitemap'`, 0008), `sources.fetch_step / cheaper_tried_at`, `source_fetches.fetch_step`, `pipeline_runs.scrapingbee_credits` (0010), `issuer_sitemaps` (not `rules`) |
| discover | `discover_products(conn, run: Run, *, llm: LLMClient, settings: Settings) -> DiscoverResult` | `sources` (`role` `index`, `product` and `sitemap`), `issuer_sitemaps.rules`, `raw_documents`, `raw_document_pages`, `issuers`, `card_products`, `extracted_facts` (`identity`) | `raw_document_pages`, `card_products` (inserts `candidate` rows only), `extracted_facts` (`identity`, status `staging`), `sources` (inserts with `origin = 'discovered'`; a `sitemap` row becomes a card's `product` row or inactive), `conflicts` (`not_listed`), `sources.discovered_text_sha256` |
| extract | `extract_documents(conn, run: Run, changed: Sequence[ChangedDocument], *, llm: LLMClient) -> ExtractResult` | `raw_documents`, `raw_document_pages`, `sources`, `document_extractions`, `issuers`, `card_products`, `lounge_programmes`, `lounges`, `spend_categories` | `raw_document_pages`, `extracted_facts` (status `staging`), `document_extractions` (0004) |
| reconcile | `reconcile(conn, run: Run) -> ReconcileResult` | `extracted_facts`, `sources`, `conflicts` | `extracted_facts.status / status_reason`, `extracted_facts.entity_id` (old lounge ids, see below), `conflicts` (opens, and resolves settled ones) |
| publish | `publish(conn, run: Run, *, now: datetime) -> PublishResult` | `extracted_facts`, `conflicts` | `extracted_facts` (status, `status_reason`, dates, `published_at`, `superseded_by`; a fact held back for review gets `review_decision`/`reviewed_at` cleared), `change_ledger`, `conflicts` (`needs_review`, see below; also for a withdrawn duplicate) |
| lounges | `merge_lounges(conn, run: Run) -> LoungeMergeResult` | `change_ledger` (this night, or not yet in a snapshot), `extracted_facts` (published), `lounges`, `lounge_aliases`, `lounge_programmes`, `card_products`, owner decisions on `programme_lounges` / `card_programmes` | `lounges`, `lounge_aliases`, `programme_lounges`, `card_programmes`, `conflicts` |
| headers | `refresh_headers(conn, run: Run, *, http: httpx.Client, settings: Settings, pack_dir: Path, time_left_s: float \| None = None, accept: bool = False) -> HeadersResult` | `header_list`, `issuers`, `senders`, `bank_senders.json` and `sender_headers.bin` of `PACK_DIR` | `header_list` (0012), `senders` (inserts only) |
| snapshot | `build_snapshot(conn, run: Run, *, now: datetime) -> SnapshotResult \| None` | `issuers`, `card_products`, `lounge_programmes`, `lounges`, `programme_lounges`, `card_programmes`, `lounge_aliases`, `seed_documents`, `senders`, `spend_categories`, `extracted_facts` (published), `sources`, `source_fetches`, `raw_documents` (`first_seen_at`), `change_ledger`, `catalog_snapshots` | `catalog_snapshots`, `change_ledger.snapshot_version` |
| rollback (manual) | `rollback_snapshot(conn, *, to_version: int, reason: str, now: datetime) -> int` | `catalog_snapshots` | `catalog_snapshots`, `change_ledger` (`snapshot_rollback`) |
| pack | `assemble_pack(conn, run: Run \| None, *, pack_dir: Path, signing_key: Ed25519PrivateKey, key_id: str, now: datetime, fx_fetched: Table \| None = None) -> PackResult \| None` | `catalog_snapshots`, `sms_templates`, `pack_parts`, `packs`, `pack_contents`, `header_list`, the files of `PACK_DIR` | `pack_parts`, `packs`, `pack_contents` ([data-pack.md](data-pack.md) section 5) |

`scraper run` = `start_run` → fetch → discover → extract → reconcile → publish → lounges → headers → snapshot → pack → `finish_run`. A stage that raises ends the run as `failed`, and later stages do not run. When discover or extract leaves work for a later run (a budget, the clock, failures), or fetch or discover finds the database at `DATABASE_MAX_MB`, the later stages do run and the run ends `partial`, with the reason in `pipeline_runs.error` and in `stats.<stage>.partial_reason`. A due source fetch leaves for another night because of its own budgets is not a partial run (`stats.fetch.budget_reached`). One command that runs stages at a time: each holds the Postgres advisory lock `scraper_pipeline` until it ends, and a second one exits 1 having done nothing. `pack` by itself and `rollback` do not take it: assembling has its own lock, held for one short transaction inside which nothing else is waited for, so a pack made after a deploy never collides with a run. Exit codes: 0 succeeded, 1 failed, 2 bad configuration or usage, 3 partial. A systemd timer on the VM runs it nightly through `deploy/scripts/nightly.sh` (deploy owns the schedule). Other subcommands: `fetch`, `discover`, `extract`, `reconcile`, `publish`, `lounges`, `headers`, `snapshot` (single stages against today's run), `fetch --retry-failed [--dry-run]` (4.4, "Stepped fetch"), `headers --accept` (4.4, headers), `pack` (no run record, so `packs.run_id` is null; prints `{"new_version": N}`, or `null` when nothing was stored; exit 1 when a part breaks its rules), `rollback --to N --reason TEXT` (then `pack`; exit 1 when only the pack fails, and the restored snapshot stays stored), `requeue --source ID [--source ID ...] [--dry-run]` (4.4, extract; needs only `DATABASE_URL`), `keygen`.

**Time.** A run always gets to publish: of `RUN_TIME_LIMIT_S`, 30 minutes (a quarter, if that is less) are kept for the stages after extract and for the request or model call under way when a stage must stop. Of the rest, fetch starts nothing new after 45%, discover after 60% and extract after all of it, counted from the start of the run; time a stage does not use goes to the next. The last of the three in a command gets everything.

**Rows are read by column name.** No stage reads `SELECT *` into a fixed type, so an older image keeps working on a newer, additive schema after a rollback.

No stage writes `issuers` or `spend_categories`; those come from `db/seeds` and later migrations or seeds. So do `lounge_programmes`, but for the lists extract finds (`candidate`), which publish lists. `senders` too, except that `headers` inserts a bank's newly registered headers (D111). `card_products` and `sources` rows come from seeds too, with these exceptions (P37, P47): `discover` inserts `candidate` cards and `discovered` sources, fetch inserts `sitemap` sources, and `publish` sets a card's `lifecycle` to `listed` when its identity fact publishes. Fetch writes `sources.last_*` and the fetch-state columns. The hand-typed product and source seeds (`0120`, `0140`) are closed: no new card or card source is added to them. No stage writes `sms_templates` or `template_generation_requests`; those belong to the API.

### 4.4 Stage rules

**fetch.** A source is due if `active` and `last_fetched_at` is null or older than its cadence (1, 7 or 30 days); others get `outcome = 'skipped'`. Store bytes under `sha256(bytes)`; `new` if it differs from `sources.last_sha256`, else `unchanged`. Only `new` documents of tier 1–3 go into `FetchResult.changed`; `new` tier 4 documents count as `signals` and stop there.

Fetching thousands of pages from banks' sites has to be polite and bounded (P37):

- **robots.txt.** Fetched once per host and night (it counts as a request; a leading byte order mark is ignored). A `Crawl-delay` longer than `FETCH_HOST_DELAY_S` is honoured, up to 30 seconds. Whether its rules are enforced is `FETCH_OBEY_ROBOTS`:
  - **`false`, the default (the owner's decision, D100).** The rules decide nothing, for any source, typed into a seed or found by `discover`: a URL is requested whatever robots.txt says (each such request is counted in `stats.fetch.robots_ignored`), and also when robots.txt cannot be fetched (asked once that night, not retried; the host is still named in `stats.fetch.robots_unreadable`). At the start of the stage every source with `fetch_state = 'disallowed'` gets `fetch_state = 'ok'`, `active = true`, so what an obeying night switched off is due again; `blocked` sources are not touched. Every other rule in this list holds unchanged: a robots.txt that answers 429 holds the host like any 429, and a refused one counts towards the host's refusals.
  - **`true`.** Obeyed for `SCRAPER_USER_AGENT` and `*`. A disallowed URL (the source's or a redirect target) is not requested: `fetch_state = 'disallowed'`, `active = false`, outcome `skipped`, counted in `stats.fetch.disallowed`. A robots.txt that cannot be fetched (401, 403, 429, 5xx, time-out) holds that host back for the night: one request, no failure counted, the host named in `stats.fetch.robots_unreadable`. A 404 means allowed.
- **Budgets.** `FETCH_HOST_DELAY_S` between two requests to one host; at most `FETCH_MAX_PER_HOST` requests to a host and `FETCH_MAX_REQUESTS` in all per night. Every due listing page (`role = 'index'`) comes first, because discover finds cards on nothing else and heavy documents must not use up a night's caps before it; then every other due source; pages known only from a sitemap last. Listing pages are few (about 100) and due weekly, so most nights belong to the documents. The pages of cards that are not `listed` (P63) come after even those: first their own pages, only while the database is under three quarters of `DATABASE_MAX_MB`, then the documents linked there, only while it is under half, so they never take the requests or the room of cards on phones. What that leaves out is counted in `stats.fetch.waiting_pages_left`, stays due and does not make a run partial. Within the first two groups the order is `priority` descending, then `consecutive_errors` ascending, then `last_fetched_at` oldest first (never fetched first), then id, except that every fourth place goes to the source that has been due longest, so one with no issuer (priority 0) is reached too. What does not fit stays due.
- **Storage.** At most `FETCH_MAX_STORE_MB` of new documents a night; one response may be 5 MB, or 20 MB for a PDF, and may take 3 minutes. When the database reaches `DATABASE_MAX_MB` nothing more is requested and the result is partial.
- **Redirects** (at most 5) are followed on the source's own host and port, or to one of the issuer's `domains` on the scheme's own port (a leading `www.` is the same host). Another host must resolve to public addresses only. Anything else is a failed fetch, and the target is not requested; the same holds for robots.txt.
- **Back-off.** `sources.consecutive_errors` counts the nights in a row whose fetch failed, for any reason: a refusal (403, 429, a time-out, a connection error), a dead link, a server fault, a wrong or oversized answer (any success resets it; a second pass of the same night does not count again). At 3: `next_fetch_after` = now + 7 days and the source is skipped until then. At 6: `fetch_state = 'blocked'`, `active = false`, listed on `/runs` for the owner. Our own requests are not retried faster and do nothing to get round a refusal: one user agent, no pretending to be a browser. What happens to a refused page then is the stepped fetch (below).
- **Block pages.** An HTML answer with at most 1,500 characters of text and the mark of a known bot check or block page (`fetch/challenge.py`: Cloudflare, Radware, Imperva, F5, "Access Denied") is a failed fetch, whatever its status.
- **Pages that are only a script shell** (under 200 characters of text) get `fetch_state = 'needs_render'` and are not sent to the model. Playwright stays opt-in (section 2).
- **Unchanged HTML is not stored again.** When the normalised-text hash equals `sources.last_text_sha256`, the fetch row points at the document already stored and no bytes are written. PDFs are unchanged only when their bytes are.
- `fetch_state` is `ok` otherwise. A source set inactive by fetch is turned on again only by the owner, in the database (deploy/README.md, "Turn a source on again"); a `blocked` one that is active again starts from no failures.

**Stepped fetch (D110, D112, P64, P77).** Only with `SCRAPINGBEE_API_KEY`; without it nothing here happens. A bank's page our own request does not bring is asked for again, at once, by the next step, and is recorded as not fetched only when every step has failed.

| Step (`fetch_step`) | What | Credits |
|---|---|---|
| `direct` | our own request, with every rule above | 0 |
| `scrapingbee` | ScrapingBee, `render_js=false` | 1 |
| `scrapingbee_js` | ScrapingBee, `render_js=true` | 5 |
| `scrapingbee_premium` | the same with `premium_proxy=true`, `country_code=in`, `render_js=false` | 10 |
| `scrapingbee_premium_js` | the same with `render_js=true` | 25 |

The paid steps are a list in `fetch/scrapingbee.py`; one more is one more line. The stealth proxy (75 credits) is never used.

- **Premium** only after the cheaper steps that fit the page failed because it is kept from us (the reasons of the next point, but for a script shell: a page that is a shell even with JavaScript is `needs_render` and gets no premium; nor does one whose site itself answers ScrapingBee 500, 502 or 504). A climb starts at a premium step only when that step is saved for the page or its site (Memory, below), and from the first step again when the direct request now gets a script shell. `SCRAPINGBEE_PREMIUM=false` leaves both steps out. Without JavaScript goes first, because refusals are not billed. When `scrapingbee_premium` too gets a block page that is a plain no (F5, "access denied"), its JavaScript step is left out. So one HTML page costs at most 41 credits, one that needs scripts 30, one PDF 11.
- **No premium for this account.** A premium request answered 401, or 400, 402 or 403 with a body that speaks of premium, a plan or a trial, ends the premium steps for the run, not the cheaper ones; `stats.fetch.scrapingbee.stopped` says so. A page that stopped there and cost nothing waits (`waits_paid`) with no failure counted; one that cost something has failed, or it would be paid for for ever.
- **One paid night a month (`SCRAPINGBEE_MONTHDAY`, D119).** On the other nights only the direct request is made, and a bank's page that needs a paid step waits for the paid night: outcome `skipped`, `source_fetches.fetch_step = 'waits_paid'`, still due, no failure counted, `fetch_state` unchanged, counted in `stats.fetch.paid_pages_left`. `/banks` says so of a listing page never read. When no night from the last paid date on had a fetch (the VM was off), the first night that has one is the paid night instead, once.
  - After 3 such nights within 7 days, all since its last answer, it is not asked for directly until they are a week old, or the paid night comes; so a page our own request used to read is soon read by it again when its site recovers. A page last read by a paid step is not asked for on the other nights at all. A 404 or any other failure no step could mend counts as ever.
  - A page read by a paid step is due again at least 7 days after it was bought and at most 25, whatever its cadence, so every paid night buys it again, also after one up to 3 days late.
  - A bank's sitemap whose first file is refused is left, and due, for the paid night.
  - `scraper fetch --paid`, `scraper run --paid` and `scraper fetch --retry-failed` have the paid steps on any night, also after that night's own run. All other rules hold for `--paid`, the 7 days between two purchases of a page and the limits among them. `--paid` without a key is a usage error (exit 2).
  - One that the night's cap (`SCRAPINGBEE_MAX_CREDITS`) or its time stopped before anything was paid has not failed: it waits for the next paid night like the others. An empty account is no such case, so a page nobody can buy any more still ends `blocked`.

- **Goes on to the next step:** a TLS, connection or time-out error; 401, 403, 407, 429, 5xx; a block page; an empty answer; a redirect to another site; a host left alone tonight (429, or three refusals); a script shell, which skips to `scrapingbee_js` (as does a page last recorded `needs_render`, unless tonight's answer was a block page).
- **Does not:** 404, 410 and other 4xx; a page too large or not of its kind; a page that answered, changed or not; a page `robots.txt` forbids, or whose `robots.txt` cannot be read, with `FETCH_OBEY_ROBOTS=true` (then the address a paid step ended on is checked too). A PDF is never asked for with JavaScript.
- **Only banks' pages** (a source with an issuer) are sent, and only their URL: no cookie, no header of ours. The answer passes the same checks as any other: size, kind, and the final address (`Spb-Resolved-Url`) on the source's host or the issuer's `domains`. ScrapingBee returns no file over 2 MB. The bytes are stored and hashed as any document; a rendered page that is valid UTF-8 is recorded as UTF-8, whatever its meta tag says.
- **Pace.** `FETCH_HOST_DELAY_S` also separates paid requests for one bank. They count against credits, not against `FETCH_MAX_REQUESTS` or `FETCH_MAX_PER_HOST`.
- **Cards nobody confirmed (P63)** come last here too, after every other source; only refused sitemap files come later. At most 5 of their pages and documents a bank and night (`WAITING_PAID_PER_ISSUER`) go to the paid steps, so at most 205 credits a bank and paid night (30 without premium). One that was read is not bought again until its card is `listed`. One that wants a paid step and cannot have it tonight (this limit, no credits, no time) stays due, with no failure counted (`stats.fetch.waiting_pages_left`). `--retry-failed` knows no such limit.
- **Credits.** No cap unless `SCRAPINGBEE_MAX_CREDITS` is set. The account's credits are read once (`/usage`), just before the first paid step of a run. Each request counts what `Spb-Cost` says; without it, the list price for a billed status (200, 404, 410, 413) or a request that broke off, else nothing. The cost is written to `pipeline_runs.scrapingbee_credits` at once. No page is begun when the cap leaves less than it may cost (its known step, else every step that fits it), so none is paid for halfway; a cap below that is spent as far as it goes. When the credits, the cap or the key fail, the rest of the night goes on as without ScrapingBee: nothing fails and the run is not partial. So does it after ScrapingBee itself failed 3 times in a row. A 429 of its own is asked again once.
- **Memory.** `sources.fetch_step` is the step that last worked, and is saved. Our own free request is always made first; when it fails, the climb goes straight to the saved step, past the paid steps below it, and on to dearer ones only if that fails. A page read by a paid step is fetched at most once a week, and on the schedule above at least once a month. Every 84 days, which is every third paid night (`cheaper_tried_at`), all paid steps are tried again in order, so a site that stops blocking gets cheaper. A direct answer sets it back to `direct`.
  - **Per site.** A page never read and never failed goes straight to the step that read the other pages of its host, when at least 2 did so within 84 days and every read page of the host needed that same step (one read by our own request counts against it). Otherwise, and once it has failed, it climbs from the start.
- **Failure.** Recorded as the direct request failed, with what each step said after it; as `needs_render` when the last step still got a script shell; as the paid step says when that is a 404 or another final answer. When the steps cost something, the source waits 7 days, also when credits or time cut them short, and also when the run is killed before it could record the outcome. **When premium credits were spent for nothing it waits 25 days, until the next month's paid night, and the failure counts double,** so three such failures (at most 123 credits) make it `blocked`, and only `--retry-failed` buys it again. A script shell that was paid for counts as a failure here too. A page the paid steps could not read is not asked for again the same night.
- **Sitemap files** a site refuses are asked for by `scrapingbee` only, at most 5 a walk, never with JavaScript.
- **Figures** in `stats.fetch.scrapingbee` (null without a key): `requests`, `credits`, `credits_by_step`, `rescued` (sources read, by step), `unserved` (sources that wanted a step and could not have it), all of the last pass; `night_credits`; `credits_left` (null when not known); `stopped` (why). `/runs` shows them.

`scraper fetch --retry-failed` asks once, now, for every source whose last fetch failed: `blocked`, `needs_render`, with `consecutive_errors` above 0, or waiting for a paid night (`waits_paid` since it was last read; not the pages of cards nobody confirmed). Holds, cadence, the sitemap page caps and what this night did before do not matter, and for a bank's page neither do the request caps (past them it goes to the paid steps at once). One that answers is active and `ok` again; one that fails keeps its state and its count. A source switched off by hand is not asked. No sitemap is walked. `--issuer ID` (repeatable; an unknown one is a usage error, exit 2) narrows it to those banks' pages. `--dry-run` lists the sources and asks nothing. Each such run buys again what still fails, whatever was bought before, within the cap of its date.

**A second pass of one night** keeps what the first one settled. A source it passed over only because it was off or not due is looked at again, so one switched on during the day is fetched by the next pass; one passed over because its host was left alone (`source_fetches.fetch_step = 'held'`) is not, unless this pass has the paid steps for it; the same holds for `waits_paid`.

**Sitemaps (P47).** A second, deterministic source of cards' own pages, beside the listing pages. No model is called for any of it. Two halves: fetch walks the sitemaps and reads the pages; discover (below) says what each page is.

- **When.** At the end of fetch, after the night's sources, on `SITEMAP_MAX_REQUESTS` requests kept back for it, through the same fetcher: every rule of this section (host delay, `Crawl-delay`, caps, holds, redirects, one user agent) holds. A bank (`issuer_type`, `website` and `domains` set) is due 7 days after a walk that worked and 14 after one that failed or found nothing; never walked first, then longest ago, then `size_rank`. A walk the caps or the clock cut short is begun again another night. Failures are recorded in `issuer_sitemaps.result` and never count against a source.
- **Which files.** Those `rules.sitemaps` names, else the `Sitemap:` lines of robots.txt, else `/sitemap.xml`, `/sitemap_index.xml`, `/sitemap-index.xml`. An index leads to its children, those named after cards first; a child named after blogs, news, images, branches, loans and the like, or another language, is not asked for. Per walk: 15 files, depth 3, 12 MB a file (packed and unpacked), 48 MB in all, 200,000 URLs, 400 card pages; beyond them the result is `truncated`.
- **Reading.** Gzip is unpacked no further than the limit. A document type declaration ends the reading, so no entity is ever declared, expanded or fetched. Files and pages off the issuer's `domains` (or on an unusual port) are dropped, as is an address that is malformed, holds a space, control character or backslash, or writes its host with a final dot; `http` becomes `https` when the website is.
- **Which pages** (`scraper/core/cardpaths.py`, no bank named). A page is kept when its path files it directly under a card section (`/credit-cards/<slug>`, `/cards/debit-card/<slug>`), or its own name ends in "card" and the path says credit, debit or cards; and dropped for blogs, forms, terms, fees, offers and other subjects, prepaid, forex and gift cards, language editions, query strings, files, and sections. Two addresses with the same kind and slug are one page: the shortest. `issuer_sitemaps.rules` (seed `0315` from `db/seeds/issuers/sitemaps.json`) adds and removes paths for one bank, names its sitemap files, or turns it `off`.
- **What is written.** Each page that is no source of the issuer and no card's `product_url` (scheme, `www.`, case, final slash and page suffix ignored) becomes a source: `issuer_page`, tier 2, `role = 'sitemap'`, `origin = 'discovered'`, `sitemap_url` = the file that lists it, cadence `monthly`. Sitemap files are not stored; nothing cites them.
- **Reading the pages.** From the next night, after every other due source, at most `SITEMAP_MAX_PAGES_PER_ISSUER` of one bank and `SITEMAP_MAX_PAGES` in all; the rest stays due (`stats.fetch.sitemap_pages_left`). Extract never reads a `sitemap` source.

**discover (P37).** Finds the cards each issuer offers from the issuer's own listing pages, so nobody types a card. It reads documents fetch stored; it makes no request of its own.

*Inputs.* The issuer registry (`db/seeds/issuers/registry.json` → `0310_issuer_registry.sql`) gives each issuer its `issuer_type`, the `domains` it publishes on, a `size_rank` 0 to 9 from the regulator's monthly card statistics, and one to three *index sources*: `sources` rows with `source_type = 'issuer_page'` (tier 2), `role = 'index'`, cadence `weekly`. `db/seeds/issuers/check_rbi.py` fails when a bank in the regulator's table with cards outstanding is neither in the registry nor in its `skipped` list with a reason.

*For each index source whose current document's text hash differs from `sources.discovered_text_sha256`:*

1. **Issuer identity, without a model.** If the issuer has no published or staged `issuer`/`identity` fact and its registry `name` or `short_name` occurs literally in the page text, stage that fact with value `{name}` and the occurrence as the quote.
2. **Links, without a model.** Parse the page's anchors into (text, absolute URL) pairs and keep those whose host is one of the issuer's `domains` (a leading `www.` on either side is the same host; no other subdomain is), on the scheme's own port or the page's own host and port.
3. **Cards, with the model.** One call per chunk of page text (the extract chunker), counted against `DISCOVER_MAX_CALLS` and `LLM_MAX_COST_USD`. The message holds the chunk, the kept anchors and the names of the issuer's existing cards; no other issuer's data. The reply schema is a list of `{name, kind: "credit" | "debit", networks: [{network, quote}], co_brand | null, quote, product_url | null}`. The model is told to copy the name and the quote from the page, to choose `product_url` from the anchors given, and to give each network the page states for that card with the line that states it.
4. **Guards, in code.** The item is dropped unless: `verify_citation(quote, page)` holds; the name occurs in the quote or the page; `product_url`, when given, is literally one of the kept anchors (else it is set to null). A network counts only when its own quote is literally on the page, as whole words, and names that network as a word, and when the whole lines the quote stands in print no other card of the issuer, speak of no other subject (the words listed under "Networks from stored pages"), and print the card's name or stand at most 600 characters under it with no other card's name between; one that fails is dropped and counted (`dropped_networks`), and the card is kept. When the card's name itself names a network, the name decides and the model's networks are not used.
5. **Same card or new?** Against the issuer's `card_products` of that kind (every lifecycle): equal product page URL, or equal normalised name or alias (`normalise_lounge_name`'s folding, then the issuer's `short_name` and the words "card", "credit", "debit" removed) → it is that card; no card is minted for the name, a `candidate` row gains a missing URL, and the networks stated are applied (below). A near match (the same set of name tokens but for one, either way) with a card this reading of the page does not itself name → a new `candidate` whose identity fact is written as `conflict` with a `needs_review` conflict, detail `possible_duplicate_product: <existing id>`. Two names printed on the same page are siblings, not a rename, and are not flagged. A link two different cards of one reading claim is nobody's own page and is set to null. Otherwise a clean miss.
6. **Mint, in code.** The id is `<issuer_id>-<slug of name>-<credit|debit>`, cut to 80 characters, `-2`, `-3`… on collision; the model never supplies an id. Insert `card_products` with `lifecycle = 'candidate'`, `name`, `short_name` (the name without the issuer prefix, cut to 40), `card_kind`, `network` (may be NULL while candidate), `co_brand`, `product_url`; stage the fact `card_product`/`identity` with value `{issuer_id, name, kind, network, product_url}` (plus `network_quote` and `network_url`, the literal line and the page that state the network, when one does) and the quote. A candidate with no network carries the flag `network_unknown` (the staged fact's `status_reason`, cleared when the network is filled). The slug is made from the name without the issuer's own name and the words "card", "credit", "debit".
7. **A listed card the page no longer shows**, on two changed readings of the page in a row, opens a `needs_review` conflict with detail `not_listed`. Nothing is withdrawn automatically. "This page showed it" means the card has an identity fact citing this source; "no longer shows" means the reading did not name it and its name is not in the page text, now and in the document discover read before; the flag is on that fact and is raised once.
8. Record the page's text hash in `sources.discovered_text_sha256`, so an unchanged page costs no call.

*Networks: one row per card and network (P45).* The snapshot has no "several networks" and no "unknown" (schema 1), and a rule names one product, so a card issued on Visa and on RuPay is two products. The networks a page states for a card are applied in the catalog's order:

- A candidate with no network takes the first one; its waiting identity facts gain `network`, `network_quote` and `network_url` and lose `network_unknown`.
- Each further one is minted as a `candidate` with the same name, `short_name`, kind, co-brand and aliases, no `product_url` (the page belongs to the first row), the id `<first row's id>-<network>` (cut to 80) and an identity fact quoting the line that states the network. When the first row waits as a `possible_duplicate_product`, so does each variant. A `listed` card gains variants the same way and is itself never changed.
- A network that a card of the same issuer and kind already has under the same name but for a network's name ("RuPay Platinum", "Platinum") is not proposed again, whatever that card's lifecycle. So reading a page twice changes nothing, ids are stable, and a variant the owner rejected does not return.
- Nothing stated: one candidate with no network. The owner sets it on `/discovered`.

*Networks from stored pages, without a model, every night.* For every active candidate and listed card, the stored text of its issuer's listing pages and cards' own pages is read again, changed or not, so candidates found before this rule are covered. A network is stated by one line (at most 300 characters) that prints the card's name (two words at least) and the network; or, on the card's own page, by a line that names two or more networks and a word of choice (variant, available, choose, issued, option, network, platform). A name that is only the bank's, a network's and "credit card" tells no card apart and is not looked for. A line that also prints another card of the issuer, or speaks of acceptance, ATMs, merchants, offers or lounges, or says "not", states nothing. For a candidate with no network, a line of its own page that names one network and says issued, network or variant counts too, when the page names no other network. On a card's own page a line that another stored page of the bank prints as well (its menu, an advertisement for another card) states nothing unless it prints the card's name. A candidate whose network was filled before its line was kept gains the line and keeps its network. A line of more than 300 characters is read sentence by sentence, for the card's name only. A question, a comparison ("Upgrade from your Visa card to …") and a payment security programme ("Verified by Visa") state nothing; nor does a digital or virtual card that comes beside this one, a network's cards in general ("Visa cards", "apply for a RuPay card"), a bill, an exchange rate or a breadcrumb, or a sentence about the network next to one about the card. "Diners" is the network only as "Diners Club", before a word such as Black or Privilege, or beside another network. ATM and acceptance lines do not count as naming a second network, and "<card> is offered on Visa Network" on the card's own page settles it over any other line there. `stats.discover` counts `networks_filled`, `networks_cleared` and `variants`.

*More forms on the card's own page (P79),* read in the same nightly pass, only from the page that is the card's own `product` source:

- The network inside, right before or set off right after the card's name: "Harbour Mastercard Credit Card", "Harbour Credit Card (RuPay variant)", in one phrase: not across a full stop, comma, dash or column. The bank's name and a remark after "Card" ("(Discontinued)") are left out of the comparison; any other word before the name makes it another card's. "Master" is Mastercard only where a name begins and before Classic, Gold, Platinum, Titanium, World, "credit" or "debit": not in "Money Master Credit Card".
- The words of the page's address, when they name a network, share a word with the card's name, and the page prints them ("Visa Harbour Debit Card" on `/visa-harbour-debit-card`). The address alone states nothing.
- A spec row whose value is networks and tiers only: "Card Platform | Visa/ Mastercard", "Card Type | RuPay". Several values or rows that differ state nothing.
- "<card> is offered on N network", when the words before "card" are the card's own or none; "Domestic Lounge Access – N / N Card" with two networks; lounge visits given per network in brackets, with no word of tiers or cards.
- "<card> is accepted at … that accept N", when the page names no other network (not Diners or American Express, whose marks other networks' cards carry abroad).

A line another stored page of the bank prints too counts only as a spec row, the address, or a full name of two telling words. A line that does not print the card's name states nothing under the title of another card or under "Recommended products", "Compare cards" and the like, until the card's own title comes again. A line about a digital, virtual or add-on card, or with a denial, never counts; one about UPI or linking counts only by the card's name. What a network offers its holders ("Visa Infinite Benefits", "Available Mastercard offers on …") and a sentence every card's page of the bank prints ("Use your debit card … across the Visa network") hint and do not state. Image `alt` text, titles and `<meta>` are not read: on the banks' pages they name other cards.

On pages too, a line about the card networks as such ("complain to the card networks (Visa / Mastercard)", "card networks such as Visa") or a definition ("Eligible Card means a card issued on Visa or RuPay") states nothing, nor does one that calls a card withdrawn.

*The documents linked from the card's own page (P85),* read last in the same pass: `document` sources tied to the card whose text is stored (a candidate's is stored just before, by the same run). They are written for many cards and speak of networks for many reasons, so fewer forms count, and none of the rules above apply:

- The document names the card (one of its names as consecutive words, the bank's and networks' names left out), and its address, the text of the link to it and its first three lines do not call it a lounge, offer, golf, campaign or promotion paper.
- In any such document: the network inside or set off right after the card's full name ("Harbour Mastercard Credit Card"; a name with one telling word, "Visa Platinum Debit Card", only in a paper about this card alone); the card's name and then networks and tiers alone, in one line or as the next cell of its table row ("Harbour Credit Card | Visa Signature"); "<card> is issued (offered, available) on (under) the N network (platform, variant)".
- Only in a paper about this card alone (its first 40 words name the card, as a whole name: "Blue Harbour Credit Card" does not name "Harbour Credit Card"; and no other card of the bank we know of is in it): "This card is issued on the N network", and a row "Card network / variant: N" or "Card type: N" whose value is networks and tiers alone. Such rows that differ state nothing.
- What may be another card or a form's list states nothing: "Harbour Credit Card, Visa Signature", "Mastercard/Harbour Credit Card", a row with two cells of networks, a tier that is the name of another card of the bank, three or more networks in one statement.
- A network set off after the name must end the phrase: "Harbour Credit Card (Visa)", not "Harbour Credit Card - Visa transactions". "Is issued on" does not count in a line that begins in the middle of a sentence, or when the line above or below makes it conditional ("... if", "subject to ...").
- Never a line that also speaks of offers, lounges, golf, programmes, privileges, paying, transfers, acceptance, ATMs, conversion rates, a replaced, withdrawn, moved or discontinued card, a choice not made ("as per availability", "if", "at the Bank's discretion"), or a digital, virtual or add-on card, nor one with a denial, the card networks as such ("card networks (Visa / Mastercard)"), "a card issued on …" or "if the card is issued on …". A sentence broken over two lines of a PDF is not joined.

The line is the `network_quote`, the document's address the `network_url`, and `/discovered` names the document by its link text. A document gives a card further networks as a page does (P45).

*A network taken back (P79).* Before that, each candidate's network is checked against the same pages. One that no line states any more goes back to not stated (`network_unknown`, on hold on `/discovered`) when the line recorded for it is a question, a comparison or a security programme, or when the card's own page states only other networks and the recorded line is from that page or was never recorded. The same pass then gives it what the page states. It is kept when the recorded line has only gone from the page, when the card's name says it, when the owner set it (an `owner_review` ledger row that changes the network) and when the owner has decided on the card. A network whose `network_url` is a document (P85) goes back as soon as that document is read again and nothing stored states the network for the card any more, also when the line has only gone from it; not while the document cannot be read. A variant whose network was taken back keeps its row, and gets that network again when it is stated again. A listed card is never touched.

*Pages from sitemaps (P47), without a model, every night, before the networks.* Each active `sitemap` source with a stored document is read once per text:

1. Its address is already some card's `product_url` → it becomes that card's `product` source; inactive when that card was rejected.
2. The path rules no longer keep it, or it shows the same text as another page of the bank (a redirect, "not found") → inactive.
3. **The name.** The words of the address and a heading of the page (`<h1>`, `og:title`, `<title>`, JSON-LD) must agree: the run of heading words that says exactly what the slug says, copied as printed with "Credit Card" when it follows, and literally in the page text, which is quoted. The slug alone is never a name. A heading that says something else but calls itself one credit or debit card is kept as printed with `name_check` `name`; a name made only of category words ("Travel Credit Card") with `name_check` `category`; "Credit Cards", "not found", a kind that contradicts the path, or no kind at all → no card. Such a page is read once more when its text changes, then inactive.
4. **The kind** is the path's, else the heading's.
5. **Same card or new?** As step 5 above, by name, alias or URL (not when `name_check` is `name`). A known card with no page gains this one; a second page of a card, and any page of a rejected card, goes inactive. A name that states a network is also the card that has the same words but for a network's name and is on that network ("Aurora RuPay" is "Aurora" on RuPay, P45). A near match is flagged only against a card with no page of its own, two cards with a page each being siblings, except names that differ by nothing but a network one of the two does not state.
6. **Mint** as step 6 above, `network` NULL and then filled by the rules below. The fact's value also has `sitemap_url`, and `name_check` when set. With `name_check` `name` the id is made from the address, which does not change, not from the doubtful heading.

When a listing page names a card that is still a candidate from the sitemap, its waiting facts gain `listing_url`; one with `name_check` `name` takes the listing page's name and quote, and its id stays. Variants copy the three keys. `stats.discover` counts `sitemap_pages`, `sitemap_candidates`, `sitemap_matched`, `sitemap_unclear` and `sitemap_not_cards`.

*For each `listed` or `candidate` card,* also without a model (the owner can confirm a card only once a page or document of its own has been read, P63): when it has a `product_url` and no source with `role = 'product'`, insert one (`issuer_page`, tier 2, `role = 'product'`, `origin = 'discovered'`, cadence `monthly`). The URL is checked again to be an anchor of a stored page: one that an identity fact of the card cites, or a listing page of the bank. From the stored text of a product page, collect links on the issuer's `domains` whose anchor text or file name holds one of: mitc, "most important terms", terms, "t&c", fees, charges, "key fact", lounge, milestone, reward, benefit; insert each as a source (`origin = 'discovered'`, `discovered_from` = the page's source, the card's id, `issuer_document` tier 1 for a PDF, `issuer_page` tier 2 otherwise, cadence `monthly`) until the card has `DISCOVER_MAX_SOURCES_PER_PRODUCT` discovered sources. A link no keyword fits is not added. A URL that is already a source is left alone, so a shared MITC is read once, with one exception: a discovered document held for a card that is not listed goes to a listed card that links it, or to the card whose own page it is. A candidate's page is therefore read for links once more when the card is listed. Listed cards come first.

The text of a candidate's documents is stored in `raw_document_pages` here, without a model, because extract leaves them alone until the card is listed. Discovered pages and documents of a rejected card go inactive, unless a variant of it is not rejected.

URLs are never model output that the scraper then fetches: every discovered URL is an anchor present on an issuer-domain page or an entry of the issuer's own sitemap, and only on the issuer's `domains`. That keeps a tier meaning what it says.

The stage commits per index page. A model failure never raises: the page stays unread and the result is partial (a `stop` or `outage` failure, or 3 pages in a row with no answer from the model, ends the reading of pages for the night). A page that fails itself (a malformed reply, an unexpected error) counts in `sources.discover_failures`: pages are read in the order fewest failures, then `size_rank` descending, then id, and from 3 failures in a row a page waits 7 days (`discover_after`, `held_pages`). It stops starting pages at `DISCOVER_MAX_CALLS`, `LLM_MAX_COST_USD` or its share of the time (4.3) and reports `partial_reason`; cost and time are checked between the chunks of one page too, and a page cut short stays unread. With the database at `DATABASE_MAX_MB` it does nothing and is partial. `stats.discover` holds the counts and the model usage.

**extract.** Works on every pending document, whichever run fetched it: the current document (`sources.last_sha256`) of an active tier 1–3 source that has no `document_extractions` row, or a `failed` one with fewer than 3 counted attempts. Index sources (`role = 'index'`) are discover's and are never extracted. A source tied to a card (its own page or a document) is not pending while the card is not `listed`: it gets no `document_extractions` row and uses no attempt, and is extracted on the first run after `publish` lists the card (a candidate's sources are fetched so the owner has them at hand when confirming, P63; its facts would be dropped as an unknown entity, and the document would never be read again). Order: the source's `priority` descending, then tier, then source id, except that every fourth place goes to the document that has waited longest. Before the stage starts, `sources.priority` is recomputed in code for every source: `1000` if `origin = 'seed'` and the source names a card, plus `10 ×` the number of template requests in the last 30 days for senders of the source's issuer (at most 20 counted), plus the issuer's `size_rank`. No list of "popular cards" exists anywhere.

- **Per document.** Page text is stored first, then the model is asked with no transaction open, then the facts and the outcome (`succeeded`) commit together. Text that cannot be read gives `unreadable`, which is final for that content.
- **A document fails.** It is recorded as `failed` with the error and skipped. A failure of scope `input`, or an unexpected error, counts as an attempt; an `outage` does not. After 3 attempts the document is left alone until its content changes (`given_up_documents`).
- **Everything would fail.** On scope `stop`, or 3 documents in a row that failed without any answer from the model, the stage stops and those failures use up no attempts. It raises when it extracted nothing, else it returns a partial result.
- **Time and budget.** After 2 hours or the stage's share of the run (4.3), `EXTRACT_MAX_CALLS` model calls, or `LLM_MAX_COST_USD` (discover's cost tonight included), no new document is started; the rest stay pending. Time and cost are checked between the chunks of a document too. One cut short there writes no facts and stays pending; it uses up an attempt only when it was the night's first and discover had spent under half the cap, so a document no night can pay for is given up after 3.
- **Known entities are the source's issuer's.** The message lists the ids of that issuer and its `listed` cards only (all issuers and their listed cards when the source names no issuer, as for a network or lounge programme page), so the prompt does not grow with the catalog. Each card is given with its network, so a rule stated for one network of a card goes to that product only, and one stated for the card goes to each. Code checks the first half: a fact about a card that shares its name with a card on another network is invalid when its quote names networks and not the card's own. `candidate` and `rejected` cards are never listed, and a fact about one is dropped as an unknown entity: a tier 1 document cannot bring a card nobody reviewed into the catalog.
- **Partial.** A result with failed or untried documents has a `partial_reason`.
- **No facts.** A document extracted with nothing staged counts in `zero_fact_documents` and is logged as `extract.zero_facts` with its source id and tier, never its text. It still counts as extracted.
- **Usage.** `stats.extract.model_usage` holds the run's calls, prompt, completion and reasoning tokens and cost, from the `usage` object OpenRouter puts in every reply. A same-night re-run overwrites it; the log line `extract.done` keeps each one.
- **Again, on request.** An extracted document is not sent again until its content changes, unless `scraper requeue` names its source. That sets the row back to `failed` with 0 attempts (`last_error = 'requeued by hand'`), for all the named sources or, if one of them does not exist, is inactive, is tier 4 or has no document, for none (exit 2). The next extract sends only those documents. When it finds facts, what the earlier extraction left in `staging` or `conflict` with no review decision becomes `rejected` (`status_reason = 'reextracted'`) and its open conflicts are resolved `keep_existing` with a note; published facts stay, and reconcile compares the new ones with them. When it finds none, nothing is closed.

Writes per-page text to `raw_document_pages` (HTML is page 1). Prompts the LLM with the page text and the known entity ids; asks for facts with a quote and page. Drops a fact with no quote. Sets `tier` from the source and `citation_verified = verify_citation(...)`:

```python
def verify_citation(quote: str, pages: Mapping[int, str], page: int | None) -> bool:
    """True if normalise(quote) is a substring of normalise(page text), on the cited page,
    or on any page when page is None. normalise = Unicode NFC, then every run of
    whitespace (including non-breaking space) becomes one space, then strip.
    No case folding, no punctuation changes: the quote must be literal."""
```

The prompt asks for a quote copied from one line of the page text as given; a sentence that wraps may run on, but a table row spread over several lines is quoted by the single line with its key value.

The message lists the benefit rule series the catalog already has for the source's issuer (all issuers when the source has none): id, product, benefit type and title. These are the published ones, then those waiting for review that are not the same benefit as a listed one, plus any found in earlier parts of the same document. A rule that is no benefit (below) is not listed. The model is told to reuse an id for the same benefit.

Undated facts get `effective_from = NULL` here.

A `benefit_rule` that gives the cardholder nothing (catalog-schema.md 3, "What a rule must give": an exclusion as a rule of its own, a milestone with no reward named, "earns points" with no rate) is invalid: it is not stored, is counted in `stats.extract.invalid` and logged as `extract.invalid_fact` with the reason, title and excluded categories. This comes before the unknown-category rule below. Its categories are not added to the card's earning rules, because the quote those rules are cited by does not state them; the prompt asks for them there, and in `not_earned` when they hold for the whole card, instead.

Spend categories (D86). The issuer's document is the authority: a `benefit_rule` names a category only when its source names or defines it, mapped by the document's own wording to `spend_categories` keys; the merchant codes it prints are mapped by code (below, "Merchant category codes"). Each reply fact carries `unmapped_categories`, a list of `{list: "eligible" | "excluded", term}` for spend terms the document uses that fit no key (`not_earned` has them too, always `excluded`; `[]` for other facts; a missing list counts as empty; malformed items are ignored; terms are whitespace-collapsed, cut to 80 characters and deduplicated case-insensitively). A category key in the rule that is not a `spend_categories` id is stripped from the value and carried the same way, and the stripped value is checked again against the rule and the catalog schema. Non-purchase payments (EMI, cash advances, card bill payments, fees and charges, international spend) are not categories and are not reported. Such a fact is never dropped for that: it is written with `status_reason = 'unknown_category: <list> "<term>"; <list> "<term>"…'` (after `citation_not_found: <why>; ` when the citation also fails; `unknown_category:` is always last), logged as `extract.unmapped_category` and counted in `pipeline_runs.stats.extract.unmapped_categories`.

**What must be printed** (D108, P82; `extract/stated.py` and `extract/reading.py`, no model). Beyond the quote itself:

- **Every number of a `benefit_rule`** stands, in digits or as a word ("two", "a visit"), in its quote or in one of its `more_quotes`: quota, second limit, gate threshold and months, earn rate, cap, and every number in `title`, `reward_description` and `note`. Points per rupees also pass on the percentage they come to ("5% CashBack"). Otherwise `citation_not_found: numbers <n> not in the quote`, and the review page shows which.
- **`more_quotes`**, a list of at most 5 `{page, quote}`: further lines that state the same rule, each literal like the quote. The snapshot gives each as a citation of the rule; the key itself is not in the catalog.
- **The kind is named:** the page of a counted or described kind (a lounge, golf, a concierge…) has a word for it. `spend_region` needs a word for "abroad" in a quote; `forex_markup` its percentage.
- **A count is the rule's own.** `quota` and the second limit must be counted, in one part of a quoted line, of this kind and in this period: the 8 of "8 domestic and 4 international visits a year" is no international count, one figure for both zones is a count of neither alone, and a date, a terminal, a footnote mark or "3 months" counts nothing. `months` stands in "previous 3 months" or the like.
- **Rupees only.** A threshold, cap or spend step beside another currency's mark or name is not printed as rupees. A markup of 0 needs "nil", "no" or the like and no percentage of a markup beside it.
- **Another card's line.** A fact whose quotes name only other cards of the bank is invalid. The longer name counts: "Aurora Plus" is not "Aurora".
- **"No golf benefit"**, "Concierge: not available": invalid, as a rule that gives nothing is.

A key of a rule that does not apply (`unlimited`, `quota_limit`, `spend_region`, `note`, a gate's `months`, `more_quotes`) is **left out**, never null.

**Held for the owner** (D108). A fact that code cannot settle is written, with the reason and the printed words in `status_reason` (`place_unknown: "Goa"; card_unknown: "Zephyr"`, after `citation_not_found: …; ` and before `unknown_category: …`), logged as `extract.held` and counted in `stats.extract.held`:

| Reason | When |
|---|---|
| `not_expressible` | The document states a condition no key can hold and the model copied it in `unexpressed` (steps by spend, visits carried over, a count shared by cards); or the document says what the rule leaves out or states otherwise (below); `"period"`: no quote or line near it counts by the rule's period; `"year"`: a counted benefit "a year" whose quotes, or else the document, do not say exactly one of the calendar's and the card's |
| `list_unknown`, `place_unknown`, `card_unknown`, `rule_unknown` | The list, place, card or rule of a listing or link does not come out as exactly one. That part of the entity id is `x` |
| `zones_unknown` | A link of an international rule where the document does not say which zones it opens |
| `lounge_unknown` | A footnote takes a room from a card that is not one known room of the list |
| `programme_ambiguous` | A rule's own words name only a network's lounges ("the Visa lounge programme"): a network has several lists |

**What a rule must not leave out** (`extract/reading.py`). A verified rule is held, with the printed line, when:

1. a counted benefit has no `spend_gate`, but its quotes, or a line of the document about its kind, ask for spends of a rupee amount;
2. the gate is measured over another time than the quotes say: "previous quarter" as `current_period`, "previous 3 months" as `previous_period`, or no word for "previous" at all;
3. its quotes, or a line about its kind, say that it ended ("discontinued", "no longer", "not applicable on this variant") and the fact has no last day;
4. its count is for add-on cardholders alone;
5. the last card named above the quote is another one (`card_unknown`), except on a card's own page (`issuer_page`).

**Lounge lists** (D108; `extract/lounge_lists.py`). The model returns printed words only: the list's label ("Set A"), a room's name and place, a card's name. It is told no list ids and mints none. When every part of the document is read, code settles the rest:

- **The list** is the source's `programme_id` or the one row with the same issuer (or operator, for a page of no bank) and label. A row whose name lacks a word of the heading that tells lists apart (domestic, international, rail, a network) is another list. Otherwise its heading, when printed there, mints a `candidate` row of `lounge_programmes`, id `<issuer or operator>-lounges[-<label>]`, and stages its `identity` fact, once however many documents print it.
- **What the owner said** holds: a row with `same_as` leads to that list, and a renamed list is compared by its aliases too. A rejected list keeps its row, so it is not minted again; what is read of it is rejected.
- **The place** is `places.lookup` of the printed city, airport, station or code; when that gives several, the printed address decides between them; when it gives none, only an airport's full name in the address does ("Delhi Road" is in many towns).
- **Names wrap.** Name, place and terminal must be *near* the quote: in it, or in at most four whole cells (or parts of a cell between commas), in order, each on its own line within three non-blank lines of it. A place is not taken from another row when the quote's own line names one.
- **The card** is matched by its names and aliases to the source's `listed` cards. A card on several networks gets a link for each unless the line names a network. A name that is not printed there is invalid.
- **The rule** is the card's only rule of the kind the link names, or of several the one stated by the same line.
- **From a rule's own quote:** a listed list's full name or alias in it gives the link too.

Entity ids for facts: `issuer` → `issuers.id`; `card_product` → `card_products.id`; `lounge_programme` → `lounge_programmes.id`; `lounge_listing` → `<programme_id>:<location_code>/<terminal>/<zone>:<normalised name>`, where terminal is the normalised label (`T1`) and an unknown terminal or zone is `x`, for example `icici-domestic-airport:DEL/T3/domestic:encalm lounge`. `field` is a dotted snake_case path. The complete set for v1 (extract drops any other entity type or field):

| `entity_type` | `entity_id` | `field` | `value` (JSON) | Becomes in the snapshot |
|---|---|---|---|---|
| `issuer` | `issuers.id` | `typical_grace_days` | integer 0..60, or `null` | `issuer.typical_grace_days` (`null` when no fact) |
| `issuer` | `issuers.id` | `identity` | `{name}`. Written by discover only | a citation of the issuer, which is what puts an issuer with no product, and its senders, in the snapshot |
| `card_product` | `card_products.id` | `fees` | `{joining_paise, annual_paise}` | `product.fees` (left out when no fact) |
| `card_product` | `card_products.id` | `identity` | `{issuer_id, name, kind, network, product_url}`; `network` and `product_url` may be `null` while staged; `network_quote` and `network_url` are present when a page's line states the network. Written by discover only | a citation of the product: a card known by name only is in the snapshot on this citation alone. The product's fields come from its `card_products` row, not from this value |
| `card_product` | `card_products.id` | `not_earned` (D107) | `{categories, mcc}`, both always there and ascending, optional `mcc_quote`: what the card as a whole earns nothing on | `product.not_earned` with its citations (left out when no fact, or when both lists are empty). [data-pack.md](data-pack.md) section 9 |
| `card_product` | `card_products.id` | `forex_markup` (D108) | `{rate_bp}`, without tax | `product.forex_markup_bp` with its citation |
| `benefit_rule` | the rule `series` (catalog id, at most 60 characters, conventionally `<product_id>.<slug>`) | `rule` | a catalog `benefit_rule` object without `id`, `series`, `effective_from`, `effective_to` and `citations` (so it includes `product_id`), and optionally `more_quotes` | one `benefit_rule` per published fact: `id` = `<series>.v<fact id>`, `series` = entity id, dates from the fact |
| `lounge_programme` | `lounge_programmes.id` | `identity` (D108) | `{issuer_id, operator, name, label}`; `issuer_id` and `label` may be `null` | nothing by itself: the owner's yes makes the list `listed` |
| `lounge_listing` | as above | `listing` | `{name, place_text, location_code, terminal, kind, zone, city}`; `terminal` and `zone` (also `both`) may be `null`; `location_code` and `city` come from `places.json`, `null` while held | `lounges` and `programme_lounges` through the lounges stage |
| `card_programme` | `<product_id>:<programme_id>:<rule_series>` | `link` | `{rule_series, zones, except}`; `rule_series` is a `benefit_rule` series of that product, `zones` null and `except` (lounge ids) `[]` when the document is silent. A held one may have `rule_series` null and the printed `card` or `programme` | `card_programmes` through the lounges stage |

`identity` facts of issuers and cards are tier 2, so reconcile's step 5 sends each to review (`needs_review`, detail starting `identity`), and they wait on `/discovered` (3.5). A list's `identity` has the tier of its source and waits the same way, on `/lounges` (3.5). Reconcile and publish do not rely on the tier: an `identity` fact of any tier goes to review and publishes only with the owner's approval. One that repeats the published identity is `rejected` as `unchanged`. An identity fact is never superseded by a later reading of the same page that says the same; a page that later prints another name for the same card stages a new fact, which goes to review as a rename.

**reconcile.** Works on every `staging` fact without a review decision: this run's, and any left by an earlier run that stopped after extract. First, a fact of an earlier run whose document is no longer its source's `last_sha256` → `rejected`, `status_reason = 'document_superseded'` (not an `identity` fact: discover stages it once, when it mints the card, so it must reach the owner even if the listing page has changed since). Before that, two repairs of older rows:

- **Lounge ids.** Facts still in `staging`, `conflict` or `published` under the id used until 2026-12-25, `<programme_id>:<location_code>:<normalised name>`, get the id above, computed from their value. Only the key changes, so the ledger has no row for it. Ledger rows keep the id they were written with.
- **Refused before.** A staged `lounge_listing` or `card_programme` whose id the owner rejected in an earlier reading, with the same quote (case, spaces and a lounge's line number aside) and no approval since → `rejected`, `refused_before`. A published one whose row the owner refused is compared the same way: in other words it is no repetition, so it goes on (tier 1 publishes and the lounges stage opens `owner_review_disagrees`).
- **Settled conflicts.** An open `same_tier_disagrees` conflict of a tier 1 fact is resolved (`accept_new`, with a note) and the fact goes back to `staging`, to be decided again below, when the fact no longer disagrees with the fact the conflict names or with any other tier 1 fact of its key that is published or waiting. If the owner has decided any of those facts, it stays open.

Two facts **disagree** when they have the same entity and field, overlapping periods, and values that differ in more than wording. Wording is `title`, `reward_description`, `note`, `more_quotes` and the merchant codes of a `benefit_rule`, except the numbers in the first two when the rule has no `earn`, `quota` or `unlimited` (below), and `name`, `place_text`, `terminal` and `city` as spelled in a `lounge_listing` (its id holds the normalised form), and `mcc` and `mcc_quote` of a card's `not_earned`. The order of category and merchant lists does not matter either.

A rule with no `earn`, `quota` or `unlimited` (milestone reward, fee waiver, welcome benefit, insurance) states what it gives only in those two texts, and the app shows them. So the set of numbers in `title` and `reward_description` together is part of its value: "Rs 500 voucher" and "Rs 5,000 voucher" disagree. Numbers are normalised: digit grouping, k/thousand, lakh, million and crore, and the unit (rupees, US dollars, %, or none), so "Rs 1.5 lakh" equals "₹1,50,000".

Then for each fact, in id order:

0. `status_reason` carries a reason to hold the fact, `unknown_category: …` or one of the table above (extract) → `conflict`, kind `needs_review`, `detail` = that text, so the review page shows the printed words; when the citation is also unverified, kind `citation_not_found` with `detail` `quote not found in document; ` (or what is not printed) and that text. This comes before step 2, so such a fact never auto-publishes and is never rejected as unchanged (stripping a key can leave `eligible_categories` empty, which would mean all spend).
1. `citation_verified = false` → `conflict`, kind `citation_not_found`.
2. Equal value (jsonb `=`) and equal dates to the published fact covering that period → `rejected`, `status_reason = 'unchanged'`. Equal in all but wording: a tier 2 or 3 fact → `rejected`, `'wording_only'`, unless P has less authority; a tier 1 fact goes on and publishes, so the newest wording stands.
3. Another of these staging facts disagrees: same tier → both `conflict` (`same_tier_disagrees`); different tiers → the lower-authority one (higher tier number) becomes `conflict` (`lower_tier_disagrees`, `existing_fact_id` = the other). If they agree, a tier 2 or 3 fact already covered by a tier 1 fact, or repeated by a newer fact of its own tier with the same dates, is `rejected` (`'unchanged'` or `'wording_only'`).
   Then a `benefit_rule` whose series has nothing published, and which is or may be the same benefit (below) as an overlapping published rule or a tier 1 rule publishing tonight → `conflict`, kind `needs_review`, `status_reason = 'duplicate_benefit'`, `existing_fact_id` = the other, `detail` starting `duplicate_benefit:` or `possible_duplicate_benefit:`. A new version of a published series is held the same way only when it would put a second counted lounge series of its product and `benefit_type`, or `airport_lounge` beside the domestic or international one, in force (catalog rule 4).
4. Tier 1 → stays `staging` (auto-publishable, even when it changes a published value). Except a card's `not_earned` that leaves out a category or code of the published one, or of one publishing before it tonight, from a different source → `conflict`, kind `needs_review`, `existing_fact_id` = that one, `detail` `shorter_list: leaves out …` (D109).
5. Tier 2 or 3 → `conflict`, kind by comparison with the published fact P for that period: P has lower tier number → `lower_tier_disagrees`; higher → `higher_tier_disagrees`; same → `same_tier_disagrees`; no P → `needs_review`.

Every `conflict` gets one `conflicts` row (`status = 'open'`). After reconcile, `staging` means "publish tonight".

**Same benefit, two series.** The model names a rule's series, so one benefit can arrive under two ids, and the phone would count it twice. Two rules of different series are compared only when product and `benefit_type` are equal, or when one is `airport_lounge` and the other one of the two airport kinds (`scraper/reconcile/benefits.py`). *Scope* is the eligible categories and merchants together, empty meaning all spend; *numbers* are the `earn` object, or the gate's threshold and period; *name* is the set of slug words, singular, without generic ones such as "spend", "reward" and "benefit". *Equal value* means equal in everything but wording, as defined above: rate, cap, gate, period, quota, categories, merchants, exclusions, `upi_spend_counts`, `delivery`, `unlimited`, `quota_limit`, `spend_region` and the numbers in the text of a rule with no `earn`, `quota` or `unlimited`; for concierge, membership, insurance and uncounted movie and dining offers also the `reward_description`, which alone tells accident cover from lost-card cover. Two rules of which only one says "international", "overseas", "foreign", "forex" or "abroad" in its series or title are not equal either. Only equal value makes a duplicate, because a duplicate is taken out of the catalog.

Two ways of stating one thing are brought to one form before comparing. A `cashback` rule that earns points counts as its percentage when its own title or description states exactly that percentage with a point worth ₹1 ("1% CashBack", 1 point per ₹100); its cap in points is then rupees. An eligible list that together with the exclusions names every spend category counts as all spend. The stored value never changes. Published rules that are no benefit are not compared, so they never hold back or replace a real one.

| Case | Result |
|---|---|
| Both a counted lounge kind that catalog rule 4 allows once, or same name | duplicate when the value is equal, else possible |
| Both counted in another way (golf, spa…), or described | duplicate when the value is equal; else possible when from different documents (covers and memberships only when they also state the same numbers) |
| Both `earn`, equal value | duplicate |
| Both `earn`, scopes equal or sharing an item, and equal numbers or different documents | possible |
| Both gated, scopes equal or sharing an item, and the same threshold and period; or two `fee_waiver` rules from different documents | possible |
| Anything else: other scope, one limited and one for all spend, another milestone threshold, one document giving two rates | different benefits |

**publish.** Publishes (a) `staging` facts (after reconcile: tier 1, verified, no conflict) and (b) any `staging`/`conflict` fact with `review_decision = 'approved'`; sets facts with `review_decision = 'rejected'` to `rejected`. For each fact F against the published fact P for the same entity and field that overlaps F's period:

- No P → publish F; ledger `added`.
- P starts on the same date as F (both null counts) → P becomes `superseded` (`superseded_by = F`); ledger `corrected`.
- Otherwise, if F has no `effective_from`, set it to the run's night. If P starts before F, set `P.effective_to = F.effective_from`; if P starts after F and F is open-ended, set `F.effective_to = P.effective_from`. Ledger `changed`.
- If F would leave P split in two (F bounded inside P) → do not publish; open a `needs_review` conflict with detail `would_split_period`.

Last, published `benefit_rule` facts whose period is not over are compared with each other. Of two overlapping *duplicates* ("possible" ones are left), the one with more authority stays, then the lower fact id. The other leaves the catalog: `conflict`, `status_reason = 'duplicate_benefit'`, a `needs_review` conflict naming the one that stays, and a ledger row with `change_kind = 'withdrawn'`, `reason = 'duplicate_benefit'`, `old_value` = its value, `new_value` = JSON `null`. So the next snapshot is a new version without it. On the review page, `keep_existing` rejects it and `accept_new` publishes it again. A pair in which the owner approved either fact is never touched.

Ledger rows carry the night, run, old and new value, both fact ids, source, tier, citation and `reason` = `auto_publish_tier1` or `review_approved`.

Publishing a `card_product`/`identity` fact sets that card's `lifecycle` to `listed`, in the same transaction, unless it is `rejected`; this is the only way a discovered card becomes listed. Publishing it while `card_products.network` is NULL is refused: the fact goes back to review with a `needs_review` conflict, detail `network_unknown`.

Publishing a `lounge_programme`/`identity` fact, which takes the owner's approval, sets that list's `lifecycle` to `listed`. It is done first, so its approved listings and links publish the same night. **Of a found list** (one with an `identity` fact, or that another row names in `same_as`) a listing or link with no approval publishes only when its id is published already or the owner's list has it (a confirmed or fact-backed row): otherwise it stays `staging`, tier 1 too. Those of a `candidate` list stay as they are; those of a `rejected` one are `rejected` (`list_rejected`). An approved listing or link with an `x` for its list, place, card or rule names nothing a row could be made of: it goes back to review, detail `unresolved: …`.

**Target, not built yet (D108):** finding the documents of lounges and benefits, rooms that leave a list, and the lists of the seeds: [lounges-and-benefits.md](lounges-and-benefits.md) sections 5 and 7.

**lounges.** "Published tonight" here includes facts whose ledger row is in no snapshot yet, so a run that stopped before its snapshot is caught up. For each `lounge_listing` fact published tonight: compute `normalise_lounge_name(name)` (NFKD, drop non-ASCII marks, lowercase, `&` → `and`, every non-alphanumeric run → one space, strip); look up `lounge_aliases` by (programme, location code, terminal, normalised name), where an alias that is not `manual` counts only if its lounge is in the listing's zone, or, for a listing with no zone, if no lounge of the same name and terminal exists in the other zone; else match `lounges` by (kind, location code, terminal, zone, normalised name); one match → add alias (`normalised`); no match → if the listing has no `city`, or is an airport listing with no `zone`, open a `needs_review` conflict with detail `incomplete_listing` and skip it (the `lounges` table requires both, catalog rule 8); otherwise create the lounge (`location_name` = `city`, id `<location_code lower>-<terminal lower or "x">-<normalised name with "-">`, cut to 80 characters, with `-2`, `-3`… appended on collision) and an `exact` alias; several matches → `conflicts` row `lounge_match_ambiguous`. What matches a closed room with `same_as` is the room it names, in exceptions of a link too. A row a document gave and the owner refused blocks every other statement about it, of any period (`owner_review_disagrees`), once for each fact. Then upsert `programme_lounges` with the fact's dates. `card_programme` facts published tonight upsert `card_programmes`.

Every night the stage also counts the `card_programmes` rows the snapshot must leave out because no published rule of that product has their `rule_series` (`stats.lounges.unlinked_card_programmes`), and logs each as `lounges.card_programme_without_rule` with the card, programme and series. Usually the rule itself is waiting for review.

Owner decisions are never overridden silently. Before a link row is written for a fact, rows of the same link with an owner decision and `fact_id` NULL that overlap the fact's period are checked: exactly one, `confirmed`, with the same period (and, for a card programme, the same `rule_series`, `zones` and exceptions) → the fact attaches (`fact_id` set; dates and decision kept); otherwise (other period or series, a `rejected` row, several rows) → nothing is written and an `owner_review_disagrees` conflict opens with detail `<table>:<row id>; owner <decision> [from, to); fact says [from, to)[ rule_series …]`. A card has one link to a list for each rule series: a fact changes only the row of its own series (owner decisions are still compared for the card and list as a whole). The review page resolves it (3.5). When a fact that had attached to an owner-decided row is later superseded or rejected, the row returns to the owner (`fact_id` set back to NULL) instead of being deleted.

**snapshot.** Builds the document per catalog-schema.md from published facts and the entity tables, as of tonight, including future-dated facts with their dates. Skips (returns None) when a snapshot exists and no `change_ledger` row has `snapshot_version IS NULL` (two other causes for a build are below: seed-only changes, and rules that give nothing). New `version` = latest + 1. Serialises once to UTF-8 bytes, stores `content`, `size_bytes`, `sha256`, `schema_version`, `changelog` (the snapshot's own changelog array), `rollback_of` and `run_id`, then stamps the included ledger rows with the version. Ledger reasons map to changelog reasons: `auto_publish_tier1` → `source_changed` (or `new_source` for a source's first document), `review_approved` → `review_approved`, `corrected` and `withdrawn` rows → `correction`, `snapshot_rollback` → `rollback`, `owner_review` → `review_approved` with no `citation` and the summary followed by "Confirmed by owner review.", "Rejected in owner review." or "Owner review decision withdrawn." (an `owner_review` row on a card programme explains the link of the series in its value). Lounges and lists are not in the snapshot (D108): a ledger row about one starts no build, and is stamped with the newest version all the same, so the lounges stage can tell what it has handled. A latest snapshot that no longer fits `catalog.schema.json` starts a build.

Database rows to snapshot fields (the snapshot must pass catalog.schema.json and the cross-reference rules, or the build fails and nothing is stored):

- **Dates.** The database uses half-open ranges (`effective_to` = first day no longer covered); the snapshot uses inclusive ones. Render `effective_to − 1 day`, `null` stays `null`. A `NULL` `effective_from` renders as `2000-01-01` ("no known start"). This applies to rules and `card_programmes`.
- **Citations.** A fact's citation is `{source_id: sources.id as a decimal string, tier, url: sources.url, document_sha256, page (left out when null), quote, retrieved_at: the earliest source_fetches.fetched_at of that source and document}`. An issuer or product carries the deduplicated citations of the published facts about it and about what hangs off it (a product: its `fees` and `not_earned` facts, its rules, its `card_programme` facts; an issuer: its facts and its products' citations). A card programme carries its own fact's.
- **Owner-confirmed rows (D70).** A `card_programmes` row with `fact_id` NULL and `owner_decision = 'confirmed'` is cited by the citations of its rule series' rules in this snapshot (the evidence that the lounge benefit exists; the programme link itself rests on owner review, recorded in the ledger); with none it is left out. Unreviewed rows are left out, and rejected ones too, also when a fact states them.
- **Known by name only (P37).** A published `identity` fact is a citation like any other. So an issuer with one is in the snapshot with no product, and a `listed` card with one is in the snapshot with no `fees`, no rule and no card programme. Nothing marks such a card in the data: the phone derives it from the absence of rules (catalog-schema.md, Product).
- **Checked before it is stored.** The build runs the document through `catalog.schema.json` and the cross-reference rules. A test builds a snapshot holding an issuer with no product and a product with no rule, the fixture `fixtures/catalog/known-product-snapshot.json`, which the app's tests read. What the app accepts is checked when the pack is made, by the snapshot in `scraper/scraper/pack/released/` ([data-pack.md](data-pack.md) section 4).
- **What is left out.** An issuer, product or programme with no citation, and everything that refers to it; a card whose `lifecycle` is not `listed`, or whose `network` is NULL, whatever facts name it; a rule that is no benefit (next point); `senders` rows whose `status` is not `active` (`retired`, `unverified`) or whose issuer is left out; `card_programmes` rows with a `NULL` `rule_series`, or whose `rule_series` has no rule of that product in the snapshot (catalog rule 9); a link to a list whose `lifecycle` is not `listed`; a link a rule of its type may not have, such as an international one without `zones` (logged as `snapshot.card_programme_left_out`); a rule or link whose rendered range is empty.
- **Rules that give nothing (P43).** A published `benefit_rule` fact that is no benefit (catalog-schema.md 3, "What a rule must give") is left out, even if the owner approved it. The fact stays `published` and still cites its card, so the card stays in the snapshot. The removal is a changelog entry with reason `correction`, the fact's citation and the cause in the summary; each is logged as `snapshot.not_a_benefit` and `stats.snapshot.not_benefits` counts them. A latest snapshot that carries such a rule starts a build with no ledger row, unless it is a rollback, which holds as below.
- **Entity tables.** `issuers.short_name`, `card_products.short_name`, `.aliases`, `.co_brand`, `.digital_only`, `.upi_capable`, `.status` and `card_kind` (→ `kind`) map one to one; `card_programmes.zones` and `.except_lounges` (→ `except`) are left out when empty; a `card_product` / `forex_markup` fact gives `forex_markup_bp`; `senders.id` → `key`; `spend_categories` → `spend_categories`.
- **Changelog for identity.** A newly listed issuer or card is an `add` entry (`issuer` or `product`), reason `review_approved`, with the identity citation. An `owner_review` ledger row on a card (rename, network, discontinued) is an `update` entry, reason `review_approved`, no citation. No new `op`, `entity` or `reason` value is used.
- **Changelog entities.** Fact `issuer` → `issuer`, `card_product` → `product`, `benefit_rule` → `benefit_rule` (id = the rule id), `card_programme` → `card_programme` (id `<product_id>/<programme_id>/<rule_series>`).
- **Seed-only changes.** A build also runs when a row of `issuers`, `card_products`, `lounge_programmes`, `senders` or `spend_categories` has `updated_at` or `created_at` later than the latest snapshot's `created_at`. Such changes get changelog entries with reason `source_changed` and no `citation`. Rows that were never in a snapshot do not count: a card that is not `listed`, an `unverified` sender. A `retired` sender counts, since it may just have left. An `owner_review` ledger row on a sender (3.5) starts a build too and gives its entry the reason `review_approved`. So a night that only found candidates, or only recorded an unverified sender, builds nothing.

**rollback.** Reads version `to_version` (refused when it no longer fits `catalog.schema.json`), re-emits its data as version latest + 1 with `rollback_of = to_version` (header fields such as version and changelog rewritten per catalog-schema.md), stores, and writes a `snapshot_rollback` ledger row stamped with the new version. The next nightly build only runs when new ledger rows exist, so the rollback holds until facts change; fix or reject the bad facts in review before then.

**pack.** [data-pack.md](data-pack.md) section 5 is the contract. In one transaction under an advisory lock: the newest snapshot in canonical form, the templates, the lounges in force today with the lists they and the card links name (data-pack.md section 14; one whose code is not in `lounges/places.json`, or whose city is not that place's, is left out and logged as `pack.lounge_left_out`), the exchange rates (the committed ones, the newest pack's and those `scraper run` fetched just before), and the six other files of `PACK_DIR` are checked, compared with the newest pack, and stored with a signed manifest when a part or the key id changed. Then packs beyond the newest 30 are deleted, and the parts none of the rest names. A run whose pack fails is `failed`; phones keep the pack they have.

**Merchant category codes and `not_earned` (D106, D107).** [data-pack.md](data-pack.md) section 9 is the contract; in short:

- `benefit_rule.rule` has optional `mcc_include` and `mcc_exclude` (codes or ranges, as printed; left out when empty) and `mcc_quote` `{page, quote}`; `card_product.not_earned` has `mcc` and the same optional `mcc_quote`. `page` is left out when the model gives none; `mcc_quote` is dropped when the fact's own quote already has every code.
- **extract** (`scraper/extract/mcc.py`) keeps a code only as copied, and checks that it stands as four digits of its own (not an amount, a masked ending or part of a phone number; a range printed as a range) in the cited quote or in `mcc_quote`, which must be literal in the document too. If not, `status_reason` is `citation_not_found: MCC 6513 not in the quote` and the fact goes to review. It then maps codes to categories through `PACK_DIR/mcc.json`, in code: by a `main` code, or by a list that has every `core` code of a category (D109). `mcc_categories` on the value, `{category: [codes]}`, says which codes gave a category that no word did. A code the table cannot place joins the fact's unmapped terms (`unknown_category: excluded "MCC 9999"`), so it goes to review as an unknown category does. It is never dropped and never guessed. An item that is not a code at all ("30xx") is held the same way. Without `mcc.json`, or with an empty table, extract fails before any model call.
- **`not_earned`** is refused as invalid when it names nothing, or when every reward its quote speaks of is an extra one ("no accelerated points on rent"). Of two in one document for the same card and dates, one that says all the other says, and is cited, replaces it.
- **reconcile** treats the three code properties, `mcc` of `not_earned` and `mcc_categories` as wording: they alone never make two facts disagree. A conflict for a code in no quote names it in `detail`.
- **snapshot** writes the two lists only when non-empty, `not_earned` only when it names something, and `mcc_quote` as a second citation of the same document. Of a quote over 1,000 characters it cites the first 1,000, and further parts until every code is shown.
- `stats.extract` counts `codes` (on the facts staged) and `codes_held` (those the table could not place).

**headers (D111).** Looks at the access providers' list of SMS headers every night and keeps the data pack's two sender parts ([data-pack.md](data-pack.md) section 2) and the sender registry current. **Deterministic: no model.** The derivation is `scraper/scraper/headers/lists.py`, the same code `tools/sender-headers/gen.py` makes the committed files with. It runs before `snapshot`, so a bank's new header is in the same night's catalog.

1. **One HEAD request.** The site makes the PDF anew every day: the date in its name (`Content-Disposition`) changes though the list may not, it sends no ETag or `Last-Modified`, and it answers a Range request with the whole file (tried 25 December 2026). So the **size** decides. The size of the last *accepted* list: outcome `same_file`, no download, unless the name changed (or carries no date) and the bytes were last compared 7 days ago or more (`header_list.checked_on`). Another size: it is downloaded.
2. **Download** to a temporary directory: at most 120 MB (reading takes about four times the file, and the container has 1 GB), 10 minutes and half of the run's remaining time; not started with less than 10 minutes left. The same SHA-256 as the last accepted list: `same_bytes`, not read. The directory is deleted before anything is stored, whatever happens; the list is never stored and no message quotes it (it names people).
3. **Read** a page at a time (about 45 seconds on one core; 311 MB at the peak in the production container, with the 76 MB file in its `/tmp`) and derive the two parts. Issuer names and the senders to respect come from the database. A header the owner retired, or gave to another issuer, is not shipped as the first one's; an active sender is never in `sender_headers`.
4. **Refuse** the whole list, keeping everything as it is, when: the PDF is no PDF, has no end, or has another layout (titles, serial numbers); its date is before the one in use or after tomorrow; more than 1% of its rows have no valid header; its row count, the banks' headers, the known banks' headers still in it, or the other businesses' headers are more than `HEADER_LIST_TOLERANCE_PCT` from the last; a bank that had headers has none (its registered name changed: `aliases.json`); one bank would lose more than a quarter of its headers, and more than one; more than 1% of the headers in `sender_headers` are still registered and would leave it; or a part breaks a rule of data-pack.md 2. The reason names everything found. The first list is measured against the committed parts, which have no row count. A business header registered as promotional only is in neither part and refuses nothing.
5. **Compare.** A part whose content is the same but for the list's date keeps its bytes, date included, so a list made anew every day makes no new pack. Outcome `unchanged` or `updated`.
6. **Store** in one transaction: the one row of `header_list`, and every header of an issuer that `senders` lacks, as seed `0313` does (`transactional`, `active`, "(DLT header list)"). **Insert only:** a row that exists is never changed, whatever its issuer, kind or status. `not_the_issuers` of `aliases.json` is respected.

- **Never fails the night.** A refusal (`refused`) or a site that does not answer (`failed`) is a result with a `reason`, in `stats.headers`, in the log and on `/runs`; the run is not `partial` for it, because the catalog is as current as ever. A refused list is looked at again the next night.
- **The owner accepts a refused list:** `scraper headers --accept` takes the list the site has now although its date, counts, banks or classes say otherwise; `reason` is then "accepted by hand: ..." and that list is the measure from then on. A broken file, another layout, malformed rows or a broken part rule cannot be accepted. `scraper pack` afterwards brings it to phones the same day. Until then the list is downloaded again each night, once.
- **Rules or aliases changed by a deploy** (`header_list.inputs_sha256`): the list is read again even when it is the same, and the comparisons with the last parts, but not the rows, are skipped. Also read again: when the registry has another name for an issuer in the parts, or the owner has retired or assigned a sender against them.
- **Which parts are in force** (`parts_in_force`): the row's, unless the committed ones come from a newer list, or from one of the same date with the rules or aliases changed since. So a correction deployed today counts at once. Stored parts that this release refuses give way to the committed ones, so they never stop a pack.
- Its requests are outside `FETCH_MAX_REQUESTS`: one a night, or two.

### 4.5 Who signs

The scraper signs the manifest of a data pack, and nothing else, with `SNAPSHOT_SIGNING_KEY` ([data-pack.md](data-pack.md) sections 3 and 5); only the scraper container receives that key. The API holds only `SNAPSHOT_PUBLIC_KEY` and `SNAPSHOT_KEY_ID`, verifies before serving, and serves the stored bytes unchanged. The app verifies with the public key it ships for that `key_id`.

## 5. Table ownership summary

| Table | Written by | Read by |
|---|---|---|
| `issuers`, `spend_categories` | seeds | scraper, api review |
| `lounge_programmes` | seeds; extract (a found list, `candidate`); publish (`listed`); api review (names, a found list rejected or the same as another) | scraper, api review |
| `card_products` | seeds (the nine hand-seeded cards, closed); discover (inserts `candidate` rows, one per network, fills a candidate's network or URL); publish (`lifecycle` → `listed`); api review (name, aliases, network, `lifecycle` → `rejected`, `status`) | scraper, api review |
| `sources` | seeds (index sources and the closed hand-typed list); discover (inserts `origin = 'discovered'`, `discovered_text_sha256`); fetch (`last_*`, `consecutive_errors`, `next_fetch_after`, `fetch_state`, `active`, `fetch_step`, `cheaper_tried_at`); discover also `discover_failures`, `discover_after`; extract (`priority`); fetch inserts `role = 'sitemap'` and discover turns those into a card's `product` source or off | scraper, api review |
| `issuer_sitemaps` | seeds (`rules`); fetch (the rest) | fetch, discover |
| `header_list` | headers | headers, pack |
| `senders` | seeds; headers (inserts banks' new headers); api templating (inserts `unverified` rows, deletes the oldest unused ones at the limit); api review (assign, retire, restore) | headers, snapshot, api templating, api review |
| `raw_documents`, `source_fetches` | fetch | extract, snapshot, review |
| `raw_document_pages` | extract, discover | discover, review |
| `document_extractions` | extract | extract |
| `pipeline_runs` | core.runs; fetch (`scrapingbee_credits`) | all stages, review |
| `extracted_facts` | extract, discover (`identity` facts), reconcile, publish; review sets `review_*` only | reconcile, publish, lounges, snapshot, review |
| `conflicts` | reconcile, publish, lounges, discover (`not_listed`, `possible_duplicate_product`); review resolves; reconcile and extract also resolve ones that no longer apply (4.4) | review, publish |
| `change_ledger` | publish, rollback, api review (`owner_review` rows only: seeded rows, discovered cards and senders); snapshot stamps `snapshot_version` | lounges, snapshot, review |
| `lounges`, `lounge_aliases`, `programme_lounges`, `card_programmes` | lounges stage; seeds (seeded lounges, aliases and memberships); review adds manual aliases, sets owner decisions on rows, renames a room, closes one that is another (`same_as`, moving its aliases and rows), inserts owner-confirmed `card_programmes` rows and applies a fact accepted in an `owner_review_disagrees` conflict | snapshot, review |
| `seed_documents` | seeds (`0210_lounge_seed_documents.sql`) | snapshot, review |
| `catalog_snapshots` | snapshot, rollback (insert only; rows immutable) | pack, api review |
| `packs`, `pack_contents`, `pack_parts` | pack | pack, api pack, api `/status` |
| `sms_templates` | seeds (`origin = 'curated'`), api templating (insert), api review (status, senders) | api templates, pack |
| `template_generation_requests` | api templating | api templating, review |
| `schema_migrations` | api platform migration runner | scraper `require_schema` |

## 6. Database invariants worth knowing

- Catalog ids match `^[a-z0-9][a-z0-9._-]{0,79}$` (catalog.schema.json `id`). Sources have bigint ids; the snapshot renders them as decimal strings.
- Date ranges in the database are half-open (`effective_to` exclusive); the snapshot's are inclusive (section 4.4, snapshot).
- Every issuer and card product has a `short_name`, every lounge a `city`, every airport lounge a `zone` and no railway lounge one (NOT NULL and CHECK constraints). Sender ids match `^[A-Z0-9]{2,20}$`, as in both JSON schemas.
- `extracted_facts`: at most one `published` fact per (entity_type, entity_id, field) on any day (exclusion constraint over `daterange(effective_from, effective_to, '[)')`). Published requires `citation_verified` or a review approval. Facts, raw documents, templates and snapshots are never deleted (packs are: the newest 30 stay); the ledger is append-only apart from stamping `snapshot_version` once.
- `lounges`: unique by kind, location code, terminal, zone and normalised name (0005 added the zone).
- `sms_templates.version` is assigned by trigger on insert and on any change to `senders`, `priority`, `status` or `description`; callers never set it. Versions strictly increase and may have gaps. Immutable template properties cannot be updated (trigger), and every entry of `senders` must exist in `senders` (trigger).
- `change_ledger` rows with `reason = 'owner_review'` have `change_kind` `owner_confirmed`, `owner_rejected` or `owner_cleared` and no fact, source, tier or citation; every other non-rollback row has all of them (0003). `change_kind = 'withdrawn'` goes with `reason` `duplicate_benefit` (0005) or `left_list` (0011) and only with them. `programme_lounges` and `card_programmes` carry `owner_decision`, `owner_decided_at` and `owner_decided_by = 'owner-review'` together or not at all.
- `catalog_snapshots` rows are immutable and each insert must have a higher version than every existing row; `size_bytes` and `sha256` are checked against `content`.
- `template_generation_requests.scrubbed_text` cannot contain a run of 4+ digits, and `scrubbed_sha256` must equal its hash.
- **`0006_discovery.sql` (P37), additive.** `issuers`: `issuer_type` (`public`, `private`, `foreign`, `small_finance`, `payments`, `nbfc`, `cooperative`, `rrb`; NULL for rows the registry has not reached), `domains text[] NOT NULL DEFAULT '{}'` (lower-case host names), `size_rank smallint NOT NULL DEFAULT 0` (0 to 9). `card_products`: `lifecycle text NOT NULL DEFAULT 'listed'` (`candidate`, `listed`, `rejected`), so every existing row behaves as before; `product_url` (NULL or `^https?://`); `network` becomes nullable with CHECK `network IS NOT NULL OR lifecycle <> 'listed'`. `sources`: `role text NOT NULL DEFAULT 'document'` (`document`, `index`, `product`), `origin text NOT NULL DEFAULT 'seed'` (`seed`, `discovered`), `discovered_from bigint REFERENCES sources(id)`, `priority integer NOT NULL DEFAULT 0`, `consecutive_errors smallint NOT NULL DEFAULT 0`, `next_fetch_after timestamptz`, `fetch_state text NOT NULL DEFAULT 'ok'` (`ok`, `disallowed`, `blocked`, `needs_render`), `discovered_text_sha256`, `discover_failures smallint NOT NULL DEFAULT 0`, `discover_after timestamptz`. `change_ledger`: `owner_review` rows may also have `entity_type` `card_product` or `sender`. No conflict kind is added: `not_listed`, `network_unknown` and `possible_duplicate_product` are details of `needs_review`.
- **`0007_unverified_senders.sql` (P38), additive.** `senders.status` gains `unverified`; `senders.issuer_id` becomes nullable with CHECK `issuer_id IS NOT NULL OR status IN ('unverified', 'retired')`, so a header that is no bank's can be retired without an issuer; an `active` sender always has one. The trigger that requires every template sender to exist in `senders` is unchanged, and an unverified row satisfies it.
- Seeds added with them, as new files because applied seed files never run again: `0310_issuer_registry.sql` (issuers not yet present, `ON CONFLICT DO NOTHING`; `issuer_type`, `domains`, `size_rank` and a missing `website` filled for those that are; the index sources) and `0311_blocked_sources_inactive.sql` (the hand-typed sources recorded as blocked become `active = false`, `fetch_state = 'blocked'`, except one this database has a document of). `0312_moved_source_urls.sql` gives a seeded source whose document moved to another host its new URL on the same row (the DreamFolks railway list, which now redirects from `.in` to `.com`: a redirect fetch refuses for a source without an issuer); it changes nothing when the old row is absent or the new URL exists. The first two sort after `0300`, which creates 26 of the issuer rows. `0313_header_list_senders.sql` (D102) adds the headers the access providers' header list (as on 25 December 2026) registers to 56 of the registry's issuers, matched by legal name through a reviewed alias table (which also names 9 headers left out because the bank holds them for another company): 1,415 headers, 1,372 of them new rows, `kind` `transactional`, `status` `active`, `display_name` ending "(DLT header list)". It inserts only: a `senders` row that exists (seeded earlier, assigned or retired by the owner, or recorded `unverified` by template generation) is never changed. The key is the header, so a later job that refreshes the list can run the same insert with more rows. The next nightly `snapshot` carries the new rows as a seed-only change. `0314_index_sources_update.sql` brings a database that applied `0310` earlier to the registry's index sources: a moved page keeps its row under the new URL, missing pages are inserted, and one seeded inactive is turned on when its address has since been established, only while its description still carries `0310`'s "[not fetched on" mark and it was never fetched (a source switched off or blocked later stays off). `require_schema` asks for `0009_pack` and `0010_stepped_fetch`: `0010` reached production first, so neither proves the other.
- **`0008_sitemaps.sql` (P47), additive.** `sources.role` gains `sitemap` and `sources.sitemap_url` (`^https?://`) is added; a `sitemap` row has a `sitemap_url` and an issuer, no card, and `origin = 'discovered'` (CHECK). `issuer_sitemaps`, one row per issuer: `rules jsonb` (`include` `[{path, kind}]`, `exclude`, `sitemaps`, `off`), `walked_at`, `next_walk_after`, `result` (`ok`, `truncated`, `none`, `failed: …`), `files`, `urls`, `card_pages`. Seed `0315_issuer_sitemap_rules.sql` writes `rules` only, and only where they differ.
- **`0009_pack.sql` (D105).** `pack_parts` (`sha256` checked against `content`), `packs`, `pack_contents`: data-pack.md section 5. `catalog_snapshots.signature` and `key_id` become nullable, and nothing writes them any more; they stay so that a rolled-back release still runs on this schema.
- **`0010_stepped_fetch.sql` (P64), additive.** `sources.fetch_step` (`direct` by default) and `cheaper_tried_at`; `source_fetches.fetch_step` (NULL when nothing was requested, `held` when the host was left alone); `pipeline_runs.scrapingbee_credits`. Step names have a format CHECK only, so a new step needs no migration. The scraper needs it (`REQUIRED_MIGRATIONS`, which names every migration it relies on, because they may land out of order).
- **`0011_reset_confirmed_cards.sql` (P63), data only.** Every discovered card confirmed before P63 waits again: its confirmed `identity` facts go back to `staging` (`conflict` when one is open) with no decision and no dates, a `listed` card is a `candidate`, and each card gets one `owner_cleared` ledger row. The nine cards typed into seed `0120` are named in the file and left alone; banks, rejected cards and the facts on fees and benefits are untouched. The next snapshot leaves the reset cards out until they are confirmed again. Nothing on an empty database. The scraper needs it too, so that it never publishes on the old confirmations.
- **`0012_header_list.sql` (D111), additive.** `header_list`: at most one row (`id boolean` CHECK), the newest accepted list's file name, size, SHA-256, date and row count, the night its bytes were last compared (`checked_on`), what else its parts were made with (`inputs_sha256`), and the two parts as bytes. The scraper needs it.
- **`0013_lounge_lists.sql` (D108).** `lounges.zone` also `both`. `lounge_programmes`: `issuer_id`, `label`, `aliases text[]`, `lifecycle` (`candidate`, `listed`, `rejected`; `listed` by default). `programme_lounges.missing_since`. `card_programmes`: `zones text[]` (NULL, or a non-empty ascending set of `abroad`, `domestic`, `international`) and `except_lounges text[]`; its no-overlap constraint also takes `rule_series`. Published and staged `card_programme` / `rule_series` facts become `link` facts (new id, field and value; the ledger keeps the old ones). `change_ledger.reason` gains `left_list`. The scraper needs it.
- **`0014_same_lounge.sql` (P86).** `lounge_programmes.same_as` (only on a `rejected` list) and `lounges.same_as` (only on a `closed` room): what the owner said they are. The scraper needs it.
- **D100 needs no migration and no seed.** `sources.fetch_state = 'disallowed'` is written only by a fetch run with `FETCH_OBEY_ROBOTS=true`; a run with the default sets such rows back to `ok` and `active` (4.4, fetch).
