# Data pack fixture

The golden pack for [data-pack.md](../../data-pack.md): one signed pack with invented banks, shops and templates (the scrub rules are the real ones). Signed with the published test key, [../catalog/test-signing-key.json](../catalog/test-signing-key.json), which no release build accepts.

| File | What it is |
|---|---|
| `pack.json` | The signed file, as `GET /v1/pack/manifest` serves it. Its `manifest` string equals [example-manifest.json](../../data-pack/example-manifest.json) |
| `pack.tampered.json` | The same signature over a manifest whose `version` is one higher. Must fail at the signature |
| `parts/` | The eleven parts, under the file names of data-pack.md section 2 |
| `mutations.json` | One change to a golden part per case, and whether the part may then be read. `part` and `case` name it, `reads` is the answer; `set` is the path to change and `value` the new value, `drop` the path to remove, `hex` whole bytes for the binary part |

`parts/catalog.json` is the canonical form of `../catalog/sample-snapshot.json`. `scraper/tests/pack/make_golden.py` writes it, both signed files and the example manifest; a test fails when they are not what it writes. `parts/scrub_rules.json` is `data/pack/scrub_rules.json` as it was on 2026-12-25; a later change of the rules need not change this copy. `parts/parse_rules.json` is `data/pack/parse_rules.json` of 2026-12-27, on the same terms.

A reader must:

1. verify `pack.json` with the test key, and refuse it when only another key is known;
2. refuse `pack.tampered.json`;
3. match every part's `size` and `sha256`, and refuse a part with one byte changed, added or missing;
4. read: 3 header keys (`ACMESH`, `ORCHSC`, `ZEDHSP`); banks `lsb` (1 header) and `nwb` (2); one active template, `nwb-cc-spend-v1`, and one withdrawn id, `nwb-cc-spend-old`; catalog version 128; 4 lounges, 3 places and 4 programmes, and the list of the card link `lsb-harbor-credit.intl-lounge` (`mastercard-lounges`) found among them, opening `blr-t2-intl-horizon` by its zone;
5. look up rates: `USD` on 2026-12-24 → 94, on 2026-12-31 the same, on 2027-01-01 none; `EUR` on 2026-12-24 → 99, of the day before;
6. look up codes: `5541` → `fuel`, main; `5814` → `dining`, not main; `8999` → known, no category; `3150` → `travel` by its range; `9999` → unknown;
7. know wallets: `SHPPAY` sends for `lantern-cash` and `orchard-money`, and "Rs 40 added to Orchard Money" from it is the second;
8. know the words of the fallback reader: "Rs 500 spent on Card XX4321 at ACME STORE" is a spend of Rs 500 at ACME STORE.

The scraper's check, the rules of the released snapshot alone (`scraper/scraper/pack/released/`) and the app's readers must all give `reads` for every case of `mutations.json`. A new check in either one gets a case there.

A writer given the parts, `created_at` `2026-12-25T21:40:05Z`, no previous version and the test key must write `pack.json` byte for byte (Ed25519 signatures are deterministic).

Variants a test needs (a second format of a part, an unknown part, a missing part, a part whose own format is not its entry's, a lower version) are made in the test from these files and signed with the test key.
