# Senders from the operators' header list

Last updated: 2026-12-25

The headers the access providers' header list registers to issuers of the registry, seeded into `senders` so the snapshot carries them and a phone knows those banks' senders by name from the first message (decisions.md D102). The list, and what else is derived from it: [tools/sender-headers/](../../tools/sender-headers/README.md). The list itself is not in the repository.

## Files

| File | What it is |
|---|---|
| `aliases.json` | Hand-edited and reviewed; the scraper image has it too, for the nightly refresh: for each issuer of `issuers/registry.json`, the principal entity (or entities) of the list that is that issuer, by its name exactly as the list prints it; or, under `unmatched`, why there is none. `not_the_issuers`: headers such an entity holds that are another company's. Nothing is matched by similarity, here or when the seed loads. |
| `issuer_headers.json` | Derived by `tools/sender-headers/gen.py`: those entities' headers, and which list they came from (date, SHA-256). Not edited by hand. The data pack's `data/pack/bank_senders.json` is made from it (D104, D105). |
| `seed.py` | Checks both against the issuer registry and writes the SQL. Run through `python3 db/seeds/build.py`. |

Generated: `0313_header_list_senders.sql`. Tests: `db/seeds/tests/test_senders.py`; `db/seeds/verify.sh` loads it twice and proves it changes no row that exists.

## What is in it (list as on 2026-12-25)

- 56 of the 58 issuers are matched, 2 of them under two spellings of their name. Not matched, each with its reason: `onecard` (a programme of several banks, no issuer) and `slice` (registered under its brand alone, which is not matched).
- 1,415 headers: 1,372 new rows, and 43 an earlier seed file already has, which stay as they are.
- A header counts for an issuer only when every entity the list gives it to is that issuer. The list is case-sensitive and a sender id is not, so a few keys have two holders; those are left out.
- `not_the_issuers` leaves out 9 headers a bank holds for another company, each with its reason: three regional rural banks of one sponsor and one of another, and subsidiaries (microfinance, lending, broking). A listed header names the bank on the user's card or account, so those would carry the wrong name. They are in neither of the phone's files: the phone treats them as headers it does not know. The reason is read from the header's letters; the list prints only the bank.
- Only the issuer itself is named: no subsidiary (securities, insurance, asset management), no bank it absorbed, no company with a like name.

## Status of a seeded row, and why

`kind = 'transactional'`, `status = 'active'`, `display_name` = the issuer's short name and "(DLT header list)".

- **Active**, because only an active sender is in a snapshot, and the point is that phones know the header. `unverified` would put 1,372 rows on `/senders` for the owner to click through and change nothing on any phone.
- **Evidence, not proof.** A registration says who holds a header, not what is sent from it. The seed therefore only inserts: a row that exists is never changed, whatever its issuer, kind or status. That covers a sender the owner assigned or retired, one an earlier seed created (a bank's offers header stays `promotional`), and one template generation recorded as `unverified`.
- **A wrong one** is retired on `/senders`; the next snapshot leaves it out. The app ships the same headers (D104, in the data pack), but not for a bank the snapshot has any sender of, so a retired one does not come back from there. For good, add it to `not_the_issuers`. The rows are found by the label in the display name.
- **`transactional` for all.** The list's purpose column says transactional, service or promotional; promotional headers are numbers and are left out. Many of the rest are plainly internal (HR, service desk, test). They are kept: on the phone a listed header only means its messages go on to the templates and the event detector, which drops what is no event.
- Purely numeric headers and headers with a run of 7 or more digits are left out: the server and the phone refuse such keys everywhere.
- **Refreshed every night** (D111). The scraper's `headers` stage reads the newest list with this `aliases.json` and adds a bank's new headers the same way: insert only. The seed is the start, not the current state.

## Changing it

1. Edit `aliases.json`. Take the entity's name from the list, upper case with single spaces.
2. `python3 tools/sender-headers/gen.py` (needs the list; see its README), then `uv run scraper pack-bundle` in `scraper/`, `python3 db/seeds/build.py`, `python3 -m unittest discover -s db/seeds/tests`, `db/seeds/verify.sh`.
3. Once `0313` has been applied somewhere, a later change reaches that database only through `db/seeds/load.sh` or a new numbered seed file (next free: `0316`).
