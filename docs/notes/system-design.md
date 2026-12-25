# System design

Last updated: 2026-12-25

The diagrams below are the reference picture of the system. Update them whenever a component or a data flow changes. Detail and reasoning live in [architecture.md](architecture.md).

## Whole system

```mermaid
flowchart LR
    subgraph SRC["Outside sources"]
        T1["Tier 1: issuer PDFs<br/>terms, lounge lists"]
        T2["Tier 2: issuer web pages"]
        T3["Tier 3: network and<br/>lounge programme pages"]
        T4["Tier 4: community sites<br/>change signal only"]
    end

    OR["OpenRouter<br/>gpt-6-luna"]

    subgraph VM["Oracle free-tier VM, Docker Compose"]
        SCR["Python scraper<br/>nightly systemd timer"]
        SEED["db/seeds<br/>catalog, lounges, senders, templates"]
        PG[("Postgres<br/>raw docs, facts, staging,<br/>ledger, snapshots, SMS templates")]
        API["Go API"]
        NPM["Nginx Proxy Manager<br/>(existing, not part of this repo)<br/>TLS"]
        REV["Internal review page<br/>own hostname, Basic auth"]
        BAK[("Local dumps<br/>deploy/backups, on the VM only")]
    end

    CF["Cloudflare<br/>proxy, TLS<br/>(Full strict to the VM: not yet)"]

    subgraph PHONE["Android app, Kotlin and Jetpack Compose"]
        CAT["Catalog store<br/>rules, lounges, senders, templates"]
        ING["SMS ingestion and parsing"]
        DB[("Encrypted event store<br/>SQLCipher")]
        ENG["Derived views<br/>merchant categories, spend, balances,<br/>billing cycles, benefits engine"]
        UI["Screens<br/>per docs/specs/ui-design.md"]
    end

    T1 --> SCR
    T2 --> SCR
    T3 --> SCR
    T4 --> SCR
    SCR -- "extract facts with citations" --> OR
    SCR -- "facts, ledger,<br/>Ed25519-signed snapshot" --> PG
    SEED -- "applied by the API at start-up" --> PG
    PG --> API
    API --> REV
    REV -- "owner confirms seeded lounges<br/>and card programmes (ledger rows)" --> PG
    API --- NPM
    NPM --- REV
    NPM --- CF
    PG -. "nightly dump" .-> BAK

    CF -- "signed catalog snapshot, SMS templates<br/>first launch, then daily check" --> CAT
    ING -- "scrubbed unmatched SMS,<br/>after user consent" --> CF
    API -- "write template" --> OR
    CF -- "new template" --> ING

    CAT --> ING
    ING --> DB
    DB --> ENG
    CAT --> ENG
    ENG --> UI
```

What crosses the phone boundary:

- **Down:** the signed catalog snapshot and the SMS templates, fetched on first launch and checked once a day by a WorkManager job. A template written for an unmatched message also comes back directly. The scraper signs the snapshot; the API checks the signature and serves the bytes unchanged; the app verifies them against public keys built into it (`ccCatalogKeys`) before installing.
- **Up:** scrubbed text of messages no template matched. Nothing else.

## Build and release

```mermaid
flowchart LR
    PUSH["Push to main<br/>(server files)"] --> CD["GitHub Actions CD<br/>all server checks"]
    CD --> GHCR[("GHCR, arm64<br/>api, scraper, deploy images")]
    GHCR -- "VM pulls, timer every 5 minutes" --> VM["deploy.sh on the VM<br/>health check, else roll back"]
    TAG["v* tag"] --> REL["App release workflow<br/>sign, checksum"]
    REL --> GHR["GitHub release<br/>per-ABI APKs, universal APK,<br/>AAB, SHA256SUMS"]
```

## Nightly pipeline

```mermaid
flowchart TD
    A["Source registry<br/>with authority tiers"] --> B["Fetch document"]
    B --> D["Store raw document<br/>under sha256 of its bytes"]
    D --> C{"Changed?<br/>PDF: byte hash<br/>HTML: normalised-text hash"}
    C -- "no" --> Z["Stop"]
    C -- "yes" --> E["Extract facts with citations<br/>via OpenRouter"]
    E --> F{"Quoted citation appears<br/>literally in the document?"}
    F -- "no" --> R["Internal review page"]
    F -- "yes" --> G["Reconcile against existing facts<br/>by tier and effective date"]
    G --> H{"Tier 1 and<br/>no conflict?"}
    H -- "no" --> R
    H -- "yes" --> I["Auto-publish"]
    R -- "approved" --> I
    I --> J["Write change ledger<br/>what, which night, why"]
    J --> W["Withdraw a published rule that repeats<br/>another, to review, with a ledger row"]
    W --> L["Lounges stage<br/>merge listings into one lounge database"]
    L --> K["Build versioned snapshot, leave out<br/>uncited items and rule-9 failures,<br/>sign with Ed25519"]
```

Proposed 2026-12-25 (P37, specified, not built): how cards get into the catalog without anyone typing them.

