# Decisions

Last updated: 2026-12-25

The single place for what is settled and what is not. Move an item between sections when its status changes, and date it. Numbers are stable: a reversed decision keeps its number and moves to "Reversed".

## Decided by the user

All dated 2026-12-23 unless a row says otherwise.

### Scope

| # | Decision |
|---|---|
| D1 | Personal use, one user. May be open-sourced later. |
| D2 | Android only. |
| D3 | Scope covers credit cards, debit cards and UPI. Spend tracking and billing date estimation come from SMS. |
| D4 | UPI spend is tracked through the same SMS pipeline and templates. |
| D29 | Balances are tracked locally for cards and bank accounts, from balance SMS and the transaction ledger, using templates. |
| D37 | Balances cover as many accounts as can be detected from SMS. Accounts are discovered the same way cards are. |
| D73 | The app is called CardMaxxing, package `dev.thecodepapaya.cardmaxxing` (2026-12-23). Refined by D81: the server-side names follow. |
| D81 | Owner, 2026-12-23, refines D73. The server side is renamed to CardMaxxing too: Go modules `thecodepapaya.dev/cardmaxxing/...` (api, tools, seed checkers), images and network alias `cardmaxxing-api` / `cardmaxxing-scraper`, Compose project `cardmaxxing` (volume `cardmaxxing_pgdata`), systemd `cardmaxxing-nightly`, VM path `/opt/cardmaxxing`, User-Agent `cardmaxxing-scraper/1.0`, review page and OpenAPI titles. Unchanged: the repo folder `cc_compare`, database, table and column names, applied migrations, wire-format fields, snapshot key ids, and the test signing key's derivation string (`docs/specs/fixtures/catalog/test-signing-key.json`, renaming it would change the key). 2026-12-24: the repo folder has since been renamed to `cardmaxxing`, so it is no longer among the unchanged. |
| D85 | Owner, 2026-12-24: "add common categories for reward maximization like phone recharge, groceries, rent payment, bill/medicine/insurance/education/govt payments etc and others". Nine spend categories join the 14: `telecom` (Recharge and telecom), `healthcare` (Healthcare), `transport` (Cabs and transit), `apparel` (Clothing), `electronics`, `gift_cards` (Gift cards), `gaming` (Online gaming), `donations`, `investments`. `telecom` (prepaid recharge, postpaid mobile, DTH, broadband) is carved out of `utilities`, which keeps electricity, gas, water and similar; `transport` is cabs, metro, bus, FASTag/tolls and parking, while flights, hotels and rail stay `travel`; `pharmacy` stays medicines and `healthcare` is hospitals, clinics and diagnostics; `government` keeps taxes and fees. A seeded rule names `telecom` only where its terms put telecom under utility: ICICI Amazon Pay (Utility MCC list includes 4812 to 4815, 4899) and Axis My Zone ("Utility & Telecom") exclude it; HDFC UPI RuPay's utility rate is MCC 4900 only, so it stays `utilities`; ICICI Coral's page does not define utility, so it is unchanged. The new keys are seeded in a new file, `0101_catalog_spend_categories_d85.sql`, because the API applies each seed file once. Where: `docs/specs/catalog-schema.md` (Spend category), `db/seeds/catalog/catalog_seed.json` (`added_by`), `db/seeds/catalog/seedtool.py` (`CATEGORY_FILES`), `scraper/scraper/extract/prompt.py`; the phone side in `app/core-merchant`. |
| D86 | Owner, 2026-12-24, about a rule that excluded telecom because the card's terms say "Utility & Telecom": "yes we follow the catgories from the source pdf of cards, better to derive categoried from it directly". Principle: the issuer's own documents are the authority for spend categories. A rule lists a category only where its cited source names or defines it, mapped by the document's own wording and MCC list when it gives one; the source's definition goes on the rule as citations and a note (no schema change). An audit of every seeded rule against its cited documents (2026-12-24) added two keys the documents treat apart from their parent: `tax` (Tax payments), carved out of `government` (Amazon Pay ICICI excludes "Tax-related payments", MCC 9311/9313, but not its Government MCCs), and `tolls` (Tolls and FASTag), carved out of `transport` (Axis excludes "Bridge Fees, Road Fees and Tolls"; HDFC Millennia Debit's exclusion list has MCC 4784 but not cabs). Rules changed to follow their sources: HDFC Millennia Credit and UPI RuPay exclude `gaming` (MITC: online skill-based gaming earns nothing) and `tax`; UPI RuPay's four rates and Millennia's 5% exclude `gift_cards` (MCC 6540); Millennia Debit excludes `investments` (6211) and `tolls` (4784); Amazon Pay's other-spends excludes `tax` instead of `government`, and its Amazon.in rates carry the card-wide exclusions; Coral's utility rate covers `telecom`, `government` and `tax` (ICICI MITC Utility MCCs, and government counted as utility since 5 Feb 2024) and its retail rate excludes those plus rent, wallet and fuel; Axis My Zone's milestone excludes `gift_cards` and `tax`; ixigo AU excludes `tax`. "Govt related" wording with no MCC list (HDFC, Axis) is read as covering tax too. No key for terms that are not purchases (EMI, cash advance, card repayments, fees, international spend) or that the phone cannot tell from a merchant name (education paid through third-party apps), or that no seeded card's rule uses (ICICI "Property Management", HDFC debit "Business Services"). All 23 earlier keys stay; of the D85 nine, `apparel`, `donations`, `electronics` and `healthcare` are named by no seeded source and stay for the phone's spend view. The nightly scraper no longer drops a document term with no key: it keeps it on the fact and reconcile opens a `needs_review` conflict with detail `unknown_category: ...` for the owner. Where: `docs/specs/catalog-schema.md` (Spend category), `db/seeds/catalog/catalog_seed.json` (`added_by: D86`, file `0102_catalog_spend_categories_d86.sql`), `scraper/scraper/extract/` and `reconcile/`, server-interfaces.md 4.4, `app/core-merchant`. |

### Server side

| # | Decision |
|---|---|
| D5 | Monorepo. Go API (a single service), Python scraping microservice run by nightly cron, Postgres, Docker Compose. |
| D6 | Hosted on an Oracle Cloud free-tier VM. |
| D7 | Sources are tiered by authority. Issuer PDFs are tier 1. |
| D8 | Lounge lists from all card providers are merged into one lounge database. |
| D9 | Fetch stores raw documents by content hash and skips unchanged ones. |
| D10 | Extraction uses an LLM and every fact carries a citation. |
| D11 | Tier-1 changes publish automatically. Only conflicts wait for review. |
| D12 | A ledger records what changed, on which night, and why. |
| D13 | Review happens on an internal page. It runs on the VM under Docker Compose. Refined by D74: it is served through Nginx Proxy Manager on its own hostname, behind HTTP Basic auth. |
| D14 | The catalog is published as a versioned, signed snapshot with a changelog. Card rules and lounge lists are separate datasets. |
| D30 | The Go API serves the catalog to the phone, backs the review page and ledger, owns database migrations, and generates SMS templates on request (D32). |
| D31 | All server-side LLM calls go through OpenRouter, not a provider directly. The model is OpenAI's latest Luna tier, `gpt-6-luna` as of 2026-12-23. The scraper and backend templating use the same model and key. |
| D38 | An auto-published fact must pass the citation check: its quoted text has to appear literally in the source document. Any snapshot version can be rolled back. |
| D39 | Repo layout: `app/` (Kotlin), `api/` (Go), `scraper/` (Python), `db/` (migrations), `deploy/` (Compose), `docs/`. |
| D40 | Nightly Postgres dump to Oracle object storage. |

D38 to D40 were accepted on trust ("haven't checked but assuming correct"), so they are fair to revisit.

### Phone side

| # | Decision |
|---|---|
| D25 | Pure Kotlin with Jetpack Compose. This replaces the earlier Flutter plan. |
| D15 | SMS processing is local first. Use the on-device LLM where the phone has one. |
| D17 | Phones without an on-device LLM must still work. The reference phone is a Pixel 10. |
| D18 | Only messages from known senders are processed. This needs a sender database or a rule. |
| D19 | Parsing order: templates, on-device LLM, backend templating, review queue. |
| D32 | Backend templating: when no template matches and the on-device LLM cannot help, the app sends a scrubbed SMS to the Go API. The backend returns a template and the app parses with it locally. |
| D41 | Scrubbing runs on the phone before anything is sent. It replaces amounts, card and account digits, reference numbers, dates, balances, names, UPI IDs and merchant names with placeholders. |
| D42 | The user can preview the scrubbed text before it is sent. |
| D43 | A returned template is tested on the phone against the original SMS before it is trusted. A failure sends the SMS to the review queue. |
| D44 | Templates generated this way become candidates for the shared catalog. |
| D49 | SMS templates are stored in the server database. The app downloads them on first launch, and a once-a-day WorkManager job checks for newer ones. |
| D50 | Several templates can be live for the same card or sender at once. An older template is not discarded when a newer one appears; it is retired only after six months without a match. |
| D51 | Scrubbing and likely-event detection start as rules, but sit behind interfaces so a small on-device model (TensorFlow Lite / LiteRT or similar) can replace or assist them later. |
| D52 | Templates are their own versioned dataset, separate from the card-rules snapshot. The app sends its current version and gets only newer templates back. |
| D53 | The daily WorkManager job also checks for a newer catalog snapshot. |
| D54 | When new templates arrive, the app re-runs them over stored messages that are unparsed or in the review queue. |
| D55 | A template written for one phone goes back to that phone straight away, but reaches other phones only after review. |
| D45 | The templating endpoint gets a rate limit and an app token before the project is opened to others. |
| D20 | An LLM-extracted amount or card number is accepted only if it appears literally in the SMS. |
| D21 | Raw SMS is kept, encrypted, with the parser version, so history can be re-parsed. |
| D33 | The app database is encrypted with SQLCipher, the key is held in the Android Keystore, and Android auto-backup is off. |
| D22 | The LLM runs both when an SMS arrives and as a background batch, and only on messages detected as one of the event types. |
| D34 | Likely-event detection starts with sender and keyword rules. A small classification model shipped with the app is added only if the rules misfire. |
| D35 | The payment rail (card swipe, UPI) is modelled separately from the funding source (credit card, bank account). UPI events are deduplicated by UPI reference number. |
| D46 | A balance is an anchor plus a running total: the last balance seen in an SMS, adjusted by ledger events since. The app shows when it was last observed and whether the figure is observed or estimated. |
| D47 | When a new balance SMS disagrees with the running total, the app quietly re-anchors to the new figure. It does not alert the user. |
| D23 | Billing-cycle confidence is internal. It appears only in settings or advanced settings, not prominently. Narrowed by P15 (proposed): in debug builds only. |
| D24 | Benefits engine: a deterministic pure function, no LLM, every result explained, usage from voucher SMS or a manual log. |
| D74 | User, 2026-12-23. No Caddy. The VM already runs Nginx Proxy Manager (in Docker) behind Cloudflare, which owns TLS, certificates and ports 80/443. The api joins NPM's Docker network and publishes no host port. Reaching the VM's host port instead was dropped, because NPM runs in Docker. The review page may be proxied for simplicity ("let the page be accessible for now"), so the API requires HTTP Basic auth whenever its review listener is not loopback, rate-limits failed logins, and answers only to `REVIEW_ALLOWED_HOSTS`. This reverses the earlier loopback-only, SSH-tunnel rule for the review page. Stronger options (NPM Access List, Cloudflare Access) are optional. Where: `deploy/docker-compose.yml`, `deploy/README.md`, `api/internal/review/auth.go`, server-interfaces.md 3.5 and 3.6. |
| D82 | Owner, 2026-12-23, refines D74: "keep a default password in code committed". The review page keeps HTTP Basic auth, with a committed default login `owner` / `cardmaxxing-review-default` (`deploy/scripts/lib.sh`). `init-secrets.sh` writes it to `deploy/secrets/review_password` unless `REVIEW_PASSWORD` is given; replacing the file or setting `REVIEW_USER` overrides it. The API keeps its guard (no password, no non-loopback listener; at least 16 characters). The default is public once the repo is, so it should be changed before the repo is opened. Refined by P27 (proposed): the repo is public now, and the password is generated. Where: `deploy/scripts/init-secrets.sh`, `deploy/README.md` "Review page login", `deploy/scripts/smoke.sh`. |
| D77 | User asked for a production-ready deployment, 2026-12-23. Backups are in: nightly `pg_dump -Fc` with a check, rotation (counts in `deploy/.env.example`) and a tested restore (`restore.sh verify` compares row counts). Reverses D26. Refined by D83: no off-VM copy. Where: `deploy/scripts/backup.sh`, `deploy/scripts/restore.sh`. |
| D83 | Owner, 2026-12-23, refines D77: skip an off-VM backup target for now. Local dumps, rotation and restore stay; the Oracle Object Storage upload step was removed from `backup.sh` and `.env.example` (it is in git history), and the runbook marks the off-VM copy "not set up, owner skipped on 2026-12-23". Dumps sit on the VM's disk only. Where: `deploy/scripts/backup.sh`, `deploy/README.md`. |
| D68 | The phone's last check before upload and the server's check of scrubbed text share one rule definition, so they cannot drift: one data file (`docs/specs/scrub-check/scrub-check.json`) that both load, with shared conformance fixtures. Asked for on 2026-12-23 after the phone's hand-written copy was found to be weaker than the server's. See `docs/specs/scrub-check.md`. |
| D58 | The whole UI must be very highly polished, performant, slick and clean. Design language and component rules live in `docs/specs/ui-design.md`. Refined by D90 and D91. |
| D72 | Refines D58 (user, 2026-12-23). Dark theme by default, with a Dark / Light / Follow system choice in Settings (stored on the phone, applied before the first frame). The UI is slick, clean and smooth, with CRED as the reference for quality and feel only (nothing copied: no name, artwork, palette or NeoPOP buttons): near-black canvas with tonal surfaces, bundled Manrope and Inter (SIL OFL) with tabular figures, one accent, and spring-based motion with haptics as a first-class part of the design system, checked through screenshot filmstrips. Card glyphs become jewel-tone faces lit from the top-left (refines D71's flat colour; still seeded by the instrument id). | `docs/specs/ui-design.md` sections 1 to 7 and 10, `theme/`, `ui/design/MotionPrimitives.kt`, `shell/AppShell.kt` |
| D90 | Owner, 2026-12-24, after using the app: "it looks like you are trying to explain the app to a user as if the user is an engineer", "that's neither good ui nor an enjoyable app". The UI speaks to an ordinary cardholder, not an engineer, and has to be good and enjoyable to use. Refines D58. How agents acted on it is P11 to P17. Where: `docs/specs/ui-design.md` "Voice and wording". |
| D91 | Owner, 2026-12-24: "the ux and ui nitty gritties are also not taken care of. i see inksplash being different from tap splash in bottom app bar and more issuse like this". Interaction details must be right and consistent across the app. Refines D58. The rules are in `docs/specs/ui-design.md` section 7.4. |

### How we work

| # | Decision |
|---|---|
| D27 | Sonnet or Opus subagents do implementation, in parallel where possible. Chat replies use short numbered points. |
| D28 | Conclusions from brainstorming go in `docs/notes/`. |
| D36 | Documentation and the notes are kept up to date with every change. |
| D48 | The system design is kept as a Mermaid diagram in [system-design.md](system-design.md). |
| D56 | Implementation is done by many parallel subagents, each reviewed by an Opus review agent as it finishes. The main session orchestrates and is the final gate for checks and adherence to these decisions. |
| D57 | After the build finishes: a further pass adds tests where coverage is thin, and GitHub Actions automation is added for continuous integration (build, lint and test each component) and delivery (build images, deploy). |
| D88 | VS Code starts the app, the backend API and the scraper container together, and one switch in code selects the local API or production (2026-12-24). How it works is P8 and P9. |
| D89 | The owner asked: "the project should build with the latest toolchains installed on this machine, migrate" (2026-12-24). Read as: the machine's own tools, not a project-local copy. The versions (JDK 25, build-tools 36.1.0) are an agent's choice, P10. |
| D92 | Owner, 2026-12-24: "setup the signing key and all and put a password and all in the key properties for the app". Release builds of the app are signed with their own key, configured in `app/key.properties`. The key and the password stay out of git. How it is set up is P23. |

### Release and production

All owner decisions of 2026-12-24.

| # | Decision |
|---|---|
| D93 | Build and deploy are automatic, with images on GitHub Packages. The VM is the single production target: no staging, no separate environments. How the VM gets them is P25. |
| D94 | The app is published as a GitHub release: an APK per CPU type, a universal APK and an app bundle. The signing secrets for that build are kept in GitHub. Where: `.github/workflows/app-release.yml`, `app/README.md`. |
| D95 | The production hostname is `cardmaxxing.thecodepapaya.dev`, a Cloudflare-proxied record the owner created. |
| D96 | On the VM's Nginx Proxy Manager, this project may only add one proxy-host entry for this app. Nothing else there may be touched. |
| D97 | Apply the version bumps Dependabot asks for. Done: Postgres 19.0, Python 3.15, uiautomator 2.4.1, psycopg 3.3.10 floor. |
| D98 | Finished work is committed straight to `main`, history linear, no branches. |

## Decided during implementation

Settled in the code and specs on 2026-12-23 while building, each checked against the code. They refine decisions above; the user has not reviewed them one by one, so they are fair to revisit.

| # | Decision | Where |
|---|---|---|
| D59 | Refines D9. A raw document is stored under the sha256 of its exact bytes, so every citation points at exact bytes. For HTML sources a second hash of the normalised main text (`sources.last_text_sha256`) decides whether a fetch counts as new; it is used for nothing else. PDFs are judged by their byte hash. | `db/migrations/0002_sources_text_hash.sql`, `scraper/scraper/fetch/stage.py` |
| D60 | Seed layout: the SQL that gets loaded is generated into the top level of `db/seeds/` by `build.py`; hand-edited inputs live in subdirectories. One loader (`db/seeds/load.sh`), and loading twice changes nothing. The API applies each top-level file once at start-up. | `db/seeds/README.md` |
| D61 | The catalog public keys are a build-time input to the app (Gradle property `ccCatalogKeys`, env `CC_CATALOG_KEYS`). Debug builds default to the published test key; a release build fails without a real key and refuses the test key at run time. Two keys can ship at once for rotation. | `app/README.md`, `app/app/build.gradle.kts`, `net/CatalogKeys.kt` |
| D62 | A card programme whose rule series has no published rule of that product in the snapshot is left out of the snapshot (catalog rule 9). Unverified rules never reach the phone through a programme. | `server-interfaces.md` 4.4, `scraper/scraper/publish/snapshot.py` |
| D63 | Rate limiting keys on the client address. Refined 2026-12-23 for Cloudflare → NPM → api: with `CLIENT_IP_HEADER` set (production: `CF-Connecting-IP`), a private or loopback peer's single valid header IP is the client. Otherwise a private or loopback peer's last `X-Forwarded-For` entry is the client (NPM appends the real peer last). A public peer is always the peer. This is trustworthy only if the origin accepts traffic from Cloudflare alone (Oracle security list limited to Cloudflare ranges, recommended in deploy/README.md). | `api/internal/ratelimit/ratelimit.go`, `deploy/README.md` |
| D64 | Refines P1. A user's merchant category correction is stored on the phone (`category_overrides`, Room database version 2) and, in the same transaction, re-categorises that merchant's stored SMS-derived spends and refunds. Manual entries are left alone. | `data/repository/CategoryOverrideRepository.kt`, `data/AppDatabase.kt` |
| D65 | Refines D54. A template fetched directly from the backend for one message also triggers the re-parse of other messages that are unparsed or in the review queue. | `sms/RepositoryStores.kt` (`DirectTemplateReparseTrigger`) |
| D66 | Snapshot and template JSON is decoded strictly on the phone: unknown keys are an error and every value must have its declared JSON type (no number read from a quoted string). API envelopes around them are decoded leniently so additive server changes do not break old phones. | `core-model` `CoreJson`, `net/JsonTypeCheck.kt`, `net/ApiModels.kt` |
| D67 | The VM's nightly scraper runs the image the last deploy pulled and retagged (`cardmaxxing-scraper:latest`); it never rebuilds on the VM. | `deploy/scripts/nightly.sh`, `.github/workflows/cd.yml` |
| D70 | Resolves Q2 (user, 2026-12-23). The strict rule stays: nothing unverified is published automatically. The owner marks seeded lounge memberships correct (or rejects them) on the internal review page, one by one or in bulk per programme, with undo, and sets and confirms which programme a card's lounge rule series uses. Confirmed rows are published, cited from the seed list they were transcribed from (lounges) or from their rule's citations (card programmes); the decision sits on the row (`owner_decision`, `owner_decided_by = 'owner-review'`) and each action writes a change-ledger row with reason `owner_review`, so the next nightly snapshot is a new version and its changelog says "Confirmed by owner review." A later fact that disagrees opens an `owner_review_disagrees` conflict. No snapshot field was added: phones decode snapshots strictly (D66). | `db/migrations/0003_owner_review.sql`, `db/seeds/0210_lounge_seed_documents.sql`, `api/internal/review/seeded.go`, `scraper/publish/snapshot.py`, `scraper/lounges/stage.py`, server-interfaces.md 3.5 and 4.4 |
| D71 | One way to name and show a card in the UI: full name (catalog product name) or short name (issuer prefix dropped, for rows beside an amount), digits written only as `x4401` and only where no `CardGlyph` shows them; the glyph is a flat colour seeded by the instrument id, shared by the card's breakdown bar and lounge swatch. Estimated balances say "Estimated" once (the chip), not again in the caption. | `ui/common/Names.kt`, `ui/format/Format.kt`, `ui/design/Rows.kt`, ui-design.md section 8 "Card names" |
| D75 | Secrets are files (Compose `secrets:` under `deploy/secrets/`, directory 0700, files 0640 readable through a supplementary group `SECRETS_GID`). The API and the scraper read them through `<NAME>_FILE`, and `DATABASE_PASSWORD(_FILE)` fills the URL's password. Plain env stays as a fallback for local use. No secret is in an image, a build arg, the environment or `docker inspect`, and the signing key is mounted only into the scraper. | `deploy/docker-compose.yml`, `api/internal/platform/config.go`, `scraper/scraper/core/config.py` |
| D76 | The nightly job is started by a systemd timer (`Persistent=true`, so a night missed during a reboot still runs), not a crontab. `nightly.sh` takes a lock, has a timeout, logs to the journal and writes `deploy/state/nightly.status`. `make status` and the API's `/status` report freshness without external services. Refines D5's "nightly cron". | `deploy/systemd/`, `deploy/scripts/nightly.sh`, `deploy/scripts/status.sh` |
| D78 | Deploys go through `deploy/scripts/deploy.sh`. It keeps the running images as `:previous`, waits up to 180 s for the api to be healthy, and otherwise rolls back and fails. The `-deploy` image of the same commit carries `compose.yaml` and `deploy/`, so the Compose files match the images (P25). Containers run non-root with read-only roots, `cap_drop: ALL` and `no-new-privileges`. Postgres sits on an internal network. Base images are pinned by version and digest. | `deploy/scripts/deploy.sh`, `deploy/bundle.Dockerfile`, `.github/workflows/cd.yml`, `deploy/*.Dockerfile` |
| D79 | Launcher icon is Slant Meter (concept 4 of `design/icon-options/`), chosen by the owner on 2026-12-23: four slanted bars stepping up on a dark gradient tile, the last bar in iris `#A39DFF`. Adaptive icon with a themed (monochrome) layer; `minSdk` 26, so no PNG fallbacks. `ic_brand_mark` is the bars alone for in-app use. | `app/app/src/main/res/drawable/ic_launcher_*.xml`, `res/drawable/ic_brand_mark.xml`, `res/mipmap-anydpi/`, `design/icon-options/README.md` |
| D80 | UI direction sharpened to match the Slant Meter icon (owner, 2026-12-23: "looks bubbly and lacks personality, I want it slightly sharper and slick"): tighter radii (2/4/8/12/16dp), no pills or circles for controls, heavier Manrope headlines and numerals, quicker crisper motion, and one motif from the icon used with restraint: the slanted level-meter bar (`LevelMeter` for "x of y" counts, slanted progress and split bars with gaps, slanted navigation indicator, brand mark in onboarding and About). Also (owner, same day): no confirmation toggles or "are you sure" steps beyond the one action, so Review's "I checked this copy" switch is gone and tapping Send is the consent (D42's preview stays); and copy is short, not verbose. Refined by D84. | `docs/specs/ui-design.md` sections 1, 3, 5 to 8; `theme/Tokens.kt`, `theme/Type.kt`, `ui/design/Slant.kt`, `ui/review/ReviewScreen.kt`, `shell/AppShell.kt` |
| D84 | Refines D80 (2026-12-23, second personality pass): the slant is the app's signature, in a fixed set of forms. An iris slant tick leads every section header and hero label (`SlantTick`, `HeroLabel`); "x of y" counts are stepped level meters standing beside their figure (each benefit card, Home's "Available now" headline, the Benefits hero per kind, the onboarding page meter); progress toward a threshold or cap, the billing cycle, the onboarding import and cycle confidence are rows of slanted segments lit grey → ink → iris tip; empty, error and done states are the bars (`MeterGlyph`); card faces carry slant bands, the printed mark and pressed-in digits; the shimmer leans at 13°; `BrandMark` is drawn from theme tokens. Hero figures go to 52sp. Rejected: slanted buttons and corner cuts (gimmicky at small sizes), haptics on meters (double buzz with the action's `confirm()`). Refined by P16 (proposed): one bar per step, so the onboarding page meter and the segmented import bar are gone. | `app/.../ui/design/Slant.kt`, `docs/specs/ui-design.md` sections 1, 6, 7.2, 8 |
| D87 | Refines D84 (2026-12-24, Spend breakdown colours). The six series colours repeated with 23 categories, so two rows on screen could share a colour. A breakdown row's colour is now a stable slot out of 30 (6 hues × 5 groups: the series colours, six in-between hues, three hand-set variant groups), so no two rows collide and a colour never changes while rows reorder or filters change. Common categories (telecom, transport, groceries, dining, online shopping, travel, fuel, utilities, pharmacy, rent, entertainment, insurance) take the first twelve, clearest slots, the rest follow in catalog order, "No category" last; beyond 30 the slots wrap (accepted). A card keeps its card-face hue; a second card of that hue steps to the next group, settled over all cards by id. Unit tests hold every slot away from pure ink and the canvas and every pair at least 30 apart (RGB), and read the category count from `db/seeds/catalog/catalog_seed.json`. Where: `docs/specs/ui-design.md` (Breakdown), `app/app/.../ui/design/SeriesTone.kt`, `ui/spend/SpendState.kt`. |
| D69 | Resolves Q3 (user, 2026-12-23). [user-cards.md](user-cards.md) is not sensitive (it holds card product names only) and stays in the repo, including when it is open-sourced. | `docs/notes/user-cards.md` |

## Reversed

| # | Was | Now | Date |
|---|---|---|---|
| D16 | Advanced settings let the user enter their own LLM provider key. | Removed. Parsing help comes only from the on-device LLM or backend templating. | 2026-12-23 |
| D25 (first form) | Flutter app with a native Kotlin layer. | Pure Kotlin with Jetpack Compose. | 2026-12-23 |
| D26 | No backups for now. | Backups included with a tested restore (D77). | 2026-12-23 |
| (deploy) Caddy | Caddy in the Compose stack terminated TLS; the review page was loopback-only, reached by SSH tunnel. | Nginx Proxy Manager (existing) behind Cloudflare; review page proxied with Basic auth (D74). | 2026-12-23 |

## Proposed, not confirmed

P1–P4 were added by the main session on 2026-12-23 to use spare build capacity when the user asked for more parallel work. Built, but the user has not reviewed the scope.

P5–P7 were chosen by agents on 2026-12-24 during a dependency update. In place, but the user has not reviewed them.

P8–P10 were chosen by an agent on 2026-12-24 while carrying out D88 and D89. In place, but the user has not reviewed them.

P11–P17 were chosen by agents on 2026-12-24 to act on D90. Built and unit-tested, but not verified on a device with data and not reviewed by the user.

P18–P22 are choices nobody asked for, made by agents in the UI rewrite and the fix round that followed (2026-12-24). Same status as P11–P17.

P23 was chosen by an agent on 2026-12-24 while carrying out D92. In place, but the user has not reviewed it.

P25–P29 were chosen by agents on 2026-12-24 while carrying out D93 and D94. In the repo, but the user has not reviewed them.

P32 was chosen by an agent on 2026-12-25. Built and tested against the fake model; not yet run in production and not reviewed by the user.

P30 was chosen by agents on 2026-12-24 in the review rounds of the SMS pipeline. Built and unit-tested, but not verified on a phone with a model and not reviewed by the user.

P24 was proposed by an agent on 2026-12-24 while applying the version bumps the user asked for. The bumps are the user's request; the change to P7 has not been reviewed.

| # | Proposal | Reason |
|---|---|---|
| P1 | A merchant normaliser and spend categoriser on the phone (`app/core-merchant`), with a bundled dictionary of Indian merchants and user corrections that stick. | SMS has no merchant category code, and reward exclusions depend on the category. No other component covered it. |
| P2 | SMS templates for more banks and card issuers than the user holds (`db/seeds/templates-more`). | D37 asks for balances on as many accounts as can be detected. |
| P3 | Seed data for the lounge database (`db/seeds/lounges`). | D8 needs a merged lounge database; this gives it a starting point before the scraper has run. |
| P4 | An end-to-end test harness with a fake OpenRouter server (`tests/e2e`, `tools/fake-openrouter`) and a contract checker (`tools/spec-check`). | Part of D57, started early. |
| P5 | Chosen by an agent, 2026-12-24. Every Go module pins `toolchain go1.27.5`; the six lines are raised by hand together with the `golang` images in `deploy/`. | Builds and tests use one patch release; Dependabot does not raise `toolchain` lines. |
| P6 | Chosen by an agent, 2026-12-24. uv is pinned to one version (0.14.0) in both the scraper image (`deploy/scraper.Dockerfile`, tag and digest) and every `setup-uv` step in CI; both change together. | CI installs from the lockfile with the same uv version that builds the image. |
| P7 | Chosen by an agent, 2026-12-24. Dependabot is told not to propose Postgres major versions or Python beyond 3.12.x. | A Postgres major needs a data migration; `requires-python` is `<3.13`. |
| P8 | Chosen by an agent, 2026-12-24. The switch is `debugApiTarget` in `app/app/build.gradle.kts`, committed as `LOCAL`. It affects debug builds only. `PRODUCTION` means the server named by `ccApiBaseUrl`, `ccAppToken` and `ccCatalogKeys`, and fails the build if one is missing. A release ignores the switch. It fails to build with a missing or non-https URL; the host `localhost`, `*.localhost`, `127.*`, `::1`, `0.0.0.0` or `10.0.2.2`; an app token that is blank or the local dev token; or catalog keys that are missing or include the test key. | The usual local addresses are refused (a LAN address or other name of this machine over https is not), and a wrong setup fails at build time. No production hostname exists in the repo yet. Refines D61: a `LOCAL` debug build always uses the test key, whatever `ccCatalogKeys` says. |
| P9 | Chosen by an agent, 2026-12-24. The dev stack (`dev/compose.yaml`, project `cardmaxxing-dev`) uses committed, published credentials: the test signing key, a dev app token and a dev review password. The scraper there only ever sees synthetic documents and a fake model. The debug manifest declares `ACCESS_LOCAL_NETWORK`. | Nothing to set up and no real key at risk; ports are on loopback only. Android 17 blocks `10.0.2.2` without that permission. |
| P10 | Chosen by an agent, 2026-12-24. JDK 25 (Android Studio's), build-tools 36.1.0 (was 37.0.0, not installed), compileSdk 37.2 unchanged, bytecode still Java 17. CI uses JDK 25 too. | The newest of each that is installed. `dev/android-env.sh` stops with a message where Gradle would silently download a missing one. |
| P11 | Chosen by an agent, 2026-12-24, for D90. Four tabs: Home, Spend, Benefits, Cards. Settings opens from an icon on Home, with a dot when there are messages the app couldn't read. Review becomes "Messages we couldn't read", opened from Settings. Neither shows the tab bar. | Settings and unread messages are rare visits, not places to live. |
| P12 | Chosen by an agent, 2026-12-24, for D90. Home answers three questions in order: spent this month, bills to pay, what your cards give you now; then at most one thing to do and one benefit from 80% of the spend it needs. Balances moved off Home to Cards. A bill the app only expects is never added to a real one. | The old hero added a guess to a real bill, and the month's spend was not on Home at all. |
| P13 | Chosen by an agent, 2026-12-24, for D90. Onboarding is welcome, SMS access, then the user's own spending and cards appearing; "Continue without SMS" leads to its own page on what still works. No step counter, downloads or message counts. Notifications are asked for separately from SMS. | Setup listed the app's own parts and never showed the user's money; declining SMS led to an empty app. |
| P14 | Chosen by an agent, 2026-12-24. A card can be added by hand (bank, card, last 4 digits). The digits are required. | product-scope.md feature 1 had no screen. The digits let a later SMS join the same card instead of making a second one. |
| P15 | Chosen by an agent, 2026-12-24. Diagnostics (statement-date confidence, versions, the on-device model) exist in debug builds only, and appear after seven taps on the version row in Settings, until the app's process ends. Release users see no confidence at all. Narrows D23, which allows it in advanced settings. | They describe the app, not the user's cards. |
| P16 | Chosen by an agent, 2026-12-24. Refines D84. A level meter draws one bar per step, so a count of N draws N bars; an unknown count or one over 8 draws none, and neither does a total of 1; every screen, Home included, follows this one rule. The onboarding page meter and the segmented import bar are gone. | Stretching 1 of 2 onto four bars drew a wrong picture. |
| P17 | Chosen by an agent, 2026-12-24. The consent sheet is reworded: "Send this copy?", the copy in readable words with a tinted word where each detail was hidden, the exact text one tap away ("See the exact text"), a request to check for your name, "Send copy" or "Not now". A copy that fails the shared scrub rules offers only "Close". Consent is still per message and per attempt (D42, D80): the approval is keyed by message and the exact previewed text and checked again at the point of sending. If the app is already reading the message, nothing is sent and the sheet says "Still reading this one". | "Scrubbed copy" and placeholders alone mean nothing to most people. The exact text can still be read before sending. |
| P18 | Chosen by an agent, 2026-12-24. Adding or identifying a card ends on a reveal: the card, a check, up to 5 of its benefits one by one, "Done". | It shows what the step was for. |
| P19 | Chosen by an agent, 2026-12-24. The lounge list left the Benefits screen: a "Find a lounge" row opens a sheet with search and the airport and railway lists. | The Benefits screen stays short. |
| P20 | Chosen by an agent, 2026-12-24. Spend's category rows filter the list, with a category chip and a sheet to change it. | Every breakdown row then behaves the same way. |
| P21 | Chosen by an agent, 2026-12-24. A card on Cards shows at most 3 lines; when more are true they are kept in this order: bill, limit, ready benefit, spending, benefit to unlock. | Rows stay scannable. |
| P22 | Chosen by an agent, 2026-12-24. Home shows a bill the app only expects only when it is due within 21 days. With SMS access off and no spending seen, Home leads with benefits. | A far-off guess is noise, and an empty spend figure says nothing. |
| P23 | Chosen by an agent, 2026-12-24, for D92. One PKCS12 keystore, RSA 4096, 10,000 days, alias `cardmaxxing`, subject `CN=CardMaxxing, O=CardMaxxing`, at `app/keystore/cardmaxxing-release.jks`; one random password for store and key. CI uses `CC_KEYSTORE_FILE`, `CC_KEYSTORE_PASSWORD`, `CC_KEY_ALIAS`, `CC_KEY_PASSWORD` instead of the file. A release without a complete configuration fails (`checkReleaseSigning`). Details and backup: `app/README.md` "Release signing". | The subject is readable in every APK, so it names no person. Failing beats an APK signed with the debug key, which could never be updated by a properly signed one. Play App Signing stays possible later. |
| P24 | PROPOSED change to P7, by an agent, 2026-12-24. The user asked for the versions Dependabot proposed, so Postgres is now 19.0 (was 18.7) and Python 3.15 (was 3.12; `requires-python` is `>=3.15,<3.16`). Dependabot still ignores later Postgres majors and Python beyond 3.15.x; those are raised by hand. | Nothing had been deployed when it was made, so no production data had to move. After the first deploy a Postgres major needs a dump and restore: a 19 image refuses to start on an 18 volume. |
| P25 | Chosen by an agent, 2026-12-24. The VM pulls: a systemd timer runs `deploy.sh auto` every 5 minutes with health check and rollback. A third image, `cardmaxxing-deploy`, carries the Compose files and scripts, so the VM needs no checkout. | GitHub needs no key to the VM and SSH need not be open to it. |
| P26 | Chosen by an agent, 2026-12-24. Images are built for arm64 only, on a native runner (`IMAGE_ARCH=amd64` overrides). | The VM is ARM. |
| P27 | Chosen by an agent, 2026-12-24, on the orchestrator's instruction because the repo went public; the owner has not confirmed it. `init-secrets.sh` generates a random review-page password and `deploy.sh` refuses the old committed default. Refines D82. | The committed default is public. |
| P28 | Chosen by an agent, 2026-12-24. Release `versionCode` is base × 10 plus the ABI index (armeabi-v7a 1, arm64-v8a 2, x86 3, x86_64 4); the universal APK and the bundle add 0, the lowest. | A phone can move from the universal APK to its own ABI's, and any next version updates all. |
| P29 | Chosen by an agent, 2026-12-24. A `v*` tag (or a manual run naming one) builds, signs and publishes the release with `SHA256SUMS`. | One deliberate step to release; app pushes alone publish nothing. |
| P30 | Chosen by agents, 2026-12-24. A message the phone's own model has not tried yet (put off by the import, model still downloading, no answer) waits under "We'll keep trying" and cannot be sent. It is offered for sending once the model answered without a usable result, at once on a phone without a model, or after 3 runs without an answer or 7 days. Where: phone-data-model.md 8.1. | SMS processing is local first. On the first day the model is still downloading, so the app asked to send messages the phone could have read itself. |
| P31 | Chosen by agents, 2026-12-25, after the first production nightly failed (HTTP 404: `temperature` sent with `require_parameters`, which no endpoint of `gpt-6-luna` supports). No temperature is sent. Extraction state is kept per document (`0004_document_extractions.sql`): 3 attempts per document, stop after 3 provider failures in a row, 2 hours per night, 32,000 output tokens then 128,000 once after a cut-off. A run that leaves documents over is `partial` and exits 3. Rules: server-interfaces.md 4.3, 4.4. | A failed extract used to lose that night's documents until their content changed, and one bad document discarded all paid work. |
| P32 | Chosen by agents, 2026-12-25, after the first successful production run published two benefits twice. The model is shown the existing rule series and told to reuse them; a new series that is or may be a known benefit goes to review; a certain duplicate already published, equal in everything the engine computes with, is withdrawn to review with a `withdrawn` ledger row (`0005_duplicate_benefits_lounge_zone.sql`); one that differs in any number, period or scope is left published. The review page refuses a second lounge-quota series of one card and type. A lounge listing's id, and a lounge's identity, include terminal and zone. Wording differences are not conflicts, but the numbers in the text of a rule with no earn rate or quota (milestone, fee waiver, welcome benefit) are not wording. Tier 1 facts held only by such false conflicts are decided again and may publish without the owner. `scraper requeue` extracts chosen documents again. Rules: server-interfaces.md 4.4. | The phone's engine would count a benefit twice, and 32 lounge conflicts were two different lounges under one id. |

## Open questions

| # | Question | Why it matters |
|---|---|---|
| Q1 | Where is the six-month clock for D50 kept? Working assumption: on the phone, since the server never learns which templates matched. The server keeps every template; the phone stops trying one after six months without a match but keeps it for re-parsing old messages. | The user has not confirmed this reading. |
| Q4 | Open check: does Google's ML Kit GenAI library (`com.google.mlkit:genai-prompt`, used for the on-device LLM) send its own usage data to Google? Not verified. | SMS text must not leave the phone except as D32 allows. |
| Q5 | Should the first inbox scan read newest messages first, so this month appears first? Today it reads oldest first (`sms/InboxReader.kt`). | The first run shows old months before the current one. It changes how the scan resumes, not just a sort order. |
| Q6 | Should new-card notifications be held back or grouped during the first inbox scan? | `sms/StoreInstrumentResolver.kt` announces every new card, so a first scan can post one per card. |
| Q7 | If notifications are skipped during setup, should the app ask again? | It does not ask again, and it never asks someone who set up without SMS. Settings only links to Android's page. |
| Q8 | Add undo for "Skip" (an unread message) and "Mark a visit used" (a lounge visit)? | Neither can be taken back today. It needs data-layer work. |
| Q9 | Let the user enter a card's start or anniversary date? | Nothing sets it, so benefits that follow the card year cannot show progress. |
| Q10 | How should the catalog grow? It has 9 card products. | Many people will not find their card, and P14 can only add cards on the list. |
| Q11 | Add bill reminder notifications? | The only notification today is for a new card. |
| Q12 | Add a comparison with last month on Spend? | Only Home has one. |
| Q13 | May a message be offered for sending before the on-device model has tried it? | Messages from the first scan are offered at once; the model runs on them later, while the phone charges. Some would never have needed sending. |
| Q15 | Make the selected block of the segmented control (Settings → Theme) visibly lighter? In the dark theme it has about 1.2:1 contrast against its track. | It is hard to see which option is selected from the block alone. Fixing it is a design choice. |
| Q16 | Set TLS to Full (strict) for the API hostname with a Cloudflare Origin CA certificate on its one proxy host? The SSL mode is zone-wide, so one hostname also needs a Cloudflare Configuration Rule. | Today Cloudflare reaches the VM over plain HTTP, so the app token and scrubbed messages cross that leg unencrypted. Needed before phones use the API. |
| Q17 | Close Nginx Proxy Manager's admin port 81 to the internet? Under D96 the owner does it, or allows it. | An admin login open to the internet guards every site on that proxy. |
| Q18 | Which licence, if any? The owner asked that the README carry no licence or release-status sections; a `LICENSE` file is not settled. | The repo is public, and without a licence nobody else may reuse the code. |
| Q19 | Which hostname serves the review page, and when? | Seeded lounges reach phones only after confirmation there (D70). |

## Resolved questions

| Question | Answer |
|---|---|
| Q14: should Review's safety check use the full scrub rules? | It does: changed by an agent in the 2026-12-24 fix round, not an owner answer. |
| Which HDFC RuPay credit card? | HDFC Bank UPI Credit Card, a digital-only card in the HDFC app. |
| Which Yes Bank card? | Uni Card, a Yes Bank credit card. |
| Phones without an on-device LLM? | Backend templating (D32). No bundled LLM. |
| How is the review page protected? | HTTP Basic auth on its own hostname through Nginx Proxy Manager; optional NPM Access List or Cloudflare Access (D74). |
| Q2: keep seeded lounges strict, or publish them marked unverified? | Strict, plus owner confirmation on the review page (D70, 2026-12-23). |
| Q3: does user-cards.md have to leave the repo before open-sourcing? | No: it is only card names, not sensitive (D69, 2026-12-23). |
| Flutter or Kotlin? | Kotlin with Jetpack Compose (D25). |
| Same model for scraper and templating? | Yes, `gpt-6-luna` through OpenRouter (D31). |
| Which accounts get balance tracking? | As many as can be detected (D37). |
