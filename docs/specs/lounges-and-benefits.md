# Lounges and premium benefits

Last updated: 2026-12-25

> **Built in part (D108, P55 to P60, P70, P82 to P84, P86).** Work packages 1, 2 and 5 (section 11), and parts of 3 and 4. Package 1: the shapes in the schemas, the checks on both sides, spec-check, the tables, the fixtures, and the part `lounges` end to end. Package 2: extract, reconcile and publish read every kind of benefit, the lists, their rooms and the card links ([server-interfaces.md](server-interfaces.md) 4.4). Package 5: the app counts every kind of benefit and shows them, with the lounge finder ([catalog-schema.md](catalog-schema.md) section 4, [phone-data-model.md](phone-data-model.md) 8.4, [ui-design.md](ui-design.md)). Package 3: only the lists that banks publish themselves, seeded (`0316`). Package 4: the review page `/lounges`, but for the two things section 6 names. **Not built:** the rest of 3, package 6, and the hint of section 8. Each builder folds its part into the spec that owns it and deletes it here.

What the app must be able to say: how many lounge visits each card gives now, domestic and international apart, and what spending unlocked them; which lounges a card opens; and what else the card gives (golf, concierge, insurance and so on).

Owners of the shapes: the part `lounges` is [data-pack/lounges.schema.json](data-pack/lounges.schema.json); benefit rules and card links stay in the `catalog` part ([catalog-schema.md](catalog-schema.md)).

## 1. Rules

1. **Nothing is guessed.** A lounge, a list, a card link and a benefit each come from a literal quote, or from the owner. "It is a Visa card, so Visa's list applies" is never inferred.
2. **The model reads, code decides.** Ids, place codes, matching and joining are code. A name or place the model returns counts only if it is literally in the document.
3. **What cannot be stated exactly is held for the owner,** never rounded to something the engine can compute.
4. **Owner first (D70, D11).** Seeded rows, new lists with all their rooms and links, and tier 2 and 3 facts wait for the owner. A tier 1 listing of a *seeded* list, and a tier 1 card link to one, publish by themselves, as every tier 1 fact does, until the owner says a found list is that one (section 6); the owner can take either back.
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

**Content**, assembled by `scraper pack` from the tables, as of today's India date (`pack/lounges.py`):

| Array | Rows |
|---|---|
| `lounges` | `status = 'active'` with at least one access entry. One whose code is not in `places.json` (5.2), or whose city is not one of that place's names, is left out and logged (`pack.lounge_left_out`) |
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
| Two rows prove to be one room | The one the owner picks stays, the other becomes `closed` and points to it (section 6, "Same room as") |

- **Size:** the 143 seeded lounges with 757 entries, 72 places, 25 lists and 21 documents, all confirmed, are 105,375 bytes and 10,243 compressed (measured with the collector, 2026-12-25). 1 MiB leaves room for about ten times that.

**Checks.** *Writer and reader* refuse a part with: a shape the schema refuses; an array out of the schema's order (compared as text), so also a lounge id, a place (kind and code), a programme id, a document id, or a programme within one `access` that occurs twice; a place, programme or document that is named and not there; a place or document that nothing names; a `read_on` that is no day. *The writer alone* also refuses bytes that are not canonical, and a programme that neither an access entry nor a card link names (a rule across parts). `mutations.json` has a case for each that both check.

**Across parts** (rule 3 of data-pack.md section 2): every list a card link names is in `programmes`. The collector above makes a miss impossible, so the writer's check only guards against a bug. The phone does not check it; a link whose list is missing opens nothing and reads like one with no lounges (section 8). A lounge id in a link's `except` that is not in the part is no error: the room has closed.

**Why the links are not in this part:** a link names a rule series and is cited from the bank's document, so it must change, and roll back, together with the rule.

**Snapshot side.** Lounge ledger rows no longer cause a new snapshot, and the changelog has no `lounge` or `lounge_programme` entries. The snapshot stage still stamps those rows with the newest snapshot version at its end, so the lounges stage can tell what it has handled. The snapshot stage leaves out a card link whose list is not `listed`, as it leaves out one whose rule is not published. A bad list is undone on the review page, not by `scraper rollback`. A rollback to a snapshot from before this change is refused, because its shape no longer validates.

## 4. Changes to the `catalog` part

