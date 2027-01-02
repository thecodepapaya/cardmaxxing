# Architecture

Last updated: 2026-12-25

This is decided unless marked "(proposed)". See [decisions.md](decisions.md) for status.

The Android app is CardMaxxing (`dev.thecodepapaya.cardmaxxing`, D73); the server side follows (Go module `thecodepapaya.dev/cardmaxxing/api`, images `cardmaxxing-api` and `cardmaxxing-scraper`, Compose project `cardmaxxing`, VM path `/opt/cardmaxxing`, D81). The repo folder is `cardmaxxing` too.

## Constraints

- **SMS processing is local first.** SMS text leaves the phone in one case only: a message no template matched is scrubbed and sent to our backend, which returns a template.
- **The server stores no personal data.** It holds public card data. No accounts.
- **Android only.** Reference phone is a Pixel 10, but phones without an on-device LLM must work too.

## Shape

See [system-design.md](system-design.md) for the diagrams.

## Stack

- **Monorepo.** Layout: `app/` (Kotlin), `api/` (Go), `scraper/` (Python), `db/` (migrations and seeds), `deploy/` (Compose), `docs/`. Also `tools/` (contract checker, fake OpenRouter, the generator of the synthetic SMS fixture matrix), `tests/e2e/` and `.github/` (CI/CD). Binding contracts between components are in `docs/specs/`; change them first.
- **Go API:** a single service.
- **Python scraper:** a microservice run nightly (a systemd timer on the VM, D76).
- **Postgres** for the catalog, raw document index, staging and ledger.
- **Docker Compose** on an Oracle Cloud free-tier VM.
- **Android app** in pure Kotlin with Jetpack Compose.
- **OpenRouter** for every server-side LLM call, using `gpt-6-luna`.

### What the Go API does

- Serves the signed data pack, which holds the catalog and the active SMS templates. It checks the manifest's signature with the public key, then serves the stored bytes unchanged; it never signs.
- Generates an SMS template from a scrubbed message, through OpenRouter. The endpoint needs the app token and is rate limited per client plus a daily cap on model calls. A sender the server has not listed is not refused: its header is recorded as unverified and the template stays a candidate (P38).
- Backs the internal review page and the change ledger: conflicts, templates, lounge lists, those the nightly run found included, and the cards that open them (`/lounges`), discovered banks and cards (`/discovered`), unverified senders (`/senders`), nightly runs, and a read-only page of every bank with its listing pages and cards (`/banks`), with the templates phones' messages gave (`/banks/from-phones`). A rejected card, or a confirmed one not published yet, can be put back to waiting; several cards of a bank are decided together (P48). In production it is on the API's own hostname under `/review/` (`REVIEW_PUBLIC_PATH`, D103), behind HTTP Basic auth with a lockout for wrong passwords and a cross-site check on every form; the API refuses to start with it public and no private password. The page also has its own listener (`:8081`), which `server status`, local runs and tests use. `init-secrets.sh` generates a random password (user `owner`), and `deploy.sh` refuses the old committed default, which is public in the repo's history (P27, refines D82).
- Owns and applies database migrations and then the seed files at start-up, since two services share one database.
- Sits behind the VM's existing Nginx Proxy Manager, which sits behind Cloudflare. By design TLS ends at Cloudflare and again at NPM (D74); today the leg from Cloudflare to the VM is plain HTTP (Hosting notes).

## Catalog pipeline

0. **Issuer registry.** A seeded list of banks with their domains and listing pages, checked against the regulator's published table (`db/seeds/issuers/`). It holds issuers, never cards (P37).
1. **Source registry.** Each source has an authority tier. A higher tier wins a conflict. A lower tier that disagrees raises a flag and does not overwrite.
   1. Issuer PDFs: terms and conditions, key-terms documents, lounge lists
   2. Issuer product web pages
   3. Card network and lounge programme pages
   4. Community sites, as a "something changed" signal only, never as data
