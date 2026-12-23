# syntax=docker/dockerfile:1
# Build context: repository root.  Multi-arch: docker buildx build --platform linux/arm64,linux/amd64
# Base images are pinned by version and multi-arch index digest; Dependabot (docker) bumps both.
FROM --platform=$BUILDPLATFORM golang:1.27.5@sha256:3e9fdd830830e9c6005d172aefd8a14aa1fd193c9975c6cb244b7810173f6d1a AS build
ARG TARGETOS TARGETARCH
WORKDIR /src/api
COPY api/go.mod api/go.sum ./
RUN --mount=type=cache,target=/go/pkg/mod go mod download
COPY api/ ./
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    CGO_ENABLED=0 GOOS=$TARGETOS GOARCH=$TARGETARCH \
    go build -trimpath -buildvcs=false -ldflags="-s -w" -o /out/server ./cmd/server

# The API's migration runner applies SEEDS_DIR/*.sql only (server-interfaces.md
# 3.2). The seed SQL is generated at the top level of db/seeds (db/seeds/README.md);
# its subdirectories hold only inputs. Those top-level files are copied as they are.
FROM scratch AS seeds
COPY db/seeds/*.sql /

# `docker build -f deploy/api.Dockerfile --target seeds-export --output <dir> .`
# writes just the seed files the image bakes in (make seeds, tests/e2e, smoke.sh).
FROM scratch AS seeds-export
COPY --from=seeds / /

# Runtime: distroless static, no shell, runs as uid 65532 (nonroot).
# The container health check is the binary itself: `/app/server healthcheck`.
FROM gcr.io/distroless/static-debian12:nonroot@sha256:afa5c872c891853ca7fcf1f12c3edb23f7eeef36189728842dd51042ff57f7ab
ARG VCS_REF=unknown
ARG SOURCE_URL=
LABEL org.opencontainers.image.title="cardmaxxing-api" \
      org.opencontainers.image.description="Go API: signed catalog snapshots, SMS templates, review page" \
      org.opencontainers.image.source="${SOURCE_URL}" \
      org.opencontainers.image.revision="${VCS_REF}" \
      org.opencontainers.image.licenses="NOASSERTION"
WORKDIR /app
COPY --from=build /out/server /app/server
COPY db/migrations /app/db/migrations
COPY --from=seeds / /app/db/seeds
ENV MIGRATIONS_DIR=/app/db/migrations \
    SEEDS_DIR=/app/db/seeds
EXPOSE 8080 8081
USER nonroot:nonroot
HEALTHCHECK --interval=10s --timeout=5s --start-period=60s --retries=3 CMD ["/app/server", "healthcheck"]
ENTRYPOINT ["/app/server"]
