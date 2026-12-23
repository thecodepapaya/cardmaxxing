# Architecture

Last updated: 2026-12-23

Status: the constraints below are decided. The rest is the working design, and the technology choices are still proposals. See [decisions.md](decisions.md).

## Constraints

- **SMS processing is strictly local.** Raw SMS and anything derived from it never leave the phone.
- **Data flows one way, server to phone.** The server holds only public card data. No accounts, no uploads.
- **One scraping service, nightly,** fills a database from multiple sources.
- **Android only.**

Why one-way flow matters: it removes most of the privacy and security burden, and it makes the project easy to open later, since the server side is public data and the app's only network call is a catalog download.

## Shape

```
 NIGHTLY PIPELINE (server, public data only)          PHONE (all personal data)
 sources → fetch → extract → reconcile → review       SMS → filter → parse → event store
                                   │                                         │
                          published catalog ───── one download ────→  benefits engine → UI
```

## Catalog pipeline

1. **Source registry.** Each source has an authority tier. A higher tier wins a conflict. A lower tier that disagrees raises a flag and does not overwrite.
   1. Issuer PDFs: terms and conditions, key-terms documents, lounge lists
   2. Issuer product web pages
   3. Card network and lounge programme pages
   4. Community sites, as a "something changed" signal only, never as data
2. **Fetch.** Store each raw document by content hash. Unchanged hash means stop, so most nights do little work.
3. **Extract.** PDF or HTML to text and tables, then an LLM fills the catalog schema. Every fact carries a citation: document, page, quoted text. A hosted LLM is acceptable here because the input is public.
4. **Reconcile.** Each fact is stored with source, tier and effective dates. Devaluations are announced before they apply, so rules must be dated.
5. **Review.** Changes wait in staging. The user gets a diff notification.
6. **Publish.** A versioned, signed snapshot with a changelog, on static hosting.

Why not fully automatic: bank pages are inconsistent and the binding terms live in PDFs, so unreviewed extraction will be wrong often enough to matter.

### What the catalog contains

- **Card rules:** benefits, quotas, spend gates, caps, exclusions, period types, how an entitlement is delivered (swipe, voucher, app).
- **Lounge lists:** lounges, programmes, and which cards map to which programme. Kept separate from card rules because the sources and rate of change differ.
- **SMS parsing templates,** so a new bank format does not need an app release.
- **Issuer facts** the app needs, such as typical grace period.

## Phone app

1. **Sender filter first.** Only messages from known bank sender IDs are parsed or stored.
2. **Three parsing tiers.**
   1. Deterministic templates per sender
   2. On-device LLM for unmatched messages, with strict structured output
   3. Manual review queue
3. **LLM guard.** An extracted amount or card number is accepted only if it appears literally in the SMS text.
4. **Rebuildable store.** Raw SMS is kept encrypted along with the parser version. Everything else is derived, so history can be re-parsed when templates improve.
5. **LLM runs as a background batch** while charging, not when an SMS arrives.

### Event types

Spend, refund or reversal, payment received, statement generated, due reminder, fee charged, EMI conversion, reward points credited, lounge voucher issued, terms-change notice.

### Billing cycle estimation

- Statement SMS arrival approximates the statement date. The due date is usually stated in the message.
- Statement day is the most common day-of-month across cycles, tolerating a day or two of drift and month-end clamping.
- Fallback with only a due reminder: due date minus the issuer's typical grace period.
- Confidence rises with each observed cycle. Manual override is always available.

### Benefits engine

- A pure function: catalog snapshot plus events in, entitlement state out.
- Deterministic. No LLM.
- Every result carries an explanation, such as "1 railway lounge visit: unlocked by ₹X spend last quarter on card Y".
- Evaluates rules as of a date, using their effective dates.
- Usage comes from voucher SMS or a manual log.

## Open-sourcing later

- No personal data in the repo. Test fixtures use anonymised SMS.
- Play Store restricts SMS permissions, which only matters if the app is distributed there. Sideloading avoids it for personal use.
