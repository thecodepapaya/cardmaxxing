# Deploy: production runbook and checklist

The server side runs on one Oracle Cloud free-tier ARM VM with Docker Compose:

```
phone ──https──> Cloudflare ──https──> Nginx Proxy Manager (already on the VM, Docker)
                                             │  Docker network ${NPM_NETWORK}
                                             └─> cardmaxxing-api:8080   public API, and the review page
                                                                       under /review/ (Basic auth)
                                   api ──(internal network "db")──> Postgres
           systemd timer (03:00 IST) ──> deploy/scripts/nightly.sh ──> scraper run + backup
```

- **Entry point:** `compose.yaml` at the repo root. It `include:`s [docker-compose.yml](docker-compose.yml) with `deploy/.env`. From the repo root, plain `docker compose ...` and the `make` targets below act on the production stack.
- **This stack:** Postgres, the Go API, and the scraper (Compose profile `jobs`, run only by the nightly timer).
- **Not in this stack:** TLS, certificates, ports 80/443, HSTS, security headers and compression. They belong to the existing Nginx Proxy Manager (NPM) and Cloudflare.

Contents: [Files](#files) · [Commands](#commands) · [First deploy](#first-deploy) · [Review page](#review-page) · [Nginx Proxy Manager](#nginx-proxy-manager) · [Cloudflare](#cloudflare) · [TLS to the VM](#tls-to-the-vm) · [Origin lock-down](#origin-lock-down) · [Operations](#operations) · [Postgres major upgrade](#postgres-major-upgrade) · [Secret rotation](#secret-rotation) · [Production checklist](#production-checklist)

## Local development (not this stack)

To run the backend on your own machine for the emulator, use the separate dev stack, [dev/README.md](../dev/README.md). Everything else in this file is about production.

## Files

| Path | What |
|---|---|
| `compose.yaml` (repo root) | Entry point; includes `deploy/docker-compose.yml` with `deploy/.env` |
| `deploy/docker-compose.yml` | The production stack |
| `deploy/.env.example` → `deploy/.env` | Non-secret settings: hostnames, NPM network, key id, limits. It holds no secrets. |
| `deploy/secrets/` | One file per secret: `postgres_password`, `app_token`, `openrouter_api_key`, `review_password`, `snapshot_signing_key`, created by `init-secrets.sh`; and, optional and put there by you, `scrapingbee_api_key`. Gitignored. |
| `deploy/api.Dockerfile`, `deploy/scraper.Dockerfile` | Images. The build context is the repo root, filtered by the root `.dockerignore` allowlist. The scraper's holds `data/pack` too (`PACK_DIR`): the `pack` stage reads it all, extract its merchant code table. |
| `deploy/bundle.Dockerfile` | The `deploy` image: `compose.yaml`, `Makefile` and `deploy/` of one commit, which `deploy.sh` unpacks on the VM. Its own allowlist is next to it. |
| `deploy/scripts/` | `bootstrap-vm.sh`, `init-secrets.sh`, `deploy.sh` (switch images, roll back on failure), `nightly.sh`, `backup.sh`, `restore.sh`, `status.sh`, `gen-signing-key.sh`, `smoke.sh` and `smoke-deploy.sh` (local only) |
| `deploy/systemd/` | `cardmaxxing-nightly` (scraper and backup) and `cardmaxxing-deploy` (new images every 5 minutes), each a `.service` and a `.timer` |
| `deploy/compose.smoke.yml`, `deploy/smoke/` | Local smoke test only: an nginx stand-in for NPM behind Cloudflare, a fake OpenRouter and a docs server |
| `deploy/backups/`, `deploy/state/` | Dumps, plus the deploy and nightly status files, the previous Compose files and locks, on the VM. Gitignored. |

## Commands

Run from the repo root (on the VM, from `/opt/cardmaxxing`).

| Command | Does |
|---|---|
| `make secrets` | Creates any missing secret files; never changes an existing one. Fills in `SNAPSHOT_KEY_ID`, `SNAPSHOT_PUBLIC_KEY` and `SECRETS_GID` in `deploy/.env`. |
| `make deploy` | Deploys the newest commit CD published, now instead of at the next timer run. Waits if a deploy is already running. |
| `make up` | Needs the source code, so not on a VM set up as below. Saves the running images as `:previous` and builds the images here. Then starts db and api and waits until both are healthy, rolling back if the api is not. |
| `make status` | Shows container health, the last deploy, catalog freshness (the API's `/status`), the last nightly run and the newest backup. Exits 1 if anything is wrong. |
| `make logs` / `make ps` | Follows the api logs / lists the containers. |
| `make nightly` | Runs what the timer runs: the scraper (locked, with a timeout), then a backup. |
| `make scraper-once` | Runs the scraper once, with no lock and no backup. |
| `make pack` | Makes the data pack phones download now, so a decision on the review page need not wait for the night. Stores nothing when nothing changed. Every deploy and nightly run does it too. |
| `make backup` | Writes a dump to `deploy/backups/`, checks it and rotates old ones. |
| `make restore-verify` | Restores the newest dump into a scratch database, compares row counts with the live database, then drops the scratch database. |
| `make rollback` | Puts back the images and Compose files of the last healthy version before this one. |
| `make down` / `make down-volumes` | Stops the stack / also deletes the database volume. |
| `make compose-config` | Validates the config. Needs `deploy/.env` and the secret files. |
| `make smoke-deploy` | **Local only.** Tests the CD path against a throwaway registry: deploys, broken and interrupted releases, failures before the switch, locks, rollback, image clean-up, `bootstrap-vm.sh`. |
| `make smoke` | **Local only.** Runs the whole production stack with test secrets and checks about 80 things (see the top-level README). |

## First deploy

The VM runs published images, so it needs no git checkout and builds nothing. It must already have Docker with Compose 2.20 or later, Nginx Proxy Manager (NPM), `make` and `openssl`. The stack is limited to about 2 GB of memory (db 768 MB, api 256 MB, scraper 1 GB while it runs).

1. **Publish images.** Push to `main` and wait for the CD run to go green.
2. **Copy the deploy files to the VM,** from this repo on your computer:

   ```sh
   ssh VM 'sudo install -d -o "$(id -un)" -g "$(id -gn)" /opt/cardmaxxing'
   git archive HEAD compose.yaml Makefile deploy | ssh VM 'tar -x -C /opt/cardmaxxing'
   ```

   The rest runs on the VM in `/opt/cardmaxxing`, as a user in the `docker` group.
3. **Settings:** `cp deploy/.env.example deploy/.env`, then set `NPM_NETWORK` (`docker network ls`, often `<npm project>_default`), `API_HOST` and, for the [review page](#review-page), `REVIEW_PUBLIC_PATH=/review`.
4. **Secrets:** `make secrets`. It asks for the OpenRouter key and generates the rest. It prints the snapshot **public** key, which the app release needs.
5. **Start:** `make deploy`. The API applies migrations and seeds on its first start. If the first deploy fails there is nothing to roll back to: fix the cause it prints, then `deploy/scripts/deploy.sh pull sha-<commit>`.
6. **Timers:** `deploy/scripts/bootstrap-vm.sh` (uses sudo, safe to repeat). It checks Docker and the NPM network, installs the four `cardmaxxing-*` systemd units, and turns on the nightly timer (once the OpenRouter key is a real one) and, with `AUTO_DEPLOY=pull`, the deploy timer, which first checks 5 minutes later. With `--no-enable` it installs the units and leaves the timers as they are. It changes nothing else on the VM: no packages, swap or firewall.
7. **Proxy:** add the [NPM proxy host](#nginx-proxy-manager) for the API, set up [TLS to the VM](#tls-to-the-vm), then check that `https://$API_HOST/healthz` says `ok`. Check the [Cloudflare](#cloudflare) settings.
8. **First catalog:** `make nightly`, or wait for 03:00 IST. It also makes the first data pack; until then phones get 404. Then `make status` should say OK.
9. **App release,** only once [TLS to the VM](#tls-to-the-vm) is done: set the secrets and variables in [.github/AUTOMATION.md](../.github/AUTOMATION.md#secrets-and-variables) and push a `v*` tag.

Then open the [review page](#review-page): confirm the seeded lounges on **Lounges**, the banks and cards the scraper found on **Cards**, and assign unverified senders on **Senders**. **Banks** shows every bank, whether its site answers and the cards found.

## Review page

`https://$API_HOST/review/`, on the API's own hostname: no DNS record, proxy host or certificate of its own (D103).

Using it (P48; rules in docs/specs/server-interfaces.md 3.5):

- **Templates:** each row is one kind of bank message with an example; the coloured parts are what phones take from it. Approve it if they are right. **Problems** lists those that fail their example (they cannot be approved) or whose sender has no bank yet.
- **Search** on Cards, Banks, Senders and Templates works together with the filters.
- **Several cards at once:** tick cards of one bank, or "All ... listed here" under a filter or search, then Confirm, Reject or Set network. What cannot be decided is left and named with the reason.
- **Taking a decision back:** a rejected card or bank is under **Rejected** on Cards, a confirmed one under **Confirmed, not published yet** until the next nightly run. A published card cannot be taken back.
- More than 5 rows at once, "Undo all decisions" and "Discontinued" ask first, with the list of what would change.

- **Turn it on:** add `REVIEW_PUBLIC_PATH=/review` to `deploy/.env`, check that `API_HOST` there is the real hostname, then `docker compose up -d api`. Empty turns it off.
- **Check:** `curl -s -o /dev/null -w '%{http_code}\n' https://$API_HOST/review/` says `401`, and a browser asks for the login. `404` means it is off. "unexpected host name" (403) means `API_HOST` is wrong.
- **TLS first, if you can.** Until [TLS to the VM](#tls-to-the-vm) is done, the password crosses the internet from Cloudflare to the VM unencrypted. If you used the page before that, change the password afterwards.
  Until **Force SSL** is on, type `https://` yourself: an `http://` address would send the password unencrypted from your browser too.

What guards it:

- Every page needs the login, `/review/healthz` and `/review/status` included. With the path set, the API refuses to start without a password, or with a short one or one published in this repo.
- Ten wrong passwords lock that client out; then it gets one try every 90 s. The client is Cloudflare's `CF-Connecting-IP`, so this holds only with the [Origin lock-down](#origin-lock-down) in place.
  If you are locked out yourself: `docker compose restart api` clears it.
- It answers only to `API_HOST` (and `REVIEW_HOST`). A form sent from another site gets 403.
- Nothing is cached, indexed or framed, and no script runs.
- Optional, stronger: **Cloudflare Access** (Zero Trust, free for a few users) on `$API_HOST/review`, which adds an e-mail code or SSO before a request reaches the VM. Limit it to that path, or the app is locked out too.

### Review page login

HTTP Basic auth, user `owner` (`REVIEW_USER` in `deploy/.env`). `init-secrets.sh` generates the password; read it on the VM with `cat deploy/secrets/review_password`.

- **Choose your own:** `REVIEW_PASSWORD=... make secrets` before the file exists, 16 characters or more.
- **Change it:** `umask 027; printf '%s\n' '<new password>' > deploy/secrets/review_password; chgrp $SECRETS_GID deploy/secrets/review_password`, then `docker compose up -d --force-recreate api`.
- The old default (`cardmaxxing-review-default`, D82) is in this public repo's history. `deploy.sh` refuses to start with it.
- The API also refuses to start with no password on a non-loopback review listener, and rejects passwords under 16 characters.

## Nginx Proxy Manager

NPM forwards to the api over the shared Docker network. The api publishes no host port.

**The proxy host** (`API_HOST`): the API and, under `/review/`, the review page.

- Details:
  - Scheme `http`
  - Forward hostname `cardmaxxing-api`, port `8080` (NPM resolves it on the shared network; no host port)
  - **Block Common Exploits** on
  - Websockets off
  - Cache Assets **off**
- SSL: the Cloudflare Origin CA certificate, following [TLS to the VM](#tls-to-the-vm) step by step (**Force SSL** goes on last). **HTTP/2** on.
- Advanced, custom Nginx configuration:

  ```nginx
  # The API's largest request body is 8 KiB (POST /v1/templates/generate answers 413 above it);
  # the review page's forms fit in 16k too.
  client_max_body_size 16k;
  proxy_connect_timeout 5s;
  proxy_send_timeout 30s;
  # Template generation can wait on the model; the API's own write timeout is 60 s.
  proxy_read_timeout 75s;
  # The server keeps no personal data: do not log client addresses for the API.
  access_log off;
  add_header X-Content-Type-Options "nosniff" always;
  add_header Referrer-Policy "no-referrer" always;
  # Then the block from "Origin lock-down": allow Cloudflare, deny all.
  ```

  NPM's default log format records no request headers, so the `X-App-Token` and `Authorization` headers are never logged. With `access_log off` nothing is logged at all. Errors still go to NPM's error log.

**A hostname of its own for the review page** is possible and not needed: set `REVIEW_HOST` in `deploy/.env`, add a DNS record, and a second proxy host with the same settings to `cardmaxxing-api`, port `8081`. The page is at its root there.

NPM must pass the original `Host` header through (its default). The API's `REVIEW_ALLOWED_HOSTS` check depends on it.

## Cloudflare

The chain is client → Cloudflare → NPM → api.

- **DNS:** `API_HOST` as a proxied (orange cloud) A/AAAA record to the VM's public IP.
- **SSL/TLS: Full (strict)** for our hostname. See [TLS to the VM](#tls-to-the-vm).
- **Client address:** Cloudflare sets `CF-Connecting-IP` to the real client and overwrites any value the client sent. The API uses it for rate limiting (`CLIENT_IP_HEADER=CF-Connecting-IP`, the default in `.env.example`). It trusts the header only when the direct peer is a private address (NPM on the Docker network).
  - Without Cloudflare's header, the last `X-Forwarded-For` entry would be a Cloudflare edge address, and every user would share one rate-limit bucket.
  - The header is only trustworthy if nobody can reach NPM without going through Cloudflare: see [Origin lock-down](#origin-lock-down).
  - *Alternative:* make NPM rewrite the client address. Add `set_real_ip_from <each Cloudflare range>; real_ip_header CF-Connecting-IP;` to NPM, then set `CLIENT_IP_HEADER=` (empty) so the API uses the last `X-Forwarded-For` entry, which NPM then fills with the real client. The default set-up does **not** do this. It uses the header directly, which needs no NPM edits.
- **Caching:**
  - The API's cache headers are correct for a CDN:
    - `/v1/pack/parts/{sha256}` is `public, max-age=31536000, immutable`, with an ETag; its errors are `no-store`.
    - `/v1/pack/manifest` is `no-cache`, with an ETag, so a phone that has the newest pack gets a 304.
    - `POST /v1/templates/generate` (every status) is `no-store`, and so are `/healthz`, the review page and its 401/429 responses.
  - Cloudflare does not cache JSON on extension-less paths by default. Leave it that way: **no Cache Rules for API paths or `/review`**. The only safe optional one is "Eligible for cache", respecting the origin's headers, for URI paths that start with `/v1/pack/parts/`: a part is named by its hash, never changes and needs no token. Never for `/v1/pack/manifest`.
  - Nothing that depends on `X-App-Token` is cacheable.
- **HTML pages** (`/review/`, `/privacy-policy.html`): turn off **Rocket Loader** and **Email Address Obfuscation** for `API_HOST` (a Configuration Rule). They add scripts, which these pages refuse to run. Auto Minify no longer exists.
- **Bots and WAF:** the app cannot solve challenges.
  - **Bot Fight Mode must be off.** On the free plan, WAF rules cannot exempt traffic from it.
  - Add a WAF custom rule *Skip* (all remaining custom rules, rate limiting, managed rules, Super Bot Fight Mode where available) for `http.host eq "api.example.com"`.
  - Keep Security Level at its default; never "I'm Under Attack" on the API hostname.
- **Body size:** Cloudflare's upload limit (100 MB on Free) is far above ours (8 KiB), so it never limits the API.

## TLS to the VM

The zone's current mode is Flexible: Cloudflare calls the VM over plain HTTP, so the app token, scrubbed messages and the review page's password cross the internet unencrypted. **Do not point phones at the API (no app release, no `ApiTarget.PRODUCTION` build) until step 3 is done.**

These steps touch only CardMaxxing's own proxy host. Other sites on the VM and the zone's setting stay as they are, and the API stays reachable throughout.

1. **Certificate.** Cloudflare → SSL/TLS → Origin Server → Create Certificate. Hostname: `cardmaxxing.thecodepapaya.dev`; remove the wildcard it suggests. Keep the page open: the private key is shown once.
2. **NPM.** SSL Certificates → Add → Custom: paste the certificate and key, name it `cardmaxxing-origin`. Then edit **only** the `cardmaxxing.thecodepapaya.dev` proxy host → SSL → choose it. Leave **Force SSL off**: while Cloudflare still calls over HTTP, a redirect to HTTPS would loop.
3. **Cloudflare.** Rules → Configuration Rules → Create: when *Hostname equals* `cardmaxxing.thecodepapaya.dev`, set **SSL** to **Full (strict)**. Do not change SSL/TLS → Overview, which is for the whole zone. The VM's port 443 must be open to Cloudflare.
4. **Check, then force.** `curl -i https://cardmaxxing.thecodepapaya.dev/healthz` must say `200` and `ok`.
   - `526`: the proxy host has another certificate. `521` or `522`: port 443 is closed. Turn the rule off while you fix it.
   - When it is right, turn on **Force SSL** and **HSTS** (without subdomains) on that proxy host and check again.

The Origin CA certificate lasts up to 15 years and is trusted only by Cloudflare, so a browser that goes straight to the VM shows a warning; that is expected.

## Origin lock-down

Anyone who knows the VM's address can send it a request with our `Host` header, skip Cloudflare and forge `CF-Connecting-IP`, which the API uses for rate limits and for the review page's lockout. So the proxy host must accept only Cloudflare.

**Recommended, touches only our proxy host:** add this to its Advanced box. Ranges as published on 2026-12-24:

```nginx
# Cloudflare only: https://www.cloudflare.com/ips-v4 and /ips-v6
allow 173.245.48.0/20;
allow 103.21.244.0/22;
allow 103.22.200.0/22;
allow 103.31.4.0/22;
allow 141.101.64.0/18;
allow 108.162.192.0/18;
allow 190.93.240.0/20;
allow 188.114.96.0/20;
allow 197.234.240.0/22;
allow 198.41.128.0/17;
allow 162.158.0.0/15;
allow 104.16.0.0/13;
allow 104.24.0.0/14;
allow 172.64.0.0/13;
allow 131.0.72.0/22;
allow 2400:cb00::/32;
allow 2606:4700::/32;
allow 2803:f800::/32;
allow 2405:b500::/32;
allow 2405:8100::/32;
allow 2a06:98c0::/29;
allow 2c0f:f248::/32;
deny all;
```

- **Check:** `https://$API_HOST/healthz` still says `ok`, and from your computer `curl -k -o /dev/null -w '%{http_code}\n' --resolve $API_HOST:443:<VM public IP> https://$API_HOST/healthz` says `403`.
- **If Cloudflare gets 403 too,** NPM does not see the real source address (its error log shows a `172.x` one, as Docker does for IPv6). Remove the block and use the security list below.
- **Keep the ranges current.** Cloudflare changes them rarely and announces it. Every few months, and whenever some users get 403, compare: `curl -s https://www.cloudflare.com/ips-v4; echo; curl -s https://www.cloudflare.com/ips-v6`.

Stronger, but for the whole VM: allow ports 80 and 443 only from the same ranges in the Oracle VCN security list. It filters before traffic reaches the VM, unlike `ufw` or `firewalld`, whose rules do not apply to ports Docker publishes. **Other sites on this VM that are not behind Cloudflare would stop working,** so check them first.

Not set up: Cloudflare Authenticated Origin Pulls (mTLS), which also shuts out other Cloudflare customers' traffic, and Cloudflare Tunnel, which needs no open port at all.

## Operations

- **Nightly:** `cardmaxxing-nightly.timer` runs `nightly.sh` at 21:30 UTC (03:00 IST). `Persistent=true` runs a missed night after a reboot.
  - Lock: `deploy/state/nightly.lock` uses `flock` on Linux. A second start exits 75 with a clear log line. A deploy holds the same lock: the nightly run waits for it, and a deploy waits for the nightly run.
  - The scraper is stopped after `NIGHTLY_TIMEOUT` (default 5h; the systemd unit allows 6h30min in all). It is told that limit and shares it: fetch may use 45% of it and discover up to 60%, extract stops 30 minutes before the end, and reconcile, publish, lounges, headers, snapshot and pack always follow. The backup runs even if the scraper failed.
  - Stages: fetch, discover (cards from banks' listing pages), extract, reconcile, publish, lounges, headers (the operators' SMS header list), snapshot, pack. Exit 3 is a partial night: discover or extract left listing pages or documents for the next run, or the database is full (below). The nightly result is then `partial`, the job still exits 0, and `last_success` does not move.
  - Logs: `journalctl -u cardmaxxing-nightly`. The last result is in `deploy/state/nightly.status`.
  - Run it now: `sudo systemctl start cardmaxxing-nightly`. Timer state: `systemctl list-timers cardmaxxing-nightly.timer`.
- **Nightly budgets** (`deploy/.env`, read by the scraper; defaults from docs/specs/server-interfaces.md section 2). Reaching one is not a failure: what is left is done on a later night.

  | Setting | Default | Limits |
  |---|---|---|
  | `FETCH_MAX_REQUESTS` | 800 | HTTP requests a night to all sites, `robots.txt` included |
  | `FETCH_MAX_PER_HOST` | 60 | requests a night to one host |
  | `FETCH_HOST_DELAY_S` | 5 | seconds between two requests to one host |
  | `FETCH_OBEY_ROBOTS` | false | `true` enforces the sites' `robots.txt` rules; `false` requests every source regardless (below) |
  | `SCRAPINGBEE_MAX_CREDITS` | 300 | ScrapingBee credits a night; 0 is no cap (below). A `deploy/.env` that still says 0 has no cap |
  | `SCRAPINGBEE_MONTHDAY` | 1 | the one night of the month (1 to 28) that may spend credits; set but empty is every night |
  | `SCRAPINGBEE_PREMIUM` | true | `false` leaves out the premium proxy, 10 and 25 credits a page |
  | `FETCH_MAX_STORE_MB` | 100 | MB of new documents stored a night, counted as downloaded (the database compresses them) |
  | `DATABASE_MAX_MB` | 800 | size of the whole database at which fetch and discover add nothing more |
  | `DISCOVER_MAX_CALLS` | 30 | model calls a night for listing pages |
  | `DISCOVER_MAX_SOURCES_PER_PRODUCT` | 6 | sources discover may add for one card |
  | `SITEMAP_MAX_REQUESTS` | 80 | requests a night for banks' sitemaps, out of `FETCH_MAX_REQUESTS`; 0 turns them off, else 20 or more |
  | `SITEMAP_MAX_PAGES_PER_ISSUER` | 8 | pages known only from one bank's sitemap, asked for a night |
  | `SITEMAP_MAX_PAGES` | 80 | the same over all banks |
  | `EXTRACT_MAX_CALLS` | 150 | model calls a night for documents |
  | `LLM_MAX_COST_USD` | 2.00 | model cost a night, discover and extract together |
  | `HEADER_LIST_REFRESH` | true | look at the operators' SMS header list every night (below); `false` turns it off |
  | `HEADER_LIST_TOLERANCE_PCT` | 10 | a new list whose counts differ from the last by more is refused |

  - Time: whatever the budgets allow, the stages stop in time to publish inside `NIGHTLY_TIMEOUT`, so raising a budget or meeting a long backlog never costs a snapshot. A `deploy/.env` made before 2026-12-25 says `NIGHTLY_TIMEOUT=3h` with a 4-hour systemd unit; that is safe, only slower to catch up. **To set on the VM, when convenient:** first run `deploy/scripts/bootstrap-vm.sh`, which installs the 6h30 unit, then set `NIGHTLY_TIMEOUT=5h`. Never 5h with the old unit: systemd would kill the job before its backup.
  - Cost: `LLM_MAX_COST_USD` is a placeholder until real nights have been read. A reply that states no cost counts at a high estimate (`estimated_cost_usd`, log line `llm.cost_missing`), so the cap still ends the night. What a night used is in `pipeline_runs.stats` (`discover.model_usage`, `extract.model_usage`) and on the review page under Runs.
  - Politeness: one user agent, the budgets above, no retry of a refusal by our own requests. A source that failed 6 nights in a row, whatever the reason (a dead link too), is set `blocked` and stays off until you turn it on (below). The scraper reads each site's `robots.txt` first and honours a longer `Crawl-delay`, but does not enforce its rules unless `FETCH_OBEY_ROBOTS=true` ("robots.txt is not enforced", below); then a disallowed source is set `disallowed` and inactive, and a site whose `robots.txt` cannot be read is left alone that night. Do not lower `FETCH_HOST_DELAY_S` for real sites.
  - Sitemaps (P47): each bank's sitemap is read about once a week, without the model, and the card pages it names a few a night, so the first two to three weeks find new cards every night. Those cards say "found in the bank's sitemap" on `/discovered`; many are old cards the bank no longer sells, so the bank's confirm button leaves them out and each is confirmed on its own row. Their pages are large (0.5 to 2 MB each before the database compresses them), so watch the database size against `DATABASE_MAX_MB`. How each walk went: `SELECT issuer_id, result, card_pages, walked_at FROM issuer_sitemaps ORDER BY 1`.
  - The first nights: about 97 listing pages are due at once (18 of them on sites that refuse the scraper: errors, which do not make a run `partial`) and discover makes 30 model calls a night (a long page takes several), so the first nights end `partial` until every bank's page has been read. Cards found wait on the review page under **Cards** (`/discovered`); senders phones asked a template for wait under **Senders** (`/senders`). Nothing found reaches a snapshot before you confirm it there, and a card can be confirmed only once the nightly run has read a page or document of its own that states its fees, benefits or terms (P63): usually the night after it is found, until then it is "On hold: no terms page". **Banks** (`/banks`) shows which listing pages answer, refuse or were not read yet.
- **SMS header list** (D111). One request a night to `HEADER_LIST_URL`; a list of another size (76 MB; probably most nights, since headers are registered daily) is downloaded to the container's `/tmp`, read in about a minute within about 310 MB of the container's 1 GB, `/tmp` included, and gone when the stage ends. `/runs` says what became of it. "Refused" or "could not be read" costs nothing: the lists in use stay, and it is tried again the next night. If the reason names a bank, its registered name changed: scraper/README.md "The header list". Now, by hand: `docker compose --profile jobs run --rm scraper headers`. The list is right although it was refused: the same with `--accept`, then `make pack`.
- **ScrapingBee** (optional; decisions.md D110, D112). A bank's page that refuses the scraper is asked for through ScrapingBee: 1 credit, then 5 with JavaScript, then through the premium proxy 10, and 25 with JavaScript. Without a key this is simply off. To install the key, on the VM in `/opt/cardmaxxing`:

  ```sh
  (umask 077; read -rs KEY; printf '%s\n' "$KEY" > deploy/secrets/scrapingbee_api_key)   # paste the key, Enter
  make secrets      # gives the file the mode and group of the other secrets (0640) and fills in SCRAPINGBEE_KEY_FILE
  docker compose --profile jobs run --rm scraper fetch --retry-failed --dry-run   # the pages it will ask for
  docker compose --profile jobs run --rm scraper fetch --retry-failed             # once, now
  ```

  - `make secrets` is needed: the scraper is not root in its container and cannot read a file of mode 600.
  - The last command gives every `blocked`, script-only, failing or waiting page one try, premium included, on any day and whatever its hold. Without it a page waits for the next paid night and a `blocked` one for ever. It refuses to start while another scraper run is going, and a nightly run that starts while it is going fails for that night, so keep clear of the nightly hour. What it read is used by the next nightly run.
  - **One paid night a month.** The nightly run spends credits only on the night of `SCRAPINGBEE_MONTHDAY` (the 1st, 03:00 IST). On the others a page that needs ScrapingBee waits, which is no failure; `/runs` says how many. When the VM was off that night, the next nightly run is the paid one. By hand, on any day: `fetch --retry-failed` as above, or `fetch --paid` (`run --paid` for all stages) for what is due. A `SCRAPINGBEE_WEEKDAY` line left in `deploy/.env` is ignored; remove it.
  - **Credits.** `SCRAPINGBEE_MAX_CREDITS` in `deploy/.env` caps one night, runs by hand on the same date included; 0 is no cap, 300 the default. When the account is empty the scraper goes on without it. A page is bought at most once a week, and by the nightly run once a month. For one run with another cap (0: none), leaving `deploy/.env` as it is:

    ```sh
    docker compose --profile jobs run --rm -e SCRAPINGBEE_MAX_CREDITS=500 scraper fetch --retry-failed
    ```

    For some banks only, first the list (asks nothing, costs nothing), then the run:

    ```sh
    docker compose --profile jobs run --rm scraper fetch --retry-failed --issuer federal --issuer kvb --issuer nsdl-payments-bank --dry-run
    docker compose --profile jobs run --rm -e SCRAPINGBEE_MAX_CREDITS=300 scraper fetch --retry-failed --issuer federal --issuer kvb --issuer nsdl-payments-bank
    ```

    A run by hand asks again, and pays again, for what still fails: run it once.

  - **The worst paid night.** A page costs at most 1 + 5 + 10 + 25 = 41 credits, a PDF 11, and only if every step is billed: refusals are free, block pages that answer 200 are not. With the nine refusing banks:

    | What | Pages | Credits at most |
    |---|---|---|
    | listing pages | 18 | 738 |
    | pages from sitemaps, 8 a bank | 72 | 2,952 |
    | pages of cards you have not confirmed, 5 a bank | 45 | 1,845 |
    | refused sitemap files, 5 a bank, 1 credit each | 45 | 45 |
    | **together** | | **5,580** |

    Pages and documents of confirmed cards at those banks come on top, 41 or 11 each. Without premium (6 a page) the same night is 855. Without a cap, one such night can empty a small account.
  - **The cap decides.** With 300 the worst paid night is 300: 7 pages for which every step is billed, 30 that premium reads after free refusals, or 300 that need the first step. No page is begun that the cap could cut short; what it leaves out waits for the next paid night, a month later. So 300 is also the most the nightly runs spend in a month.
  - **A page nobody can read stops costing.** After premium credits brought nothing it rests until the next month's paid night, and after the third time it is `blocked` until you retry it by hand.
  - `/runs` shows requests, credits, pages read and credits left; `/banks` marks a listing page that is read "through ScrapingBee".
  - New key: replace the file, then `make secrets`. Stop using it: delete the file, then `make secrets`.
- **When the database is full.** Stored documents are never deleted, so the database only grows. At `DATABASE_MAX_MB` the run ends `partial` with that name in `pipeline_runs.error`; extract, publish and snapshot still work on what is there. Look first: `df -h /`, and `docker compose exec db psql -U app -d catalog -c "SELECT pg_size_pretty(pg_database_size(current_database()))"`. Then raise `DATABASE_MAX_MB` in `deploy/.env` (no restart needed). Leave room for the dumps: documents hardly compress, so one dump is about as large as the database, and with `BACKUP_MAX_MB` (1024) below two dumps' worth only the newest is kept. If the disk is short, turn off sources you do not need instead (`UPDATE sources SET active = false WHERE id = ...`).
- **Turn a source on again.** An applied seed file never runs twice, so do it in the database, after opening the page yourself. The failure count starts from zero again. A `disallowed` source needs nothing: the scraper turns it on itself unless `FETCH_OBEY_ROBOTS=true`, and with that setting it goes off again the same night.

  ```sql
  -- What is off, and why:
  SELECT id, fetch_state, consecutive_errors, origin, url FROM sources
   WHERE fetch_state IN ('disallowed', 'blocked') ORDER BY origin DESC, id;
  -- One source on again:
  UPDATE sources SET active = true, fetch_state = 'ok', consecutive_errors = 0, next_fetch_after = NULL WHERE id = 12;
  ```

- **robots.txt is not enforced.** The owner's decision of 2026-12-25 (decisions.md D100): every source, typed or found, is requested whatever its site's `robots.txt` says. Before it, 13 hand-typed sources were never read (list: [db/seeds/GAPS.md](../db/seeds/GAPS.md#sources-a-banks-robotstxt-used-to-keep-us-from)): 8 PDFs on `www.icici.bank.in` and `www.hsbc.bank.in` (`Disallow: *.pdf`), and 5 Axis sources because `www.axis.bank.in/robots.txt` is a redirect loop.
  - The first nightly run with this version turns every `disallowed` source on again by itself and fetches it; nothing to run by hand. On `/runs`, `stats.fetch.robots_ignored` counts the requests `robots.txt` forbids (expect 8 or more) and `robots_unreadable` still names `www.axis.bank.in`, which costs 6 requests a night of that host's 60.
  - To enforce `robots.txt` again: `FETCH_OBEY_ROBOTS=true` in `deploy/.env` (no restart; the next nightly run reads it). Those sources then go `disallowed` and inactive again on that night, and a host whose `robots.txt` cannot be read is left alone. Setting it back to `false` turns them on again.
  - Everything else about politeness is unchanged and still protects the sites: one user agent, the request budgets, `FETCH_HOST_DELAY_S` and a longer `Crawl-delay`, no retry of a 403 or 429, the 7-day hold and `blocked`.
- **Noticing failure (no external services):** `make status` exits 1 and says why. It checks:
  - db and api health;
  - the API's `/status`, which is `stale` when the catalog has not been proven current within `STATUS_MAX_SNAPSHOT_AGE` (default 36h) and `failed` when the last run failed;
  - nightly status older than 36h;
  - newest backup older than 36h.

  The same data is on the review page: `https://$API_HOST/review/status` (JSON).
- **Backups:** `backup.sh` (inside nightly, or `make backup`):
  - `pg_dump -Fc` to `deploy/backups/catalog-<UTC>.dump` plus `.sha256`, checked with `pg_restore --list`;
  - keeps the newest `BACKUP_KEEP_DAILY` (7);
  - before every deploy, a separate `predeploy-<UTC>.dump`, of which the newest `BACKUP_KEEP_DEPLOY` (3) stay;
  - all dumps together stay under `BACKUP_MAX_MB` (1024): the oldest go first. A dump that would leave too little disk space is refused;
  - keeps them on the VM only. An off-VM copy is not set up: the owner skipped it on 2026-12-23 (D83). `scp` a dump off the VM by hand if you want one elsewhere.
- **Restore test:** `make restore-verify`. Run it after changes and now and then.
- **Restore for real:** `deploy/scripts/restore.sh replace deploy/backups/<file>.dump --yes`. It stops the api, recreates the database, runs `pg_restore`, then starts the api and waits until it is healthy. A dump copied in from elsewhere restores the same way.
- **Update:**
  - Automatic after every push to `main` that changes what the VM runs: CD publishes the images and the `cardmaxxing-deploy` timer deploys them within about 5 minutes. If the new version is not healthy within 180 s, the last healthy one is put back. After either, `scraper pack` makes the data pack that version calls for; if that fails, the log and `make status` say so and the deploy stands. How it works: [.github/AUTOMATION.md](../.github/AUTOMATION.md#how-the-vm-gets-a-new-version).
  - Now: `make deploy`. Pause: `sudo systemctl disable --now cardmaxxing-deploy.timer`, or `AUTO_DEPLOY=off` and run `bootstrap-vm.sh` again.
  - **When the units change** (`deploy/systemd/`), run `deploy/scripts/bootstrap-vm.sh` once more; a deploy unpacks them but does not install them.
- **Roll back by hand:** `make rollback` (`:previous`), or `deploy/scripts/deploy.sh pull sha-<older>` for any older published commit. `pull` stays in force until a commit newer than any published so far; `make rollback` until one the VM has not tried yet.
  - A deploy removes the Postgres image the version before it used, unless some container on the VM uses it. Going back to that version pulls it again.
  - Migrations only move forward. Old images must tolerate a newer schema, so migrations are additive; CI refuses `DROP` and `RENAME` without a `-- destructive-ok: <why>` comment.
  - **Back across migration `0009`** (a version without the data pack): that version starts and stays healthy, so nothing rolls back again, but it has no `/v1/pack/*` and no `scraper pack` (the log and `make status` report the failed pack; ignore it). Its `/v1/catalog/latest` answers 500 while the newest snapshot is one the pack version stored, which has no signature. Its own next new snapshot ends that; at once: `docker compose --profile jobs run --rm scraper rollback --to <any older version> --reason "signed again"`. The packs stay in the database, and going forward again needs nothing.
  - **Back across migrations `0006` and `0007`** (any version without them): that scraper reads whole rows and fails on the new columns, and after 3 nights it gives up on every waiting document. So turn the nightly job off first and leave it off until you are forward again: `sudo systemctl disable --now cardmaxxing-nightly.timer`. The old API runs on the new schema. After rolling forward, `sudo systemctl enable --now cardmaxxing-nightly.timer`. If a nightly did run in between, list the documents it gave up on and requeue their sources (`docker compose --profile jobs run --rm scraper requeue --source ID --source ID`):

    ```sql
    SELECT e.source_id, e.attempts, e.last_error FROM document_extractions e
      JOIN sources s ON s.id = e.source_id AND s.last_sha256 = e.document_sha256
     WHERE e.status = 'failed' ORDER BY e.source_id;
    ```

    From this version on the scraper names its columns, so later additive migrations do not have this problem.
  - If a migration did damage data, restore the `predeploy` dump taken just before it.
- **Graceful shutdown:** on SIGTERM the API stops accepting new connections, finishes in-flight requests for up to `SHUTDOWN_TIMEOUT` (10s), then exits. Compose waits 20 s (`stop_grace_period`) before killing it. Postgres gets 60 s for its shutdown checkpoint.
- **Migrations** run at API start under a Postgres advisory lock, so two starts cannot race. Each file is applied once and recorded in `schema_migrations`.

## Postgres major upgrade

A new major (18 to 19) cannot read the old data. `deploy.sh` notices and refuses the release (`Postgres major upgrade` in `make status`), leaving the old version running; versions of the script from before that check try it, fail and roll back. If the VM still has such older scripts, ship the new ones first: deploy a release that has them and still names the old Postgres, then the one with the new major. These commands touch only CardMaxxing:

```sh
cd /opt/cardmaxxing
make backup                                       # note the file name it prints
make down-volumes                                 # deletes CardMaxxing's containers and database volume
deploy/scripts/deploy.sh pull sha-<new commit>    # empty database; the API fills in migrations and seeds
deploy/scripts/restore.sh replace deploy/backups/catalog-<stamp>.dump --yes
make status
```

- Before the first nightly run and any review there is nothing worth keeping but seeds: skip the backup and the restore.
- The API is down from the second command to the end. `deploy.sh` cannot go back across a major: to undo, run `make down-volumes`, `pull` the old commit and restore the same dump.

## Secret rotation

Each secret is a file in `deploy/secrets/`. Services read their secrets at start, so after replacing a file run `docker compose up -d --force-recreate <service>`. The scraper reads them on its next run. To write a new value: `umask 027; openssl rand -hex 24 > deploy/secrets/<name>; chgrp $SECRETS_GID deploy/secrets/<name>`.

| Secret | Procedure |
|---|---|
| `review_password` | Replace the file, recreate `api` ([Review page login](#review-page-login)). |
| `scrapingbee_api_key` | Make a new key in the ScrapingBee dashboard, replace the file, run `make secrets`. The next scraper run reads it. |
| `openrouter_api_key` | Create the new key at OpenRouter. `make secrets` asks for it only when the file is missing, so: `rm deploy/secrets/openrouter_api_key && make secrets && docker compose up -d --force-recreate api`. Then revoke the old key. If the file was a placeholder, run `deploy/scripts/bootstrap-vm.sh` afterwards: it turns on the nightly timer once the key is a real one (`sk-or-...`). |
| `app_token` | Built into the app (`ccAppToken`), and the API accepts one token. Build and install the app with the new token, then replace the file and recreate `api`. In between, only template generation from an old app fails (401); the data pack needs no token. |
| `postgres_password` | 1. `docker compose exec db psql -U app -d postgres -c '\password app'` (asks for the new password twice; it stays out of shell history). 2. Write the same value to the file. 3. Recreate `api`. `POSTGRES_PASSWORD_FILE` only matters on the first initialisation, so `make secrets` refuses to invent a password while the database volume exists. |
| `snapshot_signing_key` | The app pins public keys by key id, and a build can carry two keys (D61). **Always give a new key a new id:** the unchanged pack is made again only for another id, and phones find the key by it. **Overlap procedure:** 1. `make keygen KEY_ID=prod-2027-07`. 2. Release an app build with **both** keys: `-PccCatalogKeys='prod-2027-01=<old>,prod-2027-07=<new>'`. 3. Wait until your phones run it. 4. On the VM, put the new seed in `deploy/secrets/snapshot_signing_key`, and set `SNAPSHOT_KEY_ID` and `SNAPSHOT_PUBLIC_KEY` to the new pair in `deploy/.env`. 5. Recreate `api`. 6. `make pack` at once: it signs a new pack with the new key (until then the API answers 500, because it refuses to serve one signed with another key). 7. A later app release can drop the old key. If the file is lost, `make secrets` refuses to make another key while `SNAPSHOT_PUBLIC_KEY` is set: installed apps would reject it. `init-secrets.sh --force` overrides, then do this procedure. |

## Production checklist

**Done in the repo (verified by `make smoke` and by hand on a local Docker):**

- [x] One entry point (`compose.yaml`); the build context is an allowlist (no `.git`, `.tools`, `app/`, `.env`, secrets or backups).
- [x] Health checks: db (`pg_isready`) and api (`/app/server healthcheck`, the image has no shell). `depends_on` waits until db is healthy. `restart: unless-stopped`.
- [x] Graceful shutdown: SIGTERM drains in-flight requests (`SHUTDOWN_TIMEOUT` 10s, `stop_grace_period` 20s). The scraper runs with `init: true`.
- [x] CPU and memory limits and reservations for the smallest Ampere shape. Postgres is tuned (`max_connections=30` to match API pool 10 plus the scraper and backups; `shared_buffers=128MB`; data checksums; `shm_size` 128m).
- [x] Log rotation (json-file 10 MB × 5) on every service, the one-off scraper included.
- [x] Least privilege:
  - non-root everywhere (api 65532, scraper 10001, Postgres 70);
  - read-only root filesystems with tmpfs where needed;
  - `cap_drop: [ALL]`, no capabilities added, `no-new-privileges`.
- [x] Networks:
  - Postgres sits on an `internal` network: no route out, no published port.
  - The api has no host port and is reachable only on NPM's network and the internal one.
- [x] Secrets:
  - Compose file secrets, read through `*_FILE`;
  - none in images, build args, the environment or `docker inspect`;
  - the signing key is mounted only into the scraper.
- [x] Images:
  - pinned by version and multi-arch digest (Dependabot bumps them);
  - multi-stage builds; distroless static API; slim non-root scraper without uv;
  - OCI labels (source, revision);
  - built natively for the VM's CPU type, arm64 (CD).
- [x] Review page: Basic auth is required off loopback, failed logins are rate limited, it answers to an allowed host only, and forms from other sites are refused; tested on its own port and under `/review/`.
- [x] Client address behind Cloudflare: `CF-Connecting-IP`, trusted only from a private peer; spoofing is tested.
- [x] Migrations run once, under an advisory lock.
- [x] Backups:
  - checked dumps with rotation;
  - restore tested (`restore.sh verify` compares row counts);
  - off-VM copy: not set up, owner skipped on 2026-12-23 (D83).
- [x] Nightly job: systemd timer (`Persistent=true`), lock, timeout, journald, status file, `make status`.
- [x] CD (`make smoke-deploy`):
  - publishes images only after every server test passed;
  - the VM pulls by commit, backs up, waits for health, and rolls back images and Compose files to the last healthy version automatically;
  - a re-run of an old CD run cannot downgrade the VM.

**The owner must do by hand:**

- [ ] DNS: a proxied record for `API_HOST`.
- [ ] [TLS to the VM](#tls-to-the-vm): Origin CA certificate, Full (strict) for our hostname, Force SSL. **Before any phone uses the API.**
- [ ] [Origin lock-down](#origin-lock-down): the Cloudflare-only block on our proxy host. The review page's lockout depends on it.
- [ ] Cloudflare: Bot Fight Mode off, WAF *Skip* rule for the API host, Rocket Loader and Email Obfuscation off for the API host.
- [ ] NPM: a proxy host for the API.
- [ ] [Review page](#review-page): `REVIEW_PUBLIC_PATH=/review` in `deploy/.env`.
- [ ] VM: [First deploy](#first-deploy).
- [ ] App release: the secrets and variables in [.github/AUTOMATION.md](../.github/AUTOMATION.md#secrets-and-variables).

**Known limits:**

- One VM, no high availability. A reboot or a reclaimed free-tier VM means downtime. The app keeps working offline from its last catalog.
- Backups sit on the same disk as the database. An off-VM copy is not set up (owner skipped on 2026-12-23), so a lost or reclaimed VM loses them too.
- `CF-Connecting-IP` is only as trustworthy as the origin lock-down.
- With `REVIEW_PUBLIC_PATH` set, the review page is reachable from the internet behind one password (owner, D103). Cloudflare Access adds a second step.
- Not verified locally:
  - the arm64 runtime on the real VM (images build for arm64, and the local test host is arm64 Docker Desktop);
  - real Cloudflare and NPM behaviour (stood in by an nginx in the smoke test);
  - the systemd timers on the VM;
  - `app-release.yml` on GitHub.