**Built** (package 1): the shapes are in `catalog.schema.json` and [catalog-schema.md](catalog-schema.md): the card link with `zones` and `except` (section 2), the closed list of benefit types, `unlimited`, `quota_limit`, `spend_gate.months`, `spend_region`, `note`, a `period` that may be `null` (section 3), the cross-reference rules 2, 4, 9 and 11, and a card's `forex_markup_bp`. The engine is catalog-schema.md section 4, with the vectors 19 to 32 in [fixtures/benefits/](fixtures/benefits/).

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

## 5. Scraper

### 5.1 Finding the documents, without a model

| Source | How |
|---|---|
| A bank's lounge, golf and benefit documents | Links on the card's own page (discover, server-interfaces.md 4.4). The keywords gain: `golf`, `concierge`, `insurance`, `priority pass`, `airport`, `meet and greet`, `spa`, `movie`, `forex`, `mark-up`, `markup`, `privilege`. A link whose text or file name holds `lounge` or `golf` is taken before the others under `DISCOVER_MAX_SOURCES_PER_PRODUCT` |
| The same, from the sitemap | The walk of P47 also keeps addresses whose last path segment holds the word `lounge` or `golf`, as document sources and never as card candidates |
| A network's or aggregator's list | A link that leaves the bank's domains is kept only when its host is in `scraper/scraper/discover/operator_hosts.json` (host → operator: Visa, Mastercard and its `priceless.com`, RuPay, Diners, Amex, Priority Pass, DreamFolks). Tier 3. SBI Card's page links Visa's and Mastercard's PDFs this way |
| Priority Pass | **Not read:** the owner said "skip" (Q30, 2026-12-25), and nothing else needs it (package 6). What it would take: its public country page links one page an airport, and that one page a lounge (server-rendered HTML; `robots.txt` allows it, seen on 2026-12-25). A small parser reads code, name, terminal and "Airside - Domestic Departures" with **no model**. India only, weekly, about 45 airport pages within the usual host budget and delay. The heading and the location line are the quote |

