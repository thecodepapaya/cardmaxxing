# CardMaxxing

[![CI](https://github.com/thecodepapaya/cardmaxxing/actions/workflows/ci.yml/badge.svg)](https://github.com/thecodepapaya/cardmaxxing/actions/workflows/ci.yml)

A personal spend and card-benefits tracker for India, on Android. It reads your bank SMS on the phone and tracks spend, bills and card benefits across credit cards, debit cards and UPI.

## What it does

- Finds your cards and transactions in bank SMS. You can also add a card by hand from the catalog.
- Tracks spend by category, balances, billing cycles and due dates.
- Shows benefits across all your cards, such as the lounge visits you have left and the spend that unlocks them.
- Keeps card rules current: a nightly job reads bank documents and publishes a new catalog when terms change.

## Privacy

- **SMS is processed on your phone.** Only messages from known bank senders are read further and stored, in an encrypted database.
- **One case sends message text out.** If the app cannot read a bank message, even with the on-device model where your phone has one, it can ask the server for a parsing template. It first replaces amounts, numbers, dates, names and similar details with placeholders, shows you the result, and sends it only if you approve.
- **What is sent:** that scrubbed text, the bank's sender ID and a hint about the type of message. The server passes the text to an AI model through [OpenRouter](https://openrouter.ai) and keeps it with the resulting template.
- **Check the preview.** Pattern-based scrubbing catches numbers and dates well but can miss a name.
- **No accounts.** The server is built to store no personal data, and does not log request bodies or client addresses.
- **Card rules are signed.** The app downloads a public card catalog and installs it only if its signature verifies.

The exact rules for what may be uploaded are in [docs/specs/scrub-check.md](docs/specs/scrub-check.md).

## How it is built

| Part | What it is |
|---|---|
| [`app/`](app/) | Android app in Kotlin and Jetpack Compose (Android 8.0 and later) |
| [`api/`](api/) | Go service: serves the signed catalog and SMS templates, and an internal review page |
| [`scraper/`](scraper/) | Python pipeline, run nightly: fetches bank documents, extracts cited facts, builds and signs the catalog |
| [`db/`](db/) | Postgres migrations and seed data |
| [`deploy/`](deploy/) | Docker Compose stack and scripts for a single VM |

## Quick start for developers

You need:

- Docker
- Go 1.27
- [uv](https://docs.astral.sh/uv/) (Python 3.12)
- Android Studio (its bundled JDK 25), with SDK platform 37.2 and build-tools 36.1.0

Start an Android emulator, then:

```sh
dev/dev.sh all    # API and database in Docker, one scraper run, build and open the app
dev/dev.sh stop   # stop the backend and keep its database
make test         # API, scraper and app tests
```

The dev stack uses a fake model and made-up bank documents, so it needs no API keys. In VS Code, F5 does the same as `dev/dev.sh all`. `make help` lists the other targets.

More: [dev/README.md](dev/README.md) for the local stack, [app/README.md](app/README.md) for app builds, signing and release settings.

## Status

This is an early, personal project.

- It is not on the Play Store.
- It has been developed against the local dev stack and an emulator, and has not yet been tested on a physical phone.
- No version has been released yet. APKs will appear under [GitHub Releases](https://github.com/thecodepapaya/cardmaxxing/releases) once the first one is tagged.
- Card rules are extracted automatically and may be incomplete or wrong. Check with your bank before relying on them.

## Documentation

- [Architecture](docs/notes/architecture.md): design and reasons
- [Specs](docs/specs/): the contracts between the components
- [Deployment](deploy/README.md): running your own server

## License

No license has been chosen yet, so no permission to reuse or redistribute the code is granted. The bundled fonts keep [their own licenses](app/app/src/main/assets/licenses/fonts/).
