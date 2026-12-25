<p align="center">
  <img src="docs/assets/readme/icon.svg" width="112" alt="CardMaxxing icon: four slanted bars rising to a lit one">
</p>

<h1 align="center">CardMaxxing</h1>

<p align="center">
  Track your spend, bills and card benefits in India, from the bank SMS already on your Android phone.
</p>

<p align="center">
  <a href="https://github.com/thecodepapaya/cardmaxxing/actions/workflows/ci.yml"><img src="https://github.com/thecodepapaya/cardmaxxing/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI status"></a>
  <a href="https://github.com/thecodepapaya/cardmaxxing/releases"><img src="https://img.shields.io/github/v/release/thecodepapaya/cardmaxxing?include_prereleases&sort=semver" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0 and later">
</p>

<table align="center">
  <tr>
    <th>Home</th>
    <th>Spend</th>
    <th>Benefits</th>
    <th>Cards</th>
  </tr>
  <tr>
    <td><img src="docs/assets/readme/home.png" width="180" alt="Home: spend this month, a bill due today and lounge visits ready to use"></td>
    <td><img src="docs/assets/readme/spend.png" width="180" alt="Spend: this month's total, split by category"></td>
    <td><img src="docs/assets/readme/benefits.png" width="180" alt="Benefits: lounge visits left, and the cards that give them"></td>
    <td><img src="docs/assets/readme/cards.png" width="180" alt="Cards: credit and debit cards with bills, limits and lounge visits"></td>
  </tr>
</table>

<p align="center"><sub>Screens show made-up banks, cards and amounts.</sub></p>

## What it does

- **Finds your cards and payments** in bank SMS, across credit cards, debit cards and UPI. You can also add a card by hand.
- **Shows where your money went,** by category, card and payment method.
- **Keeps track of bills,** with balances, billing cycles and due dates for each card.
- **Adds up your benefits** across all your cards, such as the lounge visits you have left and the spend that unlocks more.
- **Keeps card rules current.** A nightly job reads bank documents and publishes a new card catalog when terms change.

## Privacy

**Your SMS is processed on your phone.** Messages from personal numbers are never read. A message from a business sender is kept, in an encrypted database, only when the sender is a known bank or the message has the shape of a bank's payment alert. There are no accounts.

**Message text leaves the phone in one case, and only if you approve it.** When the app cannot read a bank message, even with the on-device model where your phone has one, it can ask the server for a template that can:

1. The app replaces amounts, numbers, dates, names and similar details with placeholders.
2. It shows you the result. Check it: scrubbing catches numbers and dates well, but can miss a name.
3. If you approve, it sends that text, the bank's sender ID and a hint about the type of message.

**On the server:**

- The scrubbed text goes to an AI model through [OpenRouter](https://openrouter.ai), and is kept with the resulting template.
- The server is built to store no personal data, and does not log request bodies or client addresses.
- The card catalog is public and signed. The app installs it only if the signature verifies.

The exact rules for what may be uploaded are in [docs/specs/scrub-check.md](docs/specs/scrub-check.md).

## Install

Download a signed APK from the [Releases](https://github.com/thecodepapaya/cardmaxxing/releases) page and open it on your phone. Pick the file ending in `arm64-v8a.apk` for almost any current phone, or `universal.apk` if you are not sure.

Card rules are extracted automatically from bank documents, so confirm with your bank before relying on them.

## How it is built

```mermaid
flowchart LR
    docs[Bank documents] --> scraper[Nightly scraper]
    scraper -->|signed data pack| db[(Postgres)]
    db <--> api[API]
    api -->|signed data pack| phone[Android app]
    phone -->|scrubbed text, if approved| api
```

| Part | What it is |
|---|---|
| [`app/`](app/) | Android app in Kotlin and Jetpack Compose |
| [`api/`](api/) | Go service: serves the signed data pack (catalog, SMS templates and rules), writes new templates, and has an internal review page |
| [`scraper/`](scraper/) | Python pipeline, run nightly: fetches bank documents, extracts cited facts, builds the catalog and signs the data pack |
| [`db/`](db/) | Postgres migrations and seed data |
| [`deploy/`](deploy/) | Docker Compose stack and scripts for a single VM |

## Build it yourself

You need Docker and Android Studio. The tests also need Go and [uv](https://docs.astral.sh/uv/). If the JDK or an Android SDK package is missing, the script says which version to install.

Start an Android emulator, then run from the repository root:

```sh
dev/dev.sh all    # API and database in Docker, one scraper run, build and open the app
dev/dev.sh stop   # stop the backend and keep its database
make test         # API, scraper and app tests
```

The dev stack uses a fake model and made-up bank documents, so it needs no API keys. In VS Code, the "Everything" launch configuration does the same as `dev/dev.sh all`. `make help` lists the other targets.

## Documentation

- [Local development](dev/README.md): the dev stack and its commands
- [Android app](app/README.md): builds, signing and release settings
- [Architecture](docs/notes/architecture.md): design and reasons
- [Specs](docs/specs/): the contracts between the components
- [Deployment](deploy/README.md): running your own server
