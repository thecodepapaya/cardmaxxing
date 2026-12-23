# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Status

No code exists yet. The project is in the architecture phase, so there are no build, lint or test commands. Add them here when the first component is scaffolded.

## Temporary build tools (remove at closure)

`.tools/` holds a project-local JDK, Gradle, Gradle cache and Android SDK, installed only so the app can be built here. The user wants all of it deleted once the work is coming to a close: remove the whole `.tools/` directory and tell the user it is gone. One thing landed outside it: the SDK and Gradle tools created `~/.android` (about 7 MB: SDK metadata cache, analytics settings, debug signing key) on 2026-12-23. It did not exist before, so delete it at closure too.

- `JAVA_HOME=/Users/ashutosh/cc_compare/.tools/jdk/Contents/Home`
- `ANDROID_HOME=/Users/ashutosh/cc_compare/.tools/android-sdk`
- `GRADLE_USER_HOME=/Users/ashutosh/cc_compare/.tools/gradle-home`

## Working style (set by the user)

- **Implementation goes to subagents.** Use Sonnet or Opus subagents for the actual implementation work, and run as many in parallel as the task allows.
- **Chat replies use numbered points,** so the user can refer to each one by number when giving feedback.
- **No walls of text, ever.** Keep each point short.

## What this is

A personal spend and card-benefits tracker for India, Android only. It may be open-sourced later. It covers credit cards, debit cards and UPI, and it:

- tracks which card products the user holds (picked manually from a catalog)
- detects cards and transactions from bank SMS
- tracks spend, balances and billing cycles from SMS
- tracks cumulative benefits across cards (for example lounge visits available this month, by card and by the spend criteria that unlocked them)
- keeps card rules current as banks change terms

## Stack (decided)

- Monorepo
- Go API, a single service
- Python scraping microservice, run by nightly cron
- Postgres
- Docker Compose on an Oracle Cloud free-tier VM
- Android app in pure Kotlin with Jetpack Compose
- OpenRouter for all server-side LLM calls

## Rules that are easy to break

- **SMS processing is local first.** SMS text leaves the phone in one case only: a message no template matched is scrubbed on the phone and sent to the Go API, which returns a template.
- **Nothing unscrubbed goes to our server,** and the server stores no personal data.
- **An LLM-extracted amount or card number counts only if it appears literally in the SMS.**
- **The benefits engine is deterministic and uses no LLM.**
- **Raw SMS is kept encrypted with the parser version;** everything else must be rebuildable from it.
- **No personal data in the repo.** Test fixtures use anonymised SMS.

## Notes

[docs/notes/](docs/notes/) is the project's memory: conclusions from idea, context and brainstorming sessions, written so the user can skim them or hand them to another agent.

- Read [docs/notes/README.md](docs/notes/README.md) first; it indexes the notes and sets the conventions.
- [docs/notes/architecture.md](docs/notes/architecture.md) holds the full design. Read it before changing any component.
- [docs/notes/system-design.md](docs/notes/system-design.md) holds the Mermaid diagrams. Update them when a component or data flow changes.
- [docs/notes/decisions.md](docs/notes/decisions.md) is the only place that tracks what is decided, proposed or open. Check it before treating a design choice as settled.
- After any session that reaches a conclusion, update the relevant note in the same turn.

## Keeping documentation current (set by the user)

Documentation and these notes must stay in step with the project. A change is not finished until they match it.

- When code, behaviour, commands or structure change, update this file and any affected documentation in the same piece of work.
- When a decision is made, reversed or refined, update [docs/notes/decisions.md](docs/notes/decisions.md) and every note that describes the affected area.
- When a note and the code disagree, fix whichever is wrong; do not leave the mismatch.
- Subagents doing implementation must be told to do the same, or the main session must do it for them before reporting the work done.
