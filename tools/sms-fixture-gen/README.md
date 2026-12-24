# sms-fixture-gen

Writes [docs/specs/fixtures/generic/](../../docs/specs/fixtures/generic/): about 660 synthetic bank messages with the outcome the phone must reach for each (header verdict, admission, detector, structural extraction). The format and the meaning of every expected value are in that directory's README; the rules are phone-data-model.md 8.5 and 8.6.

```sh
python3 tools/sms-fixture-gen/gen.py                       # write the files
python3 tools/sms-fixture-gen/gen.py --check               # fail when they differ from a fresh run
python3 -m unittest discover -s tools/sms-fixture-gen      # the generator's own tests
```

Python standard library only. `tools/spec-check` runs `--check` (it needs `python3` on the path; without it, it says so and checks the rest).

## How it works

- **Fixed seed.** `SEED = 20261225`, `VERSION = 1`. The numbers come from a SplitMix64 generator in the script, seeded per group, so the output is the same on every Python version and adding a case to one group does not change another.
- **Independent grammars.** Header, amount, tail, verb, rail wording, word order, date, time, balance, reference, footer. Each is handed out in shuffled rounds, so every value is used about equally often; `headers`, `amounts`, `endings` and the verb × wording × order table of `transactions` are full products.
- **Expected values by construction.** The generator records which parts it put into a message and derives the outcome from them. It is not a second parser. `expect()` applies the header table of 8.5 and the stage order of 8.1.
- **Self-check.** Before writing, every digit value is checked to be the 7.1 conversion of a literal, digit-isolated run in the body. The tests read each body again with reference rules written from the spec (money figure, completed verb, masked tail, failed and not-yet markers, sentence ends, the one merchant cue) and fail where they disagree with what the generator claimed.
- **Synthetic only.** Bank names Northwind, Tidewater, Meridian, Lakeshore; shops ACME STORE and Blue Kettle Cafe; people, UPI ids, references and digits from template-format.md 9.3; phone numbers from the reserved range `9000000000`. Nothing is copied from a real SMS, and no real bank or sender id may be added: spec-check compares the files with the seeded sender registry.

## Changing it

1. Edit `gen.py`. A change to any output raises `VERSION` only when the format or the meaning of a value changes; new or reworded cases keep it.
2. Run the script and the tests, then `cd tools/spec-check && go test ./... && go run .`.
3. Run the Kotlin conformance tests (`GenericFixturesTest`). A case the phone's code fails is a question for the spec first: the fixture follows phone-data-model.md, not the code.
4. Commit `gen.py` and the regenerated files together.
