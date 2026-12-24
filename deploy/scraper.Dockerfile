# syntax=docker/dockerfile:1
# Build context: repository root.  Multi-arch: docker buildx build --platform linux/arm64,linux/amd64
# Base images are pinned by version and multi-arch index digest; Dependabot (docker) bumps both.
# CI pins the same uv version (astral-sh/setup-uv `version:`): change them together.
FROM ghcr.io/astral-sh/uv:0.14.0@sha256:63f073253f2826c7776cfd6072c08003422c4ada0ed87c7edc734ad2358f2c7f AS uv

# Build stage: resolve and install the locked runtime dependencies into a venv.
FROM python:3.12.16-slim-bookworm@sha256:632b142d1919e68b62ff253ce73cec78dc0ea7ae7809f096f50e36311ac3d0b2 AS build
COPY --from=uv /uv /usr/local/bin/uv
ENV UV_COMPILE_BYTECODE=1 UV_LINK_MODE=copy UV_PYTHON_DOWNLOADS=never
WORKDIR /app/scraper
COPY scraper/pyproject.toml scraper/uv.lock scraper/README.md ./
RUN --mount=type=cache,target=/root/.cache/uv uv sync --frozen --no-dev --no-install-project
COPY scraper/scraper ./scraper
RUN --mount=type=cache,target=/root/.cache/uv uv sync --frozen --no-dev --no-editable
# extract and publish import jsonschema at runtime: fail the build if a runtime
# dependency is missing from the --no-dev environment.
RUN /app/scraper/.venv/bin/python -c "import jsonschema, scraper.extract.facts, scraper.publish.validate"

# Runtime: the same Python base without uv or build caches, non-root, read-only friendly.
FROM python:3.12.16-slim-bookworm@sha256:632b142d1919e68b62ff253ce73cec78dc0ea7ae7809f096f50e36311ac3d0b2
ARG VCS_REF=unknown
ARG SOURCE_URL=
LABEL org.opencontainers.image.title="cardmaxxing-scraper" \
      org.opencontainers.image.description="Nightly pipeline: fetch, extract, reconcile, publish, lounges, snapshot" \
      org.opencontainers.image.source="${SOURCE_URL}" \
      org.opencontainers.image.revision="${VCS_REF}" \
      org.opencontainers.image.licenses="NOASSERTION"
RUN useradd --system --uid 10001 --home-dir /nonexistent --no-create-home --shell /usr/sbin/nologin scraper
WORKDIR /app/scraper
COPY --from=build /app/scraper /app/scraper
ENV PATH="/app/scraper/.venv/bin:$PATH" \
    PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1
USER 10001:10001
ENTRYPOINT ["scraper"]
CMD ["run"]
