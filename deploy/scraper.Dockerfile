# syntax=docker/dockerfile:1
# Build context: repository root.  Multi-arch: docker buildx build --platform linux/arm64,linux/amd64
# Base images are pinned by version and multi-arch index digest; Dependabot (docker) bumps both.
# CI pins the same uv version (astral-sh/setup-uv `version:`): change them together.
FROM ghcr.io/astral-sh/uv:0.14.0@sha256:63f073253f2826c7776cfd6072c08003422c4ada0ed87c7edc734ad2358f2c7f AS uv

# Build stage: resolve and install the locked runtime dependencies into a venv.
FROM python:3.15.3-slim-bookworm@sha256:d774b04182cb28e408cc2857045ca7de23fcd4e813e901ea7c7038c0f43c8017 AS build
COPY --from=uv /uv /usr/local/bin/uv
ENV UV_COMPILE_BYTECODE=1 UV_LINK_MODE=copy UV_PYTHON_DOWNLOADS=never
WORKDIR /app/scraper
COPY scraper/pyproject.toml scraper/uv.lock scraper/README.md ./
RUN --mount=type=cache,target=/root/.cache/uv uv sync --frozen --no-dev --no-install-project
COPY scraper/scraper ./scraper
# The headers stage needs to know which entities of the header list are which bank.
COPY db/seeds/senders/aliases.json ./scraper/headers/aliases.json
# uv keeps the wheel it built of this package while pyproject.toml is the same, so with the cache of an earlier build it would
# install old sources: build it anew.
RUN --mount=type=cache,target=/root/.cache/uv uv sync --frozen --no-dev --no-editable --reinstall-package scraper
# extract, publish and pack import jsonschema at runtime: fail the build if a runtime
# dependency is missing from the --no-dev environment.
RUN /app/scraper/.venv/bin/python -c "import jsonschema, scraper.extract.facts, scraper.publish.validate, scraper.pack.assemble"

# Runtime: the same Python base without uv or build caches, non-root, read-only friendly.
FROM python:3.15.3-slim-bookworm@sha256:d774b04182cb28e408cc2857045ca7de23fcd4e813e901ea7c7038c0f43c8017
ARG VCS_REF=unknown
ARG SOURCE_URL=
LABEL org.opencontainers.image.title="cardmaxxing-scraper" \
      org.opencontainers.image.description="Nightly pipeline: fetch, discover, extract, reconcile, publish, lounges, snapshot, pack" \
      org.opencontainers.image.source="${SOURCE_URL}" \
      org.opencontainers.image.revision="${VCS_REF}" \
      org.opencontainers.image.licenses="NOASSERTION"
RUN useradd --system --uid 10001 --home-dir /nonexistent --no-create-home --shell /usr/sbin/nologin scraper
WORKDIR /app/scraper
COPY --from=build /app/scraper /app/scraper
# The committed parts of the data pack (docs/specs/data-pack.md): the pack stage reads them all,
# extract mcc.json.
COPY data/pack /app/data/pack
ENV PATH="/app/scraper/.venv/bin:$PATH" \
    PACK_DIR=/app/data/pack \
    PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1
# extract refuses to run without the merchant code table: fail the build instead.
RUN python -c "import os; from scraper.core.config import pack_dir; from scraper.extract.mcc import load_table; load_table(pack_dir(os.environ))"
RUN python -c "from scraper.headers.parts import aliases_path, load_aliases; load_aliases(); assert aliases_path().parent.name == 'headers'"
USER 10001:10001
ENTRYPOINT ["scraper"]
CMD ["run"]
