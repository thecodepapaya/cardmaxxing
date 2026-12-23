# System design

Last updated: 2026-12-23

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
        SCR["Python scraper<br/>nightly cron"]
        PG[("Postgres<br/>raw docs, facts, staging,<br/>ledger, snapshots, SMS templates")]
        API["Go API"]
        REV["Internal review page<br/>conflicts and change ledger"]
    end

    OBJ[("Oracle object storage<br/>nightly database dump")]

    subgraph PHONE["Android app, Kotlin and Jetpack Compose"]
        CAT["Catalog store<br/>rules, lounges, senders, templates"]
        ING["SMS ingestion and parsing"]
        DB[("Encrypted event store<br/>SQLCipher")]
        ENG["Derived views<br/>spend, balances, billing cycles,<br/>benefits engine"]
        UI["Screens"]
    end

    T1 --> SCR
    T2 --> SCR
    T3 --> SCR
    T4 --> SCR
    SCR -- "extract facts with citations" --> OR
    SCR --> PG
    PG --> API
    API --> REV
    PG -. "nightly dump" .-> OBJ

    API -- "signed catalog snapshot, SMS templates<br/>first launch, then daily check" --> CAT
    ING -- "scrubbed unmatched SMS" --> API
    API -- "write template" --> OR
    API -- "new template" --> ING

    CAT --> ING
    ING --> DB
    DB --> ENG
    CAT --> ENG
    ENG --> UI
```

What crosses the phone boundary:

- **Down:** the signed catalog snapshot and the SMS templates, fetched on first launch and checked once a day by a WorkManager job. A template written for an unmatched message also comes back directly.
- **Up:** scrubbed text of messages no template matched. Nothing else.

## Nightly pipeline

```mermaid
flowchart TD
    A["Source registry<br/>with authority tiers"] --> B["Fetch document"]
    B --> C{"Content hash<br/>changed?"}
    C -- "no" --> Z["Stop"]
    C -- "yes" --> D["Store raw document"]
    D --> E["Extract facts with citations<br/>via OpenRouter"]
    E --> F{"Quoted citation appears<br/>literally in the document?"}
    F -- "no" --> R["Internal review page"]
    F -- "yes" --> G["Reconcile against existing facts<br/>by tier and effective date"]
    G --> H{"Tier 1 and<br/>no conflict?"}
    H -- "no" --> R
    H -- "yes" --> I["Auto-publish"]
    R -- "approved" --> I
    I --> J["Write change ledger<br/>what, which night, why"]
    J --> K["Build versioned, signed snapshot"]
```

## SMS parsing on the phone

```mermaid
flowchart TD
    A["SMS arrives, or inbox backfill"] --> B{"Sender in<br/>registry?"}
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
    E -- "no" --> H["Scrub on device,<br/>user can preview"]
    H --> I["Go API returns a template"]
    I --> J{"Template passes test<br/>against the original SMS?"}
    J -- "yes" --> P
    J -- "no" --> Q["Manual review queue"]
    P --> S[("Encrypted event store<br/>raw SMS plus parser version")]
    S --> V["Spend, balances, billing cycles, benefits"]
```
