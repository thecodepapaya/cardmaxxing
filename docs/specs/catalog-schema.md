# Catalog snapshot

Last updated: 2026-12-25

Binding contract between the scraper (writes snapshots), the Go API (stores and serves them) and the phone (verifies and reads them). The machine-readable schema is [catalog.schema.json](catalog.schema.json) (JSON Schema 2020-12). This file holds the semantics and the cross-reference rules the schema cannot express. Where the two disagree, fix whichever is wrong; do not leave the mismatch.

Related specs:

- [phone-data-model.md](phone-data-model.md): the Kotlin types that mirror this file, and the benefits engine interface.
- [template-format.md](template-format.md): SMS templates. Templates are **not** part of the catalog snapshot; they are a separate versioned dataset (D52).
- [fixtures/catalog/](fixtures/catalog/): a signed sample snapshot and a test key.
- [fixtures/benefits/](fixtures/benefits/): benefits engine test vectors.

## 1. What a snapshot holds

One JSON file per published version. Top-level fields:

| Field | Meaning |
|---|---|
| `schema_version` | Always `1` for this spec. A reader rejects a schema version it does not know. |
| `snapshot_version` | Integer, strictly increasing across publishes. |
| `previous_version` | The version this one replaces. Absent only on the first snapshot. |
| `rollback_of` | Present when this snapshot re-publishes an older version's content. |
| `generated_at` | UTC timestamp, `Z` suffix. |
| `issuers` | Banks, with facts the phone needs. |
| `products` | Card products, credit and debit. |
| `spend_categories` | The closed list of category keys used by rules and by the phone's merchant categoriser. |
| `benefit_rules` | Benefits, built from the primitives in section 3. |
| `card_programmes` | Which programme a product's lounge rule is spent at. |
| `senders` | The sender registry (D18). |
| `changelog` | What changed since `previous_version`. |

The `lounges` dataset is `lounge_programmes`, `lounges` and `card_programmes`. Everything else is the `card_rules` dataset. A publish that changes only one dataset bumps only that dataset's version, but always bumps `snapshot_version`.

### Conventions

- **Money** is an integer number of paise (`*_paise`). Never a float.
- **Dates** are ISO `YYYY-MM-DD` and mean India dates (Asia/Kolkata, UTC+05:30, no daylight saving).
- **Date ranges** (`effective_from`, `effective_to`) are inclusive at both ends. `effective_to: null` means open-ended; otherwise it is not before `effective_from`.
- **Ids** match `^[a-z0-9][a-z0-9._-]{0,79}$` and are stable forever. Recommended forms: issuer `nwb`; product `<issuer>-<name>-<credit|debit>`; rule `<product>.<slug>.v<n>`; series `<product>.<slug>`.
- **Category keys** are snake_case and must be listed in `spend_categories`.
- **Every fact carries at least one citation** (D10). Tier 4 sources never appear as citations.
- **Nullable fields are always present** (written as `null`), so readers never have to tell "missing" from "null". The only optional fields, which are left out rather than written as null, are `previous_version`, `rollback_of`, issuer `website`, product `fees` and `not_earned`, rule `mcc_include` and `mcc_exclude`, citation `page`, and changelog `fields` and `citation`.
- No personal data ever appears in a snapshot.

## 2. Entities

### Issuer

`id`, `name`, `short_name`, `typical_grace_days`, `website`, `citations`.

`typical_grace_days` is the number of days from statement date to payment due date on the issuer's credit cards. The billing cycle estimator uses it as a fallback (statement date = due date minus grace days). `null` for an issuer with no credit cards, and for one whose grace days no fact states.

An issuer may have no product at all (P37). Its citation is then its identity fact: the issuer's own page naming it ([server-interfaces.md](server-interfaces.md) 4.4, discover). It is in the snapshot so that its senders are, and the phone lists it under "Which bank is it from?".

### Product

`id`, `issuer_id`, `name`, `short_name`, `kind` (`credit` | `debit`), `network` (`visa` | `mastercard` | `rupay` | `amex` | `diners`), `digital_only`, `upi_capable`, `co_brand`, `fees`, `not_earned`, `forex_markup_bp`, `status` (`active` | `discontinued`), `aliases`, `citations`.

- `short_name` is what explanations print, for example `Northwind Aurora Credit`.
- `digital_only` is true when no physical card exists.
- `upi_capable` is true only for RuPay credit cards that can be linked to UPI.
- **A product may be known by name only (P37).** Such a product has its identity (issuer, name, kind, network), at least one citation, and nothing else: no `fees`, no `not_earned`, no benefit rule, no card programme. Its citation is its identity fact, quoted from the issuer's own listing page. The schema needs no change for it and has no field that says so: a reader tells "benefits not listed yet" from the absence of rules for the product (phone-data-model.md 8.4). The benefits engine returns nothing for it.
- `network` is required and must be cited or set by the owner on the review page. A card whose network is not known is not in the snapshot; there is no "unknown" value.
- **One product per network (P45).** A card issued on several networks is one product for each, with the same `name` and `short_name` and its own `id`, `network` and rules. Two products of one issuer may therefore differ only by `id` and `network`; a reader shows the network next to the name when it offers them. Nothing in the data links them.
- **`not_earned` (D107)**, optional: `{categories, mcc, citations}`, what the bank says the card as a whole earns nothing on. `categories` are spend category keys and `mcc` merchant category codes as on a rule (section 3); both are always there, ascending, and at least one has an item. It has its own citations, because many banks list this in a document that gives no rate. For display (4.2); it changes no figure. [data-pack.md](data-pack.md) section 9.
- **Foreign spend is not a category.** A rule can say "international spends only" in its title and nowhere else, and a forex markup is no benefit (decisions.md Q27). The shapes for both are here (P60): a rule's `spend_region` and a card's optional `forex_markup_bp` (0 to 1000 basis points, without tax; a cost, so it is no rule). Extract fills both. The engine counts by `spend_region` (4.4). The app uses `forex_markup_bp` for its estimate of a foreign payment, and takes 350 when it is absent (D113), and shows it on the card's screen when it is there.