2. **Fetch.** Store each raw document under the sha256 of its exact bytes, so citations point at exact bytes. Whether a document is new is decided by the byte hash for PDFs, and for HTML by a hash of the normalised main text (`sources.last_text_sha256`), because pages change bytes nightly without changing content. Not new means stop. Fetching is budgeted: requests per night and per host, a gap between requests to one host, back-off after refusals, megabytes stored per night, and a database size at which it stops. `robots.txt` is read for its `Crawl-delay`; its rules are not enforced unless `FETCH_OBEY_ROBOTS=true` (D100).
   - **Steps** (D110, D112, D119). A bank's page that refuses our request is asked for through ScrapingBee, without and then with JavaScript, then the same two through its premium proxy, and counts as not fetched only when all fail. Credits are spent on one night a month; on the others such a page waits, and has not failed. The step that worked is remembered, credits are counted per night, and without a key none of this exists.
   - **Sitemaps** (end of fetch, P47). Once a week each bank's sitemap is walked, without a model and within its own request cap. Pages whose address looks like one card's own page become sources, read a few a night from the next night on. It covers what a listing page hides behind scripts or a "load more" button.
   - **Discover** (between fetch and extract). For each bank's listing page whose text changed: links are parsed in code and kept only on the bank's own domains, the model lists the cards on the page, and each new one becomes a candidate with an id minted by code and a cited `identity` fact; a card the page states on several networks becomes one candidate per network (P45). Each card's own page, and the terms, fees and benefits documents linked from it, become sources and are fetched and read; their links are on the card's row on `/discovered`, and only a card with one that was read can be confirmed there (P63). The model reads its benefits (extract) after that. A page from the sitemap is read without the model: it is tied to a known card, or proposes a new one named by its own heading, marked "found in the bank's sitemap", or is set aside (P47).
3. **Extract.** PDF or HTML to text and tables, then an LLM fills the catalog schema. Calls go through OpenRouter to OpenAI's latest Luna tier, `gpt-6-luna` as of 2026-12-23. Every fact carries a citation: document, page, quoted text. Each document is committed on its own and its outcome recorded, so a failure costs one document and the next run resumes from there; a night that leaves documents over ends `partial`, with the later stages run (P31). Prompts are scoped to the source's issuer, work is ordered by priority with every fourth place going to what has waited longest, and model calls and cost are capped per night over discover and extract together (P37, P40).
4. **Reconcile.** Each fact is stored with source, tier and effective dates. Devaluations are announced before they apply, so rules must be dated. Differences in wording alone are not a conflict. The model names each rule's series, so it is shown the ids that exist, and a second series that looks like a known benefit waits for review (P32).
5. **Publish.** Tier-1 changes publish automatically. Conflicts wait on the review page.
6. **Ledger.** Every change is recorded: what changed, on which night, and why (source, citation, tier). A published rule found to repeat another is withdrawn to review, with a ledger row, never deleted.
7. **Snapshot.** Versioned, with a changelog. The scraper builds it from the database. Anything without a citation is left out, and so is a card programme whose rule series has no published rule (catalog rule 9). A confirmed card with no rules yet is in it by name alone, and a confirmed bank with its senders even with no card. Every document is checked against the catalog schema and its cross-reference rules before it is stored; what the app accepts is checked when the pack is made, against a snapshot of its readers (P39, P87, D117). A change to seed-owned tables also triggers a build.
8. **SMS header list** (runs just before the snapshot, D111). Every night one request asks whether the access providers' list of SMS headers is a new one, by its size. A new one is downloaded, read by fixed rules without a model, and deleted; the banks' headers and the other businesses' headers for the data pack change only when their content does, and a bank's new header joins the sender registry. A list that looks cut, reshaped or much smaller or larger than the last, for all banks or for one, is refused whole until the owner accepts it, and neither that nor a site that is down fails the night.

