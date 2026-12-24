# CardMaxxing handoff

State of the project as of 2026-12-24, written so a new person or agent can pick it up without the chat history. It covers what the project is, what exists, how it got here (the owner's requests in order, with what was done about each), what was checked, and what is still open.

For day-to-day rules and commands read [CLAUDE.md](CLAUDE.md). For the design read [docs/notes/architecture.md](docs/notes/architecture.md). For what is decided, proposed or open read [docs/notes/decisions.md](docs/notes/decisions.md) (D1 to D98, Q1, Q4 to Q19, P1 to P32). This file summarises them; where they disagree, they win.

## 1. What it is

A personal spend and card-benefits tracker for India, Android only, for one user (the owner, on a Pixel 10). The repo is public: github.com/thecodepapaya/cardmaxxing.

- The user picks the card products they hold from a catalog.
- The app reads bank SMS on the phone to detect cards and transactions, and tracks spend, balances and billing cycles. It covers credit cards, debit cards and UPI.
- It works out benefits across cards (for example lounge visits left this month, by card and by the spend criteria that unlocked them).
- A server keeps card rules current by scraping issuer documents nightly.

The app is called CardMaxxing, package `dev.thecodepapaya.cardmaxxing`. The server side uses the same name, and so does the repo folder.

## 2. Rules that must hold

These came from the owner and shape most of the design.

1. SMS processing is local first. SMS text leaves the phone in one case only: a message no template matched is scrubbed on the phone and sent to the API, which returns a template. The user taps Send once; there is no extra consent switch.
2. Nothing unscrubbed goes to the server, and the server stores no personal data.
3. An LLM-extracted amount or card number counts only if it appears literally in the SMS.
4. The benefits engine is deterministic and uses no LLM.
5. Raw SMS is kept encrypted on the phone with the parser version; everything else must be rebuildable from it.
6. No personal data in the repo. Fixtures use synthetic SMS.
7. Specs come first: [docs/specs/](docs/specs/) is binding, and `tools/spec-check` fails on drift.
8. Card issuers' own documents are the authority for spend categories and rule terms (D86). No invented facts; a rule lists a category only when its source names or defines it.
9. Documentation and notes are updated in the same piece of work as the code.

## 3. How the owner wants work done

- Implementation goes to Sonnet or Opus subagents, as many in parallel as the task allows. The main session orchestrates, checks results itself and is the final gate.
- Chat replies use numbered points, kept short. No walls of text.
- Commit each finished piece of work straight to `main`, history linear, no branches (D98).
- UI: dark by default, sharp and slick rather than bubbly, smooth animations, highly polished. No extra confirmation toggles or "are you sure" steps. Copy short, not verbose.
- Open questions stay open until the owner answers; remind them at natural pauses.

## 4. Stack and layout

| Part | What | Where |
|---|---|---|
| API | One Go service (Go 1.27, pgx v5). Public API on `:8080`, owner review page on its own listener with HTTP Basic auth. | `api/` |
| Scraper | Python 3.15, uv. Nightly stages: fetch, extract, reconcile, publish, lounges, snapshot. | `scraper/` |
| Database | Postgres 19. Migrations plus generated seed SQL. | `db/` |
| App | Kotlin, Jetpack Compose, Room, SQLCipher, WorkManager, ML Kit GenAI. JVM modules `core-model`, `core-parsing`, `core-domain`, `core-benefits`, `core-merchant`; Android module `app`. | `app/` |
| Deploy | Docker Compose for an Oracle Cloud free-tier ARM VM, behind the VM's existing Nginx Proxy Manager and Cloudflare. No Caddy. | `compose.yaml`, `deploy/` |
| CI/CD | GitHub Actions: checks, arm64 images to GHCR that the VM pulls, signed app releases. | `.github/` |
| Checks | Contract checker, fake OpenRouter, end-to-end harness. | `tools/`, `tests/e2e/` |
| Specs | Binding contracts and shared fixtures. | `docs/specs/` |
| Notes | The project's memory. | `docs/notes/` |
| Icon sources | The four icon concepts; concept 4 (Slant Meter) is in use. | `design/icon-options/` |

Server LLM calls go through OpenRouter. The scraper signs each catalog snapshot with Ed25519; the API serves the bytes unchanged; the app verifies the signature against keys built in at compile time before installing it.

## 5. How the main flows work

**Catalog.** Scraper fetches issuer pages and PDFs, a model extracts cited facts, reconcile compares them with what is published (tier 1 sources auto-publish, conflicts go to the owner's review page, every change is kept in a ledger), and a signed snapshot is stored. The app's daily worker downloads and verifies it. Seeded lounges reach phones only after the owner confirms them on the review page (D70).

**SMS on the phone.** Receiver and inbox backfill feed one pipeline: sender filter, templates, event detector, store the raw SMS encrypted, on-device model with the literal-presence guard, then scrub, a shared scrubbed-text check (the same rule file is loaded by the phone and the API, D68), one tap of consent, and a request to the API for a template, which is tested against the original before use. Anything left goes to the review queue. Templates sync daily; several can be live for one card, and one is retired only after six months unused.

**Spend categories.** SMS carries no merchant category code, so `core-merchant` infers a category from the merchant name using a bundled rules file, with user corrections that stick. The catalog holds the closed list of 25 category keys; benefit rules name them as eligible or excluded.

**Benefits.** `core-benefits` evaluates catalog rules against the event history deterministically: periods, gates, caps, exclusions, milestones, combined across cards.

## 6. History: what the owner asked and what was done

Two working days: 2026-12-23 and 2026-12-24. The owner's words are quoted as typed.

### Brainstorm and architecture

1. "We need to make a appliaction which does the following 1. track which credit cards types I have (manual) 2. list of cards detected from sms 3. track spend across credit cards 4. track cumulative benefits of the cards eg 3 airport and 1 railway lounge vists this month … 5. keeps itself up to date based on the latest info from the banks … I'm thinking of a flutter + golang backed, python/js scraping microservice. brainstorm on this. No code writing yet."
   - Brainstormed scope; checked existing apps ([docs/notes/existing-apps.md](docs/notes/existing-apps.md)).
2. "it's just for me, android only. but i might make this open later. Add … spend tracking, billing date estimation based on sms-es … we stay strictly local for sms processing, also leveraging local llms on devices where possible. One scraping service … runs nightly, has multiple sources, some authoritarian pdf …"
3. Working style set: subagents for implementation, numbered points, no walls of text. `docs/notes` created as the memory system.
4. Rounds of numbered feedback settled the design: merged lounge database; an internal review page; encrypted SMS storage; single Go API, Python nightly scraper, Postgres, Docker Compose, monorepo; Oracle free-tier VM; auto-publish tier 1 and review only conflicts, with a ledger; UPI spend tracking; balances from balance SMS and ledgers; assume phones without an on-device model.
5. "what's better flutter or pure kotlin?" → Kotlin and Jetpack Compose.
6. Bring-your-own LLM key was proposed, then removed: "stick to on device or backend templating". Server calls go through OpenRouter.
7. "keep save templates on the db and send them to the app on first launch and once a day workmanager check for newer templates"; "there can be multiple templates running for a card at a time, so don't discard olde rones unless not used for 6 months."

### Build

8. "spawn a plethora of sub agents … you as the final orchestrator handling everyting and the final gate for all checks and adherence." Then: "start the code writing swarm rihgt now and fix after reconciliations", "add more parallelism", "remove 8 agents cap", "add tests once done and github ci cd automations", "keep committing in the process".
   - Contracts were drafted first, then every component was built in parallel by subagents, reconciled against the specs, audited by review agents and fixed.
9. Questions the owner raised on the progress report, and outcomes:
   - Where templates and seeds came from: written by agents from public issuer documents and synthetic SMS; seeded lounges now need owner confirmation on the review page (D70).
   - Scrub checks on phone and server "should be the same … share code so that i doesn't drift": one rule file both load (D68).
   - "ensure the desing system exists and is coherent and complete": [docs/specs/ui-design.md](docs/specs/ui-design.md).
   - Card names in the repo are not sensitive (D69).
   - Compiled binaries were removed from the whole git history.
10. "use a dark theme by default, a slick and clean and smooth ui like cred app"; "must have smooth and slick animations". Design system and motion primitives built; all eight screens reworked.
11. "i don't see docker compose files, we need to be production ready with this"; "we might not need caddy, i have nginx proxy manager running on the vm already"; "all this is behind cloudflare". Production Compose, secrets as files, hardened containers, deploy with rollback, nightly timer, local backup and restore, smoke test (D74 to D78).
12. "use package name dev.thecodepapaya.cardmaxxing for the app and CardMaxxing for the app name. design an appropriate logo/icon as well … show some options". Four icon concepts rendered.

### Restyle and rename (late 2026-12-23)

13. "I like 4 - slant meter / Next I want the UI to match this vibe. right nwo the UI looks bubbly and lacks personality, I want it slightly sharper and slick".
    - D79: Slant Meter icon. D80 and D84: radii cut to 2/4/8/12/16dp, no pills, heavier tighter headings, quicker motion, and the icon's 13° slant made the UI signature (slant ticks before headers, stepped slanted level meters, segmented slanted progress, card faces with diagonal bands, brand mark drawn from theme colours).
14. Batch of answers: drop the review-sheet consent switch ("don;t ask the user these confirmations"); rename server-side names (D81); "fine, keep a default password in code commited" for the review page (D82: user `owner`, password `cardmaxxing-review-default`, change before the repo is public); skip off-VM backups (D83); copy by judgement, "be short not verbose"; "kepe everything else open and in your memory and ensure to remind me later and get answers from me".

### Categories (2026-12-24)

15. "look seems fine to me" (the restyle is accepted).
16. "add common categories for reward maxmization like phone recharge, groceries, rent payment, bill/medicine.insurance/education/govt payments etc and others".
    - D85: nine keys added to the existing 14: `telecom`, `healthcare`, `transport`, `apparel`, `electronics`, `gift_cards`, `gaming`, `donations`, `investments`. Telecom was carved out of utilities; cabs, metro, buses out of travel. Merchant coverage added for all, and widened for groceries, rent, insurance, education, government, pharmacy, utilities. The category picker now shows "Used before", then "Other categories", then "No category". Names shortened to fit rows.
    - New categories ship in their own seed file per decision (`added_by` in `catalog_seed.json`), so an already-seeded database receives them.
17. "7 - fix it" (two breakdown rows could share a colour).
    - D87: 30 stable colour slots, one per category, common categories on the clearest colours; cards keep their hue and step tone. A test reads the category list from the seed so previews and colours cannot fall behind.
18. "8 - yes we follow the catgories from the source pdf of cards, better to derive categoried from it directly".
    - D86: every seeded rule's cited document was read for the category terms it uses. Two keys added because documents treat them differently: `tax` (out of `government`) and `tolls` (out of `transport`). Fifteen rules corrected. The scraper now keeps a category term it has no key for and sends the fact to review; before, the whole fact was dropped.
19. "run the release build and emulator tests" and "then remoe the tools dir once done". Both passed (section 7); `.tools/` deleted.

### Local development (2026-12-24)

20. "started an emulator, add vscode config to launcht the app, and backend api and cron docker simultaneously and add a code level toggle to test on local port or run production". Done as `.vscode/`, `dev/` and `debugApiTarget` in `app/app/build.gradle.kts` (D88).
21. "the project shoudl build with the latest toolchains installed on this machine, migrate". The Android build moved from the deleted `.tools/` to the machine's own JDK and SDK (D89).
22. "I just checked the UI and flow, it looks like you are trying to explain the app to a user as if the user is an engineer"; "that's neither good ui nor an enjoyable app"; "the ux and ui nitty gritties are also not taken care of". Every screen's wording, structure and navigation was rewritten (D90, P11 to P17), and a polish pass on interaction details followed (D91). "get the coed changes done by the agents swarms right now and we test them later": written without building, then built and tested in an integration pass the same day. A fix round by three agents and a second integration pass followed (section 7).
23. "setup the signing key and all and put a password and all in the key properties for the app". Release signing set up (D92, P23): a keystore and `app/key.properties`, both gitignored; a release without them fails instead of using the debug key. How to build, back up and restore: [app/README.md](app/README.md#release-signing).

### Publishing and production (2026-12-24)

24. The owner asked for a short README, then for no licence or release-status sections in it.
25. The repo was published on GitHub. Automatic build and deploy followed: CD publishes `-api`, `-scraper` and `-deploy` images, the VM pulls them, and one production target exists (D93, P25 to P27). `gh` was used to set the app signing secrets.
26. Signed app releases: per-ABI APKs, a universal APK and the bundle as a GitHub release on a `v*` tag (D94, P28, P29). No release tagged yet.
27. The owner created the DNS record for `cardmaxxing.thecodepapaya.dev` and limited Nginx Proxy Manager changes to one new proxy host (D95, D96). db and api were started on the VM from GHCR by hand.
28. Dependabot's bumps were applied (D97): Postgres 19.0, Python 3.15, uiautomator 2.4.1, psycopg floor 3.3.10.
29. Inbox import now retries failed rows, and two related SMS and crash fixes landed (commit `cf86de4`); its review was in progress when this was written.

## 7. What was checked, and what was not

Last results, all on 2026-12-24. The Go, contract, seed, scraper, end-to-end and smoke rows are local runs made before the Postgres 19 and Python 3.15 bumps; CI re-ran the server checks after them, but not `make smoke`.

| Check | Result |
|---|---|
| Go: vet, `REQUIRE_DB=1 go test ./...` | pass, 9 packages |
| Contract checker | 688 checks pass (2026-12-25, with a database) |
| Seeds: build check, unit tests, double-load verify | pass, 25 categories |
| Scraper: ruff, pytest | clean, 1,450 passed (2026-12-25, after P32; the Go, contract, end-to-end and smoke checks were re-run then too) |
| End-to-end (scraper → Postgres → API, fake model) | 43 of 43 |
| Compose smoke test of the production stack | pass (re-run 2026-12-25, after P32) |
| Kotlin unit tests, lint, debug build, screenshots | 2026-12-25, after the foreground import (D99, P33): 2,317 tests, 0 failed, 1 skipped (PRODUCTION build only); lint 0 errors, 13 warnings; 558 screenshots; instrumented tests compile |
| GitHub Actions | CI and CD passed at `a38dbfc`, after the dependency bumps (three images published) |
| Release build | pass after the UI rewrite, signed with the release key (v2 signature, `apksigner verify`), with a throwaway catalog key and placeholder API URL; not installed anywhere |
| Emulator tests (API 37) | 12 of 12, before the toolchain migration and the UI rewrite; since then compiled, not re-run |
| Debug app on an emulator (Android 17, local dev stack) | installs and cold-starts, no crash; only empty states seen (SMS-off empty Home) |

Not verified:

0. The UI rewrite of 2026-12-24 (screens, navigation, onboarding, adding a card, polish pass) has not been seen with data on a device, and haptics, TalkBack, 320dp width and font scale 2 are unchecked. The release build has not been installed or run.
1. Nothing has run on a physical phone: motion and haptics, Gemini Nano, real SMS, themed and round icon.
2. `v0.1.0` is published as a beta pre-release. `app-release.yml` built and signed it; its publish step failed (GitHub refuses `--target` for a commit whose workflow files differ from main) and was done by hand; the fix is in, not yet exercised by a real tag.
3. Production: only db and api have run on the VM. No request through Nginx Proxy Manager, no timer-driven deploy. The first nightly run (2026-12-24 18:48 UTC) failed at extract on an unsupported model parameter; after the fix (P31) one run succeeded: 36 documents, 212 facts, 39 published, 173 conflicts, snapshot v1. The fixes for what it got wrong (P32) are tested against the fake model only.
4. Templates have not been checked against a real inbox.
5. The Card switch in the Spend breakdown has unit tests but no screenshot.
6. Two sources returned 403 during the D86 audit (the AU ixigo page and the YES Uni document), so AU rules rest on a partner page and YES Uni was not checked.

## 8. Current state of the machine and repo

- Branch `main`, pushed to github.com/thecodepapaya/cardmaxxing, linear.
- Production: db and api in `/opt/cardmaxxing` on the VM. The OpenRouter key there is a placeholder, the nightly and auto-deploy timers are installed but disabled, and no catalog snapshot is published.
- A local dev database made on Postgres 18 needs `dev/dev.sh down` once, then `app-reset`.
- The Android build uses the tools installed on the machine: Android Studio's JDK 25, SDK platform 37.2, build-tools 36.1.0 (D89). The old project-local `.tools/` was deleted on 2026-12-24 at the owner's request. Gradle's cache is `~/.gradle`.
- `dev/dev.sh` and `.vscode/` start the API, the scraper and the app on an emulator together (D88).
- `dist/app-debug.apk` (gitignored) is the last debug build from the old toolchain, so it predates the UI rewrite. The current debug build is `app/app/build/outputs/apk/debug/app-debug.apk`.
- Screenshots from the last run are in `app/app/build/outputs/roborazzi/` (build output, not tracked).
- Docker Desktop was left running; old local images named `cardcatalog-*` may remain.

## 9. Open items for the owner

From [docs/notes/decisions.md](docs/notes/decisions.md) and the last sessions. The owner asked to be reminded until each is answered.

1. **Q1:** where the six-month clock for retiring unused templates lives. Working assumption: on the phone.
2. **Q4:** whether Google's ML Kit GenAI library sends its own usage data. Not verified.
3. **P1 to P32:** done without being asked, awaiting confirmation. Additions built (P1 to P4): the merchant categoriser, templates for more banks, lounge seed data, the end-to-end harness and contract checker. Choices made during a dependency update (P5 to P7): the Go toolchain pin, the uv version pin, and the Dependabot limits on Postgres and Python. Choices behind the local dev setup and toolchain move (P8 to P10): how the local/production switch works, the dev stack's published credentials, and build-tools 36.1.0 with JDK 25. Choices behind the UI rewrite (P11 to P17): four tabs, Home's new order, onboarding, adding a card by hand, diagnostics in debug builds only, the level-meter rule, the consent wording. Unasked-for choices (P18 to P22): the card reveal, the lounge finder sheet, the category filter, three lines per card, the 21-day expected bill. Release signing (P23): the key's algorithm, location, alias and CI variable names. The Postgres and Python limits (P24). Delivery and release (P25 to P29): pull-based deploy, arm64 only, generated review password, version codes, tag-triggered release. Messages the phone's own model has not tried yet wait and are not offered for sending (P30). The extract fixes (P31). Duplicate benefits withdrawn to review, and terminal and zone in lounge ids (P32).
4. **Three readings from the D86 audit:**
   - HDFC "Govt related" and Axis "Government Institutions" are read as covering tax.
   - HDFC Millennia's 1% rule keeps gift cards eligible, because its terms contradict themselves and the newer page was followed.
   - ICICI Amazon Pay now excludes only tax, not other government payments.
5. **Production, to make it work** (runbook: [deploy/README.md](deploy/README.md)): the Nginx Proxy Manager proxy host (needs the owner's login, and nothing else there may change), TLS Full (strict) (Q16), the real OpenRouter key, then the two timers and a first catalog snapshot.
6. **Also open:** NPM admin port 81 (Q17), a licence (Q18), the review-page hostname (Q19), and the first `v*` tag.
7. **Pixel 10 install** and a check of templates against the real inbox.
8. **Go module path** `thecodepapaya.dev/cardmaxxing/...` was chosen without asking; change it if wanted.
9. **Q5 to Q13 and Q15:** questions from the UI rewrite (scan order, notifications, undo, card year, catalog size, reminders, last-month comparison, sending rules, segmented control contrast). Listed in [docs/notes/decisions.md](docs/notes/decisions.md) under "Open questions".
10. **Back up the release key:** `app/keystore/cardmaxxing-release.jks` and `app/key.properties` are on this machine, and GitHub secrets cannot be read back, so keep your own copy. Without them an installed release can never be updated.

## 10. Known leftovers

0. The UI rewrite is built and unit-tested, but not device-verified with data: try it with real or synthetic SMS on an emulator, and re-run the 12 emulator tests. Known mismatches are listed in ui-design.md, "Voice and wording".
1. Settings and Cards have no hero; their signature is slant ticks and card faces only.
2. Very long card names shorten in Spend at large font size (digits are never cut).
3. Unlit level-meter bars are faint in the light theme.
4. With all 25 categories open in the Spend breakdown, a few cool-toned rows are close by eye.
5. Four categories (clothing, donations, electronics, healthcare) are named by no seeded card's terms; they exist for the spend view only.
6. Some issuer terms cannot be expressed yet and are logged in [db/seeds/GAPS.md](db/seeds/GAPS.md): per-cycle caps by category, exclusions that cover only part of a key (parking, postal, court fees), education paid through third-party apps, and the Axis base earn rule.
7. `db/seeds/lounges/test_build_seed.py` still points at an old path for the catalog sources file.
8. The signed sample snapshot in `docs/specs/fixtures/catalog/` has its own 11 categories, not the seed's 25, by design.

## 11. Where to start

1. Read [CLAUDE.md](CLAUDE.md), then [docs/notes/README.md](docs/notes/README.md).
2. Server work needs Docker, Go and uv; `make help` lists targets.
3. App work needs Android Studio with SDK platform 37.2 and build-tools 36.1.0; `dev/dev.sh all` runs everything on an emulator.
4. Change the spec before the code, and run `tools/spec-check`.
5. Raise section 9 with the owner.