### Citation

`source_id` (the scraper's source registry id), `tier` (1 to 3), `url`, `document_sha256` (hash of the raw document the scraper stored), `page` (optional), `quote` (must appear literally in that document, D38), `retrieved_at`.

One exception, with the same shape (no new field, so phones decode it unchanged): a seeded lounge membership, or a card programme mapping, that the owner confirmed on the internal review page (D70). A seeded lounge is cited from the seed list it was transcribed from: `document_sha256` is the hash recorded when that list was read and `retrieved_at` when it was read (the scraper never stored those bytes), and `quote` is the lounge's name as transcribed from the list. An owner-confirmed card programme carries the citations of its rule series' rules. That the item rests on owner review, not on an extracted fact, is recorded server-side in the change ledger (`reason = 'owner_review'`) and in the snapshot's changelog entry (reason `review_approved`, summary ending "Confirmed by owner review."). Details: [server-interfaces.md](server-interfaces.md) 4.4, snapshot.

### Spend category

`id`, `name`. The phone infers a category from the normalised merchant name; SMS carries no merchant category code. An event with no inferred category has category `null`.

The list is closed and seeded (`db/seeds/catalog/catalog_seed.json`); keys are only ever added, never renamed or removed. A spend belongs to exactly one key. The keys and what each covers:

| Key | Name | Covers |
|---|---|---|
| `apparel` | Clothing | Clothing, footwear and department stores. |
| `dining` | Dining | Restaurants, cafes, bars and food delivery. |
| `donations` | Donations | Charities, NGOs and religious or temple donations. |
| `education` | Education | School, college and coaching fees, and education platforms. |
| `electronics` | Electronics | Electronics and appliance stores and brands. |
| `entertainment` | Movies and entertainment | Movie tickets, events and streaming subscriptions. |
| `fuel` | Fuel | Fuel stations. |
| `gaming` | Online gaming | Online gaming and fantasy sports. |
| `gift_cards` | Gift cards | Gift cards, vouchers, voucher platforms and prepaid card loads. |
| `government` | Government payments | Government fees, challans, fines and other government services. Tax payments are `tax`. |
| `groceries` | Groceries | Supermarkets, grocery stores and quick-commerce grocery delivery. |
| `healthcare` | Healthcare | Hospitals, clinics and diagnostic labs. Medicines are `pharmacy`. |
| `insurance` | Insurance | Insurance premiums. |
| `investments` | Investments | Mutual funds, brokers and other investment platforms. |
| `jewellery` | Gold and jewellery | Jewellers, and gold, silver and other precious metals. |
| `online_shopping` | Online shopping | General online marketplaces. |
| `pharmacy` | Pharmacy | Medicines: chemists and online pharmacies. |
| `rent` | Rent | Rent payments, including through rent-payment platforms. |
| `telecom` | Recharge and telecom | Prepaid recharge, postpaid mobile bills, DTH and broadband. |
| `tax` | Tax payments | Income tax, GST, TDS, property and other tax payments. |
| `tolls` | Tolls and FASTag | Road and bridge tolls and FASTag recharges. |
| `transport` | Cabs and transit | Cabs, metro, bus and parking. Not tolls (`tolls`), or flights, hotels or rail (`travel`). |
| `travel` | Travel | Flights, hotels, rail and travel agencies. |
| `utilities` | Utilities | Electricity, gas (piped and cylinder), water and similar household utility bills. Not telecom, DTH or broadband, which are `telecom`. |
| `wallet_load` | Wallet load | Loading money into a wallet. |

**Issuer documents are the authority (D86).** A rule lists a category only where its cited source names or defines it, mapped by the document's own wording and, when it gives one, its merchant category code (MCC) list, never by our guess. The model maps the words; code maps the codes, through the table `data/pack/mcc.json` ([data-pack.md](data-pack.md) section 9), and only a code marked `main`, or a list with every `core` code of a category (D109), stands for a whole category. The source's own definition is recorded on the rule as citations (the passage that names or defines the category), and the codes it prints as `mcc_include` and `mcc_exclude`. A term a document uses that no key covers is not forced into a key: the scraper holds the fact for owner review (server-interfaces.md 4.4, extract and reconcile), and a key is added by decision if the term recurs or matters for rewards. `tax` was carved out of `government` and `tolls` out of `transport` (D86), because issuers treat them apart.

What issuers' terms call each key, as found in the seeded cards' documents on 2026-12-24 (ICICI, HDFC, Axis, AU ixigo partner page):

| Key | As named by issuers |
|---|---|
| `dining` | "Dining" (HDFC UPI RuPay: MCC 5812, 5814) |
| `education` | "Education" (ICICI: MCC 8211, 8220, 8241, 8244, 8249, 8299, 8493, 8494, 7911; HDFC: "Education related transactions"); see note 2 |
| `entertainment` | "Movie" (Axis) |
| `fuel` | "Fuel" (ICICI: MCC 1361, 3851, 5172, 5541, 5542, 5983, 9752, 5555) |
| `gaming` | "Skill Based Gaming" (ICICI: MCC 5816), "Online Skill-Based gaming" (HDFC) |
| `gift_cards` | "Gift Card" (Axis), "Gift or Prepaid Card loads & Voucher Purchase" (HDFC: MCC 6540, shared with wallet loads) |
| `government` | "Government" (ICICI: MCC 6760, 9222, 9211, 9399, 9402, 9405, and in its general list also 9311, 9313), "Govt related transactions" (HDFC), "Government Institutions" (Axis); see note 3 |
| `groceries` | "Groceries, SuperMarket" (HDFC: MCC 5411), "Grocery & Department Store" (ICICI: MCC 3333, 5411, 5412, 5441, 9751, 5311, 5331, 5499) |
| `insurance` | "Insurance" (ICICI: MCC 5960, 6300, 6381, 6399), "Insurance Premium Payment" (HDFC debit) |
| `investments` | Security brokers (HDFC debit exclusion list: MCC 6211) |
| `jewellery` | "Jewellery", "Gold & Jewellery" (Axis), "gold, silver, any precious metal" (ICICI Amazon Pay) |
| `pharmacy` | "Pharmacy" (HDFC UPI RuPay: MCC 5912) |
| `rent` | "Rent" (ICICI: MCC 7014, 7407, 5271, 6513; HDFC: MCC 6513) |
| `tax` | "Tax" (ICICI Amazon Pay: MCC 9311, 9313), "Tax Payments (any medium)" (ICICI: 9311, 9313, 7276), "Government payments/tax" (ixigo AU) |
| `telecom` | Inside "Utility" (ICICI: MCC 4812 to 4815, 4899), "Utility & Telecom" (Axis), "Telecom" (HDFC MITC) |
| `tolls` | "Bridge Fees, Road Fees and Tolls" (Axis), MCC 4784 (HDFC debit exclusion list; inside ICICI "Transportation") |
| `transport` | "Transportation" (ICICI: MCC 4111, 4112, 4784, 4131, which also spans rail and tolls), parking MCC 7523 (HDFC debit list) |
| `utilities` | "Utility" (ICICI: MCC 4899, 4900, 4901, 3887, 4897, 5416, 5417, 4812 to 4815, 4821, 4896, 4902, 3886; HDFC UPI RuPay: MCC 4900 only) |
| `wallet_load` | "Wallet", "E-Wallet Load" (ICICI, HDFC: MCC 6540) |

Notes:

1. Not spend categories, so no key: EMI, cash advances, card repayments and outstanding payments, fees and charges (the engine never counts these as spend, 4.4), and international spend (a property of the transaction, not the merchant).
2. Some issuer terms cannot be told from a merchant name, so they stay on the rule as a note only. HDFC excludes education paid through third-party apps (CRED and the like) but not education paid to the school; the phone sees the app, not the school.
3. Each issuer's definition decides. ICICI counts telecom and government (including tax) as utility, HDFC UPI RuPay's utility is MCC 4900 only, and Amazon Pay ICICI excludes tax but not other government MCCs. "Govt related" wording with no MCC list (HDFC, Axis) is read as covering tax too.
4. Named in a seeded card's documents but used by no seeded rule, so no key yet: ICICI "Property Management" (another card's exclusion), HDFC debit "Business Services" (a grab-bag of 64 MCCs). `apparel`, `donations`, `electronics` and `healthcare` are named by no seeded card's reward terms; they serve the phone's spend view.

