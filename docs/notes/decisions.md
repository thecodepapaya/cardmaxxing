# Decisions

Last updated: 2026-12-23

The single place for what is settled and what is not. Move an item between sections when its status changes, and date it. Numbers are stable: a reversed decision keeps its number and moves to "Reversed".

## Decided by the user

All dated 2026-12-23.

### Scope

| # | Decision |
|---|---|
| D1 | Personal use, one user. May be open-sourced later. |
| D2 | Android only. |
| D3 | Scope covers credit cards, debit cards and UPI. Spend tracking and billing date estimation come from SMS. |
| D4 | UPI spend is tracked through the same SMS pipeline and templates. |
| D29 | Balances are tracked locally for cards and bank accounts, from balance SMS and the transaction ledger, using templates. |
| D37 | Balances cover as many accounts as can be detected from SMS. Accounts are discovered the same way cards are. |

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
| D13 | Review happens on an internal page. It runs on the VM under Docker Compose and is not set up for outside access yet; the user will do the infrastructure setup later. |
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
| D23 | Billing-cycle confidence is internal. It appears only in settings or advanced settings, not prominently. |
| D24 | Benefits engine: a deterministic pure function, no LLM, every result explained, usage from voucher SMS or a manual log. |
| D26 | No backups for now. |
| D58 | The whole UI must be very highly polished, performant, slick and clean. Design language and component rules live in `docs/specs/ui-design.md`. |

### How we work

| # | Decision |
|---|---|
| D27 | Sonnet or Opus subagents do implementation, in parallel where possible. Chat replies use short numbered points. |
| D28 | Conclusions from brainstorming go in `docs/notes/`. |
| D36 | Documentation and the notes are kept up to date with every change. |
| D48 | The system design is kept as a Mermaid diagram in [system-design.md](system-design.md). |
| D56 | Implementation is done by many parallel subagents, each reviewed by an Opus review agent as it finishes. The main session orchestrates and is the final gate for checks and adherence to these decisions. |
| D57 | After the build finishes: a further pass adds tests where coverage is thin, and GitHub Actions automation is added for continuous integration (build, lint and test each component) and delivery (build images, deploy). |

## Reversed

| # | Was | Now | Date |
|---|---|---|---|
| D16 | Advanced settings let the user enter their own LLM provider key. | Removed. Parsing help comes only from the on-device LLM or backend templating. | 2026-12-23 |
| D25 (first form) | Flutter app with a native Kotlin layer. | Pure Kotlin with Jetpack Compose. | 2026-12-23 |

## Proposed, not confirmed

Added by the main session on 2026-12-23 to use spare build capacity when the user asked for more parallel work. Built, but the user has not reviewed the scope.

| # | Proposal | Reason |
|---|---|---|
| P1 | A merchant normaliser and spend categoriser on the phone (`app/core-merchant`), with a bundled dictionary of Indian merchants and user corrections that stick. | SMS has no merchant category code, and reward exclusions depend on the category. No other component covered it. |
| P2 | SMS templates for more banks and card issuers than the user holds (`db/seeds/templates-more`). | D37 asks for balances on as many accounts as can be detected. |
| P3 | Seed data for the lounge database (`db/seeds/lounges`). | D8 needs a merged lounge database; this gives it a starting point before the scraper has run. |
| P4 | An end-to-end test harness with a fake OpenRouter server (`tests/e2e`, `tools/fake-openrouter`) and a contract checker (`tools/spec-check`). | Part of D57, started early. |

## Open questions

| # | Question | Why it matters |
|---|---|---|
| Q1 | Where is the six-month clock for D50 kept? Working assumption: on the phone, since the server never learns which templates matched. The server keeps every template; the phone stops trying one after six months without a match but keeps it for re-parsing old messages. | The user has not confirmed this reading. |

## Resolved questions

| Question | Answer |
|---|---|
| Which HDFC RuPay credit card? | HDFC Bank UPI Credit Card, a digital-only card in the HDFC app. |
| Which Yes Bank card? | Uni Card, a Yes Bank credit card. |
| Phones without an on-device LLM? | Backend templating (D32). No bundled LLM. |
| How is the review page protected? | Runs on the VM only for now (D13). |
| Flutter or Kotlin? | Kotlin with Jetpack Compose (D25). |
| Same model for scraper and templating? | Yes, `gpt-6-luna` through OpenRouter (D31). |
| Which accounts get balance tracking? | As many as can be detected (D37). |
