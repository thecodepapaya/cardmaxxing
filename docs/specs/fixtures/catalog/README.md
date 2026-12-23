# Catalog snapshot fixtures

Test vectors for [catalog-schema.md](../../catalog-schema.md). Every issuer, product, lounge, programme, sender and URL here is fictional (`example.com`); quotes in citations are invented and do not come from any real document.

| File | What it is |
|---|---|
| `sample-snapshot.json` | A realistic snapshot, version 128: three issuers, four products (credit, debit, a digital-only RuPay UPI card), twelve rules covering every shape and a dated devaluation (`nwb-aurora-credit.dom-lounge` v1 ends 2026-12-31, v2 starts 2027-01-01), four lounges (airport and railway) across four programmes, card-to-programme mappings that change on a date, six senders and a changelog. Valid against the schema and the cross-reference rules. |
| `sample-snapshot.sig.json` | Its detached signature envelope (section 6). `size_bytes` and `sha256` refer to the exact bytes of `sample-snapshot.json`, including its trailing newline. |
| `sample-snapshot.tampered.json` | The same file with one threshold changed (`3500000` → `3000000`), same length. Verification against the envelope must fail at the SHA-256 step, and the signature must also fail over its digest. |
| `test-signing-key.json` | The Ed25519 test key pair, key id `test-2026-01`: raw 32-byte public key (base64 and hex) and the 32-byte private seed (base64). **Test only.** Release builds must not ship or accept this key id. |

Verification recipe for tests (JVM 15+ has Ed25519 built in):

1. Read `sample-snapshot.json` as bytes; do not decode and re-encode it.
2. Check `size_bytes`, then `sha256` (lower-case hex) of those bytes.
3. Build the public key from the 32 raw bytes (on the JVM: X.509 prefix `302a300506032b6570032100` followed by the raw key, `KeyFactory.getInstance("Ed25519")`).
4. Verify the base64-decoded `signature` over the 32-byte digest (not over the file, not over the hex string).