The scraper's stages run in this order: fetch, discover, extract, reconcile, publish, lounges, headers, snapshot, pack. The last puts the newest snapshot, the templates and the files of `data/pack/` into one data pack and signs it with Ed25519 (the private key is given to the scraper only); it also runs after every deploy. The run is told its time limit and always keeps 30 minutes to publish; a night that leaves work over ends `partial` (P40).

### Any bank, any card (built 2026-12-25, P34 to P41, not confirmed by the owner)

Written into the specs after the owner asked why "Add a card" showed three banks, then built; on `main` and in production, awaiting the owner's confirmation. The audit found the product was tied to the owner's nine cards in three places: the picker, the phone's sender filter (only banks with a published card were read at all), and a pipeline that could not create a card. The answer is mechanisms, not a longer list.

- **Server: curate issuers, never cards.** A registry of banks is seeded and checked against the regulator's published list. `discover` reads each bank's own listing pages, and the card pages its sitemap names (P47), and proposes its cards as cited `identity` facts; ids are minted by code and every URL is a link or a sitemap entry found on the bank's own domain. The owner confirms per bank on `/discovered`, a card only once a page or document of its own has been read (P63). A confirmed card is in the snapshot by name alone until its benefits are read; a confirmed bank is in it with its senders even with no card. Fetching has budgets, keeps a gap between requests to a host and backs off; it reads robots.txt for the Crawl-delay but does not enforce its rules unless `FETCH_OBEY_ROBOTS=true` (the owner's decision, D100); model calls and cost are capped per night.
- **Server: a template for any sender.** The templating endpoint no longer refuses a sender it has not listed; it records the header as unverified and the template stays a candidate (P38).
- **Phone: any bank's messages.** The sender directory is the catalog's registry, senders named by held templates, senders learned on the phone, and under them the headers the operators' list registers to 56 card-issuing banks, which the app ships so that a bank is known and named from its first message (D104, the data pack's `bank_senders`; the catalog decides about every bank it has senders for). A header in none of them that the access providers' header list registers to a business whose name says that it is no bank, card issuer or payment-account provider is not read at all (D102; the app ships those headers without any name, about 168,000 of them in a 288 KB part of the data pack derived by `tools/sender-headers`, read on first use). Any other unknown business header is admitted on the shape of its message alone, in memory; personal numbers are never read and a message that fails is never stored (P34). The first message to pass is held; a second, different one confirms the sender, and without one the held message is deleted after 45 days (P41). On each card only its own bank's reports count (listed senders, else the sender it was found from and those the user counts), so a shop or insurer that writes about the card adds nothing to it (P41). A prepaid wallet's messages print no ending, so the headers and words of the pack's wallet list name them, and everything else those headers write is dropped (P95). A deterministic structural extractor then reads the fields any bank's alert has, through the same literal-presence guard as the model (P35).
- **Phone: one account per account.** A bank that prints an account as `XXXX4082` and as `XX774082` means one account: endings of one bank and kind that end in each other are the same instrument, unless a short one could be several (P42, phone-data-model.md 8.7). The other party's account in a transfer alert is never one of the user's (P90, 8.6), and an account is made only by a message that proves it is the user's at that bank; a weaker one files on a known account or waits in review (P103, 8.7), where the user is asked "Is this your account?" (P105).
- **Phone: any card.** A card the list lacks can be added and tracked in full, and "It's a different Northwind card" is an answer, not a dead end (P36). Its bank is picked from every bank the app knows, never typed (D114).
- **What does not wait for the owner:** reading, parsing and tracking a card from any bank. **What does:** a bank's name and cards appearing in the pickers, benefits, and a template reaching other phones. All three are decided on the review page (D103).
- **Proof:** a generated matrix of synthetic messages from invented banks (`docs/specs/fixtures/generic/`, written by `tools/sms-fixture-gen`), run by the contract checker and the phone's conformance test.
- **Compatibility:** snapshots stay schema 1. Since merchant codes and `not_earned` (D106, D107), one that has them is refused by app 0.1.2 and older, which keep the catalog they have; no app release is protected yet (D117).

