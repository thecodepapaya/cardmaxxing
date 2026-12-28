# sender-headers

Last updated: 2026-12-25

Derives what the project takes from the access providers' list of SMS headers ([source/README.md](source/README.md)). Decisions: decisions.md D102, D104, D105. Rules and the file format: phone-data-model.md 8.5; the data pack's two sender parts: data-pack.md 2.

```sh
python3 tools/sender-headers/gen.py --download           # fetch the list (76 MB) and rewrite the derived files
python3 tools/sender-headers/gen.py                      # rewrite them from the list already here
python3 tools/sender-headers/gen.py --as-on 2027-01-01   # a list fetched by hand: say its date once
python3 tools/sender-headers/gen.py --source PATH        # a list somewhere else
python3 tools/sender-headers/gen.py --banks              # rewrite data/pack/bank_senders.json; needs no list
python3 tools/sender-headers/gen.py --check              # fail when a derived file is stale
python3 tools/sender-headers/gen.py --stats              # the counts, nothing written
python3 -m unittest discover -s tools/sender-headers     # the script's tests
```

**The list is never committed.** It is 76 MB and names every registered business, sole traders under their own names among them. Its place is `source/header-list.pdf`, which git ignores. Only the derived files are checked in, and none holds a name that is not an issuer's.

Reading the list and deriving from it is `scraper/scraper/headers/lists.py`, with the class rules beside it. `gen.py` imports it, and so does the scraper's `headers` stage, which does the same with the newest list every night (D111; server-interfaces.md 4.4). **Production needs no run of this script;** it makes the seed's `issuer_headers.json`. It also writes the two pack parts, but the bundle takes those from the server's signed pack (`scraper pack-refresh`), which is made from a newer list. Both use the Python standard library only. `tools/spec-check` runs `--check`, and so does the Seeds job in CI. Without the list `--check` checks the derived files against each other (all readable; no header of an issuer, from `issuer_headers.json`, the seeds, `bank_senders.json` or the bundled catalog, in the header-class file, whatever lists they are of; and `bank_senders.json` byte for byte what `issuer_headers.json` gives), says so and passes. Only the byte comparisons are left out, and only for a pack part whose list date is not that of `issuer_headers.json`. It does the same with a list that is not the one `issuer_headers.json` records.

## What it writes

| File | For | Content |
|---|---|---|
| `db/seeds/senders/issuer_headers.json` | the server's sender registry (`db/seeds/build.py` turns it into `0313_header_list_senders.sql`) | The headers of the entities that [db/seeds/senders/aliases.json](../../db/seeds/senders/aliases.json) names as issuers: 1,415 headers of 56 issuers, without the 9 its `not_the_issuers` table names. |
| `data/pack/sender_headers.bin` | the data pack, part `sender_headers`: the phone's sender admission | The headers of businesses whose name says that they are no bank, card issuer or payment-account provider. Keys only: 168,439 of them in the bundle, 287,573 bytes (260,372 deflated). Self-describing: `CMSH`, format version, list date, count, then the packed keys as differences. |
| `data/pack/bank_senders.json` | the data pack, part `bank_senders`: the phone's sender directory (D104) | The headers of `issuer_headers.json` under their issuer ids, with each issuer's short name from `db/seeds/issuers/registry.json`, as canonical JSON (`as_on`, `format` 1, `issuers`): 1,413 headers of 56 issuers, 15,517 bytes. Left out: the two the seed libraries call promotional. The script fails when a header is in both parts, when the seeds give one to another issuer, or when an issuer is not in the registry. |

After a change to either, `cd scraper && uv run scraper pack-bundle` rewrites `data/pack/manifest.json` ([data/README.md](../../data/README.md)).

A header is used only when it is a business sender key: letters and digits, at least one letter, no run of 7 or more digits. The list as on 2026-12-25 has 968,169 rows and 861,144 such keys. All 93,181 rows registered as `Promotional` are numeric headers; the script fails if a business key is ever registered as promotional only, because the phone has no rule for that.

## How an entity gets its class

By its name alone, through [entity_rules.json](../../scraper/scraper/headers/entity_rules.json): lists of words, reviewed by hand, that name no company, and a table for corrections of single names. The phone never reads a message of a header in its file and the user cannot undo that there, so a header goes in only when the name says what the business is.

| Class | Rule | Entities | Keys |
|---|---|---|---|
| `financial` | The name says bank, card, credit, finance, payment, wallet, prepaid, remittance, loan, co-operative (in its many spellings), chit fund, investment, nidhi, post. Wide on purpose: such a header is left out of the phone's file, so a wrong match costs nothing. | 27,253 | 53,622 |
| `unclear` | Every name no other rule knows (a bank or wallet may be registered under any plain words). Also, before `other` is tried, a name that does not say whose messages the header carries: software, telecom, messaging, internet, marketing, consulting and the like (they register headers for banks among their clients); a name of one word (it may be a bank's brand); fewer than four letters; a name cut short. Left out of the phone's file. | 233,275 | 637,110 |
| `other` | Neither, and a word of the name says so: school, hospital, jewellers, stores, hotel, travels, motors, realty, insurance, municipal and the like. | 70,931 | 168,409 in the phone's file |

2,003 keys have entities of different classes and are left out. Also left out, whatever the names say: a header any entity of `aliases.json` holds, a header the seed libraries give to an issuer, and a header longer than 12 characters.

`overrides` in the rules file corrects one exact entity name, with a reason. It is empty at present. An override for an entity that has left the list fails the script.

## A new list

Served packs follow the list by themselves, and the bundle follows them by `pack-refresh`. This refreshes the seed's headers.

1. `gen.py --download` (the date comes from the download's file name), or put the file in place and pass `--as-on`.
2. If it fails on `aliases.json`, an issuer's registered name changed: correct it there ([its README](../../db/seeds/senders/README.md)).
3. `gen.py --stats`, and look at a sample of what moved before trusting it.
4. Run `uv run scraper pack-bundle` in `scraper/`, the tests here, `python3 db/seeds/build.py`, the seed tests and the Kotlin tests (`HeaderClassesTest`, `BankSendersTest`).
5. Commit the inputs and the derived files together. Never the list. Before an app release, `pack-refresh` puts the server's two sender parts back.

A wrong class: prefer a word in `entity_rules.json`; use an override only for one entity. Add a case to `test_gen.py`.

## Limits

- A name is all there is. A shop with a financial word in its name is `financial`, and one whose name says nothing is `unclear`; both are harmless, the phone treats them as before. A bank or payment company with a shop's word and no financial word in its name would be `other`, and its header refused on phones until the server lists the sender or a rule is corrected. Before adding a word to `other`, read a sample of what it brings in.
- The phone's file is as old as the newest data pack it has.
- The reader depends on the PDF's layout (one deflated stream a page, the column told by x position). A changed layout fails loudly: no title row, or a serial number out of step.
