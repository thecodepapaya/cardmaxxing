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
        LP["Banks' card listing pages<br/>(from the issuer registry)"]
    end

    OR["OpenRouter<br/>gpt-6-luna"]

    subgraph VM["Oracle free-tier VM, Docker Compose"]
        SCR["Python scraper<br/>nightly systemd timer"]
        SEED["db/seeds<br/>catalog, issuer registry, lounges,<br/>senders (also from the operators'<br/>header list), templates"]
        PG[("Postgres<br/>raw docs, facts, staging, ledger,<br/>snapshots, senders, SMS templates")]
        API["Go API"]
        NPM["Nginx Proxy Manager<br/>(existing, not part of this repo)<br/>TLS"]
        REV["Review page<br/>API hostname, /review/<br/>Basic auth"]
        BAK[("Local dumps<br/>deploy/backups, on the VM only")]
    end

    CF["Cloudflare<br/>proxy, TLS<br/>(Full strict to the VM: not yet)"]

    subgraph PHONE["Android app, Kotlin and Jetpack Compose"]
        CAT["Data pack<br/>catalog, lounges, templates, header lists,<br/>wallets, merchant, parse and scrub rules;<br/>a bundled one is the floor"]
        LRN["Learned senders<br/>this phone only"]
        ING["SMS ingestion and parsing"]
        DB[("Encrypted event store<br/>SQLCipher")]
        ENG["Derived views<br/>merchant categories, spend, balances,<br/>billing cycles, benefits engine"]
        UI["Screens<br/>per docs/specs/ui-design.md"]
    end

    T1 --> SCR
    T2 --> SCR
    T3 --> SCR
    T4 --> SCR
    LP -- "discover: candidate cards" --> SCR
    SCR -- "list cards on a page,<br/>extract facts with citations" --> OR
    SCR -- "facts, ledger, snapshots,<br/>Ed25519-signed data pack" --> PG
    SEED -- "applied by the API at start-up" --> PG
    PG --> API
    API -- "same listener,<br/>REVIEW_PUBLIC_PATH" --> REV
    REV -- "owner confirms seeded and found lounges and lists, card programmes,<br/>discovered banks and cards, senders (ledger rows)" --> PG
    API --- NPM
    NPM --- CF
    PG -. "nightly dump" .-> BAK

    CF -- "signed data pack: catalog, lounges, templates,<br/>sender lists, rules; first launch, then daily" --> CAT
    ING -- "scrubbed unmatched SMS,<br/>after user consent" --> CF
    API -- "write template; record an<br/>unlisted sender as unverified" --> OR
    CF -- "new template" --> ING

    CAT --> ING
    ING -- "sender confirmed by<br/>its second message" --> LRN
    LRN --> ING
    ING --> DB
    DB --> ENG
    CAT --> ENG
    ENG --> UI
```

What crosses the phone boundary:

- **Down:** the signed data pack, checked on first launch and once a day by a WorkManager job; only changed parts are downloaded. A template written for an unmatched message also comes back directly. The scraper signs the pack; the API checks the signature and serves the bytes unchanged; the app verifies them against public keys built into it (`ccCatalogKeys`) before installing.
- **Up:** scrubbed text of messages no template matched, with the sender's header and the hash of the scrub rules the phone used. Nothing else. A sender the phone learned stays on the phone; the server learns a header only from such a request, and records it as unverified.

## Data pack (D105)

Contract: [data-pack.md](../specs/data-pack.md).

```mermaid
flowchart LR
    HAND["Edited by hand<br/>data/pack: merchant rules,<br/>merchant codes, scrub rules, parse rules,<br/>prepaid wallets"]
    HDR["Header list generator<br/>banks' senders, other businesses"]
    SNAP["Catalog snapshot"]
    TPL["Active and withdrawn<br/>templates"]
    PACK["scraper pack<br/>check, also with the snapshot<br/>of what the app reads; hash, sign"]
    PG[("Postgres<br/>packs, pack_parts")]
    API["Go API<br/>/v1/pack/manifest<br/>/v1/pack/parts/{sha256}"]
    REPO["data/pack in the repo<br/>unsigned bundle"]
    subgraph PHONE["Phone"]
        FLOOR["Bundled pack<br/>the floor"]
        CUR["CurrentPack<br/>one version, all parts"]
    end

    HAND --> PACK
    HDR --> PACK
    SNAP --> PACK
    TPL --> PACK
    PACK --> PG --> API
    API -- "daily: signature, version,<br/>then only changed parts" --> CUR
    API -- "make pack-refresh,<br/>before a release" --> REPO
    HAND --> REPO
    HDR --> REPO
    REPO -- "in the APK" --> FLOOR
    FLOOR -- "until a newer pack<br/>is installed" --> CUR
