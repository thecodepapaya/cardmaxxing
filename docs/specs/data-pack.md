# Data pack

Last updated: 2026-12-27

> **Built (D105 to D107):** everything here, the nightly parts of sections 14 and 15 included. No app release is protected yet, so the formats may still change in place (section 4, D117). The phone reads wallet messages by the part `wallets` (P95; section 16), and every message no template matches by the words of the eleventh, `parse_rules` (P97; section 17). The bundled pack comes from production (section 7).

Everything the phone downloads for all users is one versioned set: the **data pack**. A signed **manifest** names eleven **parts** by SHA-256. The app ships a pack (the floor), and a newer one from the API replaces it as a whole.

Machine-readable: [data-pack/manifest.schema.json](data-pack/manifest.schema.json); one manifest, byte for byte: [data-pack/example-manifest.json](data-pack/example-manifest.json); a signed golden pack: [fixtures/pack/](fixtures/pack/).

## 1. Rules

1. **All or nothing.** A phone uses the parts of one manifest together, never a mix of two.
2. **Only the scraper signs.** The API has no private key; it checks the signature and serves stored bytes unchanged.
3. **Nothing is parsed before it is verified:** the manifest by its signature, a part by its size and SHA-256 from that manifest.
4. **The version only goes up.** A phone never installs a downloaded pack that is not above the one it uses.
5. **The format of a release with users never changes** (section 4). No release has users yet (D117).
6. **Without valid scrub rules the phone sends nothing** (section 8).

## 2. Parts

`$defs` are in the manifest schema.

| Name | File | Content | Shape and rules | Made from | Max size |
|---|---|---|---|---|---|
| `bank_senders` | `bank_senders.json` | Banks' SMS headers with issuer id and name (D104) | `$defs/bank_senders`; no id and no header twice | the header list: nightly by the `headers` stage; `tools/sender-headers/gen.py` for the bundle | 64 KiB |
| `catalog` | `catalog.json` | The latest catalog snapshot | [catalog-schema.md](catalog-schema.md) sections 1 to 3, and section 9 here | `catalog_snapshots` | 8 MiB |
| `fx_rates` | `fx_rates.json` | Daily reference rates to the rupee (D113) | `$defs/fx_rates`; section 15 | the ECB's rates, fetched by the nightly run | 256 KiB |
| `lounges` | `lounges.json` | Every reviewed lounge, its place, and the lounge lists that name it | [data-pack/lounges.schema.json](data-pack/lounges.schema.json); section 14 | the lounge tables | 1 MiB |
| `mcc` | `mcc.json` | Merchant category codes with our name and spend category (D106) | `$defs/mcc`; section 9 | edited by hand | 128 KiB |
| `merchant_rules` | `merchant_rules.json` | Merchant dictionary | `$defs/merchant_rules`; the phone also runs `MerchantRules.validate`, the writer the same rules (`pack/released/parts.py`), and an app test runs it on the committed file | edited by hand | 256 KiB |
| `parse_rules` | `parse_rules.json` | The words by which the phone reads a message no template matches (P97) | `$defs/parse_rules`; section 17 | edited by hand | 64 KiB |
| `scrub_rules` | `scrub_rules.json` | Scrubbed-text rules (D68) | [scrub-check.md](scrub-check.md), [scrub-check.schema.json](scrub-check.schema.json) | edited by hand | 64 KiB |
| `sender_headers` | `sender_headers.bin` | Headers of non-financial businesses (D102) | the header-class file of phone-data-model.md 8.5, unchanged | the same | 1 MiB |
| `templates` | `templates.json` | Active templates, and ids of withdrawn ones | `$defs/templates`. A reader checks the shape only: a pattern its engine cannot use never matches (as today) and does not refuse the pack | `sms_templates` | 1 MiB |
| `wallets` | `wallets.json` | Prepaid wallets by the headers and words of their messages (P95) | `$defs/wallets`; section 16 | edited by hand | 64 KiB |

- All eleven are at format 1. The signed manifest may be at most 64 KiB and all parts together at most 10 MiB. Writer and reader both enforce every limit.
- `bank_senders` becomes JSON: one JSON reader then serves ten parts, and the second binary reader goes. It is 15.5 KB raw and 5 KB compressed, against 3.7 KB. The 168,409 headers stay binary: they are looked up in place, never decoded.
- `templates` holds no `scrubbed_sample` and no `description`: the phone needs neither, and the part is committed in this public repo (section 7).
- `merchant_rules.json` gets `format` in place of `version`.
- **Each part states its own format**, and a reader refuses a part whose number is not the manifest entry's: `format`; in `catalog` `schema_version`; in `scrub_rules` `format_version`; in `sender_headers` the version byte.

- **In every schema, `^` and `$` mean the start and the end of the text.** Python's `re` and `java.util.regex` also let `$` match before a last line break, so a check there puts `\Z` (Python) or `\z` (Java) for a `$` that ends a pattern. A pattern without them is searched for anywhere in the text. The patterns use only what Go's `regexp`, `java.util.regex` and Python's `re` read alike: no lookaround, no backreference. `format: date` is not asserted by a validator; code checks that `as_on` is a day.
- **What a schema cannot say, writer and reader both check:** a day or time that does not exist or is before year 1, a whole number that does not fit 32 bits, a range that ends before it starts, and code lists in `catalog` (`mcc`, `not_earned`) that are not ascending without repeats. `mutations.json` (section 11) has a case for each.
- **`sender_headers`:** the writer also refuses a list date that is no day, a number with a needless zero byte at its end, and a key above twelve `Z`.

**Rules across parts.** The writer checks them and does not sign a pack that breaks one. The phone does not check them, so its readers must stand a miss (an unknown category or code is simply not used).

1. Every category in `merchant_rules` and `mcc` is a spend category of `catalog`.
2. No header is in both sender parts.
3. Every list a card link of `catalog` names is a programme of `lounges`, and every programme there is named by a card link or by a lounge (section 14).

## 3. Bytes

**Canonical JSON** is RFC 8785 (JCS) limited to what the three languages write alike:

