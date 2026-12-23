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
RUN useradd --system --uid 10001 scraper
USER scraper
ENV PATH="/app/scraper/.venv/bin:$PATH"
ENTRYPOINT ["scraper"]
CMD ["run"]