```

## Build and release

```mermaid
flowchart LR
    PUSH["Push to main<br/>(server files)"] --> CD["GitHub Actions CD<br/>all server checks"]
    CD --> GHCR[("GHCR, arm64<br/>api, scraper, deploy images")]
    GHCR -- "VM pulls, timer every 5 minutes" --> VM["deploy.sh on the VM<br/>health check, else roll back"]
    TAG["v* tag"] --> REL["App release workflow<br/>sign, checksum"]
    REL --> GHR["GitHub release<br/>per-ABI APKs, universal APK,<br/>AAB, SHA256SUMS"]
    GHR -. "its AAB: after a tag if PLAY_AUTO_PUBLISH, or by hand" .-> PLAY["App Play workflow<br/>verify, fastlane"]
    PLAY --> GP["Google Play<br/>internal testing track"]
```

## Nightly pipeline

```mermaid
flowchart TD
    A["Source registry<br/>with authority tiers"] --> B["Fetch document<br/>budgets, host delay, back-off<br/>refused: ScrapingBee, with JavaScript, premium proxy,<br/>one night a month (D110, D112, D119)"]
    B --> D["Store raw document<br/>under sha256 of its bytes"]
    D --> C{"Changed?<br/>PDF: byte hash<br/>HTML: normalised-text hash"}
    C -- "no" --> Z["Stop"]
    C -- "yes" --> DV["Discover: listing pages only<br/>(next diagram)"]
    DV --> E["Extract facts with citations<br/>via OpenRouter, one issuer per prompt,<br/>calls and cost capped per night"]
    E --> F{"Quoted citation appears<br/>literally in the document?"}
    F -- "no" --> R["Review page"]
    F -- "yes" --> G["Reconcile against existing facts<br/>by tier and effective date"]
    G --> H{"Tier 1 and<br/>no conflict?"}
    H -- "no" --> R
    H -- "yes" --> I["Auto-publish"]
    R -- "approved" --> I
    I --> J["Write change ledger<br/>what, which night, why"]
    J --> W["Withdraw a published rule that repeats<br/>another, to review, with a ledger row"]
    W --> L["Lounges stage<br/>merge listings into one lounge database"]
    L --> K["Build versioned snapshot, leave out<br/>uncited items and rule-9 failures"]
    K --> RC{"Does it follow the catalog schema<br/>and its cross-reference rules?"}
    RC -- "no" --> KF["Not stored, the run fails"]
    RC -- "yes" --> KS["Sign with Ed25519, store"]
```

Stage order: fetch, discover, extract, reconcile, publish, lounges, headers, snapshot, pack. A stage that runs out of budget or time leaves the rest for the next night, the later stages still run, and the run ends `partial`.

The headers stage (D111), which never fails the night:

```mermaid
flowchart TD
    A["HEAD: name and size of<br/>the operators' header list"] --> B{"The size last accepted?"}
    B -- "yes, and compared<br/>within a week" --> Z["Nothing to do"]
    B -- "no" --> C["Download to a temporary directory"]
    C --> D{"Same SHA-256?"}
    D -- "yes" --> Z
    D -- "no" --> E["Read a page at a time, delete the file,<br/>derive both sender parts by fixed rules"]
    E --> F{"Looks right?<br/>layout, counts, banks, classes"}
    F -- "no" --> R["Refused: the old parts stay,<br/>reason on the Runs page"]
    R -. "owner: headers --accept" .-> G
    F -- "yes" --> G["Store the row; a part changes only<br/>when its content does"]
    G --> H["Insert banks' new headers<br/>into the sender registry"]
