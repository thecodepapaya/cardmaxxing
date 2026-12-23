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

FROM gcr.io/distroless/static-debian12:nonroot
WORKDIR /app
COPY --from=build /out/server /app/server
COPY db/migrations /app/db/migrations
COPY db/seeds /app/db/seeds
ENV MIGRATIONS_DIR=/app/db/migrations \
    SEEDS_DIR=/app/db/seeds
EXPOSE 8080 8081
USER nonroot:nonroot
ENTRYPOINT ["/app/server"]