Specs: phone-data-model.md 3, 8.5 to 8.7; ui-design.md "Cards layout", "Add a card"; server-interfaces.md 3.4, 3.5, 4.4; catalog-schema.md section 5. Not built: decisions.md Q20 to Q25.

Safety for auto-publish: a fact publishes only if its quoted citation appears literally in the source document, and any snapshot version can be rolled back.

### Seed data

Issuers and the issuer registry (their domains and listing pages), the nine hand-typed card products, lounge programmes, the source registry, spend categories, the sender registry, curated SMS templates and a starting lounge list come from `db/seeds/`, not from the scraper. No more cards are typed: `discover` finds them (P37). The SQL that is loaded is generated into the top level of `db/seeds/`; hand-edited inputs live in its subdirectories. The API applies each file once at start-up; the standalone loader `db/seeds/load.sh` is idempotent. Seeded lounges reach the phone once the owner confirms them on the internal review page (`/lounges`, D70), cited from the seed list they were transcribed from (`seed_documents`), or once the scraper publishes a cited listing for them. Unconfirmed seeded rows never reach the phone. The owner can also set and confirm which lounge programme a card's lounge rule series is spent at, which no document read so far states. Each owner decision is a change-ledger row (`reason = owner_review`); one on a card link makes the next nightly snapshot a new version, one on a lounge the next data pack; a later fact that disagrees opens an `owner_review_disagrees` conflict instead of overriding it.

### What the catalog contains

- **Card rules:** benefits, quotas, spend gates, caps, exclusions, period types, how an entitlement is delivered (swipe, voucher, app). Covers credit and debit cards.
- **Lounge database** (its own part of the data pack, not of the catalog): lounge lists from all card providers merged into one. Merging means matching the same lounge across lists, by airport code, terminal, zone and normalised name. Each lounge links to the programmes and cards that admit it.
- **Sender registry:** the bank sender IDs the server knows, each with its issuer. Besides those seeded with the templates, it holds the headers the access providers' header list registers to an issuer under its legal name (1,415 headers of 56 issuers as on 25 December 2026, seed `0313`, D102); the seed never changes a row that exists, and the owner retires a wrong one. The list itself (76 MB, every registered business by name) is not in the repository. On the phone it is the first of four sources of senders (P34, D104). A sender recorded from a template request is `unverified`, has no issuer and is in no snapshot until the owner assigns it (P38).
- **Cards and banks known by name:** a confirmed discovered card with no rules yet, and a confirmed bank with no card.
- **SMS parsing templates,** stored in Postgres, so a new bank format does not need an app release.
- **Issuer facts** the app needs, such as typical grace period.

## Phone app

1. **Sender admission first.** A message is processed when its sender is in the phone's directory (the catalog's registry, senders named by held templates, senders learned on the phone, the banks' and wallets' headers the app ships), or when an unknown business header's message passes the structural gate; see "Any bank, any card" (P34, P41). Personal numbers, `-P` (promotional) messages and `-G` (government) ones from a sender in no directory are never read (D116, P88); `-S`, `-T` and no suffix are treated alike. A message that fails is never stored.
2. **Parsing order,** local first.
   1. Deterministic templates per sender
   2. Structural extractor: rules with no bank names, answering only when the message is unambiguous (P35)
   3. On-device LLM, where the phone has one
   4. Backend templating: send the scrubbed SMS, get a template back, parse locally
   5. Manual review queue
3. **Literal-presence guard.** An amount or card number extracted by the model or the structural extractor is accepted only if it appears literally in the SMS text, with its currency. With no currency mark it is rupees only where its place in the sentence is certain (D118).
4. **Rebuildable store.** Raw SMS is kept encrypted along with the parser version. Everything else is derived, so history can be re-parsed when templates improve. Not kept: a held first message no second one confirmed (deleted after 45 days), an unreadable message from a sender that counts on no card, and a wallet message the rules cannot read.

