# Architecture

Last updated: 2026-12-23

This is decided unless marked "(proposed)". See [decisions.md](decisions.md) for status.

## Constraints

- **SMS processing is local first.** SMS text leaves the phone in one case only: a message no template matched is scrubbed and sent to our backend, which returns a template.
- **The server stores no personal data.** It holds public card data. No accounts.
- **Android only.** Reference phone is a Pixel 10, but phones without an on-device LLM must work too.

## Shape

See [system-design.md](system-design.md) for the diagrams.

## Stack

- **Monorepo.** Layout: `app/` (Kotlin), `api/` (Go), `scraper/` (Python), `db/` (migrations), `deploy/` (Compose), `docs/`.
- **Go API:** a single service.
- **Python scraper:** a microservice run by nightly cron.
- **Postgres** for the catalog, raw document index, staging and ledger.
- **Docker Compose** on an Oracle Cloud free-tier VM.
- **Android app** in pure Kotlin with Jetpack Compose.
- **OpenRouter** for every server-side LLM call, using `gpt-6-luna`.

### What the Go API does

- Serves the catalog snapshot and changelog to the phone.
- Serves SMS templates to the phone.
- Generates an SMS template from a scrubbed message, through OpenRouter.
- Backs the internal review page and the change ledger.
- Owns and applies database migrations, since two services share one database.

## Catalog pipeline

1. **Source registry.** Each source has an authority tier. A higher tier wins a conflict. A lower tier that disagrees raises a flag and does not overwrite.
   1. Issuer PDFs: terms and conditions, key-terms documents, lounge lists
   2. Issuer product web pages
   3. Card network and lounge programme pages
   4. Community sites, as a "something changed" signal only, never as data
2. **Fetch.** Store each raw document by content hash. Unchanged hash means stop.
3. **Extract.** PDF or HTML to text and tables, then an LLM fills the catalog schema. Calls go through OpenRouter to OpenAI's latest Luna tier, `gpt-6-luna` as of 2026-12-23. Every fact carries a citation: document, page, quoted text.
4. **Reconcile.** Each fact is stored with source, tier and effective dates. Devaluations are announced before they apply, so rules must be dated.
5. **Publish.** Tier-1 changes publish automatically. Conflicts wait on the internal review page, which runs on the VM only for now.
6. **Ledger.** Every change is recorded: what changed, on which night, and why (source, citation, tier).
7. **Snapshot.** Versioned and signed, with a changelog.

Safety for auto-publish: a fact publishes only if its quoted citation appears literally in the source document, and any snapshot version can be rolled back.

### What the catalog contains

- **Card rules:** benefits, quotas, spend gates, caps, exclusions, period types, how an entitlement is delivered (swipe, voucher, app). Covers credit and debit cards.
- **Lounge database:** lounge lists from all card providers merged into one. Merging means matching the same lounge across lists, by airport code, terminal and normalised name. Each lounge links to the programmes and cards that admit it.
- **Sender registry:** the known bank sender IDs the phone will accept.
- **SMS parsing templates,** stored in Postgres, so a new bank format does not need an app release.
- **Issuer facts** the app needs, such as typical grace period.

## Phone app

1. **Sender filter first.** Only messages from senders in the registry are processed or stored.
2. **Parsing order,** local first.
   1. Deterministic templates per sender
   2. On-device LLM, where the phone has one
   3. Backend templating: send the scrubbed SMS, get a template back, parse locally
   4. Manual review queue
3. **LLM guard.** An extracted amount or card number is accepted only if it appears literally in the SMS text.
4. **Rebuildable store.** Raw SMS is kept encrypted along with the parser version. Everything else is derived, so history can be re-parsed when templates improve.

### Template sync

- Templates live in the server database.
- The app downloads the full set on first launch.
- A once-a-day WorkManager job checks for newer templates.
- Templates are versioned separately from the card-rules snapshot, and the app fetches only what is newer than its version.
- The same daily job checks for a newer catalog snapshot.
- Newly arrived templates are re-run over stored messages that are unparsed or waiting in the review queue.
- A template written for one phone returns to it at once, but reaches other phones only after review.

