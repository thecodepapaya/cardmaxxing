# Deploy: production runbook and checklist

The server side runs on one Oracle Cloud free-tier ARM VM with Docker Compose:

```
phone ──https──> Cloudflare ──https──> Nginx Proxy Manager (already on the VM, Docker)
                                             │  Docker network ${NPM_NETWORK}
                                             ├─> cardmaxxing-api:8080   public API
                                             └─> cardmaxxing-api:8081   review page (Basic auth)
                                   api ──(internal network "db")──> Postgres
           systemd timer (03:00 IST) ──> deploy/scripts/nightly.sh ──> scraper run + backup
```

- **Entry point:** `compose.yaml` at the repo root. It `include:`s [docker-compose.yml](docker-compose.yml) with `deploy/.env`. From the repo root, plain `docker compose ...` and the `make` targets below act on the production stack.
- **This stack:** Postgres, the Go API, and the scraper (Compose profile `jobs`, run only by the nightly timer).
- **Not in this stack:** TLS, certificates, ports 80/443, HSTS, security headers and compression. They belong to the existing Nginx Proxy Manager (NPM) and Cloudflare.

Contents: [Files](#files) · [Commands](#commands) · [First deploy](#first-deploy) · [Review page login](#review-page-login) · [Nginx Proxy Manager](#nginx-proxy-manager) · [Cloudflare](#cloudflare) · [Origin lock-down](#origin-lock-down) · [Operations](#operations) · [Secret rotation](#secret-rotation) · [Production checklist](#production-checklist)

## Local development (not this stack)

To run the backend on your own machine for the emulator, use the separate dev stack, [dev/README.md](../dev/README.md). Everything else in this file is about production.

## Files

| Path | What |
|---|---|
| `compose.yaml` (repo root) | Entry point; includes `deploy/docker-compose.yml` with `deploy/.env` |
| `deploy/docker-compose.yml` | The production stack |
| `deploy/.env.example` → `deploy/.env` | Non-secret settings: hostnames, NPM network, key id, limits. It holds no secrets. |
| `deploy/secrets/` | One file per secret: `postgres_password`, `app_token`, `openrouter_api_key`, `review_password`, `snapshot_signing_key`. Created by `init-secrets.sh`. Gitignored. |
| `deploy/api.Dockerfile`, `deploy/scraper.Dockerfile` | Images. The build context is the repo root, filtered by the root `.dockerignore` allowlist. |
| `deploy/bundle.Dockerfile` | The `deploy` image: `compose.yaml`, `Makefile` and `deploy/` of one commit, which `deploy.sh` unpacks on the VM. Its own allowlist is next to it. |
| `deploy/scripts/` | `bootstrap-vm.sh`, `init-secrets.sh`, `deploy.sh` (switch images, roll back on failure), `nightly.sh`, `backup.sh`, `restore.sh`, `status.sh`, `gen-signing-key.sh`, `cd-ssh.sh` (GitHub's SSH entry point, optional), `smoke.sh` and `smoke-deploy.sh` (local only) |
| `deploy/systemd/` | `cardmaxxing-nightly` (scraper and backup) and `cardmaxxing-deploy` (new images every 5 minutes), each a `.service` and a `.timer` |
| `deploy/compose.smoke.yml`, `deploy/smoke/` | Local smoke test only: an nginx stand-in for NPM behind Cloudflare, a fake OpenRouter and a docs server |
| `deploy/backups/`, `deploy/state/` | Dumps, plus the nightly status file and locks, on the VM. Gitignored. |

## Commands

Run from the repo root (on the VM, from `/opt/cardmaxxing`).

| Command | Does |
|---|---|
| `make secrets` | Creates any missing secret files. Fills in `SNAPSHOT_KEY_ID`, `SNAPSHOT_PUBLIC_KEY` and `SECRETS_GID` in `deploy/.env`. |
| `make deploy` | Deploys the newest commit CD published, now instead of at the next timer run. |
| `make up` | Needs the source code, so not on a VM set up as below. Saves the running images as `:previous` and builds the images here. Then starts db and api and waits until both are healthy, rolling back if the api is not. |
| `make status` | Shows container health, the last deploy, catalog freshness (the API's `/status`), the last nightly run and the newest backup. Exits 1 if anything is wrong. |
| `make logs` / `make ps` | Follows the api logs / lists the containers. |
| `make nightly` | Runs what the timer runs: the scraper (locked, with a timeout), then a backup. |
| `make scraper-once` | Runs the scraper once, with no lock and no backup. |
| `make backup` | Writes a dump to `deploy/backups/`, checks it and rotates old ones. |
| `make restore-verify` | Restores the newest dump into a scratch database, compares row counts with the live database, then drops the scratch database. |
| `make rollback` | Puts back the images that ran before the last deploy. |
| `make down` / `make down-volumes` | Stops the stack / also deletes the database volume. |
| `make compose-config` | Validates the config. Needs `deploy/.env` and the secret files. |
| `make smoke-deploy` | **Local only.** Tests the CD path against a throwaway registry: deploy, broken release, rollback, SSH entry point. |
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
3. **Settings:** `cp deploy/.env.example deploy/.env`, then set `NPM_NETWORK` (`docker network ls`, often `<npm project>_default`), `API_HOST` and `REVIEW_HOST`.
4. **Secrets:** `make secrets`. It asks for the OpenRouter key and generates the rest. It prints the snapshot **public** key, which the app release needs.
5. **Timers and checks:** `deploy/scripts/bootstrap-vm.sh` (uses sudo, safe to repeat). It checks Docker and the NPM network, installs the nightly timer and, with `AUTO_DEPLOY=pull`, the deploy timer. It adds swap only on a VM with under 4 GB of RAM and turns on unattended security updates only if they are off.
6. **Start:** `make deploy`. The API applies migrations and seeds on its first start. If the first deploy fails there is nothing to roll back to: fix the cause it prints, then `deploy/scripts/deploy.sh pull sha-<commit>`.
7. **Proxy:** add the [NPM proxy host](#nginx-proxy-manager) for the API, then check that `https://$API_HOST/healthz` says `ok`. Check the [Cloudflare](#cloudflare) settings.
8. **First catalog:** `make nightly`, or wait for 03:00 IST. Then `make status` should say OK.
9. **App release:** set the secrets and variables in [.github/README.md](../.github/README.md#secrets-and-variables) and push a `v*` tag.

The review page is not reachable from outside until it has its own proxy host, so that can wait. When you want it: a DNS record for `REVIEW_HOST`, the second proxy host, then confirm the seeded lounges on **Seeded**.

## Review page login

HTTP Basic auth, user `owner` (`REVIEW_USER` in `deploy/.env`). `init-secrets.sh` generates the password; read it on the VM with `cat deploy/secrets/review_password`.

- **Choose your own:** `REVIEW_PASSWORD=... make secrets` before the file exists, 16 characters or more.
- **Change it:** `umask 027; printf '%s\n' '<new password>' > deploy/secrets/review_password; chgrp $SECRETS_GID deploy/secrets/review_password`, then `docker compose up -d --force-recreate api`.
- The old default (`cardmaxxing-review-default`, D82) is in this public repo's history. `deploy.sh` refuses to start with it.
- The API keeps its own guard: with no password it refuses to start on a non-loopback review listener, and it rejects passwords under 16 characters.

## Nginx Proxy Manager

NPM forwards to the api over the shared Docker network. The api publishes no host port.

**Proxy host 1: the API** (`API_HOST`)

- Details:
  - Scheme `http`
  - Forward hostname `cardmaxxing-api`, port `8080` (NPM resolves it on the shared network; no host port)
  - **Block Common Exploits** on
  - Websockets off
  - Cache Assets **off**
- SSL:
  - If the Cloudflare zone is in **Flexible** mode, choose no certificate and leave Force SSL **off**: Cloudflare then calls NPM over HTTP, and a redirect to HTTPS would loop forever. See [Cloudflare](#cloudflare) for what that costs.
  - Otherwise, a certificate valid for Cloudflare Full (strict): a Cloudflare Origin Certificate added as a Custom certificate (recommended), or Let's Encrypt with the DNS challenge.
  - With a certificate: **Force SSL** on, **HTTP/2** on.
  - **HSTS** on. Leave HSTS subdomains off unless every subdomain is HTTPS.
- Advanced, custom Nginx configuration:

  ```nginx
  # The API's largest request body is 8 KiB (POST /v1/templates/generate answers 413 above it).
  client_max_body_size 16k;
  proxy_connect_timeout 5s;
  proxy_send_timeout 30s;
  # Template generation can wait on the model; the API's own write timeout is 60 s.
  proxy_read_timeout 75s;
  # The server keeps no personal data: do not log client addresses for the API.
  access_log off;
  add_header X-Content-Type-Options "nosniff" always;
  add_header Referrer-Policy "no-referrer" always;
  ```

  NPM's default log format records no request headers, so the `X-App-Token` header is never logged. With `access_log off` nothing is logged at all. Errors still go to NPM's error log.

**Proxy host 2: the review page** (`REVIEW_HOST`)

- Forward to `cardmaxxing-api`, port `8081`, scheme `http`, with the same SSL settings.
- Advanced:

  ```nginx
  client_max_body_size 64k;
  add_header X-Frame-Options "DENY" always;
  add_header X-Content-Type-Options "nosniff" always;
  add_header Referrer-Policy "same-origin" always;
  ```

- What the API does on this listener:
  - Every page needs **HTTP Basic auth** ([Review page login](#review-page-login)). Wrong passwords are rate limited per client (10, then about one try every 90 s).
  - It answers only to `REVIEW_HOST`. Cross-origin form POSTs get 403.
  - The API refuses to start without a review password, because the listener is not loopback-only in Docker. `init-secrets.sh` always writes one.
- Optional, stronger:
  - An NPM **Access List** (allow only your IPs, or add a second password).
  - **Cloudflare Access** (Zero Trust, free for a few users) in front of `REVIEW_HOST`, which adds SSO or email OTP before the request reaches the VM.

NPM must pass the original `Host` header through (its default). The API's `REVIEW_ALLOWED_HOSTS` check depends on it.

## Cloudflare

The chain is client → Cloudflare → NPM → api.

- **DNS:** `API_HOST` and `REVIEW_HOST` as proxied (orange cloud) A/AAAA records to the VM's public IP.
- **SSL/TLS mode: Full (strict).** With "Flexible", Cloudflare talks to the origin over plain HTTP, so the app token and scrubbed messages cross the internet between Cloudflare and the VM unencrypted. The mode is zone-wide; to change it for one hostname only, add a certificate to its proxy host and a Cloudflare Configuration Rule that sets SSL to Full (strict) for that hostname. Turn on Always Use HTTPS. Minimum TLS 1.2.
- **Client address:** Cloudflare sets `CF-Connecting-IP` to the real client and overwrites any value the client sent. The API uses it for rate limiting (`CLIENT_IP_HEADER=CF-Connecting-IP`, the default in `.env.example`). It trusts the header only when the direct peer is a private address (NPM on the Docker network).
  - Without Cloudflare's header, the last `X-Forwarded-For` entry would be a Cloudflare edge address, and every user would share one rate-limit bucket.
  - The header is only trustworthy if nobody can reach NPM without going through Cloudflare: see [Origin lock-down](#origin-lock-down).
  - *Alternative:* make NPM rewrite the client address. Add `set_real_ip_from <each Cloudflare range>; real_ip_header CF-Connecting-IP;` to NPM, then set `CLIENT_IP_HEADER=` (empty) so the API uses the last `X-Forwarded-For` entry, which NPM then fills with the real client. The default set-up does **not** do this. It uses the header directly, which needs no NPM edits.
- **Caching:**
  - The API's cache headers are correct for a CDN:
    - `/v1/catalog/{version}` and its `/signature` are `public, max-age=31536000, immutable`; the snapshot also has an ETag.
    - `/v1/catalog/latest`, `/changelog` and `/v1/templates` are `no-cache`.
    - `POST /v1/templates/generate` (every status) is `no-store`, and so are `/healthz`, the review page and its 401/429 responses.
  - Cloudflare does not cache JSON on extension-less paths by default. Leave it that way: **no Cache Rules for API paths**. The only safe optional one is "Cache Everything" for `/v1/catalog/[0-9]+*`, which is immutable and needs no token.
  - Nothing that depends on `X-App-Token` is cacheable.
- **Review hostname:** turn off **Rocket Loader** and **Email Address Obfuscation** (Speed / Scrape Shield, or a Configuration Rule for `REVIEW_HOST`). They rewrite HTML. Auto Minify no longer exists.
- **Bots and WAF:** the app cannot solve challenges.
  - **Bot Fight Mode must be off.** On the free plan, WAF rules cannot exempt traffic from it.
  - Add a WAF custom rule *Skip* (all remaining custom rules, rate limiting, managed rules, Super Bot Fight Mode where available) for `http.host eq "api.example.com"`.
  - Keep Security Level at its default; never "I'm Under Attack" on the API hostname.
- **Body size:** Cloudflare's upload limit (100 MB on Free) is far above ours (8 KiB), so it never limits the API.

## Origin lock-down

**Recommended: allow ports 80/443 into the VM only from Cloudflare's ranges, in the Oracle VCN security list.**

- The security list filters before traffic reaches the VM, so Docker's iptables rules cannot bypass it. A host firewall can be bypassed that way: `ufw`/`firewalld` rules do not apply to ports Docker publishes (NPM's 80/443), which is the classic trap.
- Steps:
  1. Get the current ranges: `curl -s https://www.cloudflare.com/ips-v4; curl -s https://www.cloudflare.com/ips-v6`.
  2. Oracle Console → Networking → your VCN → the subnet's Security List (or the instance's NSG) → Ingress rules:
     - delete `0.0.0.0/0` for TCP 80 and 443;
     - add one stateful rule per Cloudflare CIDR for TCP 443 (and 80 if NPM still needs HTTP for redirects);
     - keep SSH (22), ideally limited to your own IP.
  3. Re-check the list every few months. Cloudflare rarely changes it.
- Check from a machine outside Cloudflare: `curl -m 5 -k https://<VM public IP>/healthz -H 'Host: api.example.com'` must time out.
- **Check first:** other sites on the same NPM that are **not** behind Cloudflare stop working. Put them behind Cloudflare too, or use the next option.

Also possible:

- **Cloudflare Authenticated Origin Pulls (mTLS):**
  - Upload Cloudflare's origin-pull CA to NPM.
  - Add `ssl_client_certificate /data/custom_ssl/cloudflare-origin-pull-ca.pem; ssl_verify_client on;` to the proxy hosts' Advanced config.
  - Turn on "Authenticated Origin Pulls" in Cloudflare SSL/TLS → Origin Server.
  - This protects per hostname without touching the firewall.
- **Cloudflare Tunnel (`cloudflared`):** strongest. It needs no inbound ports at all. Run `cloudflared` as a container on `NPM_NETWORK` (or point it straight at `cardmaxxing-api`) and close 80/443 completely. This is a bigger change to the existing NPM set-up, so it is not the default.

## Operations

- **Nightly:** `cardmaxxing-nightly.timer` runs `nightly.sh` at 21:30 UTC (03:00 IST). `Persistent=true` runs a missed night after a reboot.
  - Lock: `deploy/state/nightly.lock` uses `flock` on Linux. A second start exits 75 with a clear log line.
  - The scraper is stopped after `NIGHTLY_TIMEOUT` (default 3h). The backup runs even if the scraper failed.
  - Logs: `journalctl -u cardmaxxing-nightly`. The last result is in `deploy/state/nightly.status`.
  - Run it now: `sudo systemctl start cardmaxxing-nightly`. Timer state: `systemctl list-timers cardmaxxing-nightly.timer`.
- **Noticing failure (no external services):** `make status` exits 1 and says why. It checks:
  - db and api health;
  - the API's `/status`, which is `stale` when the catalog has not been proven current within `STATUS_MAX_SNAPSHOT_AGE` (default 36h) and `failed` when the last run failed;
  - nightly status older than 36h;
  - newest backup older than 36h.

  The same data is on the review page: `https://$REVIEW_HOST/status` (JSON).
- **Backups:** `backup.sh` (inside nightly, or `make backup`):
  - `pg_dump -Fc` to `deploy/backups/catalog-<UTC>.dump` plus `.sha256`, checked with `pg_restore --list`;
  - keeps the newest `BACKUP_KEEP_DAILY` (14);
  - keeps them on the VM only. An off-VM copy is not set up: the owner skipped it on 2026-12-23 (D83). `scp` a dump off the VM by hand if you want one elsewhere.
- **Restore test:** `make restore-verify`. Run it after changes and now and then.
- **Restore for real:** `deploy/scripts/restore.sh replace deploy/backups/<file>.dump --yes`. It stops the api, recreates the database, runs `pg_restore`, then starts the api and waits until it is healthy. A dump copied in from elsewhere restores the same way.
- **Update:**
  - Automatic after every push to `main` that touches the server: CD publishes the images and the `cardmaxxing-deploy` timer deploys them within about 5 minutes, or puts the old version back if the new one is not healthy within 180 s. How it works, and the SSH alternative: [.github/README.md](../.github/README.md#how-the-vm-gets-a-new-version).
  - Now: `make deploy`. Pause: `sudo systemctl disable --now cardmaxxing-deploy.timer`, or `AUTO_DEPLOY=off` and run `bootstrap-vm.sh` again.
  - A new image waits while the nightly run is active.
- **Roll back by hand:** `make rollback` (`:previous`), or `deploy/scripts/deploy.sh pull sha-<older>` for any older published commit. Either stays in force until a newer commit is published.
  - Migrations only move forward. Old images must tolerate a newer schema, and migrations are additive by convention.
- **Graceful shutdown:** on SIGTERM the API stops accepting new connections, finishes in-flight requests for up to `SHUTDOWN_TIMEOUT` (10s), then exits. Compose waits 20 s (`stop_grace_period`) before killing it. Postgres gets 60 s for its shutdown checkpoint.
- **Migrations** run at API start under a Postgres advisory lock, so two starts cannot race. Each file is applied once and recorded in `schema_migrations`.

## Secret rotation

Each secret is a file in `deploy/secrets/`. Services read their secrets at start, so after replacing a file run `docker compose up -d --force-recreate <service>`. The scraper reads them on its next run. To write a new value: `umask 027; openssl rand -hex 24 > deploy/secrets/<name>; chgrp $SECRETS_GID deploy/secrets/<name>`.

| Secret | Procedure |
|---|---|
| `review_password` | Replace the file, recreate `api` ([Review page login](#review-page-login)). |
| `openrouter_api_key` | Create the new key at OpenRouter, replace the file, recreate `api`, then revoke the old key. |
| `app_token` | Built into the app (`ccAppToken`), and the API accepts one token. Build and install the app with the new token, then replace the file and recreate `api`. In between, only template generation from an old app fails (401); catalog and template sync need no token. |
| `postgres_password` | 1. `docker compose exec db psql -U app -d postgres -c '\password app'` (asks for the new password twice; it stays out of shell history). 2. Write the same value to the file. 3. Recreate `api`. `POSTGRES_PASSWORD_FILE` only matters on the first initialisation. |
| `snapshot_signing_key` | The app pins public keys by key id, and a build can carry two keys (D61). **Overlap procedure:** 1. `make keygen KEY_ID=prod-2027-07` (new id). 2. Release an app build with **both** keys: `-PccCatalogKeys='prod-2027-01=<old>,prod-2027-07=<new>'`. 3. Wait until your phones run it. 4. On the VM, put the new seed in `deploy/secrets/snapshot_signing_key`, and set `SNAPSHOT_KEY_ID` and `SNAPSHOT_PUBLIC_KEY` to the new pair in `deploy/.env`. 5. Recreate `api`. 6. Re-sign the current catalog at once (the API refuses to serve a snapshot signed with another key): `docker compose --profile jobs run --rm scraper rollback --to <latest version> --reason "re-sign with prod-2027-07"`. 7. A later app release can drop the old key. |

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
- [x] Review page: Basic auth is required off loopback, failed logins are rate limited, it answers to an allowed host only, and CSRF checks stay.
- [x] Client address behind Cloudflare: `CF-Connecting-IP`, trusted only from a private peer; spoofing is tested.
- [x] Migrations run once, under an advisory lock.
- [x] Backups:
  - checked dumps with rotation;
  - restore tested (`restore.sh verify` compares row counts);
  - off-VM copy: not set up, owner skipped on 2026-12-23 (D83).
- [x] Nightly job: systemd timer (`Persistent=true`), lock, timeout, journald, status file, `make status`.
- [x] CD (`make smoke-deploy`):
  - publishes images only after every server test passed;
  - the VM pulls by commit, waits for health, and rolls back images and Compose files automatically.

**The owner must do by hand:**

- [ ] DNS: proxied records for `API_HOST` and `REVIEW_HOST`.
- [ ] Cloudflare: SSL **Full (strict)** (or accept Flexible, see [Cloudflare](#cloudflare)), Bot Fight Mode off, WAF *Skip* rule for the API host, Rocket Loader and Email Obfuscation off for the review host.
- [ ] Origin lock-down: Oracle security list limiting 80/443 to Cloudflare's ranges (or Authenticated Origin Pulls / Tunnel).
- [ ] NPM: a proxy host for the API, and one for the review page when wanted.
- [ ] VM: [First deploy](#first-deploy).
- [ ] App release: the secrets and variables in [.github/README.md](../.github/README.md#secrets-and-variables).

**Known limits:**

- One VM, no high availability. A reboot or a reclaimed free-tier VM means downtime. The app keeps working offline from its last catalog.
- Backups sit on the same disk as the database. An off-VM copy is not set up (owner skipped on 2026-12-23), so a lost or reclaimed VM loses them too.
- `CF-Connecting-IP` is only as trustworthy as the origin lock-down.
- Once it has a proxy host, the review page is reachable from the internet behind a password (owner decision, 2026-12-23). Add an Access List or Cloudflare Access for more.
- Not verified locally:
  - the arm64 runtime on the real VM (images build for arm64, and the local test host is arm64 Docker Desktop);
  - real Cloudflare and NPM behaviour (stood in by an nginx in the smoke test);
  - the systemd units on the VM;
  - `app-release.yml` and the SSH deploy job on GitHub.