`telecom` was carved out of `utilities` (D85). A rule whose source names "utilities" or "utility bills" lists `utilities` only; it lists `telecom` as well only where its cited text or MCC list names telecom, mobile, recharge, DTH or broadband.

### Card programme

A link from a rule of a card to a list of lounges: the visits of rule series `rule_series` are spent at the lounges of `programme_id`. The lists and their lounges are not here: they are the part `lounges` of the data pack ([lounges-and-benefits.md](lounges-and-benefits.md) section 3).

| Field | Meaning |
|---|---|
| `product_id`, `programme_id`, `rule_series` | Together the key, at most one in force on a day. So a card's domestic and international visits can both be spent at one list, each with its own zones, and one rule can have several lists |
| `zones` | Optional. Which rooms of the list these visits open: a non-empty, ascending set of `abroad` (any country but India), `domestic`, `international` (both: airports in India). Absent: every room of the rule's kind on the list. Never on a link of a railway rule, always on one of an `international_airport_lounge` rule, whose visits may work outside India only |
| `except` | Optional. Lounge ids on the list this card does not open (a footnote: "only for Diamant cards"), ascending. An id the part no longer has is no error |
| `effective_from`, `effective_to`, `citations` | As in a rule |

### Sender

`key`, `issuer_id`, `kind` (`transactional` | `service` | `promotional`).