### Template lifetime

- Several templates can be live for one card or sender at the same time, because banks send more than one format in parallel.
- A newer template never replaces an older one.
- A template is retired only after six months without a match.
- Working assumption, not yet confirmed: the phone tracks when each template last matched. The server keeps every template. A retired template is skipped for new messages but kept for re-parsing old ones.

### LLM use

- **On-device model** where the phone has one (Gemini Nano on the Pixel 10; confirm the API before building on it).
- **When:** both on arrival and as a background batch, and only for messages detected as one of the event types.
- **Detecting the type without the LLM:** sender and keyword rules to start, behind an interface so a small bundled model can take over later.
- **No user-supplied provider key.** That option was dropped.

### Backend templating

For phones with no on-device LLM, and for anything the local model cannot parse.

1. The phone scrubs the SMS: amounts, card and account digits, reference numbers, dates, balances, names, UPI IDs and merchant names become placeholders. The user can preview the result.
2. The phone sends the scrubbed text to the Go API.
3. The backend asks the LLM, through OpenRouter, for a template and returns it.
4. The phone tests the template against the original SMS, then parses locally. A failed test sends the SMS to the review queue.
5. The template is saved in the server database as a candidate for the shared set, so each new format is solved once.

Scrubbing accuracy: pattern rules catch numbers and dates reliably but can miss free-text names. The app starts with rules plus the preview.

Room for a model later: scrubbing and likely-event detection each sit behind an interface, so a small on-device model (TensorFlow Lite, now LiteRT, or similar) can replace or assist the rules without changing the rest of the pipeline.

The endpoint spends the owner's OpenRouter key, so it gets a rate limit and app token before the project is opened.

### Encryption

- The app database is encrypted with SQLCipher.
- The key is generated on first run and held in the Android Keystore.
- Android auto-backup is turned off for the app.
- Caveat: the same SMS stays unencrypted in the phone's own inbox. This protects our copy and the derived ledger, not the originals.

### Event types

Spend, refund or reversal, payment received, statement generated, due reminder, balance update, fee charged, EMI conversion, reward points credited, lounge voucher issued, terms-change notice.

### UPI and debit cards

- UPI spend comes through the same pipeline and templates.
- The payment rail (card swipe, UPI) is modelled separately from the funding source (credit card, bank account). UPI on a RuPay credit card is credit card spend, often with different reward rules.
- UPI events are deduplicated by UPI reference number.
- Debit cards have no billing cycle, but they do carry spend-gated benefits such as lounge access.

### Balance tracking

- Tracked locally for cards (available limit, outstanding) and bank accounts (available balance), for as many accounts as SMS reveals.
- Sources: balance SMS, and the balance figure many transaction SMS carry, both read by templates.
- The last balance seen in an SMS is the anchor; ledger events since then adjust it.
- The app shows when the balance was last observed and whether the figure is observed or estimated.
- A new balance SMS that disagrees with the running total quietly becomes the new anchor. The user is not alerted.

### Billing cycle estimation

- Statement SMS arrival approximates the statement date. The due date is usually stated in the message.
- Statement day is the most common day-of-month across cycles, tolerating a day or two of drift and month-end clamping.
- Fallback with only a due reminder: due date minus the issuer's typical grace period.
- Confidence is tracked internally and shown only in settings or advanced settings. Manual override is always available.

### Benefits engine

- A pure function: catalog snapshot plus events in, entitlement state out.
- Deterministic. No LLM.
- Every result carries an explanation, such as "1 railway lounge visit: unlocked by ₹X spend last quarter on card Y".
- Evaluates rules as of a date, using their effective dates.
- Usage comes from voucher SMS or a manual log.

### Not in scope for now

- Backups.

## Hosting notes

- Free-tier VMs can be reclaimed, so Postgres is dumped nightly to Oracle object storage.
- If the VM is ARM-based, container images must be built for ARM.
- The internal review page is not exposed outside the VM yet. The user will set up infrastructure and access later.

## Open-sourcing later

- No personal data in the repo. Test fixtures use anonymised SMS.
- Play Store restricts SMS permissions, which only matters if the app is distributed there.
