# syntax=docker/dockerfile:1
# The Pi admin page (tools/trk/cmd/trackky-admin). Build from the repo root:
#   docker build -f deploy/admin/Dockerfile -t trackky-admin:test .
# Multi-arch without emulation: the build stage runs on the build machine and cross-compiles; the
# final stage has no RUN steps.

FROM --platform=$BUILDPLATFORM golang:1.27-alpine@sha256:8a75a689dd0c842764e6df05ff6d8a06fd2c2824f3668352f747bef28e6b39fa AS build
WORKDIR /src/tools/trk
COPY tools/trk/go.mod tools/trk/go.sum ./
RUN go mod download
COPY tools/trk/ ./
ARG TARGETOS
ARG TARGETARCH
RUN CGO_ENABLED=0 GOOS=${TARGETOS} GOARCH=${TARGETARCH} \
    go build -trimpath -ldflags "-s -w" -o /out/trackky-admin ./cmd/trackky-admin

FROM gcr.io/distroless/static-debian12:nonroot@sha256:afa5c872c891853ca7fcf1f12c3edb23f7eeef36189728842dd51042ff57f7ab
COPY --from=build /out/trackky-admin /trackky-admin
# Compose runs it as the admin helper's uid (TRACKKY_ADMIN_UID/GID) so it can use the spool.
USER nonroot:nonroot
ENV LISTEN_ADDR=:8080 ADMIN_SPOOL=/spool
EXPOSE 8080
ENTRYPOINT ["/trackky-admin"]