`key` is the normalised sender id defined in [template-format.md](template-format.md) section 5.1 (`AD-NWBANK-S` → `NWBANK`). The same normalisation is used for templates' `senders`, so a sender key and a template sender are directly comparable.

The registry is what the server knows, not the limit of what the phone reads (P34, revising D18). A `transactional` or `service` key gives the phone the sender's issuer at once. A `promotional` key gives it too, but says that the bank also sends offers from the header: the phone tests every message of it and keeps only payments, bills and balances (P89, phone-data-model.md 8.5). It refuses nothing by `kind`; of a listed key only a message with the suffix `-P` is never read. For a bank the registry has no sender of, the phone falls back on the banks' headers the app ships (D104). A business header that is in no registry is admitted by the phone on the shape of its message alone, kept on the phone under a local issuer key, and takes its issuer when a later snapshot lists the key (phone-data-model.md 8.5, 8.7). Only senders with status `active` and an issuer in the snapshot are published; a sender the server has not verified never is. Besides the senders seeded with the template libraries, the registry holds the headers the access providers' header list registers to an issuer under its legal name (seed `0313`, D102; 1,415 headers of 56 issuers as on 25 December 2026): `transactional`, `active`, and retired by the owner when one proves wrong, since a registration is evidence and not proof. Because the `-P` suffix is dropped by normalisation, `kind` is a property of the key, not of the suffix: a bank that sends offers from the same header as alerts keeps that key `transactional`, and templates reject promotional text by pattern (template-format.md 5.1).

### Changelog entry

`op` (`add` | `update` | `remove`), `entity`, `id`, `summary` (one human sentence), `fields` (for updates: `path`, `before`, `after`), `reason` (`source_changed` | `new_source` | `review_approved` | `correction` | `rollback` | `expired`), `citation`.

- For a `card_programme` the `id` is `<product_id>/<programme_id>/<rule_series>`. Lounges and lists have no entries. For a sender it is the key.
- `review_approved` covers both a fact a reviewer approved and an owner-review decision on a seeded row (D70); the latter has no `citation` and its summary says so.
- The snapshot carries only the entries since `previous_version`. The API serves the full history. The ledger in Postgres is the source of truth; the changelog is its public, per-version projection.

## 3. Benefit rules

A rule is one dated version of one benefit on one product.

| Field | Meaning |
|---|---|
| `id` | Unique per version. |
| `series` | Stable across versions of the same benefit. One benefit has one series: the engine evaluates each series on its own, so the scraper holds back or withdraws a second one ([server-interfaces.md](server-interfaces.md) 4.4). All versions in a series share `product_id` and `benefit_type`. |
| `product_id` | The product. |
| `benefit_type` | One of the closed list below. |
| `title` | Short display title, used in explanations. |
| `period` | `calendar_month`, `calendar_quarter`, `calendar_year`, `statement_cycle`, `card_anniversary_year`. `null` only when nothing needs one: `quota`, `earn` and `quota_limit` absent or null, and no gate or one over `previous_months`. |
| `quota` | Uses per period, or `null`. |
| `spend_gate` | `{threshold_paise, measured_over}` or `null`. `measured_over` is `previous_period`, `current_period` or `previous_months`; only the last has `months`, 1 to 12. |
| `earn` | `{unit: "paise", rate_bp}` (cashback in basis points) or `{unit: "points", points, per_spend_paise}`, or `null`. |
| `cap` | `{amount}` in the earn unit, per period, or `null`. Only with `earn`. |
| `eligible_categories` | Empty means all. Otherwise spend counts only if its category is listed or its merchant is in `eligible_merchants`. |
| `eligible_merchants` | Normalised merchant keys. Empty means no merchant restriction. |
| `excluded_categories` | Spend in these categories never counts. |
| `mcc_include`, `mcc_exclude` | Optional (D106). Merchant category codes the cited document names as earning or counting, and as not: a code or a range, both ends in full and the lower first (`"6513"`, `"3000-3299"`), ascending as text, unique, no item in both lists. For display; absent when empty. The categories they stand for are already in the two category lists. A rule whose codes stand in another place of the document than its rate has a second citation for them, and one with a very long list may have more. [data-pack.md](data-pack.md) section 9. |
| `upi_spend_counts` | Whether spend on the UPI rail counts. |
| `delivery` | How the entitlement reaches the user: `swipe`, `voucher`, `app`, `statement_credit`, `reward_points`, `on_request`, or `membership_card`: a separate card, such as Priority Pass, that the cardholder asks for. |
| `reward_description` | What a milestone, waiver or welcome benefit gives, for display. |
| `effective_from`, `effective_to` | Inclusive dates. |
| `citations` | At least one. |

**Optional properties** (D108), absent when they do not apply:

| Property | Meaning | Example |
|---|---|---|
| `unlimited` | `true`, never `false`; then `quota` and `quota_limit` are not there | "Unlimited complimentary lounge access" |
| `quota_limit` | `{quota, period}`: a second limit over a shorter period. Its period is `calendar_month` or `calendar_quarter`; the rule's is a longer one of `calendar_quarter`, `calendar_year`, `card_anniversary_year` | 8 a year, at most 2 a quarter |
| `spend_gate.months` | Only with `measured_over` `previous_months`: that many full calendar months before the month of as-of, 1 to 12 | "₹50,000 in the previous 3 calendar months" |
| `spend_region` | `foreign` or `india`: only such spending counts (4.4) | "5X on international spends" |
| `note` | At most 200 characters, a condition the engine does not compute, shown with the benefit | "No spend needed in the first 3 months of a new card." |