- UTF-8, no byte-order mark, no whitespace between tokens, **no newline at the end**.
- Object keys are ASCII, unique and sorted by byte. Arrays keep their order.
- Numbers are integers from −(2^53 − 1) to 2^53 − 1. A fraction or an exponent is an error.
- Strings escape only `"`, `\` and U+0000 to U+001F: `\b \t \n \f \r`, else `\u00xx` in lower case. No unpaired surrogates.
- At most 32 arrays and objects inside one another.

In Python: `json.dumps(o, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode()`, after checking keys (ASCII), numbers (`int`, not `bool` or `float`, in range) and depth; `.encode()` itself fails on an unpaired surrogate.

- **Canonical:** the manifest, the signed file, `bank_senders`, `catalog`, `fx_rates`, `lounges`, `templates`. The same input therefore gives the same bytes and hash.
- **As committed:** `mcc`, `merchant_rules`, `parse_rules`, `scrub_rules`, `wallets`. The file people edit *is* the part; nothing rewrites it. White space, key order and escapes are free; for the rest the rules above hold (no byte-order mark, no key twice, the same keys, numbers, strings and depth), and the writer refuses a file that breaks them.
- **Only Python writes.** `scraper/scraper/headers/lists.py` writes `bank_senders` in the same form, with the line above. Go and Kotlin hash the bytes they receive. No reader re-serialises, and none checks that a file is canonical.

**Manifest:** `format`, `version`, `created_at`, and per part `name`, `format`, `sha256`, `size` (the schema has the detail). A part's own content date, where it has one, is inside the part.

`version = max(previous version + 1, created_at in Unix seconds)`. So a server that starts from an empty or restored database still goes forward, and a pack from the dev stack is newer than the bundled one. This is the rule of the packs a server makes, and no reader checks it. The bundle's version is copied from the production pack, or is 1 before there is one (section 7).

**Signed file.** One JSON object holds the manifest *as a string*, so what is verified, stored and served is one file:

```json
{"algorithm":"ed25519-sha256","format":1,"key_id":"test-2026-01","manifest":"{\"created_at\":…}","signature":"<base64>"}
```

`signature = Ed25519(key, SHA-256(UTF-8 bytes of the manifest string))`: the algorithm, key pair and key ids of catalog-schema.md section 6. The manifest is ASCII. The signed bytes are the string after JSON decoding. The signed file is canonical JSON too, so a writer's output can be compared byte for byte; a reader does not check that.

The environment variables keep their names (`SNAPSHOT_SIGNING_KEY`, `SNAPSHOT_KEY_ID`, `SNAPSHOT_PUBLIC_KEY`), and so does the build property `ccCatalogKeys`.

## 4. Compatibility

An app reads a set of (name, format) pairs built into it. This is the only compatibility mechanism; there is no minimum app version.

1. A part whose shape must change gets the next format number. The manifest then lists the name **twice**, the old format beside the new, for as long as a supported app needs the old one. Dropping one is the owner's decision.
2. For each name it needs, the app takes the entry with the highest format it reads. No such entry: it refuses the manifest and keeps its pack.
3. The app ignores entries with a name or format it does not know, and unknown properties of the manifest and of its entries. Parts are decoded strictly: an unknown property or enum value refuses the pack.
4. So a new property, a new enum value (an event type, a network) or a looser limit inside a part is a **new format**, not a new version of the old one. More rows in the existing shape are safe.
5. A breaking change of the manifest itself is a new route, `/v2/pack`.

**No app release is protected yet** (D117), 0.1.3 included. Until the owner says that a release has users:

- **A format may change in place,** and a part may be added as a required one: rules 1 and 4 do not hold yet. Production signs a pack in the new shape after the deploy, and an app that cannot read it keeps the pack it has.
- **The snapshot is taken again in the same commit.** `scraper/scraper/pack/released/` holds what the app of today reads:
  - `<name>.1.schema.json` for the nine JSON parts, each complete in itself (what it uses of `$defs` is copied into it).
  - `catalog.py`: the rules of the app's catalog reader that a schema cannot state, transcribed from the app.
  - `parts.py`: the same for the other JSON parts, the size limits, and the whole reader of the binary `sender_headers`, which has no schema.
  - `reader.py`: the app's strict JSON reader and the schema validator, so that a looser `canonical.py` changes nothing in the check.
  - `manifest.py`: the signed file and the manifest in it.
- **How to take it:** change the files the format touches, then their hashes in `tests/pack/test_released.py`. That test fails on any change nobody meant. Last taken 2027-01-02, with the four `*_accounts` lists of `parse_rules`.

**From the day a release has users,** the snapshot of that release is final. No file in it is edited, rules 1 and 4 hold, and a new format adds new files and a line in `compat.py`.

In both times:

- **Stricter than the app in three places,** because phones differ among themselves: a scrub pattern stays in the dialect of template-format.md 6.1 (without named groups), a merchant name uses only characters of Unicode 3.2 and no capital sigma, and a required text of nothing but U+0085 is blank.
- **The writer runs the snapshot** (`pack/compat.py`, called by `check_part`, `check_pack` and `sign`) after its own rules, and refuses to sign a pack that fails it or lacks one of its formats.
- **The app passes over what it does not know:** another part, a higher format beside format 1, and more properties in the manifest or its entries (`PackSyncTest`, "a pack with a part and formats this app does not know is installed without them"). The signed file itself keeps exactly its five properties.
- **The API is held by tests:** `internal/templating/released_test.go` sends the request the app sends and checks the answer against the template shape of the snapshot and the 409; `internal/pack/pack_test.go` serves the golden pack byte for byte.
- **The release workflow** refuses a tag from `v0.1.3` on while a file of the snapshot is missing or empty.

## 5. Server: assembling

**`scraper pack`** (stage `pack`, also the last stage of `scraper run`, after `snapshot`), in one transaction under `pg_advisory_xact_lock(hashtext('pack'))`. It needs `DATABASE_URL`, `SNAPSHOT_SIGNING_KEY` and `SNAPSHOT_KEY_ID`, and no run (`packs.run_id` is then null):

1. **Collect.** `catalog`: canonical form of the `content` of the highest `catalog_snapshots` version. `templates`: every `active` row and the ids of the `withdrawn` ones, both by id. `bank_senders` and `sender_headers`: the parts in force (server-interfaces.md 4.4, headers), from the newest header list accepted, else the files in the image. `fx_rates`: the file in the image, the newest pack's part and tonight's rates joined (section 15). `lounges`: section 14. The other five: the files in the image (`PACK_DIR`).
2. **No snapshot yet:** log `pack.no_snapshot`, store nothing, succeed.
3. **Check** every part: size, schema, the rules of section 2, the catalog's cross-reference rules, and the released formats (section 4). Template patterns are not checked again: the API validated them on insert, and spec-check the seeded ones. Any failure: nothing is stored, exit 1, the run is `failed`, and phones keep the pack they have.
4. **Unchanged:** the same (name, format, sha256) set under the same key id as the newest pack stores nothing.
5. **Store** the parts, the manifest and its signature.
6. **Prune:** packs beyond the newest 30, then parts that no pack names. So `pack_parts` never holds a part that no signed pack names.

**When.**

| Event | Pack |
|---|---|
| Nightly run | the last stage; the only one that asks for exchange rates (section 15) |
| Deploy, and a rollback of one | `deploy.sh` runs `scraper pack` once the api it switched to is healthy, while it still holds the nightly lock; a failure is reported (`pack` in `deploy.status`) and changes nothing else (an image from before the pack has no such command). The deploy timer also makes one when none was tried for the running version: so the deploy that brings the pack, done by the script before it, is followed by the first pack within 5 minutes. This is how a change of a file in `data/pack/` reaches phones |
| Owner's review actions | the next nightly run, or `make pack` at once; phones ask once a day. So a bad template that is withdrawn can live on a phone for about two days, or one with `make pack` |
| `scraper rollback` | runs `pack` after it stores the restored snapshot |

A new header list needs no commit: the `headers` stage (D111, built) reads it at night, and the pack made after it carries the two sender parts when their content changed. The committed two stay the bundle, and are refreshed by hand with `gen.py` before a release.

There is no pack rollback: a bad catalog is rolled back (server-interfaces.md 4.4), a bad template withdrawn, a bad file reverted and deployed. Each gives a new, higher pack.

**Tables** (migration `0009_pack.sql`):

```sql
CREATE TABLE pack_parts (
    sha256     text PRIMARY KEY,
    name       text NOT NULL,
    content    bytea NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK (sha256 = encode(sha256(content), 'hex'))
);
CREATE TABLE packs (
    version    bigint PRIMARY KEY CHECK (version >= 1),
    signed     bytea NOT NULL,          -- the signed file, exactly as served
    key_id     text NOT NULL,
    run_id     bigint REFERENCES pipeline_runs(id),
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE pack_contents (
    version bigint  NOT NULL REFERENCES packs(version) ON DELETE CASCADE,
    name    text    NOT NULL,
    format  integer NOT NULL,
    sha256  text    NOT NULL REFERENCES pack_parts(sha256),
    PRIMARY KEY (version, name, format)
);
```

The same migration makes `catalog_snapshots.signature` and `key_id` nullable (not dropped: a deploy that rolls back runs the old images on the new schema). A snapshot is no longer signed by itself, because no one serves it by itself: the row stays as the catalog's history, changelog and rollback source. A later migration drops the columns.

**Templates and `POST /v1/templates/generate`.** The endpoint changes only by `scrub_rules` and its 409 (section 8). Its answer goes to the asking phone at once, unsigned, over TLS, and is tested there before use (D43, D55). It enters the `templates` part when the owner activates it, and its id enters `withdrawn` when the owner withdraws it, so the asking phone learns that too.

## 6. API

Package `internal/pack` replaces `internal/catalog`. Shapes: [openapi.yaml](../../api/openapi.yaml).

| Route | 200 | Other |
|---|---|---|
| `GET /v1/pack/manifest` | the signed file of the highest version; `ETag: "<version>"`, `Cache-Control: no-cache` | 304 on a matching `If-None-Match`; 404 `not_found` when there is no pack |
| `GET /v1/pack/parts/{sha256}` | the part's bytes; `ETag: "<sha256>"`, `Cache-Control: public, max-age=31536000, immutable`; `application/json`, or `application/octet-stream` for `sender_headers` | 304; 400 `bad_request` unless 64 lower-case hex digits; 404 when it is not in `pack_parts` |

- As with today's catalog routes: no app token, no rate limit. The content is public and signed, and a token that ships in every APK would keep nobody out. `HEAD` works.
- `If-None-Match` is compared weakly (`W/` ignored): Cloudflare weakens an ETag when it compresses. An error answer carries `Cache-Control: no-store`, so a 404 for a part is never cached.
- Parts are safe in any cache, because the phone checks the hash. Cloudflare does not cache these paths by itself; a cache rule for `/v1/pack/parts/*` is optional and in `deploy/README.md`.
- Before a manifest is served, its `key_id` must be `SNAPSHOT_KEY_ID` and its signature must verify; otherwise 500 `internal` and a log line. A pass is remembered per version.
- `GET /status` gains `"pack": {"version", "created_at"} | null`.

## 7. The bundled pack

`data/pack/` holds the pack the app ships: an **unsigned** `manifest.json` of the same shape, and the eleven part files of section 2. Each file exists once in the repo, and every reader uses that one: the app, the scraper, the generator. (`internal/scrubcheck` keeps its embedded copy, because `go:embed` cannot leave the module.)

- **Why unsigned.** Android's check of the app's own signature protects the bundle. CI can then rebuild it on any commit without a key, a debug build needs no production key, and no test-signed pack can ship.
- **Packaging.** `core-model` adds `../../data` as a resource directory and includes only `pack/**`, so app and JVM modules read `pack/<file>` from the classpath.
- **Scraper image.** It copies `data/pack/` and sets `PACK_DIR`. `data/**` is among the paths that trigger CI and CD, and when it changed CD's CI runs the app's tests too, before anything is published: only they run `MerchantRules.validate` and the phone's readers over the committed files.

One generator, `scraper/scraper/pack/`, the same code that assembles on the server:

| Command | Does |
|---|---|
| `scraper pack-bundle [--check]` | Writes `data/pack/manifest.json` from the files beside it. `version` and `created_at` come from `data/production-pack.json`; without that file, 1 and `2026-01-01T00:00:00Z`. `--check` fails if the manifest is stale or a part breaks its rules. It takes no more than version and time from `production-pack.json`: between an edit and its deploy a part rightly differs from production's, and `checkReleasePack` below is what refuses that in a release. Needs no database and no key. CI runs it |
| `scraper pack-refresh --api URL --keys SPEC` | Downloads the live pack, verifies it with `SPEC` (`ccCatalogKeys` syntax), writes the parts the server makes (`bank_senders.json`, `catalog.json`, `fx_rates.json`, `lounges.json`, `sender_headers.bin`, `templates.json`) and `data/production-pack.json` (the signed file as served), then runs `pack-bundle`. `make pack-refresh` |

`production-pack.json` is not packaged. It proves where the committed catalog, rates, lounges, templates and sender parts come from.

**Before a release:** deploy, `make pack-refresh`, commit, tag. A release is then built from the tag alone, offline, and always gives the same pack.

- **Gradle `checkReleasePack`** (release builds, beside the `ccCatalogKeys` check) fails unless `manifest.json` matches the files; `production-pack.json` exists and verifies with a key of `ccCatalogKeys` (which already refuses the test key); and `version`, `created_at` and every entry of `manifest.json` are in the production manifest. So every bundled part is one production signed, the scrub floor included, and one version never means two contents.
- **How old the bundle is, nothing checks.** A newer pack in production does not fail a release: `checkReleasePack` reads only committed files, and a phone downloads the newer pack on its first sync. A limit of 14 days in the workflows was planned (P51) and is not built.
- A hand-edited part that production does not serve yet fails the check. That is why the deploy comes first; `pack-refresh` names the parts that differ from the live pack, and refuses a live pack that lacks a part.
- **What gets committed** is what the public API already serves. The refresh is still read before it is committed, because git keeps it for good: a template's pattern is checked for a name or number the scrubber missed.

No test may assert what `catalog.json`, `fx_rates.json`, `lounges.json` or `templates.json` contain, since a refresh changes them, nor which wallets `wallets.json` lists. `parse_rules.json` is hand-edited and the parser's tests run over it, so an edit that breaks a reading fails there. Tests use [fixtures/pack/](fixtures/pack/).

## 8. Phone

One type, `Pack` (a manifest and its parts' bytes, verified when loaded, each part decoded on first use), and one holder, `CurrentPack`. Everything that needs a part asks the holder: the sender directory, header classes, templates, merchant rules, merchant codes, parse rules, scrub rules, exchange rates, wallets, catalog. Work on one message, or one drawing of a screen, takes the `Pack` once and uses it to the end, so a switch in between mixes nothing.

**Storage** (since Room version 5, in the encrypted database): `packs(version, signed, installed_at)`, the active pack and the one before it, and `pack_parts(sha256, content)`, the parts those two name. A part may be 8 MiB: a test on the emulator stores and reads one of that size, because Android's cursor window holds 2 MB. `sync_state` gets `pack_version` (the active version) and `pack_applied` (part name → sha256 whose follow-up work is done). The new version has no `catalog_snapshots` and no migration: a phone with an older build is installed afresh (P66).

**Which pack is active.** At the first use in a process:

1. The stored pack with the highest version whose signature (by a key this app still has), hashes and sizes hold, unless the bundled `version` is higher. So a damaged pack falls back to the previous one.
2. Otherwise the bundled pack, and the stored ones are deleted: after an app update, or when no stored pack holds (damage, or an update dropped the key that signed them).
3. Until the encrypted database opens: the bundled pack. Nothing is parsed or sent before it opens.

A pack that does not hold is deleted, and the next sync downloads the newest again. A fallback goes to a *lower* version, so it applies `templates` with one difference: a template the phone holds as withdrawn stays withdrawn.

**Daily sync** (`DailySyncWorker`; one run at a time):

1. `GET /v1/pack/manifest` with `If-None-Match: "<active version>"`. 304 or 404: done.
2. Signed file: at most 64 KiB, `format` 1, known algorithm, `key_id` built in, signature verifies.
3. Decode the manifest. `version` not above the active one: done, nothing changes.
4. Choose entries (section 4). Check the size limits before any download.
5. Download the parts whose SHA-256 is in neither the stored parts nor the bundle (a stored one that no longer matches its hash does not count), by a path built from the hash, never from a URL in an answer. Stop reading at `size` bytes, counted after any HTTP compression is undone. Check size, then hash.
6. Decode and check **every** part with its own reader (section 2), unchanged ones too.
7. **Activate** in one database transaction: store the signed file and **all** its parts (also those taken from the bundle, which an app update may change), set `pack_version`, apply `templates`, delete packs before the previous one and the parts neither of the two names. Then the holder switches.

| Failure | Result |
|---|---|
| Network, 5xx, a body cut short | nothing changes; retried as today (5 attempts, growing delays) |
| Signature, key id, hash, format, a part's rules | pack refused, reason logged without content; tried again at the next daily run |
| Database | the transaction rolls back; retried |

The bundled pack is activated by the same step 7, without storing parts. There is no wait for a first download any more: "Add a card", bank names, templates and categories are there at first launch, and the inbox import starts at once.

**Applying `templates`.**

- A record of `active` is inserted or updated by id and keeps its local state. If a property that may never change differs from the stored one, the stored record stays and the id is logged. `description` and `scrubbed_sample` are not compared.
- An id in `withdrawn` that the phone holds becomes `withdrawn`.
- A template in neither list is left alone. That is a template this phone was given directly and the owner has not decided on, or one activated after the pack was made.
- A sender kept for a directly fetched template stays (phone-data-model.md 8.1, N6).
- `ParserVersion.templateSet` holds the active pack version from now on.

**What a changed part sets off.** Work is chosen by comparing each part's hash with `pack_applied`, and the hash is recorded when the work is done or queued, so a process that dies in between does it at the next start. The work is therefore worked out from what is stored, never from a list of differences that would be lost, and doing it twice changes nothing.

| Part changed | Work |
|---|---|
| `templates` | The re-parse of D54, as today: waiting messages, messages parsed by a template that is withdrawn, and structural parses of messages from senders an active template names. In a charging batch |
| `templates`, `parse_rules`, `wallets`, the senders in `catalog` | Every stored message and the whole inbox are read again by the import job (phone-data-model.md 8.1, P93) |
| `catalog`, `bank_senders`, `wallets` | The sender directory is rebuilt and cards move to the bank now known (phone-data-model.md 8.7). A sender that is new gets its own read of the inbox, in a charging batch (8.1) |
| `catalog`, `merchant_rules` | One pass over stored events, no message is parsed: the user's correction, else what the rules give for the stored `merchant_key`, else the category it has if the catalog still lists it. The key itself is not recomputed |
| `fx_rates` | Payments in other currencies that have no rupee value are estimated (phone-data-model.md 8.8). One that has an estimate keeps it |
| `sender_headers`, `mcc`, `lounges` | Nothing. They count from the next message, or the next time a screen is drawn |
| `scrub_rules` | Nothing. A waiting message is checked when it is about to be sent |

The read again is decided by its own value (`read_by`), which is written when it is done, not when it is queued. `bank_senders` and `sender_headers` are not in it: they change with the operators' list, about weekly, and no stored message is read otherwise for them.

A new pack never raises `PIPELINE_VERSION`; that is for changes of code.

**Scrub rules** (D107).

- **One rule set applies: the active pack's.** A newer pack's rules replace the bundled ones like any other part, whether they are stricter or looser. Nothing is checked twice and nothing is merged.
- **They never fail open.** Rules that do not load at step 6 refuse the whole pack, and the active one stays. The checks of step 6: the schema, at least one rule, no unknown kind or step, every pattern compiles. If the active pack's rules cannot be read when a text is to be sent, the check throws and nothing is sent. No code path treats missing rules as "passes".
- **A looser rule is a deliberate edit:** `fixtures/scrub/reject.json`, `accept.json` and `generated.json` run against `data/pack/scrub_rules.json` in CI, so it changes a fixture too. The same run shows that a rule does not block what the scrubber writes; a rule that needs a better scrubber ships together with it.
- The scrubber (code, on the phone) and the user's consent come before this check and do not depend on the pack.

**Phone and server in step.** The server applies the rules built into it to every request, as today. The phone says which rules it used, so the server can tell an old phone from a bad text:

1. `POST /v1/templates/generate` gains `scrub_rules`, the SHA-256 of the `scrub_rules` part the phone checked with. It is the same for everyone on that pack, says nothing about the user, and is not stored. A value that is not 64 lower-case hex digits is a malformed request: 400 `bad_request`, whatever the text.
2. The text passes the server's rules: the hash is not looked at.
3. The text breaks one and the hash is the server's own (the SHA-256 of its embedded file): 422 `unscrubbed_text` or `text_too_long`, as today.
4. The text breaks one and the hash is another or missing: **409 `scrub_rules_outdated`**. Nothing is stored or forwarded, as with 422.
5. On 409 the phone runs the daily sync once, now. If its `scrub_rules` changed, it checks the same scrubbed text with the new rules and, if that passes, sends it once more. In every other case (no newer pack, the new rules refuse it, a second 409) the message stays in review and is not sent again by itself.

- So a phone one pack behind repairs itself in one round. A phone whose rules are *stricter* than the server's refuses by itself until its next sync.
- API and scraper images come from one commit, and the pack is assembled after the new API is healthy. For those seconds, or while `scraper pack` fails, step 5 finds no newer pack and the message waits in review.
- An older app whose scrubber does not hide what a new rule refuses keeps such messages in review until it is updated. It loses new templates for those, and nothing else.

**Tests:** a pack with one rule fewer accepts what the bundle refused, and one with a rule more refuses what it accepted, both in the pipeline's check and in the guard before upload; a pack with no rules, an unknown kind or a pattern that does not compile is refused and the old rules stay; with no readable rules the check throws and the HTTP client is never called; 409 then a newer pack sends once more, 409 with none does not.

## 9. Merchant category codes (D106)

A merchant category code (MCC, ISO 18245) is the four-digit kind of business a card network gives a shop. Card terms name codes ("no reward points on MCC 6513"). An SMS never carries one.

**The table, `data/pack/mcc.json`.** One hand-reviewed file, read by the scraper and shipped as the part; there is no second copy.

```json
{ "format": 1,
  "codes":  [ { "code": "5541", "name": "Fuel station", "category": "fuel", "main": true } ],
  "ranges": [ { "from": "3000", "to": "3350", "name": "Airline", "category": "travel", "main": false } ],
  "core":   { "education": ["8211", "8220", "8241", "8244", "8249", "8299"] } }
```

- **Content:** every code the networks' public manuals list, by number. Ranges stand for the blocks that name single companies: airlines 3000–3350, car rental 3351–3500, hotels 3501–3999. These are the blocks the networks set aside; some numbers in them have no company yet (`data/README.md`).
- **Sourced** from the card networks' public merchant manuals and the code lists in issuers' own terms (catalog-schema.md, Spend category). Which manual, its edition and the day it was read go in `data/README.md`. Numbers are facts; `name` is **our own short wording**, never the manual's text, and no licensed table is copied.
- **`category`** is one of our spend categories, by what the category covers in catalog-schema.md; `null` where none fits. Never a guess.
- **`main`** is true when a document that names this code *alone* can be read as naming the category: 5541 for fuel, 6513 for rent. It is false for a corner of one: 7523 (parking) is `transport`, but "no points on 7523" does not exclude cabs.
- **`core`** (optional, D109) gives a category the codes that *together* stand for all of it. A category needs none, and only `education` has one: banks print exactly those six. Each is an entry of `codes` with that category, at least two, ascending; the key is a spend category. Only extract uses it; a reader on the phone accepts it and does nothing with it.
- **Deterministic:** one entry a line, `codes` ascending by `code`, `ranges` by `from`, each once, no overlap of ranges. `pack-bundle --check` fails otherwise. "One entry a line" is a rule for the committed file `data/pack/mcc.json`, so that a diff names what changed; it is no rule of the part, no reader looks at it, and the golden pack does not follow it.
- **Lookup of a code:** its entry in `codes`, else the range it is in, else unknown.
- **Lookup of a printed range** (`5811-5814`): every entry of `codes` and `ranges` that it overlaps; none is unknown. It is *main* for a category only when every entry found is main and has that one category.

**On a benefit rule.** Two optional lists beside the categories, in the fact's value and in the catalog (target shape, `$defs/mcc_list`):

| Property | Meaning |
|---|---|
| `mcc_include` | Codes the cited document names as earning or counting |
| `mcc_exclude` | Codes it names as not earning or not counting |

- Each item is a code or a range as the document prints it, both ends in full, the lower first: `"6513"`, `"3000-3299"`. Ascending as text, unique, absent when empty. No item is in both lists.
- **They change no figure.** The engine decides by category, as today. Two rules that differ only in their codes are the same benefit (catalog-schema.md 4.2).
- Older snapshots without them stay valid.
- `catalog.schema.json` and its copy in the scraper have the two properties and `product.not_earned`. An app that does not know them (v0.1.2 and older) refuses such a snapshot and keeps the catalog it has (section 4).

**Extract** keeps the codes it finds and maps them, all in code.

1. The model returns the two lists with the rule and copies them; it maps no code. (The prompt's "or MCC list", server-interfaces.md 4.4, goes; categories named in words stay the model's, as today.)
2. **Literal presence, checked by code:** each code, both ends of a range included, must stand in the cited quote as a run of exactly four digits (ASCII) that is not plainly an amount, a decimal, a percentage, a masked card ending or part of a phone number. A range must be printed as one: "5411, 5499" is not `5411-5499`. When the codes are in another place of the *same document* than the rate, the value also carries `mcc_quote` `{page, quote}`, which must be literal in the document too; the snapshot turns it into a second citation of the rule. A quote longer than a citation may be (1,000 characters) is cited in as many parts as it takes to show every code.
3. A rule with a code found in neither quote is treated as an unverified citation: it goes to review (`citation_not_found`, detail naming the code). The code is not silently dropped. Nor is an item that is no code at all ("30xx"): it joins the unmapped terms like an unknown code (point 5), and the fact is held.
4. A rule that states only an exclusion is still no benefit and is refused (P43), codes and all (`not_a_benefit` treats `mcc_exclude` like `excluded_categories`). What a document says the card as a whole does not earn on is a fact of the card (below).
5. **Then the table maps them**, in the step that already strips unknown categories (`extract/facts.py`). No model is called:

| The table says | `mcc_exclude` | `mcc_include` |
|---|---|---|
| a category, `main` | the category joins `excluded_categories` | the category joins `eligible_categories` |
| a category whose `core` codes are **all** in this one list, as codes or inside printed ranges (D109) | the category joins `excluded_categories` | the category joins `eligible_categories` |
| a category, not `main`, and a core code is missing | code kept, category not excluded | held for review, unless the rule already lists the category |
| `null` | code kept | held for review |
| nothing (unknown code) | held for review | held for review |

- A category the document names in words stays, whatever the codes say (D86). A category that would end up on both sides is not added, and the code is held.
- **Why a category is there** is recorded on the fact: `mcc_categories`, `{"education": ["8211", …]}`, each category that only the codes gave with the codes or ranges that gave it. Written by code, never read from the model; the review page shows it with the value; it is not in the catalog.
- *Held* **is** today's `unknown_category` (D86), nothing new: the code joins the fact's unmapped terms (`excluded "MCC 9999"`), reconcile makes it a `needs_review` conflict, and the review page shows it. The code stays on the fact. The owner approves it as it is, or adds the code to the table and runs `scraper requeue --source ID`.
- **Reconcile** treats the three properties, and `mcc_categories`, as wording (`benefits.WORDING_FIELDS`): codes alone never make two facts disagree. A tier 1 fact that adds codes to a published rule publishes; from tier 2 or 3 it is `wording_only`. A category that a code added is a real difference, as if named in words.
- Why an unclear inclusion is held and an unclear exclusion is not: a missing `eligible_categories` entry can turn "5% on fast food" into 5% on everything.
- Counts in `stats.extract`: `codes`, `codes_held`.
- Published rules get codes when their document is read again (`scraper requeue --source ID`); nothing is backfilled without a citation.

**What the card earns nothing on, stated for the card (D107).** Many banks list it in a document of its own that gives no rate, so it yields no rule. It is a fact of the card, with its own citation.

| Step | Contract |
|---|---|
| Fact | `entity_type` `card_product`, `field` `not_earned`, value `{categories, mcc}` and optional `mcc_quote`. `categories`: spend category keys; `mcc`: a list as `mcc_exclude`. Both are always there, sorted. Both are empty only on a held fact whose every term is unknown; the snapshot leaves such a one out even when it is approved. Dates as for any fact |
| Extract | One per card the document applies to, when it says that the card, not one rate, offer or milestone, earns no reward on something. It does not matter whether the document also gives rates. "No *accelerated* points on" is no such statement. The quote is the line or list that says it |
| Codes | Points 1 to 3 and 5 above, with `mcc` read as `mcc_exclude` and `categories` as `excluded_categories`. A term or code that fits nothing is held as `unknown_category` |
| Reconcile, publish | As `fees`: one published value per card and day. Compared as sets of categories; `mcc` and `mcc_quote` are wording. So two documents of one tier that name different categories are a `same_tier_disagrees` conflict, and the owner picks the fuller one. **A shorter list from another source is held (D109):** when a tier 1 fact leaves out a category or code of the published one (or of one that publishes before it the same night) and comes from a different source, it is a `needs_review` conflict, detail `shorter_list: leaves out …`, and the published list stays until the owner decides. A code inside a range of the new list is not left out. The same source read again replaces its list, shorter or not |
| Review page | No new page. A held or disagreeing fact is on `/conflicts` like any other, its value and quote shown as they are today for any fact. A published one is in the change list |
| Snapshot | Optional `product.not_earned` `{categories, mcc, citations}`, the value in force on the night, left out when there is no fact. Changelog entity `product`. Cross-reference rule 2 covers its categories |
| Phone | Card detail's line, below. It changes no figure: an earning rule is computed from its own scope and its own citation (P43) |

Documents read before this is built give the fact when they are read again (`scraper requeue --source ID`), which costs a model call each: the owner starts it for the banks' terms after the deploy.

**Phone.**

- A rule's codes are shown in plain words after its category: "Fuel (codes 5541, 5542)".
- "Doesn't earn on" (ui-design.md, Card detail) is the "Not earned on" of catalog-schema.md 4.2: what the earning rules exclude, together with the card's `not_earned`. *Its codes* are the rules' `mcc_exclude` and the card's `not_earned.mcc`, each once. A category gets, in brackets, those that map to it: "Rent (6513)". After the categories come the codes that no earning rule includes and no category on the line covers, by their table name: "Parking (7523)"; a code the table lacks is "code 9999". A printed range counts as one item: it goes with a category when every entry it overlaps has that category, and is "codes 5811–5899" otherwise. At most five items a category, and five after the categories, then "and 3 more".
- Merchant rules carry no codes: nothing would use them yet, and a later need is a new format (section 4).

## 10. Security notes

- **The signing key signs what the database holds.** Whoever can write to Postgres can get content signed, as today with facts. Section 5's checks limit it to well-formed data, but since D107 that includes looser scrub rules.
- **An old signed pack replayed** is refused by its version (section 8, step 3), and parts of two packs cannot be mixed: the signature covers every hash with its name, format and size. The same key signed catalog snapshots before, but over their digest; none of them is a manifest: they have no `format` and no `parts`.
- A server that keeps serving an old pack cannot be told from one with no news. Settings shows the active pack's `created_at`.
- **Key rotation:** ship an app with both keys, wait until phones have it, then change the server's key. A new key id alone makes a new pack (section 5, step 4). An app without the new key refuses packs and keeps its own.
- **A stolen key** can sign a very high version that a phone then never leaves by syncing. The way out is an app release without that key: it drops the stored packs (section 8) and uses its bundle. Until then the key's holder can also loosen the phone's scrub check. What then still stands between a message and the network is the scrubber, the user's consent, and that the phone sends to one fixed https host only.
- **Size:** the phone reads at most 64 KiB before it has verified a signature, and at most the signed sizes after.

## 11. Conformance fixtures

[fixtures/pack/](fixtures/pack/): a signed pack with invented data, a tampered manifest, and the parts. Every reader and writer tests against it, so scraper, API and app can be built apart. Its README lists the assertions.

`mutations.json` beside it holds changed parts and whether each may be read. The scraper's check and the app's readers both run every case, so they cannot come to accept different files.

`tools/spec-check` checks: the golden pack and the bundle against the schemas, hashes and sizes; the golden signature, and that the tampered one fails; the scrub rules against the regex dialect (as now); `example-manifest.json` equal to the golden manifest string; the catalog against its schema, and the rules across parts of section 2; and the personal-data scan over `data/pack/` (SHA-256 values left out, they contain runs that look like phone numbers). In `catalog.json` and `lounges.json` alone phone numbers are not reported (banks publish helplines and lounge desks on their own pages); card numbers and email addresses still are. The catalog's cross-reference rules (catalog-schema.md section 3) are written once, in the scraper: `pack-bundle --check` and the scraper's tests run them on the bundle.

## 12. Moving production

1. The deploy that brings the pack applies the migration, and the `scraper pack` after it (section 5, "When") makes the first pack from the latest snapshot in the database, whatever its version and whitespace (the part is its canonical form).
2. The first bundle is made by hand, before the old routes go, from the public `GET /v1/catalog/{version}` and `GET /v1/templates`, with no `production-pack.json`. `make pack-refresh` replaces it after step 1; release builds fail until then.
3. A phone with v0.1.1 or v0.1.2 gets 404 from the old routes and keeps the data it has until it is updated. Going to the app with the data pack means installing it afresh (P66).

## 13. What the pack replaced

Gone from the API, the scraper, the app and the specs: the `/v1/catalog/*` routes and `GET /v1/templates`, a snapshot's own signature and envelope, the app's two separate syncs and its state for "no list of cards yet", and the files `bank-senders.bin`, `sender-headers.bin`, `merchant-rules.json` and `docs/specs/scrub-check/`. Nothing reads them, and nothing may bring back a second download beside the pack.

## 14. The part `lounges` (D108)

How cards, lists and lounges fit together, and every check: [lounges-and-benefits.md](lounges-and-benefits.md) section 3.

1. **Format 1, canonical JSON,** written by `scraper pack` from the reviewed lounge tables (`pack/lounges.py`). Only rows the owner confirmed or a published fact backs are in it (D70).
2. **Lounges and lounge lists are nowhere else.** The links from a card's rule to a list (`card_programmes`) stay in `catalog`, with the rule they name.
3. **The rule across parts** (section 2). The collector puts every linked list there, with no lounges if need be, whatever has happened to the list since the snapshot, so one bad list never stops a pack; the check only guards against a bug. The phone stands a miss.
4. **A changed `lounges` part sets off nothing** on the phone (section 8); the screens read the new one. A decision on a lounge starts no snapshot either: the next pack has it, with the same catalog.
5. **A snapshot from before the part** still has the lounges in it, until the first night after the deploy. `scraper pack` leaves them out of the catalog, so that the deploy's own pack is made at once.
6. **The first bundle** has the lists that the committed catalog's card links name, and no lounges, until `pack-refresh`.
7. **The golden pack** is written by `scraper/tests/pack/make_golden.py`; run it after a change of a fixture part or of the sample snapshot.
8. **Size:** all 143 seeded lounges on 25 lists, with 757 entries and 72 places, are 105 KB (10 KB compressed). When they were 59 KB, on a development machine's JVM the phone's reader took 82 ms the first time and under 8 ms after that; a phone is not measured.

## 15. The part `fx_rates` (D113, P78)

A small public table: what one unit of a currency was worth in rupees, by day. The server asks the source once a night, every phone downloads the same table with the pack, and the phone looks rates up in it. So nobody learns which payment, currency or day a phone was interested in.

```json
{"currencies":["AED","EUR","USD"],"days":[{"date":"2026-12-24","rates":[25294300,null,92893300]}],"format":1,"source":"ecb"}
```

- `currencies`: ISO 4217 codes, ascending, never `INR`. `days`: ascending, a date once; a day without quotes has no entry.
- `rates`: one entry per currency, in the order of `currencies`: **millionths of a rupee for one unit**, a whole number from 1 to 1,000,000,000,000, or `null` when that currency was not quoted that day.
- Canonical JSON (section 3). The part holds the 400 days up to its newest one: a year of milestones, and a month over.
- A reader refuses the pack when any of this is broken (`FxRatesTable`, `read_part`; both run [mutations.json](fixtures/pack/mutations.json)).
- **Looking up:** the rate of the day, else of the last day before it that has one, at most 7 days back (the longest gap in ten years of the source is 5). Never a later day.

**Source: the European Central Bank's euro foreign exchange reference rates,** `eurofxref-hist-90d.xml` (70 KB, no key). One file holds 90 days, so one request a night is enough and a missed night heals itself.

- **Terms** ([ECB](https://www.ecb.europa.eu/services/using-our-site/disclaimer/html/index.en.html), read 2026-12-25): free to reuse when reproduced accurately, with the ECB cited as the source and any change stated. Ours are stated here and in the app: rates are **crossed to the rupee** (euro to rupee divided by euro to the currency) and rounded. The app names the ECB wherever it explains an estimate.
- The rates are "for information purposes only", published about 16:00 CET on working days. They are not what a card network charges, which is why the app always shows an estimate as one.
- **Currencies at a fixed rate** to one the ECB quotes are worked out from it: AED, BHD, JOD, OMR, QAR, SAR (US dollar), BND (Singapore dollar), MOP (Hong Kong dollar), BTN and NPR (rupee). The rates are the official ones (`PEGS` in `scraper/fx/ecb.py`), checked on 2026-12-25 against the mid rates another central bank publishes (within 0.3%; BTN is not in that table).
- That is 39 of the 73 currencies the phone can read. The others (KWD, LKR, VND, EGP, BDT, TWD and more) have no rate, and a payment in one stays "not in rupees yet".
- **Looked at and not taken:** RBI/FBIL (four currencies, no terms for reuse found), the Swiss customs table (the data is a company's), the Polish central bank (all rights reserved), Ukraine's, Norway's and Russia's (about as many currencies, or no licence found).

**Assembling.** `scraper run` asks `FX_RATES_URL` (default: the file above) once, before its `pack` stage, and `next_part` joins, a later table's day replacing an earlier one's: the committed file, the newest pack's part, tonight's rates. A date after today is left out.

- **A rate that cannot be right is left out** (`screen` in `pack/fx_rates.py`): one more than 25% from the last believed rate of its currency (the largest one-day move in the bundled table is 9.5%). After 10 days without a believed rate the limit is a factor of two, so a real jump is taken up by itself; a wild figure never is. A known day keeps the rate it had when a later file lacks it or has it wrong. When the rupee itself is wrong every rate is, and the night adds nothing.
- **The review page's Runs** say of every night how new the newest rates are, why they were not fetched, and what was left out (`pipeline_runs.stats.fx_rates`: `error`, `newest`, `refused`).

- **A failure is no failure:** the source not answering, or answering something else, is logged (`fx.fetch_failed`), shown on Runs, and the pack keeps the days it has. Phones then use a rate up to 7 days old, and after that make no estimate until the table moves again.
- `scraper pack` and `scraper rollback` ask nothing and keep the days there are. So a deploy with an older file loses none.
- On working days the table changes, so there is a new pack nearly every night: 105 KB, 45 KB compressed.
- **The committed file** is refreshed with `scraper fx-rates` (`--history` reads the file since 1999, 8 MB), or by `pack-refresh`.

## 16. The part `wallets` (P95)

A prepaid wallet (a shop's own balance, such as Amazon Pay balance) prints no masked ending in its messages, so nothing in the text looks like an account. The phone knows a wallet by two things together: the header that sent the message, and the words that name the wallet. The list is a part of the pack, so a wallet is added without an app update.

```json
{ "format": 1,
  "providers": [
    { "id": "orchard-money", "name": "Orchard Money", "headers": ["ORCHRD"], "phrases": ["orchard money"] } ] }
```

- **Hand-edited** (`data/pack/wallets.json`), shipped as committed. Sources and how to add one: [data/README.md](../../data/README.md).
- `id`: a slug (lower-case letters and digits, single hyphens), at most 40 characters. It stays for good: what the phone stores will name it. `name`: what the app shows, ASCII, at most 40.
- `headers`: normalised as in `bank_senders`. **A header may be under several providers**, and may also be a bank's or a business's in the two sender parts. Which of them counts for a message is for the admission rules of phone-data-model.md; no rule across parts looks at it.
- `phrases`: lower-case words of `a-z` and `0-9` with single spaces, 4 to 40 characters, at least one letter.
- **Not general words alone.** A phrase made only of words like "wallet", "balance", "money" or "your" is refused, because anybody's offer prints them. The whole list is the `not` of `$defs/wallet_phrase`, and `WalletDirectory` has the same words; `mutations.json` holds the two together.
- **No phrase in another provider's,** as the same or as whole words inside it: such a phrase could never tell the two apart.
- At most 200 providers, each with 1 to 32 headers and 1 to 32 phrases. Provider ids, headers and phrases ascending, each once. The list of providers may be empty.
- **Matching** (`WalletDirectory.match`): the text in lower case, with every run of characters that are no letter, mark or digit read as one space, holds the phrase as whole words. "Orchard-Money" names it, "orchard moneyback" does not. The answer is the one provider of that header that is named; none or several give no answer.
- **The part is required,** like the other ten: a pack without it, or with a part that breaks a rule, is refused whole.
- **Used by** the sender directory and the wallet test: which messages are read is in [phone-data-model.md](phone-data-model.md) 8.5, "Wallets", and what a wallet is on the phone in 8.7. A changed part has the inbox read again, because what it did not name before was dropped (section 8).
- **The first release with the part:** production must have signed a pack that has it (deploy, then `scraper pack`, which the deploy runs), then `make pack-refresh`. Then read the diff, commit and tag. Until then `checkReleasePack` fails, and `pack-refresh` against a live pack without it answers `missing_part`.

## 17. The part `parse_rules` (P97)

The words by which the phone reads a message that no template matches: the detector, the admission test, the structural extractor, the wallet reader and the marks of two messages about one payment (phone-data-model.md 8.2, 8.5, 8.6). A bank that words its messages in a new way then needs a new pack, not a new app.

```json
{ "format": 1, "lists": { "money_out": ["spent", "debited", "txn of"], "failed": ["declined", "could not be"] } }
```

- **The words are data, the engine is code.** An entry is literal text: no pattern, no wildcard, no option. So a list cannot make a slow or a wrong pattern, and no reader needs a check for one. What is done with a list is named in the tables below and lives in `core-parsing` (`Wording` and what it holds).
- **Hand-edited** (`data/pack/parse_rules.json`), shipped as committed. How to add a wording, and when that is not enough: [data/README.md](../../data/README.md#parse-rules-packparse_rulesjson).
- **Entries:** `a-z` and `0-9`, with single spaces, hyphens, slashes or apostrophes between; 2 to 40 characters, at least one letter. The text is compared in lower case, and an apostrophe stands for both ways of writing it. 1 to 100 entries a list, none twice. The order in the file means nothing.
- **Every list is there** and no other: a missing, empty or unknown one refuses the pack, like every broken rule here.
- **Kinds.** `phrases`: whole words; an entry of nothing but everyday words ("to your card") is refused, because it would match in every message. `grammar`: whole words, everyday ones too. `single`: the same, one word each. `anywhere`: found inside longer words too ("convert" in "converted"), so 4 characters at least, and no everyday words alone. The everyday words are the `not` of `$defs/parse_phrases`, and `ParseRules` has the same ones.
- **One way only.** No entry is in two of `money_out`, `money_in`, `money_back`, `back_nouns`, nor in two of `wallet_out`, `wallet_in`, `wallet_back`; nor in one of these and in `failed`, `scheduled`, `initiated_words`, `not_made`, `wallet_failed` or `wallet_pending`.
- **Cores (●).** A list marked so has every word it shipped with in the code too (`WordList.core`), and what applies is both together. These are the lists where a missing word could book money wrongly or admit a message. An edit adds to them; taking one of those words out changes nothing until the app has a newer core. With a word fewer in one of the others, less is read, or a name, a kind of message or a mark of two messages about one payment is missed.
- **A word that says the opposite of its list is left out** (`ParseRules.isBarred`): one that a pack adds to a list that tells a payment and that holds a core word of another way the money went, of a payment not made or to come, of a code, an offer or another figure ("debited" in `money_in`, "is due" or "will be zapped" in `money_out`, "otp" in `txn_nouns`); a core word of a payment in a list that sets a figure or an ending aside; a word like "declined" in `naming_words`; and in `conditions` a word of the payment itself ("credited", "payment", "amount", "rs") or nothing but everyday words, which would hide every credit. The pack is not refused for it, because only the app knows its cores; a test proves that the shipped file has no such word.
- **The four `*_accounts` lists only label.** What they say is shown beside an account's name and nothing computes with it, so the worst a wrong word does is a wrong caption; they have no core. A word with "savings", "saving", "current" or "salary" in one is left out.
- **What this does not stop:** a new word that means something else than its list says. "Awaited" in `succeeded` books a debit that is awaited, as a wrong template would. So every new word comes with a message it must not read (data/README.md).
- **One reader a pack.** The phone compiles the lists once, when they are first needed, and a new pack with the same words (by the part's hash) keeps what is compiled. Nothing is compiled for a message.
- **Used by** nothing on the server yet. A changed part has everything read again (section 8), so a message the old words missed becomes an event.

**What stays in code,** and so needs an app release: the words that one more of would open the reader (`FixedWords`: marks of rupees; card and account words; "from", "to", "for", "on" and the like before a card, an account or a wallet; the words for a bill; the footers where a payment's sentence ends, "if not done by you"; the words that make an "if" advice and no condition, "if not received contact us", and those a credit can hang on, "cancelled", "approved"; abbreviations whose dot ends no sentence); the shapes of amounts, masked endings, dates, times, references and UPI addresses; currencies and their marks, which the scrubber shares; the order of the rules, and what counts as one sentence; that an unknown sender's message must have an amount, a completed payment and a masked ending, is judged in memory, and is never read from a personal number or a promotional header.

**Amounts with no currency mark (D118; phone-data-model.md 8.8).** A new verb for `money_out`, `money_in` or `money_back` is read with a marked amount only. For "zapped 500" too, add it to the `unmarked_*` lists for the places where the bank prints it: each place is a list of its own, because "received 2" says less than "debited by 2". `txn_nouns` serve both. These lists only say which number is an amount; whether money moved is still for the lists above. No list lets an unmarked figure open an unknown sender.

**Names (`name_ends` to `plain_words`).** Before anything is decided, the deciding words inside a shop's or payer's name are taken out: "Rs 500 spent at CASHBACK STORE" is a payment, not an offer.

**Money and the payment**

| List | Kind | What the engine does with it |
|---|---|---|
| `money_out` ● | phrases | Money that left the card or account, and it is done: the message can be a spend |
| `money_in` ● | phrases | Money that came in, and it is done |
| `money_back` ● | phrases | Money that came back: a refund, also where `money_out` or `money_in` is in the sentence too |
| `back_nouns` ● | phrases | A noun for money back ("refund of Rs 500 credited") |
| `txn_nouns` ● | phrases | A payment told by a noun: "txn of Rs 500", "txn: Rs 500", and what `succeeded` can follow |
| `card_used` | phrases | "Card XX1234 ⟨used⟩ for Rs 500", "… at" |
| `withdrawal_nouns` | phrases | "⟨Withdrawal⟩ of Rs 500": money out told by a noun |
| `succeeded` | phrases | A payment noun with one of these is a payment that was made |
| `transfer_rails` ● | phrases | The payment went by bank transfer, not by card or UPI |
| `atm_words` ● | phrases | The payment was cash from a machine: rail ATM, and a card of no stated kind is a debit card |

**Amounts with no currency mark**

| List | Kind | What the engine does with it |
|---|---|---|
| `unmarked_moved` | phrases | "A/c XX1234 ⟨debited⟩ by 500": before "by", "with" or "for" and the number |
| `unmarked_told` | phrases | "You ⟨spent⟩ 500": right before the number, at the start of a sentence or after one of `unmarked_subjects` |
| `unmarked_subjects` | grammar | Who or what `unmarked_told` may be about: the reader, or money. Not "books received 2" |
| `unmarked_out` | phrases | "500 ⟨debited⟩ from", "… at": the number begins the sentence and the verb follows it |
| `unmarked_in` | phrases | "500 ⟨credited⟩ to", "… into": the same |
| `before_a_balance` | single | May stand before a balance's or limit's label for its unmarked number to be rupees ("your bal", not "daily limit") |
| `counted_things` ● | phrases | Earlier in the sentence, or before the label: the number counts these and is no money |
| `codes_and_requests` ● | phrases | Earlier in the sentence: the number is a code, or is asked for |

**Payments that were not made, or not yet**

| List | Kind | What the engine does with it |
|---|---|---|
| `failed` ● | phrases | The payment beside it was not made: no event |
| `future_auxiliaries` ● | grammar | Before "be" or "get" and a verb of `future_verbs`: the payment is to come |
| `future_verbs` ● | phrases | The verbs that can follow them. Every verb of `money_out`, `money_in` and `money_back` that a pack adds counts as one too |
| `scheduled` ● | phrases | The payment is to come |
| `initiated_words` ● | phrases | To come, unless the same sentence also states a completed payment |
| `mandate_words` ● | phrases | With `mandate_states`: a standing order was set up, nothing was paid |
| `mandate_states` ● | phrases | See `mandate_words` |
| `request_words` ● | phrases | With `request_states`: somebody asked for money |
| `request_states` ● | phrases | See `request_words` |
| `not_made` ● | phrases | Beside a payment that only a noun tells: it is no completed payment |
| `not_complete` ● | grammar | Beside a refund for a named payment: it is none yet |
| `conditions` ● | grammar | Before or after money in or back: a promise ("credited back if …", "on cancellation, …"), not what happened, unless what follows is advice, tells of the past, or the sentence says that the money came (phone-data-model.md 8.5) |
| `asked_for` ● | grammar | After a payment noun: the payment is asked for, not told ("to approve txn of") |
| `not_a_withdrawal` ● | phrases | Beside `withdrawal_nouns`: a request or a limit |

**One-time codes and offers**

| List | Kind | What the engine does with it |
|---|---|---|
| `otp_names` ● | phrases | The message gives a one-time code: never read, never stored |
| `offer_phrases` ● | anywhere | An advert, anywhere in the text: no event unless a payment is stated beside it |
| `offer_words` ● | phrases | The same, as whole words |
| `offer_invites` ● | phrases | At the start of a sentence with `offer_sells` or an amount: an offer |
| `offer_promises` ● | phrases | An offer wherever it is in the sentence |
| `offer_sells` ● | phrases | What makes an invitation an offer |
| `offer_topics` ● | phrases | A second amount in a sentence with one of these is not the payment's |
| `other_subjects` ● | phrases | The message is about a fee, an EMI or points: left to a template or the phone's model |

**Cards, accounts, balances and bills**

| List | Kind | What the engine does with it |
|---|---|---|
| `available_words` ● | phrases | The amount after it is what is left ("Avl Bal", "Avl Lmt") |
| `balance_words` ● | grammar | The amount after it is a balance |
| `balance_kinds` ● | phrases | May stand before `balance_words` ("closing balance") |
| `limit_words` ● | phrases | The amount after it is a credit limit |
| `outstanding_words` ● | phrases | The amount after it is what the card owes |
| `statement_words` ● | phrases | With a due amount: a card's statement |
| `due_cues` ● | phrases | The date after it is the due date |
| `pays_a_bill` ● | grammar | Money received on a card is the holder's own payment, not a shop's refund |
| `another_sum` ● | grammar | An amount beside one of these is not the same sum in another currency |
| `international_words` | phrases | With a payment noun: the payment was made abroad |
| `service_words` | grammar | Beside `international_words`: about a setting or a fee, not a payment |

**Whose money, and who was paid**

| List | Kind | What the engine does with it |
|---|---|---|
| `payee_cues` | single | The name after it is who was paid |
| `payer_cues` | single | The name after it is who paid |
| `other_party_words` ● | phrases | The ending after it is the other party's, never the user's card |
| `own_transfer_nouns` ● | phrases | "Your ⟨transfer⟩ to … was successful": one message more about a payment already told |
| `holding_words` ● | single | The number after it is a wallet's, loan's or policy's: no card and no account |
| `holding_account_words` ● | single | The same before the word "account" only ("rewards account") |
| `holding_mentions` ● | phrases | The balance in the message is not the card's or account's |
| `fund_words` ● | phrases | Units of a fund came in: the credit is not money |
| `numbered_things` ● | single | A masked number after it is an order's or a customer's, not an ending |
| `people_words` ● | single | The same with "id" or "no" between |
| `ppf_accounts` | phrases | Right before an account's word and ending, in brackets after it, or before the account's word in a deposit told with no ending: the account is labelled PPF (phone-data-model.md 8.7, "Kind of account") |
| `ssy_accounts` | phrases | The same: Sukanya Samriddhi |
| `rd_accounts` | phrases | The same: recurring deposit |
| `fd_accounts` | phrases | The same: fixed deposit |
| `party_stops` | grammar | A name ends before it, as a whole word |
| `party_stop_starts` | grammar | A name ends before a word that begins so ("ref" in "refno") |
| `not_a_party` | grammar | A phrase with one of these is not a name |
| `reference_labels` | phrases | The number after it is the payment's reference |

**Names that hold a deciding word**

| List | Kind | What the engine does with it |
|---|---|---|
| `name_ends` ● | single | A shop's or payer's name ends here when its words are taken out of the reading (below) |
| `naming_words` ● | single | Words that decide what a message is, but not inside a name ("CASHBACK STORE") |
| `outcome_words` ● | single | Words that say what became of a payment: a name with one is not taken out |
| `plain_words` ● | single | A name of these alone is no name |

**Which kind of message**

| List | Kind | What the engine does with it |
|---|---|---|
| `voucher_signs` | anywhere | With "lounge": a lounge voucher |
| `terms_signs` | anywhere | A change of terms |
| `statement_signs` | anywhere | With "statement": one was made |
| `emi_signs` | anywhere | With "EMI": a payment was turned into one |
| `points_signs` | anywhere | With "points": they were credited |
| `fee_words` | phrases | With `fee_signs`: a fee |
| `fee_signs` | anywhere | See `fee_words` |
| `due_signs` | anywhere | A reminder of a due payment |
| `balance_signs` | phrases | Before a balance or limit: a message about the balance |

**Wallets**

| List | Kind | What the engine does with it |
|---|---|---|
| `wallet_out` ● | phrases | Paid from the wallet |
| `wallet_in` ● | phrases | Came into the wallet |
| `wallet_added` ● | phrases | Those of `wallet_in` that the detector's own words lack: read as "credited" there |
| `wallet_back` ● | phrases | Came back to the wallet |
| `wallet_payment_nouns` ● | phrases | With `wallet_succeeded`: paid from the wallet |
| `wallet_succeeded` | phrases | See `wallet_payment_nouns` |
| `wallet_failed` ● | phrases | Not made: no event |
| `wallet_pending` ● | phrases | To come: no event |
| `wallet_conditions` ● | grammar | A condition or a promise: no event |
| `wallet_not_money` ● | phrases | Right after the amount: no money that moved ("Rs 50 off") |
| `wallet_savings` ● | phrases | Right after the amount of a payment: what was saved, not what was paid |
| `wallet_other_products` ● | grammar | Right after the wallet's name: another product of the same company |
| `wallet_other_balances` ● | grammar | Before a balance: not this wallet's |
| `wallet_balance_bounds` ● | phrases | Beside a balance: a bound, not what is there |
| `wallet_order_news` ● | phrases | News of an order whose payment was told before |
| `wallet_other_means` ● | phrases | Beside a payment: paid with that, or only partly from the wallet |
| `wallet_gift_words` | phrases | The credit is the provider's gift, not the user's money |
| `wallet_offer_things` | phrases | An expiry date beside one of these is not the credit's |
| `wallet_name_ends` | grammar | A shop's name ends before it |
| `wallet_not_a_party` | grammar | A phrase with one of these is not a shop's name |
| `wallet_generic_names` | single | A name of these alone is no name ("our store") |
| `unlisted_wallet_verbs` ● | phrases | Money moved in a wallet no list has: the message is dropped, not queued |

**Two messages about one payment**

| List | Kind | What the engine does with it |
|---|---|---|
| `step_received` | phrases | Of a bank's two messages about one card payment: the one that says it was received |
| `step_taken_in` | phrases | The same ("has been processed"), unless `step_credited` is there too |
| `step_credited` | phrases | The one that says it was credited to the card |
| `order_confirmed` | phrases | With "order": a wallet's second message about one payment |