Budgets, delays, back-off and `FETCH_OBEY_ROBOTS` (D100) apply unchanged. A site that refuses (rupay.co.in and Mastercard's file answer 403) is left alone. **When a list cannot be read,** or never was, the list stays: with the rooms it had when last read (a failed read ends nothing), or with none. Cards may link to it, the phone then shows the visits and the operator's own page (section 8), and `/lounges` shows the gap. Its rooms can still come from a bank's own document.

### 5.2 Reading a list

1. **Built** (server-interfaces.md 4.4, "Lounge lists"): what the model returns, the check that name and place stand near the quote, the place by `places.lookup`, held as `place_unknown` when it is not exactly one. The rule for wrapped names, tried on ICICI's PDF of 2026-12-24: 54 of its 86 names stand whole in their row's line, 85 pass, and the last one is held.
2. **The table of places**, `scraper/scraper/lounges/places.json` (built, for the 72 airports and stations of the seeded lounges).
   - The table is a file in the scraper's image and not a database table, so a new spelling is one line, a deploy and a `requeue`. It holds every airport of India with scheduled flights and every station a list names. Codes: IATA's own code search for airports, Indian Railways' enquiry for stations, each row with the page it was checked on in `source`; reviewed by hand. The station codes GAPS.md calls unchecked (`BYNR`, `CHI`, `KHED`, `KRMI`, `THVM`, `UD`, `DWK`) are checked now or left out.
   - A test holds: no code twice for a kind; an alias shared by two places is on neither; every row of `db/seeds/lounges/lists/` finds its own code by its city, or is on a short list of exceptions in the test with the reason.
3. **Zone** only when the list says it, by column, heading or address line. A list headed "Domestic" with no zone per row does not make its rooms domestic. No zone → held (`incomplete_listing`, as today).
4. **Completeness,** by code: when at least 80% of the quotes of a list start with a whole number, the highest is compared with the listings read, held ones included; a difference is a gap on `/lounges` (built there, section 6; `stats.lounges.short_lists` is not).
5. **A room that leaves its list:** when the list's document is read in full again (point 4 agrees, or the list has no numbers and at least 80% of its rooms are still there) and neither it nor another current document of the list names a room, its membership ends. Otherwise nothing ends and the list is a gap.
   - A membership with a fact: the fact's `effective_to` becomes that night (rejected instead when it began that night) and the ledger gets `withdrawn` with the new reason `left_list`. The row follows its fact, as today.
   - One the owner confirmed from a seed is not ended by itself (D70): `programme_lounges.missing_since` is set, and the owner decides on `/lounges`. It is cleared when the list names the room again.

### 5.3 New lists

**Built** (server-interfaces.md 4.4): the `identity` fact, the `candidate` row, known or new, and that everything of a list waits for the owner. What the owner does with it: section 6. Rejecting it sets `lifecycle` `rejected`, and publish rejects what was read of it.

**The seed** (built, `0316_lounge_lists.sql`): 13 new lists and the lounges of `mastercard-india-lounges`, with `issuer_id` and `label` on the older ones; Axis's union is split into Set A (12 rooms, the id that exists) and Set B, and a row that moves keeps its decision; `ixa-t1-zesto-lounge`, whose code is wrong, is closed. What was read and where: [db/seeds/lounges/README.md](../../db/seeds/lounges/README.md). No `card_programmes` row is seeded: links come from facts or the owner.

### 5.4 Linking cards

**Built** (server-interfaces.md 4.4): the join by code, one link a network, exceptions, zones, and the list a rule's own words name. Two things to know:

- A footnote's `except` resolves only against rooms the list already has in the database. The first reading of a new list therefore holds such a link (`lounge_unknown`); a `requeue` after the rooms are in settles it.
- A footnote that gives a card *another* room instead (Axis: Olympus, Primus and Horizon use an 080 lounge in place of the BLR one) is an `except`, and the owner adds the room.
- A link the owner made, or took back, is never overridden silently (D70): a later fact that differs opens `owner_review_disagrees`.

### 5.5 Benefits

**Built** (server-interfaces.md 4.4): the 22 kinds and their keys, every number in a cited quote, `unexpressed` and `not_expressible`, the facts and their values, and how reconcile compares them.

### 5.6 Tables

Built: migration `0013_lounge_lists.sql` ([server-interfaces.md](server-interfaces.md) section 6). The seed writes `issuer_id` and `label`; extract writes them and `lifecycle` for a new list. Nothing writes `missing_since` or `left_list` yet; the review page writes `aliases` when a list is renamed, and `same_as` of both tables (migration `0014_same_lounge.sql`). `zones` and `except_lounges` are written when a fact has them, or when the owner sets them on `/lounges`.

## 6. Review page: `/lounges`

**Built** (P83, P86): [server-interfaces.md](server-interfaces.md) section 3.5, **Lounges**. **Not built:** taking over by hand a link that a document gave (reject it with *Not right* first, then nothing stands in for it: a second link of the same rule to the same list is refused), and the owner setting a place the table does not know.

1. **Lists.** Each list: publisher, number of lounges (confirmed, waiting, from a document), number of cards, source and the day it was last read. **A list the nightly run found** stands above the others with its bank, the document it is printed in, the printed heading and label, its rooms by zone and place with each row's quoted line, and the cards the document links to it. The owner answers:
   - *Confirm the list and its N lounges*, *Confirm the list only*, or *Reject the list*. **A yes to a list is no yes to its rooms or cards:** each of them publishes only with its own yes, also when tier 1 states it, tonight or on any later night. This holds for every list a run found and for a list that a found one is said to be.
   - *Same list as…*: the found list is one that exists. What was read of it (waiting, confirmed or refused) moves there with the owner's answers; a room or link the other list already has is not shown twice, and its earlier decision stands. The found row stays, `rejected` with `same_as`, and keeps its printed name and label: the next reading finds it by them and files under the other list.
   - *Rename*: the name shown and sent to phones. The old name becomes an alias, so the document's heading still finds the list; the printed label never changes.
2. **A room on a list.** *Confirm*; *Reject*, called *Not right* where a document gave the row, with a note; and *Correct…*:
   - *Same room as…*: the room picked stays, the other becomes `closed` with `same_as`. Its aliases, its places on lists and the exceptions that name it follow. Where both stood on one list the row of the room that stays is kept: confirmed by either is confirmed; its own decision stands otherwise. Rooms at another airport or station, terminal or zone need a second yes on a page that says what differs. For a row not published yet it says which known room the line means (a `manual` alias), and confirms it; the line must stand in the document. *Same list as* takes that name along, and *Not right* or *Undo* takes it back.
   - *Rename*: the name shown. The name it is matched by does not change.
3. **Cards and lists.** By bank, each card with a lounge rule: the rule in words ("2 a quarter after ₹50,000 last quarter"), its list, zones, exceptions, **the number of lounges that gives**, and the quote or "set by you". The form sets list, zones and exceptions. Several cards of a bank can be given one list at once.
4. **Gaps**, each a count with its rows: a lounge rule with no list; a list some card uses with no lounges; a link whose rule is not published; a list no card uses; a room its list no longer names (`missing_since`); **a short list**: at least 80% of the lines read of a list in one document start with a whole number, and numbers from 1 to the highest are missing (unless another list of that document has them and the two share no number, so are numbered together); at least 5 lines; **a name not recognised**: a place, card, benefit, list or excepted room as printed; **a document not readable for 30 days**: the last try failed and the last good reading is older.

**A wrong mapping is seen** by its number of lounges, its quote beside the list's name, and the gaps; **and taken back** also when a document gave it:

- *Not right*, on a link or a room, sets `owner_decision = 'rejected'` on the row, fact or not; on one not published yet it rejects the fact. The row is then in no snapshot and no pack. The same line read again changes nothing (reconcile: `refused_before`, or `unchanged`); case, spaces and a lounge's line number are not words. Other words wait for the owner again, or open `owner_review_disagrees` where a row exists, also when they name the same room.
- *Undo* clears the decision, or restores what the ledger row says was there before (P48). For *Same room as* and *Same list as* it moves back exactly the rows its ledger entry lists. A yes to a list, room or link that a run has published cannot be undone, only refused (*Not right*); nor can *Same list as* once a run has used it.
- Every action writes its ledger row. Decisions on found lists, rooms and links are carried out by the next nightly run; those on existing rows reach phones with the next pack (`make pack`), links with the nightly run, since they are in the catalog.

`GET /` counts the rooms waiting and, beside them, the links and lists that wait; each bank on `/banks` with a lounge rule leads to its part of block 3.

## 7. Spending abroad (answers Q27, P60)

- **Region.** How the phone counts by `spend_region` is catalog-schema.md 4.4.
- Extract sets it when the cited text says so, so the reconcile rule that tells such pairs apart by the words in their title also compares the field.
- **Markup** is a cost and not a benefit, so it is no rule: fact `card_product` / `forex_markup`, value `{rate_bp}` (0 to 1000, without tax), published as optional `product.forex_markup_bp` with its citation among the product's. The phone adds it to its estimate of a payment in another currency (D113, phone-data-model.md 8.8), and 3.5% where a card has none; it changes no other figure.

## 8. Phone

Which rooms a card opens and how uses are marked: [phone-data-model.md](phone-data-model.md) 8.4. The screens: [ui-design.md](ui-design.md). Left to build:

**The entry charge is only a hint.** Banks take ₹1, ₹2 or ₹25 at the lounge desk (ICICI's and Axis's terms). It is never counted by itself: the shop name may be a company's, a bank may send no message for so small an amount, and a voided or refunded entry looks alike. When a card with a lounge quota has such a spend, of exactly 100, 200 or 2,500 paise, whose merchant name has the word "lounge" or all the telling words of the name of a room that card opens, the app asks once whether to mark a visit. *Telling words:* the name's words after `normalise_lounge_name`, without `lounge`, `the`, `at`, `by`, `and`, `of`, `airport`, `terminal`, `domestic`, `international`, `executive`, `premium`; a room with fewer than two never matches this way. Each is looked for as a whole word. Not asked for a benefit that is unlimited, locked or used up, when a visit on that card and day is already marked, or after 14 days. "No" is stored in a small table of the user's data, `visit_answers`, by the message's id, which a re-parse keeps; "yes" is an ordinary mark of the charge's date. On screen it is at most one quiet row, on Benefits and that card's page: "Aurora ··4401 was charged ₹2 at a lounge on 17 Dec.", "Mark a visit used", "No". Either answer ends it. No notification.

## 9. Removed when this is built

| Where | Goes |
|---|---|
| catalog.schema.json, Kotlin `CatalogSnapshot` | the collections and `datasets` of section 4 |
| `publish/snapshot.py` | building lounges and programmes; it moves to the pack's collector |
| extract | `location_code` and `city` from the model |

Gone: the first two rows (package 1), and the review page's `/seeded`, replaced by `/lounges` (P83).

**Fixtures.** `scraper/tests/pack/make_golden.py` writes the signed ones (the test key is public), and a test runs it. No other package touches them: a test that needs a variant makes it itself.

**First bundle.** `lounges.json` holds the lists that the committed catalog's card links name (one) and no lounges, places or documents: with four empty arrays the link would break the rule across parts. `make pack-refresh` fills both from production before the release.

## 10. Out of scope

- **Golf courses.** Not the same shape: no code, no terminal, booked through a helpline, lists that differ by card and weekday. The benefit is carried, and its citation links the bank's page.
- **Lounges outside India** (decisions.md Q29). A link with `abroad` shows the list's own finder.
- Opening hours, facilities, crowding, guest prices.
- Quotas in steps, and quotas shared between cards. Held, section 5.5.

## 11. Work packages

They start when the data pack (its scraper, API and app parts), the merchant codes and the foreign-currency work are merged: all three change files named here. **1 goes first, alone, and before the freeze.** 2, 3, 4 and 5 then run side by side. 6 is optional. Each file has one owner; a package that needs a change in another's file asks for it.

| # | Package | Owns | Gives the others |
|---|---|---|---|
| 1 (built) | **Shapes** | `catalog.schema.json`, `data-pack/*.schema.json` and their copies in `publish/` and `pack/schemas/`; `example-manifest.json`; `fixtures/pack`, `fixtures/catalog`, `fixtures/benefits`; `tools/spec-check`; the migration; `scraper/scraper/pack/`, `publish/snapshot.py`, `publish/validate.py`, `publish/changelog.py`; `data/pack/{lounges,catalog,manifest}.json`; `api/internal/pack` tests; `core-model`, and the app's part reader under `net` | Everything typed: tables, schemas, Kotlin types, the vectors. Today's behaviour stays: the app reads lounges from the new part. It also makes the smallest changes in the others' files that the new tables and fact shapes force, `tests/e2e` included, so that `main` stays green; from then on the owners below hold them |
| 2 (built) | **Scraper: reading** | `extract/`, `reconcile/`, `publish/facts.py`, and their tests | The facts of server-interfaces.md 4.4 |
| 3 | **Scraper: finding, places, merging** | `discover/`, `fetch/sitemaps.py`, `lounges/` with `places.json`, `db/seeds/lounges/` and its generated SQL, `db/seeds/build.py`, GAPS.md | `places.lookup(kind: str, text: str) -> list[Place]` (one item is a hit), agreed here so that 2 can start with a stub |
| 4 (built, but for section 6) | **Review page** | `api/internal/review/` | |
| 5 (built) | **App** (Opus) | `core-benefits`, `core-domain`, `data`, `ui`. Engine and `CardLounges` first, then the screens | |
| 6 | **Priority Pass** (not built: the owner said "skip", Q30) | a new `lounges/priority_pass.py`, its source rows and tests | Nothing depends on it |

`docs/`: each package moves its own part of this file into the spec that owns it; the last one deletes the file.

**Done when**

1. The golden pack verifies in Go, Python and Kotlin with nine parts; each check of section 3 has a bad part that is refused by whom section 3 says; the same tables give the same bytes twice; an unconfirmed seeded row and a `candidate` list are in no part; a link to a list rejected after the snapshot still makes a pack, with the list and no rooms; one card with a domestic and an international link to one list passes database, schema and reader; the converted bundle passes `pack-bundle --check`; vectors 19 to 32 are checked by an independent small implementation, as the first 18 were; `make test` and the end-to-end run pass.
2. A synthetic document with two sets gives two lists, and each card its own; a name wrapped over two lines is found and an invented one refused; an invented place or card is refused; "Goa" alone is held; a card on two networks gets a link for each, and a line that names one network only that one; "refer to Visa" gives no link; an international rule with silent zones is held; a footnote gives `except`. One synthetic document for each row of "Can it say this?"; steps are held as `not_expressible`; a number that is not in a quote is refused; "No golf benefit" makes no rule; `forex_markup` publishes on the product.
3. "Allahabad" gives `IXD`; the table's tests of 5.2 pass; an off-domain link to an unknown host is dropped; a full re-read that lacks a room ends it with a `left_list` row, a shortened one ends nothing, and one the owner confirmed only gets `missing_since`; a list confirmed tonight has its listings in tonight's pack; the seeds load twice without a change, and over a database seeded before them give Set A and Set B with My Zone's link intact.
4. Each gap of section 6 appears for a seeded database that has it and goes when fixed; the number of lounges equals what the pack gives for that card; *Not right* on a fact-backed link takes it out of the next snapshot, and *Undo* brings it back; *Same room as* and its undo restore every row; setting one list for several cards asks first above 5; the old D70 tests pass on the new routes.
5. All 32 vectors pass character for character; the table of section 8 holds; a room in an international terminal on a domestic list shows the domestic count; mark, undo and remove restore the figure, and a re-parse keeps the marks and the "No"; the hint never changes a count; the texts of ui-design.md, word for word; screenshots at 360dp, font scale 1.3 and 2, both themes.
6. A saved country, airport and lounge page give rooms with no model call; a page of another shape gives none and an error in `stats`.

Then, by the owner: confirm the lists, give the cards without one a list on `/lounges`, and requeue the banks' lounge and benefit documents (one model call or more each).
