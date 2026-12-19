# 003 server-docker

## Goal
Run Caddy, the server and Grafana on the Pi with one `docker compose up`, hardened, over
HTTPS on the LAN.

## Scope
- In: `server/Dockerfile`, `server/.dockerignore`, `deploy/docker-compose.yml`,
  `deploy/Caddyfile`, `deploy/.env.example`, `scripts/smoke.sh`.
- Out: Grafana dashboards and provisioning content (004), Pi host setup (012).

## Acceptance criteria
- Multi-stage Dockerfile: Go build with `CGO_ENABLED=0`, version/commit via build args,
  final image distroless `nonroot`, builds for `linux/arm64` and `linux/amd64`.
- Compose: services `caddy`, `trackky-server`, `grafana` (plus a one-shot `caddy-init` that
  chowns Caddy's data volume so Caddy itself runs non-root); all base images pinned by digest;
  every service `read_only: true` (with tmpfs where needed), `security_opt:
  [no-new-privileges:true]`, `cap_drop: [ALL]` (only `caddy-init` adds `CHOWN`),
  `restart: unless-stopped`, json-file logging with `max-size`/`max-file`.
- Only Caddy publishes ports (443, and 80 only to redirect). Caddy serves `/api/*` to the
  server and everything else to Grafana, using `tls internal` for the host IP from `.env`.
- The `data` volume is read-write for the server and read-only for Grafana.
- Healthcheck on the server hits `/api/health` (the server binary gets a `-healthcheck` flag
  since distroless has no curl).
- `deploy/.env.example` lists every variable with a comment and no real secret;
  `deploy/.env` is git-ignored.
- `scripts/smoke.sh` starts the stack with a throwaway `.env` and volume, waits for health,
  checks HTTPS through Caddy (`curl -k`), confirms a wrong token gets 401, syncs
  `contract/sync_request.json`, checks the containers run as non-root, and always tears down.

## Verify
```
docker build -f server/Dockerfile -t trackky-server:test .
docker compose -f deploy/docker-compose.yml config -q
./scripts/smoke.sh
```

## Depends on
002
