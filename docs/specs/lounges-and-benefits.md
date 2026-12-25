# Lounges and premium benefits

Last updated: 2026-12-25

> **Target, not built yet (D108, P55 to P60).** Until it is built, lounges are in the catalog snapshot and the other specs say what the code does. Section 9 lists what the build removes. Each builder folds its part into the spec that owns it and deletes it here.

What the app must be able to say: how many lounge visits each card gives now, domestic and international apart, and what spending unlocked them; which lounges a card opens; and what else the card gives (golf, concierge, insurance and so on).

Owners of the shapes: the part `lounges` is [data-pack/lounges.schema.json](data-pack/lounges.schema.json); benefit rules and card links stay in the `catalog` part ([catalog-schema.md](catalog-schema.md)).

## 1. Rules

1. **Nothing is guessed.** A lounge, a list, a card link and a benefit each come from a literal quote, or from the owner. "It is a Visa card, so Visa's list applies" is never inferred.
2. **The model reads, code decides.** Ids, place codes, matching and joining are code. A name or place the model returns counts only if it is literally in the document.
3. **What cannot be stated exactly is held for the owner,** never rounded to something the engine can compute.
4. **Owner first (D70, D11).** Seeded rows, new lists, and tier 2 and 3 facts wait for the owner. A tier 1 listing of a list that is `listed`, and a tier 1 card link to one, publish by themselves, as every tier 1 fact does; the owner can take either back (section 6).
5. **On the phone everything is deterministic,** and no visit leaves it.

