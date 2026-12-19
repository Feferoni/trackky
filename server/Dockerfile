# syntax=docker/dockerfile:1
# Build from the repo root:  docker build -f server/Dockerfile -t trackky-server:test .
# Multi-arch without emulation:  docker buildx build --platform linux/arm64,linux/amd64 ...

FROM --platform=$BUILDPLATFORM golang:1.27-alpine@sha256:8a75a689dd0c842764e6df05ff6d8a06fd2c2824f3668352f747bef28e6b39fa AS build
WORKDIR /src/server
COPY server/go.mod server/go.sum ./
RUN go mod download
COPY server/ ./
ARG TARGETOS
ARG TARGETARCH
ARG VERSION=dev
ARG COMMIT=unknown
RUN CGO_ENABLED=0 GOOS=${TARGETOS} GOARCH=${TARGETARCH} \
    go build -trimpath \
      -ldflags "-s -w -X main.version=${VERSION} -X main.commit=${COMMIT}" \
      -o /out/trackky-server ./cmd/trackky-server
# Empty data and backups dirs owned by nonroot (65532) so a fresh named volume is writable.
RUN mkdir /out/data /out/backups

# The final stage has no RUN steps so it builds for any target platform without emulation.
FROM gcr.io/distroless/static-debian12:nonroot@sha256:afa5c872c891853ca7fcf1f12c3edb23f7eeef36189728842dd51042ff57f7ab
COPY --from=build /out/trackky-server /trackky-server
COPY --from=build --chown=65532:65532 /out/data /data
COPY --from=build --chown=65532:65532 /out/backups /backups
USER nonroot:nonroot
ENV LISTEN_ADDR=:8080 DB_PATH=/data/trackky.db
EXPOSE 8080
ENTRYPOINT ["/trackky-server"]
