# syntax=docker/dockerfile:1
# Build context: repository root.  Multi-arch: docker buildx build --platform linux/arm64,linux/amd64
FROM python:3.12-slim-bookworm
COPY --from=ghcr.io/astral-sh/uv:0.9.18 /uv /usr/local/bin/uv
ENV UV_COMPILE_BYTECODE=1 UV_LINK_MODE=copy UV_PYTHON_DOWNLOADS=never \
    PYTHONUNBUFFERED=1
WORKDIR /app/scraper
COPY scraper/pyproject.toml scraper/uv.lock scraper/README.md ./
RUN uv sync --frozen --no-dev --no-install-project
COPY scraper/scraper ./scraper
RUN uv sync --frozen --no-dev
# extract and publish import jsonschema at runtime, but scraper/pyproject.toml
# lists it only in the dev group. Install it (and its own dependencies) at the
# exact versions pinned in uv.lock, without pytest/ruff. Harmless once
# jsonschema moves to [project].dependencies.
RUN uv export --frozen --only-group dev --no-hashes --no-annotate --no-header --no-emit-project \
      | grep -E '^(jsonschema|jsonschema-specifications|referencing|rpds-py|attrs|typing-extensions)==' \
      > /tmp/runtime-extra.txt \
 && uv pip install --python /app/scraper/.venv/bin/python --no-deps -r /tmp/runtime-extra.txt \
 && rm /tmp/runtime-extra.txt \
 && /app/scraper/.venv/bin/python -c "import jsonschema, scraper.extract.facts, scraper.publish.validate"
RUN useradd --system --uid 10001 scraper
USER scraper
ENV PATH="/app/scraper/.venv/bin:$PATH"
ENTRYPOINT ["scraper"]
CMD ["run"]
