# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Status

No code exists yet. The project is in the architecture phase, so there are no build, lint or test commands. Add them here when the first component is scaffolded.

## Working style (set by the user)

- **Implementation goes to subagents.** Use Sonnet or Opus subagents for the actual implementation work, and run as many in parallel as the task allows.
- **Chat replies use numbered points,** so the user can refer to each one by number when giving feedback.
- **No walls of text, ever.** Keep each point short.

## What this is

A personal credit card tracker for India, Android only. It may be open-sourced later. It:

- tracks which card products the user holds (picked manually from a catalog)
- detects cards and transactions from bank SMS
- tracks spend per card and estimates billing cycles from SMS
- tracks cumulative benefits across cards (for example lounge visits available this month, by card and by the spend criteria that unlocked them)
- keeps card rules current as banks change terms

## Hard constraints (decided by the user)

- **SMS processing is strictly local.** Raw SMS and anything derived from it never leave the phone. Use on-device LLMs where the device supports them.
- **Data flows one way: server to phone.** The server side holds only public card data. There are no user accounts and no uploads.
- **One scraping service, run nightly,** populates a database from multiple sources, including authoritative PDFs (lounge access lists, card terms and conditions) and bank benefit pages.
- **Android only.**
- **Design for open-sourcing later:** no personal data in the repo, and test fixtures must use anonymised SMS.

## Architecture

Two halves joined by a published catalog snapshot.

### Catalog pipeline (server, public data only)

`sources → fetch → extract → reconcile → review → publish`

- **Source registry** with authority tiers. Higher tier wins a conflict; a lower tier disagreeing raises a flag and does not overwrite.
  1. Issuer PDFs (terms, key-terms documents, lounge lists)
  2. Issuer product web pages
  3. Card network and lounge programme pages
  4. Community sites, as a change signal only, never as data
- **Fetch** stores raw documents by content hash and skips unchanged ones.
- **Extract** fills the catalog schema with an LLM. Every fact carries a citation (document, page, quoted text).
- **Reconcile** stores each fact with source, tier and effective dates. Rule changes are dated, since devaluations are announced ahead of when they apply.
- **Review** holds changes in staging until approved.
- **Publish** produces a versioned, signed snapshot with a changelog.

Two datasets: card rules (benefits, quotas, spend gates, caps, exclusions, period types) and lounge lists (lounges, programmes, card-to-programme mapping). SMS parsing templates also ship in the snapshot so new formats do not need an app release.

### Phone app

`SMS → sender filter → parse → event store → benefits engine → UI`

- **Sender filter first:** only messages from known bank sender IDs are parsed or stored.
- **Parsing tiers:** deterministic templates, then on-device LLM for unmatched messages, then a manual review queue.
- **LLM guard:** an extracted amount or card number is accepted only if it appears literally in the SMS text.
- **Raw SMS is kept encrypted with the parser version;** all other data is derived and rebuildable by re-parsing.
- **Event types:** spend, refund or reversal, payment received, statement generated, due reminder, fee charged, EMI conversion, reward points credited, lounge voucher issued, terms-change notice.
- **Billing cycle estimation:** statement SMS arrival approximates the statement date and usually states the due date. Statement day is the most common day-of-month across cycles. Fallback is due date minus the issuer's typical grace period from the catalog. Confidence rises per observed cycle; manual override is always available.
- **Benefits engine:** a deterministic pure function of (catalog snapshot, events) producing entitlement state with an explanation for every result. No LLM. Benefit periods can be calendar month, quarter, statement cycle or card anniversary year.

## Notes

[docs/notes/](docs/notes/) is the project's memory: conclusions from idea, context and brainstorming sessions, written so the user can skim them or hand them to another agent.

- Read [docs/notes/README.md](docs/notes/README.md) first; it indexes the notes and sets the conventions.
- [docs/notes/decisions.md](docs/notes/decisions.md) is the only place that tracks what is decided, proposed or open. Technology choices such as Flutter, Python, Postgres and the Go API are still proposals there, not settled.
- After any session that reaches a conclusion, update the relevant note in the same turn.