In the code the order is: sender admission (a wallet's message is read and stored, or dropped, right there), templates, event detector (not an event: dropped, nothing stored), store the raw SMS, structural extractor, on-device LLM, backend templating, review queue (`DefaultParsePipeline` in `app/core-parsing`, phone-data-model.md 8.1). The first import of past messages is one WorkManager job run as a foreground service with a silent progress notification, so it carries on when the app is closed (D99, P33). A message that fails while the inbox is imported waits on a short list and is tried again by later runs, because raw SMS is what everything is rebuilt from. A failed try counts only when storing works (the run stored something, or a test row could be written and deleted), and at most once a day; after three counted tries the message is given up and Settings says how many were. So an outage gives up nothing and stops the run early, and bad messages cannot block the ones behind them.

The UI follows `docs/specs/ui-design.md` and was rewritten against it on 2026-12-24, with a fix round after. It builds and its unit tests, lint and screenshots pass; it is not device-verified with data. Four tabs: Home, Spend, Benefits, Cards. Settings opens from Home, and the review queue, shown as "Messages we couldn't read", opens from Settings. This note does not describe screens further.

### Data pack (D105 to D107; built in the app, the server's part is still to be merged)

- Everything the phone downloads for all users is one versioned set: a signed manifest that names eleven parts by hash (banks' senders, non-financial headers, merchant rules, merchant codes, scrub rules, templates, catalog, exchange rates, lounges, prepaid wallets, the words of the fallback reader). Contract: [data-pack.md](../specs/data-pack.md).
- The words by which the phone reads a message no template matches (`parse_rules`, P97) are data; what is done with them is code. So a bank's new wording comes with the daily pack, and nothing in a pack can take away or turn round a word the app knows, among them those that keep out unknown senders and mark a payment as not made. A new word with a wrong meaning can still misread, as a wrong template can (data-pack.md section 17).
- The app ships a pack (`data/pack/`), so a fresh install works offline from the first minute. A newer signed one replaces it whole, daily; unchanged parts are not downloaded again.
- The daily job checks the signature before it reads the manifest, and each part's size and SHA-256 before it reads the part. Then every part passes its own strict reader, and one database transaction switches packs. Anything that fails leaves the active pack. A stored pack that no longer holds falls back to the one before it, then to the bundled one.
- The public keys are built into the app (Gradle property `ccCatalogKeys`). Debug builds talking to the local dev stack use the published test key; a release build fails without a real key, refuses the test key, and proves its bundled pack against a manifest production signed (`checkReleasePack`). Two keys can ship at once while the signing key rotates.
- A new pack sets off only what its changed parts need: a full read again of stored messages and inbox when a part that decides how messages are read changed (P93), a re-parse of waiting messages, a rebuilt sender directory, stored spends categorised again, payments in other currencies estimated.
- The scraper assembles and signs it as its last stage; the API only serves it.
- The part `lounges` (D108) holds every reviewed lounge and the lists that name it. A card's rule links to a list, and the list to its lounges; the phone joins them without a model. Golf, concierge, insurance and other card benefits are extracted into the catalog, and the app counts and shows them: [lounges-and-benefits.md](../specs/lounges-and-benefits.md).
- Merchant codes named in card terms are kept with their citation and mapped to our spend categories on the server. The phone still decides by category, because an SMS carries no code, and shows the codes on the card's screen.

### Merchants and spend categories

SMS carries no merchant category code, so `app/core-merchant` normalises merchant text to a key and assigns a spend category from the active pack's merchant rules and catalog (proposal P1). The categories are a closed, seeded list of 25 keys (catalog-schema.md, Spend category; D85 added `telecom`, `healthcare`, `transport`, `apparel`, `electronics`, `gift_cards`, `gaming`, `donations` and `investments`, with `telecom` carved out of `utilities`; D86 added `tax`, carved out of `government`, and `tolls`, carved out of `transport`). Issuers' documents are the authority for categories (D86): a rule lists a category only where its cited source names or defines it (its wording or MCC list), and a term the scraper finds with no key is held for owner review as a `needs_review` conflict (detail `unknown_category: ...`) rather than dropped. A user's correction is stored on the phone (`category_overrides`, Room database version 2) and re-categorises that merchant's stored SMS-derived spends and refunds in the same transaction; manual entries are left alone.

### Templates on the phone

- Templates live in the server database; all active ones, and the ids of withdrawn ones, are a part of the data pack.
- When a new pack changes them, they are re-run over stored messages that are unparsed or waiting in the review queue. So is a template fetched directly for one message. A re-parse never calls the backend.
- A template written for one phone returns to it at once, but reaches other phones only after review.

### Template lifetime

- Several templates can be live for one card or sender at the same time, because banks send more than one format in parallel.
- A newer template never replaces an older one.
- A template is retired only after six months without a match.
- Working assumption, not yet confirmed: the phone tracks when each template last matched. The server keeps every template. A retired template is skipped for new messages but kept for re-parsing old ones.

### LLM use

- **On-device model** where the phone has one: Gemini Nano through Google's ML Kit GenAI Prompt API (`com.google.mlkit:genai-prompt`). A phone without it reports the model unavailable and falls through to backend templating. A message the model has not tried yet (import, model still downloading, no answer) waits for it and is not offered for sending; each charging batch tries again, until the third run without an answer or 7 days (P30, phone-data-model.md 8.1). Whether the library sends its own usage data to Google is not yet checked (Q4).
- **When:** both on arrival and as a background batch, and only for messages detected as one of the event types.
- **Detecting the type without the LLM:** sender and keyword rules to start, behind an interface so a small bundled model can take over later.
- **No user-supplied provider key.** That option was dropped.

### Backend templating

For phones with no on-device LLM, and for anything the local model cannot parse. Never for a message the local model has yet to try.

1. The phone scrubs the SMS: amounts, card and account digits, reference numbers, dates, balances, names, UPI IDs and merchant names become placeholders. Then the scrubbed text must pass the scrubbed-text check, or nothing is sent. The check refuses a run of four or more digits in any script, an amount after `Rs`/`INR`/`₹`, an e-mail or UPI id, a link, and any line break or unusual space.
2. The user sees the scrubbed preview and allows or refuses the upload; a refusal or "ask later" puts the message in the review queue, the latter as awaiting consent. Only after consent does the phone send the scrubbed text, the sender id and a hint to the Go API. The approval is for one message and the exact text shown: it is checked again at the point of sending, any other text is refused, and another message that scrubs to the same text is not covered. While the message is already being processed (arrival or batch), the approved retry does not start and the user is asked to try again in a moment; a slower run can never replace a parsed result with a review item, undo a skip, or ask again after the user chose not to send (phone-data-model.md 8.1).
3. The backend asks the LLM, through OpenRouter, for a template and returns it.
4. The phone tests the template against the original SMS, then stores it and parses locally, and re-parses other waiting messages with it. A failed test sends the SMS to the review queue and the template is not stored.
5. The template is saved in the server database as a candidate for the shared set, so each new format is solved once.

One check, two places (D68): the phone runs the scrubbed-text check before upload, and the server runs it again before storing or forwarding anything. Both load the same rules, as data: the phone from its active data pack (`data/pack/scrub_rules.json`), the server from its embedded copy. The phone names its rules by hash, and a server with other rules that refuse the text answers 409, so the phone syncs once and tries once more (D107). They are ordered regex rules in the shared template dialect, plus a few declarative steps. Each side has only a small generic interpreter, so the two cannot drift. Shared fixtures in `docs/specs/fixtures/scrub/` run in both test suites. Details: [scrub-check.md](../specs/scrub-check.md).

Scrubbing accuracy: pattern rules catch numbers and dates reliably but can miss free-text names. The app starts with rules plus the preview.

Room for a model later: scrubbing and likely-event detection each sit behind an interface, so a small on-device model (TensorFlow Lite, now LiteRT, or similar) can replace or assist the rules without changing the rest of the pipeline.

The endpoint spends the owner's OpenRouter key, so it requires the app token and is rate limited: a per-client token bucket plus a daily cap on model calls. Behind Cloudflare and NPM the client is `CF-Connecting-IP` (`CLIENT_IP_HEADER`), trusted only from a private peer. Without that setting it is the last `X-Forwarded-For` entry from a private peer, otherwise the connection address. The header is only trustworthy if the origin accepts traffic from Cloudflare alone (D63, deploy/README.md "Origin lock-down").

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
- UPI events are deduplicated by UPI reference number. A copy on a hidden card is kept only when no visible card or account has one.
- A payment reported by the bank and again by a shop or payment app is counted once (`CrossSenderDeduplicator`, P34). A card payment told as "received" and later as "credited" is too (`CreditedPayments`, P92), and so are a message delivered twice within seconds a transfer the bank confirms after its debit, and an order confirmed beside the wallet payment for it (`RepeatedReports`, P96).
- Money moved between the user's own cards and accounts is not spend: a card bill paid from an account, or a transfer to the user's other account, leaves the account's balance and no spend total (`OwnTransfers`, P94; phone-data-model.md 8.2). The user can say that one was a spend, and take that back (`said_spends`, P98).
- A wallet is an instrument of its own, one per provider, with a balance like an account's and nothing a card has. What it pays is spend. Money the user puts in it is not: from an account it is a transfer, and from a card it stays on the card's bill but is in no total over all cards. Only for a wallet that has told of a payment, else the money would be counted nowhere. Credits with a last day are spent first and leave the balance when it is over (P95; phone-data-model.md 8.2, 8.7).
- A payment in another currency keeps its amount and currency. Its rupees are the bank's (in the message, or posted within 10 days: `ForeignSettlement`), else what the user typed, else the phone's estimate: the day's rate plus the card's foreign currency fee, 3.5% when that is not known, and 18% GST on the fee. The estimate is made once, stored, counts in totals and spend gates, and is marked in the UI (D113, P78; phone-data-model.md 8.8). Rates come from one public table, fetched once a night by the server and downloaded whole by every phone, so no request names a payment.
- Debit cards have no billing cycle, but they do carry spend-gated benefits such as lounge access.

### Balance tracking

- Tracked locally for cards (available limit, outstanding) and bank accounts (available balance), for as many accounts as SMS reveals.
- Sources: balance SMS, and the balance figure many transaction SMS carry, both read by templates.
- The last balance seen in an SMS is the anchor; ledger events since then adjust it. Of two events at one time, the one whose message arrived last is the newer (P92), except within one burst of messages whose printed balances chain in one order (D118).
- The app shows when the balance was last observed and whether the figure is observed or estimated.
- A new balance SMS that disagrees with the running total quietly becomes the new anchor. The user is not alerted.

### Billing cycle estimation

- Statement SMS arrival approximates the statement date. The due date is usually stated in the message.
- Statement day is the most common day-of-month across cycles, tolerating a day or two of drift and month-end clamping.
- Fallback with only a due reminder: due date minus the issuer's typical grace period.
- Confidence is tracked internally and shown only in Settings' diagnostics, in debug builds (D23, P15). Manual override is always available.

### Benefits engine

- A pure function: catalog snapshot plus events in, entitlement state out.
- Deterministic. No LLM.
- Every result carries an explanation, such as "1 railway lounge visit: unlocked by ₹X spend last quarter on card Y".
- Evaluates rules as of a date, using their effective dates.
- Usage comes from voucher SMS or a manual log.

## Hosting notes

Full runbook and checklist: [deploy/README.md](../../deploy/README.md). One deployment, production, at `cardmaxxing.thecodepapaya.dev` (D93, D95); no staging.

State on 2026-12-25: the VM runs `main` through the auto-deploy timer, healthy, and the API is public at https://cardmaxxing.thecodepapaya.dev through its NPM proxy host. The real OpenRouter key is installed and the nightly and deploy timers are on. Still to come: Full (strict) TLS (Q16), which the review page's password needs too, and `REVIEW_PUBLIC_PATH=/review` in the VM's `deploy/.env` (D103).

- **Request chain:** client → Cloudflare → Nginx Proxy Manager (already on the VM, in Docker) → api. There is no Caddy (D74). The target is Full (strict) TLS; today Cloudflare reaches the VM over plain HTTP ("Flexible"), which must change for this hostname before phones use the API (Q16). On NPM this project may only add its own proxy-host entry (D96).
- **Compose:** `compose.yaml` at the repo root includes `deploy/docker-compose.yml`. It runs:
  - Postgres, on an internal network with no route out and no published port;
  - the API, which joins NPM's Docker network (`NPM_NETWORK`) and publishes no host port;
  - the scraper (profile `jobs`, never started by `up`).
- **Local development** is a separate Compose project, `cardmaxxing-dev` (`dev/compose.yaml`, run by `dev/dev.sh` and the VS Code tasks, D88): the same two images built locally, a fake model and synthetic documents, ports on loopback. It shares no volume, network, image tag or secret with production. The app's `debugApiTarget` switch picks it or production.
- **Containers:** non-root, read-only root filesystems, all capabilities dropped, `no-new-privileges`. CPU and memory limits are sized for the smallest Ampere shape, and logs rotate.
- **Secrets** are files read through `<NAME>_FILE` (Compose secrets); the signing key is mounted only into the scraper (D75).
- **Nightly:** a systemd timer (`Persistent=true`) runs `deploy/scripts/nightly.sh`: a locked scraper run with a timeout (`NIGHTLY_TIMEOUT`, 5h, inside the unit's 6h30min; the scraper is told the limit), then the backup, which runs even if the scraper failed (D76).
- **Backups:** dumps go to `deploy/backups`, nightly and before each deploy, with rotation and a tested restore (`restore.sh verify`), (D77, reverses D26). They stay on the VM: an off-VM copy is not set up, the owner skipped it on 2026-12-23 (D83). A reclaimed free-tier VM loses them.
- **Watching it:** `make status` and the API's `/status` show catalog freshness, the last nightly run and backup age, with no external service.
- **Images** are built for arm64 only (P26): `cardmaxxing-api`, `cardmaxxing-scraper` and `cardmaxxing-deploy` on GHCR. The `-deploy` image carries the Compose files and scripts, so the VM needs no git checkout.
- **Delivery:** the VM pulls (P25). A systemd timer runs `deploy.sh auto` every 5 minutes, which dumps the database, switches to a newly published commit, waits for health and rolls back images and Compose files on failure. GitHub holds no key to the VM. The nightly scraper runs the pulled image without rebuilding.
- **App release:** a `v*` tag makes GitHub Actions sign the app and publish a GitHub release with per-ABI APKs, a universal APK, the app bundle and `SHA256SUMS` (D94, P28, P29; [app/README.md](../../app/README.md#release-signing)). The same bundle, the release's own file, can go to Google Play through fastlane: by hand, or on the tag, after the release is published, to the internal testing track once `PLAY_AUTO_PUBLISH` is set (D101, D120; the Play Console setup is the owner's, [.github/AUTOMATION.md](../../.github/AUTOMATION.md#google-play)).

## Public repository

The repo is public at github.com/thecodepapaya/cardmaxxing. A licence is not settled (Q18).

- No personal data in the repo. Test fixtures use anonymised SMS. [user-cards.md](user-cards.md) lists only the names of the card products the user holds; the user decided it is not sensitive and stays in the repo (D69).
- Play Store restricts SMS permissions, which only matters if the app is distributed there.
