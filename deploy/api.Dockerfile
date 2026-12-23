# syntax=docker/dockerfile:1
# Build context: repository root.  Multi-arch: docker buildx build --platform linux/arm64,linux/amd64
FROM --platform=$BUILDPLATFORM golang:1.27 AS build
ARG TARGETOS TARGETARCH
WORKDIR /src/api
COPY api/go.mod api/go.sum ./
RUN go mod download
COPY api/ ./
RUN CGO_ENABLED=0 GOOS=$TARGETOS GOARCH=$TARGETARCH \
    go build -trimpath -ldflags="-s -w" -o /out/server ./cmd/server

# The API's migration runner applies SEEDS_DIR/*.sql only, not subdirectories
# (server-interfaces.md 3.2), while the seed SQL lives in per-topic
# subdirectories. Flatten it here into one directory, in a fixed order:
# catalog entities first, then lounges, then templates (curated templates
# before templates-more, whose banks.sql reuses issuers seeded earlier).
# Names are stable, so each file is recorded once as seed:<name>.
FROM --platform=$BUILDPLATFORM alpine:3 AS seeds
COPY db/seeds /in
RUN set -eu; mkdir -p /out; i=10; \
    for d in catalog lounges templates templates-more/banks templates-more/cards; do \
      if [ -d "/in/$d" ]; then \
        for f in $(find "/in/$d" -maxdepth 1 -type f -name '*.sql' | sort); do \
          cp "$f" "/out/${i}_$(echo "$d" | tr / -)_$(basename "$f")"; \
        done; \
      fi; \
      i=$((i + 10)); \
    done; \
    find /in -maxdepth 1 -type f -name '*.sql' -exec cp {} /out/ \; ; \
    ls -1 /out

# `docker build -f deploy/api.Dockerfile --target seeds-export --output <dir> .`
# writes just the flattened seed files (make seeds; used for a bare-process API).
FROM scratch AS seeds-export
COPY --from=seeds /out /

FROM gcr.io/distroless/static-debian12:nonroot
WORKDIR /app
COPY --from=build /out/server /app/server
COPY db/migrations /app/db/migrations
COPY --from=seeds /out /app/db/seeds
ENV MIGRATIONS_DIR=/app/db/migrations \
    SEEDS_DIR=/app/db/seeds
EXPOSE 8080 8081
USER nonroot:nonroot
ENTRYPOINT ["/app/server"]
