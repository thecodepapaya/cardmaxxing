# Top-level build/test/run targets. Run `make help`.
JAVA_HOME      ?= $(CURDIR)/.tools/jdk/Contents/Home
ANDROID_HOME   ?= $(CURDIR)/.tools/android-sdk
GRADLE_USER_HOME ?= $(CURDIR)/.tools/gradle-home
GRADLE_ENV     = JAVA_HOME=$(JAVA_HOME) ANDROID_HOME=$(ANDROID_HOME) GRADLE_USER_HOME=$(GRADLE_USER_HOME) PATH=$(JAVA_HOME)/bin:$$PATH
COMPOSE        = docker compose -f deploy/docker-compose.yml --env-file deploy/.env
PLATFORMS      ?= linux/arm64,linux/amd64

.PHONY: help build test run api-build api-test api-run scraper-build scraper-test scraper-run \
        app-build app-test db-up db-down images images-multiarch up down logs nightly backup keygen compose-config

help:
	@grep -E '^[a-z-]+:.*##' $(MAKEFILE_LIST) | sed 's/:.*##/\t/' || true
	@echo "Targets: build test run | api-{build,test,run} | scraper-{build,test,run} | app-{build,test} | images images-multiarch up down logs nightly backup keygen compose-config"

build: api-build scraper-build app-build  ## build every component
test: api-test scraper-test app-test      ## run every component's tests
run: up                                   ## run the server stack (db + api) with Compose

# ---- Go API ----
api-build:                                ## build api/bin/server
	cd api && go build -o bin/server ./cmd/server
api-test:
	cd api && go test ./...
api-run:                                  ## run API locally; needs env (see deploy/.env.example) e.g. `set -a; . deploy/.env; set +a`
	cd api && go run ./cmd/server

# ---- Python scraper ----
scraper-build:
	cd scraper && uv sync
scraper-test:
	cd scraper && uv run pytest
scraper-run:                              ## one nightly pipeline run against $$DATABASE_URL
	cd scraper && uv run scraper run

# ---- Android app (project-local JDK/SDK in .tools) ----
app-build:
	cd app && $(GRADLE_ENV) ./gradlew assembleDebug
app-test:
	cd app && $(GRADLE_ENV) ./gradlew test

# ---- Local database for development ----
db-up:                                    ## throwaway Postgres on localhost:5432 (user app, password dev, db catalog)
	docker run -d --name cardcatalog-dev-db -p 127.0.0.1:5432:5432 -e POSTGRES_USER=app -e POSTGRES_PASSWORD=dev -e POSTGRES_DB=catalog postgres:18-alpine
db-down:
	-docker rm -f cardcatalog-dev-db

# ---- Docker / deploy ----
compose-config:                           ## validate the Compose file
	$(COMPOSE) --profile jobs config -q
images:                                   ## build both images for this machine's architecture
	docker build -f deploy/api.Dockerfile -t cardcatalog-api:latest .
	docker build -f deploy/scraper.Dockerfile -t cardcatalog-scraper:latest .
images-multiarch:                         ## build both for arm64+amd64 (needs a buildx builder with multi-platform support)
	docker buildx build --platform $(PLATFORMS) -f deploy/api.Dockerfile -t cardcatalog-api:latest .
	docker buildx build --platform $(PLATFORMS) -f deploy/scraper.Dockerfile -t cardcatalog-scraper:latest .
up:
	$(COMPOSE) --profile jobs build scraper
	$(COMPOSE) up -d --build db api caddy
down:
	$(COMPOSE) down
logs:
	$(COMPOSE) logs -f api
nightly:                                  ## scraper run + backup (what host cron calls)
	deploy/scripts/nightly.sh
backup:
	deploy/scripts/backup.sh
keygen:                                   ## print a new snapshot signing key pair
	deploy/scripts/gen-signing-key.sh $(KEY_ID)