```

The discover stage (P37, built 2026-12-25, not confirmed by the owner): how cards get into the catalog without anyone typing them.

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
    RG --> SM["Walk each bank's sitemap weekly, no model<br/>own request cap, safe XML (P47)"]
    SM --> SP["Card pages by path rules,<br/>read a few a night"]
    SP --> SN{"Heading says what<br/>the address says?"}
    SN -- "no card" --> SX["Set aside"]
    SN -- "yes, or the owner must check" --> DI
    DC --> DN["Networks read from stored pages and linked documents, no model:<br/>one candidate per network a line states (P45)"]
    DK --> DN
    DN --> DS["Its own page and the terms, fees and benefits<br/>documents linked from it fetched and read, no model (P63)"]
    DS --> DT{"One of them about this card,<br/>with fees, benefits or terms?"}
    DT -- "no" --> DH["On hold: no terms page yet"]
    DH -- "next nights" --> DS
    DT -- "yes, links on its row" --> DR["Review page /discovered<br/>confirm per bank, in bulk"]
    DR -- "confirmed" --> DP["Published: card listed by name,<br/>bank listed with its senders"]
    DP --> DX["Its benefits follow through extract"]
```

## SMS parsing on the phone

```mermaid
flowchart TD
    A["SMS arrives, or inbox backfill"] --> B{"Sender admitted?<br/>(next diagram)"}
    B -- "no" --> X["Ignore, never stored"]
    B -- "yes" --> C{"Template<br/>matches?"}
    C -- "yes" --> P["Parsed event"]
    C -- "no" --> D{"Keyword rules say<br/>likely event?"}
    D -- "no" --> X2["Ignore"]
    D -- "yes" --> SX{"Structural extractor:<br/>unambiguous, values literal?"}
    SX -- "yes" --> P
    SX -- "no" --> E{"On-device LLM<br/>available?"}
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

The first steps for any bank in detail (P34, P35, P41; built 2026-12-25, not confirmed by the owner).

```mermaid
flowchart TD
    A["SMS arrives, or inbox backfill"] --> H{"Business header?<br/>(has a letter, normalises)"}
    H -- "no: a personal number" --> X["Ignore, body never read"]
    H -- "yes" --> PR{"Promotional?<br/>(suffix P)"}
    PR -- "yes" --> X
    PR -- "no" --> WA{"Names a wallet of the pack's list<br/>that this header sends for?"}
    WA -- "yes" --> WR{"One amount, a completed verb,<br/>the wallet's name tied to it?"}
    WR -- "yes" --> WP["Store it with its event,<br/>on the provider's one wallet"]
    WR -- "no" --> WX["Drop it: never stored, queued or sent<br/>(goes on only from a bank's header,<br/>with a card or account ending)"]
    WA -- "no, and the header is<br/>only a wallet's" --> WX
    WA -- "no" --> K{"In the phone's directory?<br/>catalog, template senders, learned,<br/>else the banks' headers the app ships"}
    K -- "listed or named by a template" --> C{"Template<br/>matches?"}
    K -- "learned, a bank's header,<br/>or listed as promotional" --> GL{"Body test: a payment told from<br/>the card's side, a bill or a balance"}
    GL -- "fails" --> X2
    GL -- "passes" --> C
    K -- "no" --> HL{"Suffix G (government notice), or<br/>header given to a non-financial<br/>business by the operators' header list?"}
    HL -- "yes" --> X
    HL -- "no, or not in the list" --> G{"Admission gate, in memory:<br/>money figure, completed verb,<br/>masked ending; not OTP, offer,<br/>failed or not yet happened, or told<br/>from the other side"}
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
    P --> R["Find the card: exact, then a card added by hand<br/>or under a local key with the same digits,<br/>else a new card if the message proves it is the user's (P103)<br/>or the user said so (P105),<br/>else review"]
    R --> O["Totals: per card only its own bank's reports<br/>(listed; else the sender it was found from<br/>and those the user counts)"]
```