```mermaid
flowchart TD
    RG["Issuer registry seed<br/>banks, their domains and listing pages"] --> FI["Fetch listing pages<br/>budgets, host delay, back-off<br/>robots.txt rules not enforced (D100)"]
    FI --> DS{"Page text changed?"}
    DS -- "no" --> DZ["Stop, no model call"]
    DS -- "yes" --> DL["Parse links in code<br/>keep the bank's own domains"]
    DL --> DM["Model lists cards on the page<br/>name and quote copied from it"]
    DM --> DG{"Quote literal? URL one of<br/>the page's links?"}
    DG -- "no" --> DD["Dropped"]
    DG -- "yes" --> DI{"Same as a known card?"}
    DI -- "yes" --> DK["Nothing minted"]
    DI -- "maybe" --> DR
    DI -- "no" --> DC["Candidate card, id minted by code,<br/>identity fact staged with citation"]
    DC --> DR["Review page /discovered<br/>confirm per bank, in bulk"]
    DR -- "confirmed" --> DP["Published: card listed by name,<br/>bank listed with its senders"]
    DP --> DX["Its own page and documents become sources;<br/>benefits follow through extract"]
```

## SMS parsing on the phone

```mermaid
flowchart TD
    A["SMS arrives, or inbox backfill"] --> B{"Sender in<br/>registry? (today)"}
    B -- "no" --> X["Ignore, never stored"]
    B -- "yes" --> C{"Template<br/>matches?"}
    C -- "yes" --> P["Parsed event"]
    C -- "no" --> D{"Keyword rules say<br/>likely event?"}
    D -- "no" --> X2["Ignore"]
    D -- "yes" --> E{"On-device LLM<br/>available?"}
    E -- "yes" --> F["On-device LLM extracts fields"]
    F --> G{"Values appear literally<br/>in the SMS?"}
    G -- "yes" --> P
    G -- "no" --> H
    E -- "not yet, or no answer" --> W["Wait, next charging batch<br/>tries again (P30)"]
    W --> E
    E -- "no model, or waited<br/>7 days or 3 tries" --> H["Scrub on device"]
    H --> HC{"User allows upload<br/>after preview?"}
    HC -- "no, or ask later" --> Q
    HC -- "yes" --> SC{"Passes the scrubbed-text check?<br/>(same rule file as the server)"}
    SC -- "no" --> Q
    SC -- "yes" --> I["Go API checks again,<br/>returns a template"]
    I --> J{"Template passes test<br/>against the original SMS?"}
    J -- "yes" --> T["Store template, re-parse<br/>other waiting messages"]
    T --> P
    J -- "no" --> Q["Manual review queue"]
    P --> S[("Encrypted event store<br/>raw SMS plus parser version")]
    S --> V["Spend, balances, billing cycles, benefits"]
```

Added 2026-12-25 (P34, P35, P41, built, not confirmed by the owner): the first steps for any bank. The rest of the diagram above is unchanged.

```mermaid
flowchart TD
    A["SMS arrives, or inbox backfill"] --> H{"Business header?<br/>(has a letter, normalises)"}
    H -- "no: a personal number" --> X["Ignore, body never read"]
    H -- "yes" --> PR{"Promotional?<br/>(suffix P, or listed as such)"}
    PR -- "yes" --> X
    PR -- "no" --> K{"In the phone's directory?<br/>catalog, template senders, learned"}
    K -- "listed or named by a template" --> C{"Template<br/>matches?"}
    K -- "learned" --> GL{"Body test: a payment told from<br/>the card's side, a bill or a balance"}
    GL -- "fails" --> X2
    GL -- "passes" --> C
    K -- "no" --> G{"Admission gate, in memory:<br/>money figure, completed verb,<br/>masked ending; not OTP, offer,<br/>failed or not yet happened, or told<br/>from the other side"}
    G -- "fails" --> X2["Ignore, never stored"]
    G -- "passes" --> TW{"Another message of<br/>the sender passed too?"}
    TW -- "no" --> HO["Store and hold:<br/>no card, no event, no upload;<br/>deleted after 45 days"]
    TW -- "yes" --> LS["Remember the sender on this phone,<br/>read the held one, and the inbox again later"]
    LS --> C
    C -- "yes" --> P["Parsed event"]
    C -- "no" --> D{"Likely event?<br/>(failed and future payments are not)"}
    D -- "no" --> X2
    D -- "yes" --> ST["Store raw SMS, encrypted"]
    ST --> SE{"Structural extractor:<br/>unambiguous?"}
    SE -- "yes" --> LG{"Values appear literally<br/>in the SMS?"}
    LG -- "yes" --> P
    LG -- "no" --> M
    SE -- "no" --> M["On-device LLM, then backend<br/>templating, then review (as above)"]
    P --> R["Find the card: exact, then a card added by hand<br/>or under a local key with the same digits,<br/>else a new card"]
    R --> O["Totals: per card only its own bank's reports<br/>(listed; else the sender it was found from<br/>and those the user counts)"]
```