Extract reads all of them and a card's `forex_markup_bp` ([server-interfaces.md](server-interfaces.md) 4.4); the engine computes them (section 4).

**Benefit types.** The order, read down and left to right, is the order of the enum and of totals. Those of D108 in bold.

| Type | Shape | Notes |
|---|---|---|
| `domestic_airport_lounge` | quota | The bank's "domestic" visits |
| `international_airport_lounge` | quota | The bank's "international" visits. Where they work is the link's `zones`, which such a link always has: it can be *outside India only* |
| **`airport_lounge`** | quota | One count for both. Never in force on a card together with either of the two above (rule 4) |
| `railway_lounge` | quota | |
| **`lounge_guest_visit`** | quota | Free visits counted for guests alone. A guest who pays is no benefit. When a guest uses up the cardholder's own visits there is one rule, the cardholder's, and `note` says so |
| **`golf_round`**, **`golf_lesson`** | quota | One count for games *or* lessons is `golf_round`, and the title says so |
| **`meet_and_greet`**, **`airport_transfer`**, **`spa_visit`** | quota | |
| **`movie_offer`**, **`dining_offer`** | quota or described | "Buy one ticket, get one, twice a month" has a quota of 2 |
| **`concierge`**, **`membership`**, **`insurance_cover`** | described | A membership is a third party's programme the card pays for |
| `milestone_reward`, `fee_waiver`, `reward_rate`, `cashback`, `fuel_surcharge_waiver`, `welcome_benefit`, `other` | by their primitives | |

- **Quota types** have a `quota` or `unlimited`, and no `earn`. `movie_offer` and `dining_offer` with a count are quota rules, without one described.
- **Described types** are `concierge`, `membership`, `insurance_cover`, `movie_offer`, `dining_offer`. Such a rule needs a `reward_description` that is not blank, may have a gate, and has no `earn`.

### Shapes

The engine's behaviour follows from which primitives are present, checked in this order:

1. **earn**: `earn` is not null. Reward rates, cashback, fuel surcharge waivers. No quota, no gate.
2. **quota**: `quota` is not null, or `unlimited`. Lounge visits. Optional gate.
3. **threshold**: `spend_gate` is not null. Milestones and fee waivers.
4. **info**: none of the above. Not computed, and shown only when it is a benefit (4.2): a described type or a welcome benefit that says what it gives.

The schema enforces that quota types have a quota or `unlimited`, described types a description, earn types have `earn`, and milestones and fee waivers have a gate.

### What a rule must give

A rule is in the catalog only if it says what the cardholder gets (P43). The scraper's code decides (`not_a_benefit` in `scraper/reconcile/benefits.py`), not the model. A rule must have one of:

1. an `earn` rate;
2. a `quota`, or `unlimited`;
3. a `spend_gate` and a `reward_description` or `title` that names the reward (a `fee_waiver` needs neither: its type says what it gives);
4. neither, but a `reward_description` or `title` that names something the card gives (a welcome gift). A described type passes on its `reward_description` as it is.

Losing a real benefit is worse than keeping a line of filler, so a rule whose words the code cannot place stays.

These are not benefits, and are refused by extract and left out of every snapshot:

| Reason | Rule |
|---|---|
| `exclusion_only` | Its title or description says only what earns nothing ("No reward points on rent"). A rule that also gives something ("1% fuel surcharge waived, no reward points on fuel") stays. |
| `no_reward_stated` | No `earn`, `quota` or `unlimited`, no `reward_description`, and a title that names no reward ("Quarterly spend milestone"); fee waivers excepted. |
| `no_rate_stated` | An `other` rule with no gate that says only that the card earns points or cashback, with no number. |

An exclusion belongs in `excluded_categories` of the card's earning rules, stated by the document that gives their rates, and in the product's `not_earned` when it holds for the card as a whole. A refused rule's categories are not copied to the earning rules, whose citation does not state them. A rule that only lists `mcc_exclude` is an exclusion like any other.

This is a check on what the scraper publishes, not a cross-reference rule: the phone still accepts such a rule, and `catalog.schema.json` allows it.

### Cross-reference rules (checked by the scraper before publish and by the phone on load)

The phone rejects a snapshot that breaks any of these, exactly as it rejects one with a bad signature.