**Where this starts from** (checked against the code, the seeds, the banks' documents and the live catalog on 2026-12-25):

| Finding | Detail |
|---|---|
| No lounge opens for any card on phones | The live catalog (version 5) has 26 lounges, all on ICICI's list, and one card link, Axis My Zone to Axis's list, which has no published lounge. No seed has a card link |
| The visit count beside a lounge follows the room's zone, not the link's rule | `BenefitsPresenter.benefitTypeFor` in `ui/benefits/BenefitsState.kt`. A room in an international terminal on a *domestic* list shows no count |
| Axis's two sets are one list in the seed | Set A has 11 entries and Set B 20. The seed has the union under `axis-domestic-airport` |
| SBI Card's Set B is missing | The PDF in the seed holds only the 16 lounges of Set A. SBI Card's page (`/en/personal/benefits/airport-lounge-access.page`) prints both sets: B has 30 lounges and its own cards |
| The model's airport codes are wrong at times | Live: ICICI's "Allahabad, Zesto Lounge" is published at `IXA` (Agartala). Allahabad is `IXD` |

## 2. The model

```text
card product ── benefit rule (how many, how often, after what spend)
      └── card link: rule series → lounge list (+ zones, exceptions)
                                      └── lounge (place, terminal, zone)
```

| Term | Meaning |
|---|---|
| **Lounge list** (`lounge_programmes`) | One list of lounges that a group of cards opens. A document with two lists for two groups of cards ("Set A", "Set B") is **two** lists. Run by a network, an aggregator (Priority Pass) or the bank itself |
| **Lounge** | One room: place, terminal, zone, name |
| **Zone** | Which passengers the room serves: `domestic`, `international` or `both`; `null` for railway. A room for arrivals counts only when its list says which |
| **Benefit rule** | The count: quota, period, spend gate. Its type is the bank's word for the *quota*, not the zone of the room |
| **Card link** (`card_programmes`) | "The visits of this rule are spent at this list" |

**A quota's type and a room's zone are different things.** ICICI's and SBI Card's *domestic* programmes list rooms in international terminals. So the visits a card has at a room come from the link's `rule_series`, never from the zone.

## 3. The part `lounges`

The ninth part of the data pack: `lounges`, `lounges.json`, format 1, canonical JSON (data-pack.md section 3), at most 1 MiB. It replaces `lounge_programmes` and `lounges` of the catalog; there is no second copy.

```json
{"documents":[{"id":"22","read_on":"2026-12-24","sha256":"3619e3fb7ad54c484443f5c3b0413800e7a652705ce6579c9a6643961a9df517","tier":1,"url":"https://www.northwind.example/lounge-list.pdf"}],
 "format":1,
 "lounges":[{"access":[{"document":"22","page":1,"programme":"nwb-lounges-set-a","quote":"2 Ahmedabad The Lounge Terminal 1 Domestic"}],
   "id":"amd-t1-the-lounge","kind":"airport","name":"The Lounge","place":"AMD","terminal":"T1","zone":"domestic"}],
 "places":[{"city":"Ahmedabad","code":"AMD","country":"IN","kind":"airport","name":"Sardar Vallabhbhai Patel International Airport"}],
 "programmes":[{"finder_url":null,"id":"nwb-lounges-set-a","name":"Northwind lounges, Set A","operator":"issuer"}]}
```

(Line breaks are for reading; the real file has none.)

**Content**, assembled by `scraper pack` from the tables, as of today's India date:

| Array | Rows |
|---|---|
| `lounges` | `status = 'active'` with at least one access entry. One whose code is not in `places.json` (5.2) is left out and logged |
| `access` | `programme_lounges` rows in force that day, of a `listed` list, not `rejected` by the owner, with a published fact, or with no fact and `owner_decision = 'confirmed'` and a seed document (D70) |
| `programmes` | Those an access entry names, and those a card link of the `catalog` part of this pack names, whatever their `lifecycle` now. Rows of `lounge_programmes` are never deleted, so a link always finds its list. `finder_url` is the row's `website` when it is `https` |
| `places`, `documents` | Those the lounges and access entries name. City and airport name come from `places.json`, not from the lounge's row |

- **One citation an entry:** of several, the lowest tier, then the newest `read_on`, then the lowest source id. Runs of white space in a quote become one space (that is how a quote is compared too); of a quote still over 300 code points the first 300 are kept.
- **Document id:** the source's id; when entries cite several versions of one source, the oldest `read_on` (then the lower hash) keeps it and the others get `-2`, `-3`.
- **Ids** are minted by code when the row is made (`<code>-<terminal or x>-<name>`, server-interfaces.md 4.4) and are then only a key: they never change and are never used again, whatever happens to the room.

| What happens | Id |
|---|---|
| The same list is read again, or another list names the room | The same: found by alias, then by name, terminal and zone |
| A list prints a new name for it | The same, when the match is certain or the owner maps it (`map-lounge`, today). The name shown changes only when the owner renames the room (section 6) |
| It moves to another terminal | A new room: two known terminals that differ are never one. The old one ends when its lists stop naming it (5.2) |
| Two rows prove to be one room | The older row stays, the other becomes `closed` (section 6, "Same room as") |

- **Size:** today's 139 lounges with 323 list entries are about 70 to 100 KB raw and under 15 KB compressed (measured with one typical quote for all). 1 MiB leaves room for about ten times that.

**Checks.** *Writer and reader* refuse a part with: a shape the schema refuses; a lounge id, a place (kind and code), a programme id, a document id, or a programme within one `access` that occurs twice; a place, programme or document that is named and not there. *The writer alone* also refuses: an array out of the schema's order (compared as bytes), a row nothing names, bytes that are not canonical, a `read_on` that is no day.

**Across parts** (rule 3 of data-pack.md section 2): every list a card link names is in `programmes`. The collector above makes a miss impossible, so the writer's check only guards against a bug. The phone does not check it; a link whose list is missing opens nothing and reads like one with no lounges (section 8). A lounge id in a link's `except` that is not in the part is no error: the room has closed.

**Why the links are not in this part:** a link names a rule series and is cited from the bank's document, so it must change, and roll back, together with the rule.

**Snapshot side.** Lounge ledger rows no longer cause a new snapshot, and the changelog has no `lounge` or `lounge_programme` entries. The snapshot stage still stamps those rows with the newest snapshot version at its end, so the lounges stage can tell what it has handled. The snapshot stage leaves out a card link whose list is not `listed`, as it leaves out one whose rule is not published. A bad list is undone on the review page, not by `scraper rollback`. A rollback to a snapshot from before this change is refused, because its shape no longer validates.

## 4. Changes to the `catalog` part

The shapes below go into `catalog.schema.json` (and its copy in the scraper) in the commit that builds them, not before: a test pins that file. They go on top of `mcc_include`, `mcc_exclude` and `product.not_earned` (data-pack.md section 9), which change none of this. They must land **before the freeze of data-pack.md section 4**; after it they need catalog format 2.

**Removed:** `lounge_programmes`, `lounges`, `datasets` (a part's hash says whether it changed), and the changelog entities `lounge` and `lounge_programme`.

**Card link** (`card_programme`) gains two optional properties:

| Property | Meaning |
|---|---|
| `zones` | Which rooms of the list these visits open: a non-empty, ascending set of `abroad` (any country but India), `domestic`, `international` (both: airports in India). Absent: every room of the rule's kind on the list. A room with zone `both` matches `domestic` and `international`. Never on a link of a railway rule |
| `except` | Lounge ids on the list this card does not open (a footnote: "only for Diamant cards"), ascending. Absent when none |

- **Kind.** A link of an airport rule opens airport rooms only, one of a railway rule railway rooms only, even when one list holds both.
- **Key:** `product_id`, `programme_id` and `rule_series` together, at most one in force on a day. So a card's domestic and international visits can both be spent at one list, each with its own zones, and one rule can have several lists. The changelog id becomes `<product_id>/<programme_id>/<rule_series>`.
- `rule_series` names a rule of a lounge type, `lounge_guest_visit` included.

**Benefit types.** The closed list. Its order, read down and left to right, is the order of the enum and of totals. New ones in bold.

| Type | Shape | Notes |
|---|---|---|
| `domestic_airport_lounge` | quota | The bank's "domestic" visits |
| `international_airport_lounge` | quota | The bank's "international" visits. Where they work is the link's `zones`, which such a link always has: it can be *outside India only* (5.4) |
| **`airport_lounge`** | quota | One count for both. Never in force on a card together with either of the two above; reconcile holds the later one (`quota_clash`) |
| `railway_lounge` | quota | |
| **`lounge_guest_visit`** | quota | Free visits counted for guests alone. A guest who pays is no benefit. When a guest uses up the cardholder's own visits there is one rule, the cardholder's, and `note` says so |
| **`golf_round`**, **`golf_lesson`** | quota | One count for games *or* lessons is `golf_round`, and the title says so |
| **`meet_and_greet`**, **`airport_transfer`**, **`spa_visit`** | quota | |
| **`movie_offer`**, **`dining_offer`** | quota or described | "Buy one ticket, get one, twice a month" has a quota of 2 |
| **`concierge`**, **`membership`**, **`insurance_cover`** | described | A membership is a third party's programme the card pays for |
| `milestone_reward`, `fee_waiver`, `reward_rate`, `cashback`, `fuel_surcharge_waiver`, `welcome_benefit`, `other` | as today | |

- **Quota types must have a `quota` or `unlimited`, and no `earn`.** "Golf" with no number the document states is held (section 5), not published as described. `movie_offer` and `dining_offer` with a count are quota rules, without one described.
- **Described types** are `concierge`, `membership`, `insurance_cover`, `movie_offer`, `dining_offer`. Such a rule needs a `reward_description` that is not blank, may have a gate, and has no `earn`. So 4.2's "what counts as a benefit" becomes: a rule with `earn`, `quota`, `unlimited` or `spend_gate`, or one of a described type or `welcome_benefit` with a `reward_description`. Still fields only, never words (P43, P44); `not_a_benefit` in the scraper lets the described types through the same way.
- **`period` may be `null`** only when nothing needs one: `quota`, `earn` and `quota_limit` absent or null, and no gate or one over `previous_months`. So "Unlimited lounge access" needs no invented period.
- **One benefit, stated twice** (4.2) also compares `unlimited`, `quota_limit`, `spend_gate.months` and `spend_region`. For the described types `reward_description` must be equal too, as for two welcome benefits; otherwise a card's accident cover and its lost-card cover would count as one. `note` is wording.

**New optional properties of a rule**, absent when they do not apply:

| Property | Meaning | Example |
|---|---|---|
| `unlimited` | `true`, never `false`; then `quota` and `quota_limit` are not there | "Unlimited complimentary lounge access" |
| `quota_limit` | `{quota, period}`: a second limit over a shorter period. Its period is `calendar_month` or `calendar_quarter`; the rule's is a longer one of `calendar_quarter`, `calendar_year`, `card_anniversary_year` | 8 a year, at most 2 a quarter |
| `spend_gate.months` | Only with the new `measured_over` value `previous_months`: that many full calendar months before the month of as-of, 1 to 12 | "₹50,000 in the previous 3 calendar months" |
| `spend_region` | `foreign` or `india`: only such spending counts (section 7) | "5X on international spends" |
| `note` | At most 200 characters, a condition the engine does not compute, shown with the benefit | "No spend needed in the first 3 months of a new card." |

`delivery` gains `membership_card`: a separate card, such as Priority Pass, that the cardholder asks for. All others mean the bank card itself, a voucher, the app, and so on, as today.

**A card's `forex_markup_bp`:** section 7.

**Can it say this?**

| Text | Today | Target |
|---|---|---|
| 2 domestic visits a quarter after ₹50,000 in the previous quarter | yes | same |
| The same after ₹50,000 in the previous 3 months | no (approximated) | `previous_months` |
| 4 golf rounds a year; 1 lesson a month | only as `other` with a count, "use" | own types |
| Concierge, insurance, membership | refused or not shown | described |
| Buy one ticket, get one | only as `other` | `movie_offer` |
| 1% fuel surcharge waived, up to ₹250 a month | yes | same |
| 2% forex markup | no | card fact |
| 1 visit at ₹50,000, 2 at ₹1,00,000 (steps); unused visits carried over; quarters counted from the card's start; one count shared by two cards | no | **no: held** |

**Cross-reference rules.** 2: `programme_id` is checked by the writer against the part `lounges`. 4: at most one quota or unlimited series of one type on a date still holds for the five lounge types (a voucher SMS names only a type), and `airport_lounge` excludes the two airport types; other types may have several. 8 goes to the part's schema. 9 also asks that the rule is of a lounge type. New, 11: a link's key is in force once on a date. The scraper holds what would break 4 or 11, because one such row would refuse the whole catalog.

**Engine** (added to 4.3 to 4.10 of catalog-schema.md). `unlimited` rules have shape `quota`.

1. **Usage** of a rule. A `benefit_usage_logged` event whose `rule_series` is a rule in force on the card counts on that rule only. Any other one (no series, or a series the card no longer has) and every `lounge_voucher_issued` counts by its `benefit_type`: on the card's one counted rule of that type; for the two airport types with no such rule, on its `airport_lounge` rule; and nowhere when there are several rules or none.
2. **`unlimited`:** gate not met → `locked`, `available` 0; else `unlocked`, `available` null. `quota` and `used` are null. It adds nothing to a total's number.
3. **`quota_limit`.** `W` is the limit's period containing as-of, whole, also where it begins before the rule's own period. `left = max(0, quota − used)`; `left_W = max(0, limit.quota − used in W)`; `available = min(left, left_W)`; `exhausted` at 0. The limit **binds** when `left_W < left`. Then the period named in the explanation, the total's `{this}` and the contribution's `period_end` are those of `W`. A rule that `needs_setup` still does, limit or not.
4. **`previous_months`:** the window is the `months` full calendar months before the month of as-of, whatever the rule's period, so a benefit can lock again in the middle of a quarter. Not met: `locked`, or `missed` for a threshold.
5. **`spend_region`:** section 7.
6. **Described** rules have shape `info`, or `threshold` when gated.
7. **`period` null:** the entitlement's `period` is null and it never `needs_setup`.
8. **Quarters and months are calendar ones.** Nothing counts quarters from the card's start. A `card_anniversary_year` rule on a card with no start date stays `needs_setup` (Q9 is open; this build does not answer it).
9. **Payments in another currency** count with the rupees they have, the phone's estimate included (D113, phone-data-model.md 8.8), so a gate can look met a little early or late until the bank posts them. One with no rate, "not in rupees yet", counts 0. `GateProgress` and `EarnProgress` say how many eligible spends in their window were left out that way: `unconverted`, left out of the JSON when 0.

New output, each left out of the JSON when it has its default, so that fixtures 01 to 18 stay as they are: `Entitlement.unlimited` (false), `Entitlement.quota_limit` (`{quota, used, period, binds}`, null), `EntitlementTotal.unlimited_cards` (0; cards with an `unlocked` unlimited rule of the type).

Explanations. `noun(0)` is the plural. With `period` null ` {this}` is left out.

| Case | Template |
|---|---|
| unlimited, no gate | `Unlimited {noun(0)} on {card}: included with the card` |
| unlimited, gate met | `Unlimited {noun(0)} on {card}: unlocked by {money(S)} spend {gate}` |
| unlimited, locked, current gate | `0 {noun(0)} {this} on {card}: spend {money(R)} more {this} to unlock unlimited {noun(0)}` |
| unlimited, locked, any other gate | as a quota: `0 {noun(0)} {this} on {card}: {money(S)} spent {last}, {money(T)} needed` |
| `gate` and `last` for `previous_months` | `in the previous {n} months`; `last month` for 1 |
| the limit binds, some left | the quota templates with `W`'s `{this}`, then always ` ({U} of {Q} used {this})` with the rule's |
| the limit binds, none left | `0 {noun(0)} left {this} on {card}: all {limit.quota} for {this} used`, `{this}` being `W`'s |
| total, some left and unlimited cards | `{N} {noun(N)} available, and unlimited on {n} card: {parts}` (`cards` unless 1) |
| total, 0 left and unlimited cards | `Unlimited {noun(0)} on {n} card` (`cards` unless 1) |

Nouns: `airport lounge visit`, `guest lounge visit`, `golf round`, `golf lesson`, `airport meet-and-greet`, `airport transfer`, `spa visit`, `movie offer`, `dining offer`.

**Vectors to add** (`fixtures/benefits/`, package 1). `N` stands for `Northwind Aurora Credit x4401`; the rule is a domestic lounge and as-of is 2026-12-16 unless stated.

| # | Case | Expected |
|---|---|---|
| 19 | Unlimited, no gate, `period` null, 3 marks | `Unlimited domestic airport lounge visits on N: included with the card`; total `Unlimited domestic airport lounge visits on 1 card` |
| 20 | Unlimited, `previous_months` 3, ₹50,000 needed, ₹42,000 spent from 1 Sep to 30 Nov and ₹20,000 in December | `0 domestic airport lounge visits on N: ₹42,000 spent in the previous 3 months, ₹50,000 needed` |
| 21 | As-of 2027-01-10, 2 a quarter, same gate; ₹50,000 on 1 Oct at 00:10 IST and ₹9,000 on 30 Sep at 23:50 IST | window 1 Oct to 31 Dec; `2 domestic airport lounge visits this quarter on N: unlocked by ₹50,000 spend in the previous 3 months` |
| 22 | The same with as-of 2027-02-01 | window 1 Nov to 31 Jan; `0 domestic airport lounge visits this quarter on N: ₹0 spent in the previous 3 months, ₹50,000 needed` |
| 23 | 8 a year, 2 a quarter; 3 used this year, 1 of them this quarter | binds; `1 domestic airport lounge visit this quarter on N: included with the card (3 of 8 used this year)`; `period_end` 2026-12-31 |
| 24 | The same, 2 used this quarter | `0 domestic airport lounge visits left this quarter on N: all 2 for this quarter used` |
| 25 | The same, 7 used this year, 1 of them this quarter (a tie) | does not bind; `1 domestic airport lounge visit this year on N: included with the card (7 of 8 used)` |
| 26 | 4 a card year from 15 Nov, 1 a quarter; one use on 20 Oct | the year has used 0, the quarter 1; `0 domestic airport lounge visits left this quarter on N: all 1 for this quarter used` |
| 27 | The same with no card start date | `needs_setup`, as fixture 16 |
| 28 | Golf: 4 a year in one series, 1 a month in another; a mark on the first, and a mark with no series | the first has 3 left, the second 1; the mark with no series counts nowhere |
| 29 | `spend_region` `foreign`, 5 points per ₹100: a rupee spend, a foreign one posted at ₹2,104.55, a foreign one with no rupees | only the second earns; `unconverted` 1 |
| 30 | Two `insurance_cover` rules with different descriptions, and one of them a second time | two entitlements of shape `info`, `{title} on N` |
| 31 | `airport_lounge`, 6 a year; a voucher SMS of type `domestic_airport_lounge` | 5 left |
| 32 | One card with 2 a quarter and one with unlimited | total `2 domestic airport lounge visits available, and unlimited on 1 card: 2 on N this quarter` |

## 5. Scraper

### 5.1 Finding the documents, without a model

| Source | How |
|---|---|
| A bank's lounge, golf and benefit documents | Links on the card's own page (discover, server-interfaces.md 4.4). The keywords gain: `golf`, `concierge`, `insurance`, `priority pass`, `airport`, `meet and greet`, `spa`, `movie`, `forex`, `mark-up`, `markup`, `privilege`. A link whose text or file name holds `lounge` or `golf` is taken before the others under `DISCOVER_MAX_SOURCES_PER_PRODUCT` |
| The same, from the sitemap | The walk of P47 also keeps addresses whose last path segment holds the word `lounge` or `golf`, as document sources and never as card candidates |
| A network's or aggregator's list | A link that leaves the bank's domains is kept only when its host is in `scraper/scraper/discover/operator_hosts.json` (host → operator: Visa, Mastercard and its `priceless.com`, RuPay, Diners, Amex, Priority Pass, DreamFolks). Tier 3. SBI Card's page links Visa's and Mastercard's PDFs this way |
| Priority Pass | **Only if the owner says yes to Q30;** nothing else needs it (package 6). Its public country page links one page an airport, and that one page a lounge (server-rendered HTML; `robots.txt` allows it, seen on 2026-12-25). A small parser reads code, name, terminal and "Airside - Domestic Departures" with **no model**. India only, weekly, about 45 airport pages within the usual host budget and delay. The heading and the location line are the quote |

Budgets, delays, back-off and `FETCH_OBEY_ROBOTS` (D100) apply unchanged. A site that refuses (rupay.co.in and Mastercard's file answer 403) is left alone. **When a list cannot be read,** or never was, the list stays: with the rooms it had when last read (a failed read ends nothing), or with none. Cards may link to it, the phone then shows the visits and the operator's own page (section 8), and `/lounges` shows the gap. Its rooms can still come from a bank's own document.

### 5.2 Reading a list

1. **What the model returns** for a listing: which of the document's lists it stands on, `name`, `place_text` (the city, airport or station **as printed**), `terminal`, `zone`, `kind`. No code, and no city of its own.
2. **Checked by code.** `name` and `place_text` are each literal on the cited page, near the quote; otherwise `citation_not_found`. The quote is one line of the page (as today), and a table cell often wraps: ICICI's list prints "* 080 VIP" and "Lounge" on two lines around the row's own. So a text is *literal near the quote* when it is in the quote, or when it splits between words into at most four pieces, in order, each on a line of its own within three non-blank lines of the quote, each a whole cell (between two or more spaces, ` | `, or the ends of the line). `normalise` of the citation check applies; footnote marks (`*`, `#`, `†`) at either end are not part of a name, and a word with no letter or digit (a dash) is skipped. Tried on ICICI's PDF of 2026-12-24: 54 of its 86 names stand whole in their row's line, 85 pass this rule, and the last one is held.
3. **Place.** `place_text` is looked up in `scraper/scraper/lounges/places.json` (`{code, kind, name, city, country, aliases, source}`), by `places.lookup(kind, text)`: equal to a city, name or alias, compared as `normalise_lounge_name` does. One hit gives `location_code` and `city`. None, or several (Goa has two airports) → the list's address cell or heading for the row, when the model gave it as `address_text` and it is literal, is searched for one place's name or alias. Still not one → held, `place_unknown`.
   - The table is a file in the scraper's image and not a database table, so a new spelling is one line, a deploy and a `requeue`. It holds every airport of India with scheduled flights and every station a list names. Codes: IATA's own code search for airports, Indian Railways' enquiry for stations, each row with the page it was checked on in `source`; reviewed by hand. The station codes GAPS.md calls unchecked (`BYNR`, `CHI`, `KHED`, `KRMI`, `THVM`, `UD`, `DWK`) are checked now or left out.
   - A test holds: no code twice for a kind; an alias shared by two places is on neither; every row of `db/seeds/lounges/lists/` finds its own code by its city, or is on a short list of exceptions in the test with the reason.
4. **Zone** only when the list says it, by column, heading or address line. A list headed "Domestic" with no zone per row does not make its rooms domestic. No zone → held (`incomplete_listing`, as today).
5. **Completeness,** by code: when at least 80% of the quotes of a list start with a whole number, the highest is compared with the listings read, held ones included; a difference is `stats.lounges.short_lists` and a gap on `/lounges`.
6. **A room that leaves its list:** when the list's document is read in full again (point 5 agrees, or the list has no numbers and at least 80% of its rooms are still there) and neither it nor another current document of the list names a room, its membership ends. Otherwise nothing ends and the list is a gap.
   - A membership with a fact: the fact's `effective_to` becomes that night (rejected instead when it began that night) and the ledger gets `withdrawn` with the new reason `left_list`. The row follows its fact, as today.
   - One the owner confirmed from a seed is not ended by itself (D70): `programme_lounges.missing_since` is set, and the owner decides on `/lounges`. It is cleared when the list names the room again.

### 5.3 New lists

Fact `lounge_programme` / `identity`, value `{issuer_id, operator, name, label}`: one for each list a document holds. `label` ("Set A") and `name` come from its heading, which is the quote; a document with one list and no label has `label` null. Id by code: `<issuer_id or operator>-lounges[-<label>]`, with `-2` on a collision.

- **Known or new.** It is a known list when issuer (or operator) and label are the same; or when the source is the same and both the document and the table have just one list for it. Otherwise a `candidate`.
- **It always waits for the owner,** like a card's identity (P37). Until then its listings and links are staged against it, publish leaves them `staging`, and nothing of it is in a pack or a snapshot. **Confirming a list** approves its identity and, with it, every listing of it that is staged and held for no reason of its own; held ones stay in Gaps. Rejecting it rejects them.

**The seed.** Ids that exist stay, so no link moves:

| List | Change |
|---|---|
| `axis-domestic-airport` | Becomes Set A (`label` `Set A`, 11 entries, 12 rooms). My Zone, whose link is live, is a Set A card. Rows for rooms of Set B only move to the new list with any decision they carry |
| `axis-domestic-airport-set-b` | New: Set B's 20 entries |
| `sbi-card-domestic-lounges` | Is Set A already; gets the label |
| `sbi-card-domestic-lounges-set-b` | New: 30 lounges, from SBI Card's page, which becomes a source |

A database that is already loaded gets this from a new seed file, as `0314` did for sources; seed files are applied once. The same file closes `ixa-t1-zesto-lounge`, whose code is wrong. No `card_programmes` row is seeded: links come from facts or the owner.

### 5.4 Linking cards

- **The join is code.** A list document that names cards under a list gives a `card_programme` fact for each: the model copies the printed card name, and code matches it to the issuer's `listed` cards by the name and alias rule of discover, step 5.
  - The network variants of one card (P45: same name, one product a network) are **all** meant, unless the printed line names a network; then only that one.
  - No card, or two different cards → held, `card_unknown`, with the printed name. A card that is a `candidate` waits until it is listed.
- **From the model:** which of the document's lists a card's line stands under, the zones it states, and a footnote's exceptions.
- **Exceptions.** `except` holds printed lounge names, resolved by code against the list. One that does not resolve to exactly one room holds the fact. A footnote that gives a card *another* room instead (Axis: Olympus, Primus and Horizon use an 080 lounge in place of the BLR one) is an `except` and is also reported in `unexpressed`, so the owner adds the room.
- **`rule_series`:** the card's published or staged lounge rule from the same line ("2 complimentary lounge access per quarter"), else its only rule of that type, else held, `rule_unknown`.
- **Zones silent.** For `domestic_airport_lounge`, `airport_lounge` and railway rules: `zones` null, every room of the list. For an `international_airport_lounge` rule: held, `zones_unknown`; whether such visits work inside India is exactly what differs between banks.
- **"As per the Visa lounge programme."** A rule's own quote that names a programme gives the link too, but only when it holds, as whole words, the full `name` of exactly one `listed` list, or of one alias in that list's `aliases` ("Priority Pass"). **A network's name alone** ("Visa", "visit Mastercard, RuPay & Visa", "network partners") **is never a match,** whatever network the card is on: a network runs several lists (Visa's PDF has two). It is held as `programme_ambiguous` with the printed words, and the owner picks the list, for several cards at once if they like.
- A link the owner made, or took back, is never overridden silently (D70): a later fact that differs opens `owner_review_disagrees`.

### 5.5 Benefits

- The prompt gets the types of section 4 with one line each. `known_rule_series`, D86 and the codes of D106 work as they do.
- **Every number** in `title`, `reward_description` and `note` must be in a cited quote (`stated_numbers`); otherwise `citation_not_found`.
- **`unexpressed`:** like `unmapped_categories`, a list of the document's own words, each literal in it, for conditions the rule cannot state (steps, carry-over, a count shared by two cards, visits tied to a trip, a limit per booking). A rule with one is held with `not_expressible: "…"`. The owner approves it as it is, or rejects it.
- **`period`.** "A month" and "a quarter" are calendar ones, unless the document says they run from the card's start or statement (then `unexpressed`, or `statement_cycle`). "4 a year" is ambiguous: `calendar_year` or `card_anniversary_year` when the same document says which; else the value holds `calendar_year` and the fact is held as `not_expressible: "year"`.
- **Conditions that have a place:** a waiver for new cards, or one count for cardholder and guest, goes to `note`. "No points on international spends" on an earning rule is `spend_region` `india`.
- **Reconcile.** `engine_value` and `same_benefit` read the new fields as 4.2 does (section 4). `quota_clash` holds for the lounge types only, counts `unlimited` as a quota, and adds the `airport_lounge` clash.

**Facts**, all in one place:

| Entity type / field | Entity id | Value |
|---|---|---|
| `lounge_programme` / `identity` | the list's id | `{issuer_id, operator, name, label}` |
| `lounge_listing` / `listing` | `<list>:<CODE>/<terminal>/<zone>:<name>` as today, built by code | `{name, place_text, location_code, city, terminal, zone, kind}`; code fills `location_code` and `city` |
| `card_programme` / `link` | `<product>:<list>:<rule_series>` | `{rule_series, zones, except}`; `zones` null and `except` `[]` when silent. Replaces the field `rule_series` |
| `benefit_rule` / `rule` | the series, as today | today's keys and the new ones of section 4, null when they do not apply; the snapshot leaves nulls of the new keys out |
| `card_product` / `forex_markup` | the product | `{rate_bp}` |

### 5.6 Tables

One migration, the next free number (after the pack's `0009`), in package 1. Replaced constraints need a `-- destructive-ok` line.

| Table | Change |
|---|---|
| `lounges` | `zone` also `both` |
| `lounge_programmes` | `issuer_id`, `label`, `aliases text[]`, `lifecycle` (`candidate`, `listed`, `rejected`; existing rows `listed`). `website` stays and is the finder |
| `programme_lounges` | `missing_since date` |
| `card_programmes` | `zones text[]`, `except_lounges text[]`. **`card_programmes_no_overlap` also takes `rule_series`:** today a card can have one link a list, so its domestic and international visits could not both use one |
| `extracted_facts` | Existing `card_programme` / `rule_series` facts become `link` facts: new entity id, field and value |
| `change_ledger` | Reason `left_list`, allowed with `withdrawn` |

Matching (server-interfaces.md 4.4, lounges) is unchanged but for one thing: `both` against `domestic` or `international` is a possible match and always goes to review, where today two different zones are never compared.

## 6. Review page: `/lounges`

One page in place of `/seeded`; its actions, undo, "asking first" and ledger rows (P48, D70) carry over. Three blocks:

1. **Lists.** Each list: operator, number of lounges (confirmed, waiting, from a document), number of cards, source and the day it was last read. A waiting list is confirmed or rejected there (5.3), and its rooms open below it, each with its place, its quote and these actions: *Confirm*, *Reject*, *Rename* (the old name stays as an alias), *Same room as…* (its lists and aliases move to the older room, exceptions that name it follow, and it becomes `closed`).
2. **Cards and lists.** By bank, each card with a lounge rule: the rule in words ("2 a quarter after ₹50,000 last quarter"), its list, zones, exceptions, **the number of lounges that gives**, and the quote or "set by you". The form sets list, zones and exceptions. Several cards of a bank can be given one list at once.
3. **Gaps**, each a count with its rows: a lounge rule with no list (with the programme's printed name when 5.4 held one); a list some card uses with no lounges; a link whose rule is not published; a list no card uses; a short list (5.2); a room its list no longer names (`missing_since`); a place or printed card name not recognised; a list whose document has not been readable for 30 days.

**A wrong mapping is seen** by its number of lounges, its quote beside the list's name, and the gaps; **and taken back** also when a document gave it. Today a row with a fact takes no decision, so an automatically published link could not be undone. From now on:

- *Not right*, on a link or a room, sets `owner_decision = 'rejected'` on the row, fact or not. The row is then in no snapshot and no pack. The same statement read again changes nothing; a different one opens `owner_review_disagrees`.
- Setting a link by hand where a document gave one takes the row over: its values are the owner's, `fact_id` is cleared, `confirmed`. It is cited by its rule's citations (D70).
- *Undo* clears the decision, or restores what the ledger row says was there before (P48). For *Same room as* it moves back exactly the rows its ledger entry lists.
- Every action writes its ledger row and reaches phones with the next pack: rooms and lists with `make pack` or the nightly run, links with the nightly run, since they are in the catalog.

`GET /` counts lists, rooms and links waiting. `/banks` links each bank to its part of block 2.

## 7. Spending abroad (answers Q27, P60)

- **Region.** With `spend_region` `foreign`, a spend or refund counts only when its event is `international`; with `india`, only when it is not. That property comes with the app's foreign-currency work (D107; phone-data-model.md 8.8): the amount is foreign, or the message calls the transaction international. The amount is the event's rupee amount, estimated by the phone until the bank posts it, and one not in rupees yet counts 0 (section 4, engine 9).
- An SMS that shows a foreign purchase only in rupees and does not say "international" cannot be recognised, so a foreign rule's figure is always "About".
- Extract sets it when the cited text says so, so the reconcile rule that tells such pairs apart by the words in their title also compares the field.
- **Markup** is a cost and not a benefit, so it is no rule: fact `card_product` / `forex_markup`, value `{rate_bp}` (0 to 1000, without tax), published as optional `product.forex_markup_bp` with its citation among the product's. The phone adds it to its estimate of a payment in another currency (D113, phone-data-model.md 8.8), and 3.5% where a card has none; it changes no other figure.

## 8. Phone

**Types.** `core-model`: `LoungeDirectory` (the part), the new fields of section 4, and `BenefitUsageLogged.rule_series` (nullable; stored manual entries decode unchanged).

**Which lounges a card opens** (`CardLounges` in `core-benefits`, pure, the only place that joins; the UI's own `LoungeAccess` stays a row type): the card's links in force today → their list → rooms with that list in `access`, of the rule's kind, minus `except`, that match `zones`. The count beside a room is the entitlement of the link's `rule_series`; with several, unlimited first, then the most left, then the lower series. A link of a `lounge_guest_visit` rule opens no room by itself.

| Room | Link's rule and zones | Opens, with the count of |
|---|---|---|
| Domestic list, room in the international terminal | domestic, none | yes, the domestic rule |
| Room zone `both` | international, `[international]` | yes, the international rule |
| Any room in India | international, `[abroad]` | no |
| Railway room on a list with both kinds | domestic, none | no |

**Visits used.**

1. **The user marks them,** as today, for any benefit with a `quota` (not an unlimited one: there is nothing to count down). It stores the rule series and the India date, today by default. The snackbar has "Undo", and the benefit's details list this period's marks, each with "Remove"; both delete the entry.
   - **Marks are the user's own data, not derived.** They live in `manual_entries`, encrypted on the phone, and are never sent. A re-parse, a new pack or a rebuild from the messages puts them back into `events` from there; a card that is merged takes its marks along; clearing the app's data deletes them.
2. **A voucher message** counts as one use (D24, unchanged).
3. **The entry charge is only a hint.** Banks take ₹1, ₹2 or ₹25 at the lounge desk (ICICI's and Axis's terms). It is never counted by itself: the shop name may be a company's, a bank may send no message for so small an amount, and a voided or refunded entry looks alike. When a card with a lounge quota has such a spend, of exactly 100, 200 or 2,500 paise, whose merchant name has the word "lounge" or all the telling words of the name of a room that card opens, the app asks once whether to mark a visit. *Telling words:* the name's words after `normalise_lounge_name`, without `lounge`, `the`, `at`, `by`, `and`, `of`, `airport`, `terminal`, `domestic`, `international`, `executive`, `premium`; a room with fewer than two never matches this way. Each is looked for as a whole word. Not asked for a benefit that is unlimited, locked or used up, when a visit on that card and day is already marked, or after 14 days. "No" is stored in a small table of the user's data, `visit_answers`, by the message's id, which a re-parse keeps; "yes" is an ordinary mark of the charge's date. No notification.

**When the part changes:** nothing is re-parsed; screens read the new one.

**Fallback:** a link whose list has no lounges, or is missing, is a card with visits and no list. It says so (ui-design.md) and never disappears.

## 9. Removed when this is built

| Where | Goes |
|---|---|
| catalog.schema.json, Kotlin `CatalogSnapshot` | the collections and `datasets` of section 4 |
| `publish/snapshot.py` | building lounges and programmes; it moves to the pack's collector |
| extract | `location_code` and `city` from the model |
| Review | `/seeded` |
| App | `benefitTypeFor`, the zone-to-type lookup in `ui/benefits/BenefitsState.kt` |

**Fixtures to regenerate** (they are signed, so not touched here): `fixtures/pack/parts/lounges.json` is new, from the 4 lounges and 4 programmes of `fixtures/catalog/sample-snapshot.json`; `parts/catalog.json` and the sample snapshot lose them; then `pack.json`, `pack.tampered.json`, `data-pack/example-manifest.json` and the README's list. `manifest.schema.json`: `lounges` joins the `name` enum and `minItems` becomes 8. `fixtures/benefits/` gains vectors 19 to 32 of section 4.

Package 1 regenerates them **once**, with a script it commits (`scraper/tests/pack/make_golden.py`; the test key is public), and no other package touches them: a test that needs a variant makes it itself. Added to the golden README's reading list: 4 lounges, 4 programmes, and one card link found in the part.

**First bundle.** `data/pack/catalog.json` is production's catalog in the old shape and would no longer validate. Package 1 takes the removed collections out of it with a script, and writes `lounges.json` with the lists its card links name (one today) and no lounges, places or documents: with four empty arrays the link would break the rule across parts. `make pack-refresh` fills both from production before the release.

## 10. Out of scope

- **Golf courses.** Not the same shape: no code, no terminal, booked through a helpline, lists that differ by card and weekday. The benefit is carried, and its citation links the bank's page.
- **Lounges outside India** (decisions.md Q29). A link with `abroad` shows the list's own finder.
- Opening hours, facilities, crowding, guest prices.
- Quotas in steps, and quotas shared between cards. Held, section 5.5.

## 11. Work packages

They start when the data pack (its scraper, API and app parts), the merchant codes and the foreign-currency work are merged: all three change files named here. **1 goes first, alone, and before the freeze.** 2, 3, 4 and 5 then run side by side. 6 is optional. Each file has one owner; a package that needs a change in another's file asks for it.

| # | Package | Owns | Gives the others |
|---|---|---|---|
| 1 | **Shapes** | `catalog.schema.json`, `data-pack/*.schema.json` and their copies in `publish/` and `pack/schemas/`; `example-manifest.json`; `fixtures/pack`, `fixtures/catalog`, `fixtures/benefits`; `tools/spec-check`; the migration; `scraper/scraper/pack/`, `publish/snapshot.py`, `publish/validate.py`, `publish/changelog.py`; `data/pack/{lounges,catalog,manifest}.json`; `api/internal/pack` tests; `core-model`, and the app's part reader under `net` | Everything typed: tables, schemas, Kotlin types, the vectors. Today's behaviour stays: the app reads lounges from the new part, and the engine ignores the new fields. It also makes the smallest changes in the others' files that the new tables and fact shapes force, `tests/e2e` included, so that `main` stays green; from then on the owners below hold them |
| 2 | **Scraper: reading** | `extract/`, `reconcile/`, `publish/facts.py`, and their tests | The facts of the table in 5.5 |
| 3 | **Scraper: finding, places, merging** | `discover/`, `fetch/sitemaps.py`, `lounges/` with `places.json`, `db/seeds/lounges/` and its generated SQL, `db/seeds/build.py`, GAPS.md | `places.lookup(kind: str, text: str) -> list[Place]` (one item is a hit), agreed here so that 2 can start with a stub |
| 4 | **Review page** | `api/internal/review/` | |
| 5 | **App** (Opus) | `core-benefits`, `core-domain`, `data`, `ui`. Engine and `CardLounges` first, then the screens | |
| 6 | **Priority Pass** (only on a yes to Q30, after 3) | a new `lounges/priority_pass.py`, its source rows and tests | Nothing depends on it |

`docs/`: each package moves its own part of this file into the spec that owns it; the last one deletes the file.

**Done when**

1. The golden pack verifies in Go, Python and Kotlin with eight parts; each check of section 3 has a bad part that is refused by whom section 3 says; the same tables give the same bytes twice; an unconfirmed seeded row and a `candidate` list are in no part; a link to a list rejected after the snapshot still makes a pack, with the list and no rooms; one card with a domestic and an international link to one list passes database, schema and reader; the converted bundle passes `pack-bundle --check`; vectors 19 to 32 are checked by an independent small implementation, as the first 18 were, and wait for package 5 in the app's conformance test; `make test` and the end-to-end run pass.
2. A synthetic document with two sets gives two lists, and each card its own; a name wrapped over two lines is found and an invented one refused; an invented place or card is refused; "Goa" alone is held; a card on two networks gets a link for each, and a line that names one network only that one; "refer to Visa" gives no link; an international rule with silent zones is held; a footnote gives `except`. One synthetic document for each row of "Can it say this?"; steps are held as `not_expressible`; a number that is not in a quote is refused; "No golf benefit" makes no rule; `forex_markup` publishes on the product.
3. "Allahabad" gives `IXD`; the table's tests of 5.2 pass; an off-domain link to an unknown host is dropped; a full re-read that lacks a room ends it with a `left_list` row, a shortened one ends nothing, and one the owner confirmed only gets `missing_since`; a list confirmed tonight has its listings in tonight's pack; the seeds load twice without a change, and over a database seeded before them give Set A and Set B with My Zone's link intact.
4. Each gap of section 6 appears for a seeded database that has it and goes when fixed; the number of lounges equals what the pack gives for that card; *Not right* on a fact-backed link takes it out of the next snapshot, and *Undo* brings it back; *Same room as* and its undo restore every row; setting one list for several cards asks first above 5; the old D70 tests pass on the new routes.
5. All 32 vectors pass character for character; the table of section 8 holds; a room in an international terminal on a domestic list shows the domestic count; mark, undo and remove restore the figure, and a re-parse keeps the marks and the "No"; the hint never changes a count; the texts of ui-design.md, word for word; screenshots at 360dp, font scale 1.3 and 2, both themes.
6. A saved country, airport and lounge page give rooms with no model call; a page of another shape gives none and an error in `stats`.

Then, by the owner: confirm the lists, give the cards without one a list on `/lounges`, and requeue the banks' lounge and benefit documents (one model call or more each).
