# Decisions

Last updated: 2026-12-23

The single place for what is settled and what is not. Move an item between sections when its status changes, and date it.

## Decided by the user

| # | Decision | Date |
|---|---|---|
| D1 | Personal use, one user. May be open-sourced later. | 2026-12-23 |
| D2 | Android only. | 2026-12-23 |
| D3 | SMS processing is strictly local. Use on-device LLMs where possible. | 2026-12-23 |
| D4 | One scraping service, run nightly, fills a database from multiple sources, including authoritative PDFs (lounge lists, terms and conditions) and bank benefit pages. | 2026-12-23 |
| D5 | Scope includes spend tracking and billing date estimation from SMS. | 2026-12-23 |
| D6 | Working style: Sonnet or Opus subagents do implementation, in parallel where possible. Chat replies use short numbered points. | 2026-12-23 |
| D7 | Conclusions from brainstorming go in `docs/notes/`. | 2026-12-23 |

## Proposed, not confirmed

Recommended during design. Do not treat as settled.

| # | Proposal | Reason |
|---|---|---|
| P1 | No Go API in v1; serve the catalog as a static file. The user's original idea was a Go backend. | With one-way data flow there is nothing to serve but a file. |
| P2 | Python for the pipeline. | Strongest tooling for PDFs, scraping and LLM extraction. |
| P3 | Postgres with raw, staging and published layers. | Keeps unreviewed extractions away from the phone. |
| P4 | Flutter app with a thin native Kotlin layer for the SMS receiver and inbox backfill. Flutter was the user's original idea; the Kotlin layer is the addition. | SMS access needs native Android code. |
| P5 | Encrypted local backup export. | There is no server copy of personal data. |
| P6 | The pipeline is a scheduled job, not a long-running service. | It runs nightly and has no callers. |

## Open questions

| # | Question | Why it matters |
|---|---|---|
| Q1 | Drop the Go API for v1? | Decides whether there is a backend to build at all. |
| Q2 | Which phone model? | Decides between the system LLM (Gemini Nano, supported phones only) and a bundled model such as Gemma. |
| Q3 | Which cards does the user hold? | Seeds the source registry and stress-tests the rules schema. |
| Q4 | Approve every catalog change, or auto-publish changes from issuer PDFs and review only conflicts? | Sets how much manual work the pipeline creates. |
| Q5 | Where does the nightly pipeline run: scheduled CI job, small VPS, or a machine at home? | Affects cost, database choice and how open-sourcing works. |