1. Ids are unique within their collection (sender `key` likewise).
2. Every `issuer_id`, `product_id`, `programme_id` and category key (a product's `not_earned.categories` included) refers to an entity in the same snapshot. A `programme_id` names a list of the part `lounges`: the writer of a pack checks it, the phone does not.
3. Versions of one series do not overlap in effective dates, and share product and benefit type.
4. For one product and one of the five lounge types, at most one series with a `quota` or `unlimited` is effective on any date (a voucher SMS names a type, not a series). `airport_lounge` counts as the same type as `domestic_airport_lounge` and `international_airport_lounge`. Other types may have several.
5. No rule on a `debit` product uses `statement_cycle`.
6. A category is not both eligible and excluded on the same rule, and no item is in both `mcc_include` and `mcc_exclude`.
7. `upi_capable` is true only on RuPay credit products.
8. (A lounge's `zone`: now in the schema of the part `lounges`.)
9. A card programme's `rule_series` exists, belongs to its `product_id` and is of a lounge type, `lounge_guest_visit` included. Its `zones` and `except` are ascending, and `zones` is there or not as section 2 says.
10. `previous_version`, when present, is lower than `snapshot_version`.
11. A card programme's key is in force once on a date.

## 4. Benefits engine semantics

The engine is a pure function (D24): catalog, instruments, statement days, events and an as-of date in; entitlement state out. No LLM, no clock, no I/O. The Kotlin signature is in [phone-data-model.md](phone-data-model.md#benefitsengine). The fixtures in [fixtures/benefits/](fixtures/benefits/) are the acceptance tests; an implementation must reproduce `expected` exactly, explanations included.

### 4.1 Inputs

- **Instruments:** only `credit_card` and `debit_card` instruments with a `product_id` that exists in the catalog are evaluated. Bank accounts, unmapped cards and archived instruments are skipped.
- **Statement days:** a map from instrument id to statement day (1 to 31), produced by the billing cycle estimator or the user's override.
- **Card since:** the instrument's `card_since` date anchors the card anniversary year.
- **Events:** already deduplicated by the UPI deduplicator. An event's date is its `occurred_at` converted to an India date. Events dated after as-of are ignored.

### 4.2 Which rule version applies

For each instrument, take the rules of its product with `effective_from <= as_of <= effective_to` (open end if null). If more than one version of a series qualifies (a broken catalog), take the one with the latest `effective_from`. The version effective on as-of governs everything, including a gate measured over a previous period that fell under an older version.

**What counts as a benefit.** Of those rules, only the ones that give the cardholder something are evaluated: a rule with `earn`, `quota`, `unlimited` or `spend_gate`, or one of a described type or a `welcome_benefit` with a `reward_description` (it has no figure to state). Any other rule is not a benefit, whatever its title: one that only lists `excluded_categories` ("No reward points on rent"), or only describes something under another type. It gets no entitlement and counts nowhere as a benefit of the card. No text is matched to decide this.

**One benefit, stated twice.** Rules of different series on one product are the same benefit when `benefit_type`, `period`, `earn`, `cap`, `spend_gate`, `quota`, `unlimited`, `quota_limit`, `spend_region` and scope (`eligible_categories`, `eligible_merchants`, `excluded_categories`, each as a set, and `upi_spend_counts`) are equal. Title, reward text, delivery and citations do not tell them apart, nor does `note`, with three exceptions. Two rules of a described type are the same only when their `reward_description` is equal too, gate or not: accident cover and lost-card cover are two benefits. Two welcome benefits with no figures are the same only when their `reward_description` is equal too, ignoring case and spacing. Two `milestone_reward` rules are different when each `reward_description` holds a number the other lacks ("₹1,000 voucher", "500 points").

Two rules with `earn` are also the same benefit when one states it in paise and the other in points: equal `benefit_type`, `period`, `title` (ignoring case and spacing), `excluded_categories`, `eligible_merchants`, `upi_spend_counts` and `spend_region`; equal rate and `cap` with a point taken as ₹1 (for this comparison only); and `eligible_categories` equal, or empty on one side with no `eligible_merchants`. Merchant codes are never compared.

Rules are taken in this order, and one is dropped when it repeats a rule already kept: no `eligible_categories` first, then with a `reward_description`, then the latest `effective_from`, then an `earn` in paise, then the greatest `series`, then the greatest `id` (plain string order).

**Not earned on.** A category the card earns nothing on, on as-of. Earning rules here are the effective rules with `earn`, except `fuel_surcharge_waiver`. A category is not earned on when an earning rule excludes it and no other earning rule counts it (a rule counts it when it does not exclude it, has no `spend_region`, and either lists it or restricts nothing), or when the product's `not_earned.categories` has it and no earning rule lists it as eligible (D107). It is for display only and changes no figure. An earning rule for all spend does not take a category off the line, since the bank says so for the whole card. Merchant codes are shown with these categories ([data-pack.md](data-pack.md) section 9); they decide none of them, because extract has already mapped them.

### 4.3 Periods

The current period is the one containing as-of. The previous period is the one containing the day before the current period starts. `clamp(y, m, day)` is `day` or the last day of that month, whichever is smaller.

| Period | Current period containing date x |
|---|---|
| `calendar_month` | First to last day of x's month. |
| `calendar_quarter` | Jan to Mar, Apr to Jun, Jul to Sep, Oct to Dec. |
| `calendar_year` | 1 Jan to 31 Dec. |
| `statement_cycle` | With statement day D: let `s = clamp(x.year, x.month, D)`. If `x <= s` the cycle ends on `s` and starts the day after `clamp(previous month, D)`. Otherwise it starts on `s + 1` and ends on `clamp(next month, D)`. |
| `card_anniversary_year` | With card since C: let `a = clamp(x.year, C.month, C.day)`. The year starts on `a` if `x >= a`, otherwise on `clamp(x.year - 1, C.month, C.day)`. It ends the day before the next anniversary. |

A statement-cycle rule with no statement day, or an anniversary rule with no card-since date, returns status `needs_setup`, whatever else it has. A rule with `period` null has no period, its entitlement's `period` is null, and it never needs setup. Quarters and months are calendar ones; nothing counts quarters from the card's start.

### 4.4 Eligible spend

A `spend` or `refund` event counts for a rule on an instrument when all of these hold:

1. Its `instrument_id` is that instrument.
2. Its India date is inside the window and not after as-of.
3. Not (`upi_spend_counts` is false and its rail is `upi`).
4. Its category is not in `excluded_categories`. A null category is never excluded.
5. If `eligible_categories` or `eligible_merchants` is non-empty: its category is in `eligible_categories` or its `merchant_key` is in `eligible_merchants`.
6. With `spend_region` `foreign` the event is `international`; with `india` it is not (phone-data-model.md 8.8: the amount is foreign, or the message calls the transaction international). A foreign purchase an SMS shows only in rupees, without that word, cannot be recognised, so such a figure is shown as "About".

Net eligible spend = sum of eligible spend amounts minus sum of eligible refund amounts, floored at 0. Payments, fees, EMI conversions and every other event type are never spend. Amounts are rupees: a spend or refund in another currency counts with the rupee value the bank stated or the user typed, and until then with the phone's own estimate, for gates and for earning (D113; phone-data-model.md 8.8). It counts 0 only when there is no rate for its currency. The engine is handed rupees and applies no rate itself. `gate.unconverted` and `earn.unconverted` say how many spends in the window met every condition above but had no rupees; left out of the JSON when 0.

### 4.5 Gates

The gate window is the current period for `current_period`, the previous period for `previous_period`, and for `previous_months` the `months` full calendar months before the month of as-of, whatever the rule's period; so a benefit can lock again in the middle of a quarter. The gate is met when net eligible spend in the window is at least `threshold_paise`.

### 4.6 Usage

Usage of a quota rule = sum of `count` over the `lounge_voucher_issued` and `benefit_usage_logged` events on that instrument that count on it, dated inside the current period and not after as-of. Which rule an event counts on:

1. A `benefit_usage_logged` whose `rule_series` is a rule in force on the card: that rule only.
2. Any other (no series, a series the card no longer has, every voucher), by its `benefit_type`: the card's one quota rule of that type; for the two airport types with no rule of that type, its `airport_lounge` rule; nowhere when there are several rules or none, or when the card has the type without limit only.

**Unlimited.** Gate not met: `locked`, available 0. Otherwise `unlocked`, available null. `quota` and `used` are null, and uses change nothing.

**Second limit (`quota_limit`).** `W` is the limit's period containing as-of, whole, also where it begins before the rule's own period. `left = max(0, quota − used)`, `left_W = max(0, limit.quota − used in W)`, `available = min(left, left_W)`. The limit *binds* when `left_W < left`; then `W` is the period the explanation, the total and the contribution's `period_end` name.

### 4.7 Earn

Per eligible transaction: cashback earns `floor(amount × rate_bp / 10000)` paise; points earn `floor(amount / per_spend_paise) × points`. A refund subtracts what the same amount would have earned. Uncapped = max(0, sum). Earned = min(uncapped, cap) when there is a cap.

### 4.8 Status

| Shape | Status |
|---|---|
| quota | `locked` if the gate is not met (available 0). Otherwise `available = max(0, quota − used)`, or as 4.6 says with a second limit or `unlimited`: `unlocked` if above 0 or unlimited, `exhausted` if 0. |
| threshold | `achieved` if met. Not met: `in_progress` for `current_period`, `missed` for `previous_period` and `previous_months`. |
| earn | `capped` if there is a cap and uncapped ≥ cap, otherwise `earning`. |
| info | `info`. |
| any | `needs_setup` as in 4.3. Quota rules then report quota and available 0, used null. |

### 4.9 Explanations

Every entitlement and every total has a human-readable explanation, built exactly from these templates (D24). Fixtures compare them character for character.

Building blocks:

- `money(p)`: `₹`, then the rupees with Indian digit grouping (last three digits, then groups of two: `₹1,02,000`), then `.` and two paise digits only if paise is not zero (`₹324.99`).
- `pts(n)`: `n` with Indian grouping, then ` point` if n is 1, else ` points`.
- `unit(v)`: `money(v)` for cashback, `pts(v)` for points.
- `card`: product `short_name`, a space, `x`, the instrument's `last4`. Example: `Northwind Aurora Credit x4401`.
- `noun(type, n)`: `domestic airport lounge visit`, `international airport lounge visit`, `railway lounge visit`, `airport lounge visit`, `guest lounge visit`, `golf round`, `golf lesson`, `airport meet-and-greet`, `airport transfer`, `spa visit`, `movie offer`, `dining offer`, and `use` for any other benefit type that carries a quota, with `s` appended unless n is 1.
- `this`: `this month`, `this quarter`, `this year`, `this statement cycle`, `this card year`. With `period` null, ` {this}` is left out.
- `last`: `last month`, `last quarter`, `last year`, `last statement cycle`, `last card year`; for a `previous_months` gate `last month` when `months` is 1.
- `gate`: `last` for a `previous_period` gate, `in the previous {n} months` for `previous_months` (`last month` for 1), `this` for `current_period`.
- S = net eligible spend in the gate window, T = threshold, R = max(0, T − S), A = available, U = used, Q = quota, E = earned, C = cap.

Quota shape:

| Case | Template |
|---|---|
| unlocked, no gate | `{A} {noun(A)} {this} on {card}: included with the card` |
| unlocked, gate | `{A} {noun(A)} {this} on {card}: unlocked by {money(S)} spend {gate}` |
| either of the above with U > 0 | append ` ({U} of {Q} used)` |
| exhausted | `0 {noun(0)} left {this} on {card}: all {Q} used` |
| locked, current gate | `0 {noun(0)} {this} on {card}: spend {money(R)} more {this} to unlock {Q}` |
| locked, any other gate | `0 {noun(0)} {this} on {card}: {money(S)} spent {last}, {money(T)} needed` |
| the limit binds, some left | the templates above with `W`'s `{this}`, then always ` ({U} of {Q} used {this})` with the rule's own |
| the limit binds, none left | `0 {noun(0)} left {this} on {card}: all {limit.quota} for {this} used`, `{this}` being `W`'s |
| unlimited, no gate | `Unlimited {noun(0)} on {card}: included with the card` |
| unlimited, gate met | `Unlimited {noun(0)} on {card}: unlocked by {money(S)} spend {gate}` |
| unlimited, locked, current gate | `0 {noun(0)} {this} on {card}: spend {money(R)} more {this} to unlock unlimited {noun(0)}` |
| unlimited, locked, any other gate | as a quota |

Threshold shape:

| Case | Template |
|---|---|
| achieved | `{title} on {card}: unlocked by {money(S)} spend {gate}` |
| in_progress | `{title} on {card}: {money(S)} of {money(T)} spent {this}, {money(R)} to go` |
| missed | `{title} on {card}: {money(S)} spent {last}, {money(T)} needed` |

Earn shape:

| Case | Template |
|---|---|
| earning, no cap | `{title} on {card}: {unit(E)} earned {this} on {money(S)} eligible spend` |
| earning, cap | the above, then `, {unit(C − E)} left before the cap` |
| capped | `{title} on {card}: {unit(C)} earned {this}, cap reached` |

Here S is net eligible spend in the current period.

Other:

| Case | Template |
|---|---|
| info | `{title} on {card}` |
| needs_setup, statement cycle | `{title} on {card}: needs the statement day` |
| needs_setup, anniversary | `{title} on {card}: needs the card anniversary date` |

### 4.10 Output

- `entitlements`: one per instrument and benefit (4.2: effective, a benefit, not a repeat), ordered by instrument id, then series (plain string order).
- `totals`: one per benefit type that has at least one quota-shape entitlement, in benefit type order. `available` is the sum of `available` over those entitlements. `contributions` lists the ones with available above 0, in entitlement order. Explanation: `{N} {noun(N)} available`, then, if any contribute, `: ` and the parts `{A} on {card} {this}` joined by `, `. `unlimited_cards` is the number of cards with an `unlocked` unlimited rule of the type; they add nothing to `available`. With some: `{N} {noun(N)} available, and unlimited on {n} card: {parts}` (`cards` unless 1), and with `available` 0 `Unlimited {noun(0)} on {n} card`.
- `unlimited` (false), `quota_limit` (`{quota, used, period, binds}`, null) of an entitlement and `unlimited_cards` (0) of a total are left out of the JSON at the default in brackets.

Example from fixture 14: `4 domestic airport lounge visits available: 1 on Northwind Aurora Credit x4401 this month, 1 on Meridian Compass Debit x5566 this month, 2 on Lakeshore Harbor Credit x7720 this quarter`.

## 5. Versioning

- `snapshot_version` only ever increases. A rollback is a new publish with a higher version, `rollback_of` set to the version whose content it restores, and changelog entries with reason `rollback`. The phone therefore needs one rule: accept a snapshot only if its version is higher than the installed one.
- `schema_version` changes only on a breaking change to this spec. Additive changes (a new optional field) keep it, so readers must ignore unknown fields **only** where the schema allows them. The current schema allows none, so any additive change also ships a schema update before the scraper writes it.
- **What the app refuses (P39, D105).** The app decodes strictly: a property or an enum value it does not know, a null `network`, `kind` or `status`, an empty `citations` list, a tier 4 citation, a quote over 1,000 code points or `upi_capable` on anything but a RuPay credit card refuses the snapshot. Its rules are in `scraper/scraper/pack/released/` (P87). No release is protected yet (D117), so a new property or value may come in place, with the app and that snapshot in one commit; once a release has users it is a new format of the `catalog` part ([data-pack.md](data-pack.md) section 4). More issuers, products, senders, rules and links in the existing shapes are always safe, as are an issuer with no product and a product with no rule.

## 6. Signing

A snapshot is not signed by itself. It is the `catalog` part of the data pack, whose manifest is signed ([data-pack.md](data-pack.md) sections 3 and 8). What applies to both is the algorithm, `ed25519-sha256`:

1. `digest = SHA-256(bytes)`, the 32 raw bytes, over exactly the bytes that are served.
2. `signature = Ed25519_sign(private_key, digest)`: Ed25519 (RFC 8032, pure, not Ed25519ph) over the 32-byte digest, not over the bytes and not over the hex string. In JSON it is standard base64 of the 64 bytes.
3. `key_id` names the key. The app may ship more than one public key, to allow rotation.

The private key lives only with the scraper (an environment secret on the VM). A test key pair is in [fixtures/catalog/](fixtures/catalog/); a release build must never accept it.
