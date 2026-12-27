# CardMaxxing handoff

State of the project as of 2026-12-25, written so a new person or agent can pick it up without the chat history. It covers what the project is, what exists, how it got here (the owner's requests in order, with what was done about each), what was checked, and what is still open.

For day-to-day rules and commands read [CLAUDE.md](CLAUDE.md). For the design read [docs/notes/architecture.md](docs/notes/architecture.md). For what is decided, proposed or open read [docs/notes/decisions.md](docs/notes/decisions.md) (D1 to D100, Q1, Q4 to Q26, P1 to P42). This file summarises them; where they disagree, they win.

## 1. What it is

A personal spend and card-benefits tracker for India, Android only, for one user (the owner, on a Pixel 10). The repo is public: github.com/thecodepapaya/cardmaxxing.

- The user picks the card products they hold from a catalog, or adds a card the catalog lacks by hand.
- The app reads bank SMS on the phone, from any bank, to detect cards and transactions, and tracks spend, balances and billing cycles. It covers credit cards, debit cards and UPI.
- It works out benefits across cards (for example lounge visits left this month, by card and by the spend criteria that unlocked them).
- A server keeps card rules current by scraping issuer documents nightly, and finds each bank's cards on the bank's own listing pages.

The app is called CardMaxxing, package `dev.thecodepapaya.cardmaxxing`. The server side uses the same name, and so does the repo folder.

## 2. Rules that must hold

These came from the owner and shape most of the design.

1. SMS processing is local first. SMS text leaves the phone in one case only: a message no template matched is scrubbed on the phone and sent to the API, which returns a template. The user taps Send once; there is no extra consent switch.
2. Nothing unscrubbed goes to the server, and the server stores no personal data.
3. An LLM-extracted amount or card number counts only if it appears literally in the SMS.
4. The benefits engine is deterministic and uses no LLM.
5. Raw SMS is kept encrypted on the phone with the parser version; everything else must be rebuildable from it. Not kept: a message that fails sender admission (never stored), a held first message of a sender no second message confirmed (deleted after 45 days), and an unreadable message from a sender that counts on no card.
6. No personal data in the repo. Fixtures use synthetic SMS.
7. Specs come first: [docs/specs/](docs/specs/) is binding, and `tools/spec-check` fails on drift.
8. Card issuers' own documents are the authority for spend categories and rule terms (D86). No invented facts; a rule lists a category only when its source names or defines it.
9. Documentation and notes are updated in the same piece of work as the code.
10. The server curates issuers, never cards: a card's id comes from code, its name and links from the bank's own page, and nothing discovered reaches phones before the owner confirms it (P37, awaiting confirmation).
11. On each card only its own bank's senders count, never by message volume (P41, awaiting confirmation).
12. No app release is protected yet (D117): a data format may change in place, and the snapshot in `scraper/scraper/pack/released/` is taken again with it (P87). Once a release has users, its formats never change (P39).

## 3. How the owner wants work done

- Implementation goes to Sonnet or Opus subagents, as many in parallel as the task allows. The main session orchestrates, checks results itself and is the final gate.
- Chat replies use numbered points, kept short. No walls of text.
- Commit each finished piece of work straight to `main`, history linear, no branches (D98).
- UI: dark by default, sharp and slick rather than bubbly, smooth animations, highly polished. No extra confirmation toggles or "are you sure" steps. Copy short, not verbose.
- Open questions stay open until the owner answers; remind them at natural pauses.

## 4. Stack and layout

| Part | What | Where |
|---|---|---|
| API | One Go service (Go 1.27, pgx v5). Public API on `:8080`; owner review page with HTTP Basic auth under `/review/` of it (`REVIEW_PUBLIC_PATH`, D103) and on its own listener. | `api/` |
| Scraper | Python 3.15, uv. Nightly stages: fetch, discover, extract, reconcile, publish, lounges, snapshot. | `scraper/` |
| Database | Postgres 19. Migrations plus generated seed SQL. | `db/` |
| App | Kotlin, Jetpack Compose, Room, SQLCipher, WorkManager, ML Kit GenAI. JVM modules `core-model`, `core-parsing`, `core-domain`, `core-benefits`, `core-merchant`; Android module `app`. | `app/` |
| Deploy | Docker Compose for an Oracle Cloud free-tier ARM VM, behind the VM's existing Nginx Proxy Manager and Cloudflare. No Caddy. | `compose.yaml`, `deploy/` |
| CI/CD | GitHub Actions: checks, arm64 images to GHCR that the VM pulls, signed app releases. | `.github/` |
| Checks | Contract checker, fake OpenRouter, generator of the synthetic SMS fixture matrix, end-to-end harness. | `tools/`, `tests/e2e/` |
| Specs | Binding contracts and shared fixtures. | `docs/specs/` |
| Notes | The project's memory. | `docs/notes/` |
| Icon sources | The four icon concepts; concept 4 (Slant Meter) is in use. | `design/icon-options/` |

Server LLM calls go through OpenRouter. The scraper signs each catalog snapshot with Ed25519; the API serves the bytes unchanged; the app verifies the signature against keys built in at compile time before installing it.

## 5. How the main flows work

**Catalog.** Scraper fetches issuer pages and PDFs, a model extracts cited facts, reconcile compares them with what is published (tier 1 sources auto-publish, conflicts go to the owner's review page, every change is kept in a ledger), and a signed snapshot is stored. Before extract, `discover` reads each seeded bank's listing pages and proposes its cards as cited identity facts; the owner confirms them per bank on the review page (`/discovered`), and a confirmed card is listed by name until its terms are read. The app's daily worker downloads and verifies the snapshot. Seeded lounges reach phones only after the owner confirms them on the review page (D70).

**SMS on the phone.** Receiver and inbox backfill feed one pipeline: sender admission, templates, event detector, store the raw SMS encrypted, a rule-based structural extractor and then the on-device model, both behind the literal-presence guard, then scrub, a shared scrubbed-text check (the same rule file is loaded by the phone and the API, D68), one tap of consent, and a request to the API for a template, which is tested against the original before use. Anything left goes to the review queue. Templates sync daily; several can be live for one card, and one is retired only after six months unused. The first import of past messages runs as a foreground job with a progress notification (D99).

**Any bank's messages.** The phone's sender directory is the catalog's registry, senders named by templates it holds, senders it learned, and under them the banks' registered headers the app ships (D104). An unknown business header is admitted on the shape of its message, in memory; its first passing message is held and a second, different one confirms the sender. On each card only its own bank's reports count. The server writes a template for a sender it has not listed and records it as unverified, for the owner to assign on `/senders`.

**Spend categories.** SMS carries no merchant category code, so `core-merchant` infers a category from the merchant name using a bundled rules file, with user corrections that stick. The catalog holds the closed list of 25 category keys; benefit rules name them as eligible or excluded.

**Benefits.** `core-benefits` evaluates catalog rules against the event history deterministically: periods, gates, caps, exclusions, milestones, combined across cards.

## 6. History: what the owner asked and what was done

Three working days: 2026-12-23 to 2026-12-25. The owner's words are quoted as typed.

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
26. Signed app releases: per-ABI APKs, a universal APK and the bundle as a GitHub release on a `v*` tag (D94, P28, P29). `v0.1.0` and `v0.1.1` have been published since (section 7).
27. The owner created the DNS record for `cardmaxxing.thecodepapaya.dev` and limited Nginx Proxy Manager changes to one new proxy host (D95, D96). db and api were started on the VM from GHCR by hand.
28. Dependabot's bumps were applied (D97): Postgres 19.0, Python 3.15, uiautomator 2.4.1, psycopg floor 3.3.10.
29. Inbox import now retries failed rows, and two related SMS and crash fixes landed (commit `cf86de4`).

### Any bank, any card (2026-12-25)

30. After the first import stopped on a real phone: "finding your cards/parsing sms should be a workmanager task so that it can continue even if app is closed else stops. would require a notification too i assume automatically", and "also show progress while processing sms".
    - D99, P33: the import is one WorkManager job run as a `dataSync` foreground service with a silent notification; app and notification show "Read 1,240 of 3,800 messages".
31. "why does add a card only show 3 banks? did we overfit to my card list?" and "get this product flow right … don't overfit to specific scenarios. assume any bank and any card". An audit found the product tied to the owner's nine cards in three places: the picker, the phone's sender filter and a pipeline that could not create a card. The answer was mechanisms, not a longer list (P34 to P39), specified first (`f1a8cee`) and then built by parallel agents:
    - Phone: the sender directory and structural admission (P34), the structural extractor (P35), unlisted cards on every screen, with merging (P36, Room database version 3), cross-sender duplicates removed.
    - Server: migrations `0006` and `0007`; an issuer registry of 58 issuers checked against the regulator's table (seeds `0310`, `0311`); the `discover` stage; polite fetching with budgets; model call and cost caps; review pages `/discovered` and `/senders`; templates for unverified senders (P38); snapshots held to what the released app reads (P39).
    - Proof: a generated, bank-agnostic SMS fixture matrix with invented banks (`tools/sms-fixture-gen`, 662 cases at first, 993 now), checked by spec-check and the phone's conformance test; discovery and unverified senders in the end-to-end harness.
32. Review rounds, each fixed by agents and reviewed again:
    - Server (P40, `6072cd0`): storage and time limits for a small VM, redirects kept on the bank's hosts, review before a new sender widens a template, safer retire and bulk confirm.
    - Phone (P41, `737cc5b`, `7928b3f`, `b671358`): the two-message rule, own reports only, payments told from the other side, greetings, footers and shop names that decide nothing, a hidden card refusing its sender. Versions 0.1.1 and 0.1.2.
33. Q26: 13 hand-typed sources were never read because of `robots.txt`. "do it for all regardless", and for pages the scraper finds itself, "yes widen it".
    - D100: `robots.txt` rules are not enforced (`FETCH_OBEY_ROBOTS`, default `false`); its `Crawl-delay` and every other limit stay. One source moved to the host it redirects to (seed `0312`).
34. "added two files to docs folder to help you filter sms", then the operators' current header register (968,169 rows) in place of the 2020 list.
    - D102: the list is never committed (76 MB, every business by name). Seed `0313` carries 1,415 headers of 56 issuers, insert-only. The app ships the 168,409 headers of businesses whose name says they are not financial (`sender-headers.bin`, 288 KB), which are never read as unknown senders. Built for a weekly refresh, which is not built. Not committed or deployed when this was written.
35. "i expect the the new and latest version of backend to be deployed on the docker vm and latest client app to be in the releases on gihub."
    - The VM runs `main` through the auto-deploy timer, with the real OpenRouter key and both timers on. `v0.1.1` was published by `app-release.yml`; `v0.1.2` was in final review when this was written.
36. "some accounts are duplicated eg bank XXXX4082 and XX774082". P42: endings of one bank that end in each other are one account; accounts already stored twice are merged at the next app start. Not yet seen on a physical phone.
37. "things like 'no reward point of rent' are being listed as benefits": the phone lists only rules that give something, counts a repeated one once, and names what earns nothing in one line on Card detail (P44). The server side is fixed separately.
38. "can we bundle the json of senders as an additional asset with play store?", "yes include it". D104: the app ships 1,413 headers of 56 banks (`bank-senders.bin`, 3.7 KB), the floor of the sender directory: a bank is known and named from its first message.
39. "unconverted spend should count towards milestones, if no bank posting after 10 days, then simply keep the converted INR value stored", then "actually save the default forex as 3.5% for cards with unknown forex charge". D113, P78: the phone estimates the rupees of a payment in another currency from a public table of daily rates the server fetches once a night.

## 7. What was checked, and what was not

Last results, 2026-12-25, after the any-bank work, unless a row says otherwise.

| Check | Result |
|---|---|
| Go vet and tests, seed checks, linters | pass in CI at `9e5e799` (not counted here) |
| Contract checker | 732 checks pass with a database, 711 without |
| Generic SMS fixture matrix | 993 cases, `python3 tools/sms-fixture-gen/gen.py --check` |
| Scraper: pytest | 1,723 passed |
| End-to-end (scraper → Postgres → API, fake model) | 59 of 59 |
| Compose smoke test of the production stack | 101 checks pass |
| Deploy smoke test (`make smoke-deploy`) | 87 checks pass |
| Kotlin unit tests, lint, screenshots | 2,986 tests, 0 failed, 1 skipped (PRODUCTION build only); lint 0 errors, 13 warnings; 808 screenshots |
| GitHub Actions | CI and CD passed at `9e5e799`; the app release workflow built and published `v0.1.1` (tag at `7928b3f`) |
| Release build | `v0.1.1` built and signed by CI; not installed anywhere |
| Emulator tests (API 37) | 12 of 12 on 2026-12-24, before the toolchain migration and the UI rewrite; since then compiled, not re-run |
| Debug app on an emulator (Android 17, local dev stack) | 2026-12-24: installs and cold-starts, no crash; only empty states seen |

Not verified:

1. Nothing has been verified on a physical phone: motion and haptics, TalkBack, Gemini Nano, real SMS, themed and round icon, the release app.
2. The 12 instrumented emulator tests have not been re-run since the UI rewrite.
3. Templates, sender admission and the structural extractor have not been checked against a real inbox; their proof is the synthetic fixture matrix.
4. `discover`, the fetch budgets and D100 are in production, but no discovered bank or card has been confirmed: the review page was not reachable before D103 (section 9).
5. The Card switch in the Spend breakdown has unit tests but no screenshot.
6. Two sources returned 403 during the D86 audit (the AU ixigo page and the YES Uni document), so AU rules rest on a partner page and YES Uni was not checked.

## 8. Current state of the machine and repo

- Branch `main`, pushed to github.com/thecodepapaya/cardmaxxing, linear.
- Production: `/opt/cardmaxxing` on the VM runs `main` through the auto-deploy timer, healthy; the API is public at https://cardmaxxing.thecodepapaya.dev through its Nginx Proxy Manager proxy host. Migrations `0006` and `0007` and seeds `0310` to `0312` are applied, the real OpenRouter key is installed, the nightly and deploy timers are on, and `NIGHTLY_TIMEOUT=5h` sits inside the nightly unit's 6h30min.
- App: `v0.1.0` to `v0.1.2` are beta pre-releases on GitHub; 0.1.3 was never tagged; 0.1.4 (`versionCode` 5) is prepared and not tagged.
- Next free numbers: migration `0008`, seed `0315`.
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
3. **P1 to P44, P46:** done without being asked, awaiting confirmation. Additions built (P1 to P4): the merchant categoriser, templates for more banks, lounge seed data, the end-to-end harness and contract checker. Choices made during a dependency update (P5 to P7): the Go toolchain pin, the uv version pin, and the Dependabot limits on Postgres and Python. Choices behind the local dev setup and toolchain move (P8 to P10): how the local/production switch works, the dev stack's published credentials, and build-tools 36.1.0 with JDK 25. Choices behind the UI rewrite (P11 to P17): four tabs, Home's new order, onboarding, adding a card by hand, diagnostics in debug builds only, the level-meter rule, the consent wording. Unasked-for choices (P18 to P22): the card reveal, the lounge finder sheet, the category filter, three lines per card, the 21-day expected bill. Release signing (P23): the key's algorithm, location, alias and CI variable names. The Postgres and Python limits (P24). Delivery and release (P25 to P29): pull-based deploy, arm64 only, generated review password, version codes, tag-triggered release. Messages the phone's own model has not tried yet wait and are not offered for sending (P30). The extract fixes (P31). Duplicate benefits withdrawn to review, and terminal and zone in lounge ids (P32). How the foreground import runs (P33). Any bank, any card (P34 to P41): structural sender admission, the structural extractor, unlisted cards, the issuer registry and `discover`, templates for unverified senders, snapshots frozen at what the released app reads, the nightly limits, and what an unknown sender may do to the user's money. What the phone lists as a benefit (P44).
4. **Three readings from the D86 audit:**
   - HDFC "Govt related" and Axis "Government Institutions" are read as covering tax.
   - HDFC Millennia's 1% rule keeps gift cards eligible, because its terms contradict themselves and the newer page was followed.
   - ICICI Amazon Pay now excludes only tax, not other government payments.
5. **Production** (runbook: [deploy/README.md](deploy/README.md)): TLS from Cloudflare to the VM set to Full (strict) (Q16); the review page at `/review/` (D103), once `REVIEW_PUBLIC_PATH=/review` is in the VM's `deploy/.env`. Discovered banks and cards are confirmed on `/discovered` and senders on `/senders`, so until the owner does that nothing new reaches "Add a card". No issuer-registry listing page is inactive once seed `0314` is applied, but 18 of the 97 (9 banks) refuse the scraper, give no card until there is another way to fetch them, and mostly go `blocked` after 6 failed nights (P46; [db/seeds/GAPS.md](db/seeds/GAPS.md#issuer-registry)).
6. **Also open:** NPM admin port 81 (Q17), a licence (Q18), and Q20 to Q25 from the any-bank work (a benefit typed by the user, a "cover this card" signal, automatic template activation, identities published without review, what admission leaves out, a tolerant catalog reader).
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
9. Left out of the any-bank work (Q24): a payment whose message names no card or account, prepaid cards as their own kind (listed wallets are read since P95), messages not in English, a two-digit card ending.
10. Where the screens do not follow the UI spec yet is listed in ui-design.md, "Where the code does not follow this yet".

## 11. Where to start

1. Read [CLAUDE.md](CLAUDE.md), then [docs/notes/README.md](docs/notes/README.md).
2. Server work needs Docker, Go and uv; `make help` lists targets.
3. App work needs Android Studio with SDK platform 37.2 and build-tools 36.1.0; `dev/dev.sh all` runs everything on an emulator.
4. Change the spec before the code, and run `tools/spec-check`.
5. Raise section 9 with the owner.
