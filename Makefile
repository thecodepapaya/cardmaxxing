# Top-level build/test/run targets. Run `make help`.
# JAVA_HOME and ANDROID_HOME: from the environment, else Android Studio's JDK and the standard SDK location.
ANDROID_ENV    = . ./dev/android-env.sh
COMPOSE        = docker compose
VCS_REF        ?= $(shell git rev-parse --short HEAD 2>/dev/null || echo unknown)
IMAGE_LABEL_ARGS = --build-arg VCS_REF=$(VCS_REF)
PLATFORMS      ?= linux/arm64,linux/amd64

.PHONY: help build test run api-build api-test api-run scraper-build scraper-test scraper-run \
        app-build app-test db-up db-down seeds images images-multiarch secrets up deploy rollback down down-volumes \
        ps logs status scraper-once nightly pack pack-refresh backup restore-verify keygen compose-config smoke smoke-deploy

help:
	@grep -E '^[a-z-]+:.*##' $(MAKEFILE_LIST) | sed 's/:.*##/\t/' || true
	@echo "Targets: build test run | api-{build,test,run} | scraper-{build,test,run} | app-{build,test} | db-up db-down seeds | images images-multiarch secrets up deploy rollback down down-volumes ps logs status scraper-once nightly pack pack-refresh backup restore-verify keygen compose-config smoke smoke-deploy"

build: api-build scraper-build app-build  ## build every component
test: api-test scraper-test app-test      ## run every component's tests
run: up                                   ## run the production server stack (db + api) with Compose

# ---- Go API ----
api-build:                                ## build api/bin/server
	cd api && go build -o bin/server ./cmd/server
api-test:
	cd api && go test ./...
api-run:                                  ## run API locally; needs env (docs/specs/server-interfaces.md section 2), e.g. DATABASE_URL, APP_TOKEN, SNAPSHOT_*
	cd api && MIGRATIONS_DIR=$(CURDIR)/db/migrations SEEDS_DIR=$(CURDIR)/db/seeds go run ./cmd/server

# ---- Python scraper ----
scraper-build:
	cd scraper && uv sync
scraper-test:
	cd scraper && uv run pytest
scraper-run:                              ## one nightly pipeline run against $$DATABASE_URL
	cd scraper && uv run scraper run
PACK_API       ?= https://cardmaxxing.thecodepapaya.dev
pack-refresh:                             ## take the parts the server makes from the live pack into data/pack; needs KEYS='<keyId>=<base64 public key>'
	cd scraper && uv run scraper pack-refresh --api '$(PACK_API)' --keys '$(KEYS)'

# ---- Android app (the JDK and SDK installed on this machine: dev/android-env.sh) ----
app-build:
	$(ANDROID_ENV) && cd app && ./gradlew assembleDebug
app-test:
	$(ANDROID_ENV) && cd app && ./gradlew test

# ---- Local database for development ----
db-up:                                    ## throwaway Postgres on localhost:5432 (user app, password dev, db catalog)
	docker run -d --name cardmaxxing-dev-db -p 127.0.0.1:5432:5432 -e POSTGRES_USER=app -e POSTGRES_PASSWORD=dev -e POSTGRES_DB=catalog postgres:19-alpine
db-down:
	-docker rm -f -v cardmaxxing-dev-db

# The API applies SEEDS_DIR/*.sql only (no subdirectories). The seed SQL is generated
# at the top level of db/seeds (db/seeds/README.md); this exports exactly the files the
# API image bakes in, through the image's own seeds-export stage.
SEEDS_FLAT     ?= $(CURDIR)/deploy/build/seeds
seeds:                                    ## export the seed files the API image bakes in (db/seeds/*.sql) to deploy/build/seeds
	rm -rf $(SEEDS_FLAT)
	docker build -q -f deploy/api.Dockerfile --target seeds-export --output type=local,dest=$(SEEDS_FLAT) . >/dev/null
	@ls -1 $(SEEDS_FLAT)

# ---- Docker / deploy (production: compose.yaml -> deploy/docker-compose.yml; guide: deploy/README.md) ----
compose-config:                           ## validate the production Compose config (needs deploy/.env and deploy/secrets)
	$(COMPOSE) --profile jobs config -q
images:                                   ## build both images for this machine's architecture
	docker build -f deploy/api.Dockerfile $(IMAGE_LABEL_ARGS) -t cardmaxxing-api:latest .
	docker build -f deploy/scraper.Dockerfile $(IMAGE_LABEL_ARGS) -t cardmaxxing-scraper:latest .
images-multiarch:                         ## build both for arm64+amd64 (needs a buildx builder with multi-platform support)
	docker buildx build --platform $(PLATFORMS) -f deploy/api.Dockerfile $(IMAGE_LABEL_ARGS) -t cardmaxxing-api:latest .
	docker buildx build --platform $(PLATFORMS) -f deploy/scraper.Dockerfile $(IMAGE_LABEL_ARGS) -t cardmaxxing-scraper:latest .
secrets:                                  ## create deploy/secrets/* and fill SNAPSHOT_* / SECRETS_GID in deploy/.env (idempotent)
	deploy/scripts/init-secrets.sh $(KEY_ID)
up:                                       ## build images here, start db + api, roll back if the api never gets healthy
	deploy/scripts/deploy.sh save-previous
	$(MAKE) images
	deploy/scripts/deploy.sh local
deploy:                                   ## on the VM: deploy the newest images CD published now, instead of waiting for the timer
	DEPLOY_LOCK_WAIT=900 deploy/scripts/deploy.sh auto
rollback:                                 ## put back the images that ran before the last deploy
	deploy/scripts/deploy.sh rollback
down:                                     ## stop the stack (keeps the database volume)
	$(COMPOSE) --profile jobs down
down-volumes:                             ## stop the stack AND delete its database volume
	$(COMPOSE) --profile jobs down -v
ps:
	$(COMPOSE) ps
logs:
	$(COMPOSE) logs -f --tail 100 api
status:                                   ## containers, catalog freshness (/status), last nightly run, newest backup
	deploy/scripts/status.sh
scraper-once:                             ## one scraper run in its container, no backup, no lock
	$(COMPOSE) --profile jobs run --rm scraper run
nightly:                                  ## what the systemd timer runs: locked scraper run + backup
	deploy/scripts/nightly.sh
pack:                                     ## on the VM: make the data pack now (after a decision on the review page), no nightly run
	$(COMPOSE) --profile jobs run --rm scraper pack
backup:                                   ## pg_dump to deploy/backups, checked and rotated
	deploy/scripts/backup.sh
restore-verify:                           ## restore the newest backup into a scratch db and compare row counts
	deploy/scripts/restore.sh verify
keygen:                                   ## print a new snapshot signing key pair
	deploy/scripts/gen-signing-key.sh $(KEY_ID)
smoke:                                    ## local end-to-end check of the production Compose stack; removes everything after
	deploy/scripts/smoke.sh
smoke-deploy:                             ## local check of the CD path: registry, pull, switch, failed deploys, rollback, locks
	deploy/scripts/smoke-deploy.sh
