---
id: TASK-027
title: 027a build-and-deploy
status: Done
assignee: []
created_date: '2026-12-20T13:54:59Z'
updated_date: '2026-12-20T13:58:10Z'
field_updated_at:
  labels: '2026-12-20T13:58:10.211Z'
  content: '2026-12-20T13:58:10.437Z'
labels:
  - server
  - grafana
  - tools
  - deploy
  - docs
  - scripts
dependencies:
  - TASK-014
  - TASK-026
references:
  - docs/tasks/027a-build-and-deploy.md
ordinal: 60000
workflow_history:
  - at: '2026-12-20T13:54:59Z'
    status: Done
  - at: '2026-12-20T13:58:10Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
One build and deploy process, run from the PC: build arm64 images here, ship images and config to
the Pi over ssh, start them there, check health. All tooling logic lives in a tested Go program
(`tools/trk`); every entry point is a `mise run <target>:<action>` task named after where it acts.

### Why
A `git pull` + plain `docker compose up` on the Pi ran the old server image with the new dashboard
(bind-mounted from the repo), so every Grafana chart went empty. Building on the Pi is also slow.

### Scope
- In: `tools/trk/**` (new Go module, `go 1.27`), `mise.toml`, `mise.local.toml.example`, `.gitignore`,
  root `.env.example` (new; the agent writes it, nobody reads it back), `deploy/docker-compose.yml`,
  `deploy/grafana/Dockerfile` and `deploy/grafana/**` (bake dashboards + provisioning into the image),
  `deploy/systemd/**`, `server/Dockerfile` (only if needed for the arm64 build), `CLAUDE.md`
  (Layout / Running things), `docs/pi-setup.md` (rewrite for the new flow), `docs/tasks/STATUS.md`
  (environment facts). Removing: `scripts/phone.sh`, `scripts/pi.sh`, `scripts/doctor.sh`,
  `scripts/deps.sh`, `deploy/scripts/update.sh`, `deploy/scripts/gen-env.sh`, `deploy/scripts/backup.sh`,
  `deploy/scripts/restore.sh`, `deploy/scripts/_common.sh` and their shell tests, once ported.
- Out: `android/` sources and Gradle files, `server/` Go code, the sync API, `scripts/smoke.sh` and
  `scripts/test-backup.sh` (task 027b replaces them; keep them working until then — update the paths they
  use). Never read `.env`, `.env.*`, `deploy/.env` or `deploy/.env.example` (permission rules deny it).

### Verify
```sh
mise run tools:lint && mise run tools:test && mise run server:test && mise run server:lint
mise run docker:build:pi && docker image inspect trackky-server:$(git rev-parse --short HEAD) --format '{{.Architecture}}'
mise run docker:test        # existing smoke test against the new compose layout (incl. second up)
mise tasks
mise run dev:doctor -- --offline
```
(Do not run Gradle tasks: another agent uses Gradle at the same time. Do not ssh to the Pi.)
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 `tools/trk` (Go) — Standard library only (no ssh/docker Go libraries): it runs `ssh`, `rsync`, `docker`, `adb`, `git`, `zstd` through one injectable command-runner interface, so every command is unit-testable without those tools. Table-driven tests; `go vet`, `staticcheck`, `go test -race` clean.
- [x] #2 `tools/trk` (Go) — Structured, readable progress output (step name, duration, ✓/✗) and a `--verbose` flag that prints each external command (never secrets). Non-zero exit with a clear message on failure.
- [x] #3 `tools/trk` (Go) — Commands (subcommands of `trk`) — `pi deploy [--dirty] [--skip-tests]`: refuse a dirty tree unless `--dirty` (tag gets `-dirty`); unless `--skip-tests`, run the unit test tasks first; build `trackky-server:<tag>` and `trackky-grafana:<tag>` for `linux/arm64` with `docker buildx` (tag = short commit, `VERSION`/`COMMIT` build args set); for each image, skip the transfer if the Pi already has that image ID, else `docker save | zstd | ssh … 'zstd -d | docker load'`; rsync the deploy bundle (compose file, Caddyfile, systemd units, the arm64 `trk` binary) to `$PI_DIR` (default `~/trackky`), never `.env`; write `TRACKKY_TAG=<tag>` into `$PI_DIR/release.env` (previous value kept as `PREVIOUS_TAG`); run `docker compose up -d --remove-orphans` there (no build, `pull_policy: never` on the Pi); wait (bounded, 120 s default) for the server healthy and Caddy serving `/api/health`; print `compose ps`, the health JSON and the deployed tag. On failure: last 50 log lines of failing services, exit 1, and print the rollback command.
- [x] #4 `tools/trk` (Go) — Commands (subcommands of `trk`) — `pi rollback`: switch `release.env` to `PREVIOUS_TAG`, `up -d`, health check.
- [x] #5 `tools/trk` (Go) — Commands (subcommands of `trk`) — `pi status`, `pi logs [service]`.
- [x] #6 `tools/trk` (Go) — Commands (subcommands of `trk`) — `pi setup`: idempotent first-time setup over ssh: check docker/compose/zstd/rsync on the Pi (print the apt command if missing, never sudo by itself), create `$PI_DIR` (0700), move an existing `~/git/trackky/deploy/.env` to `$PI_DIR/.env` if `$PI_DIR/.env` does not exist (mode 0600; prints only which keys exist, never values), or generate a new one (`env gen` logic). Keep the existing Docker volumes (same compose project name `trackky`), so the database survives. Install the backup timer units pointing at `$PI_DIR`.
- [x] #7 `tools/trk` (Go) — Commands (subcommands of `trk`) — `env gen [--force]`: write `.env` (root of the repo locally, `$PI_DIR` on the Pi) with a 32-byte hex `API_TOKEN`, a random Grafana password and the deploy settings with defaults; mode 0600; refuses to overwrite without `--force`; prints only the keys.
- [x] #8 `tools/trk` (Go) — Commands (subcommands of `trk`) — `backup` / `restore <file>`: port of the shell scripts (VACUUM INTO via the server binary in the container, keep newest `BACKUP_KEEP`); runs on the Pi via the shipped binary and the systemd timer.
- [x] #9 `tools/trk` (Go) — Commands (subcommands of `trk`) — `android connect | install | logs`: port of `phone.sh` (start `adb nodaemon server` if no server answers — `adb start-server` hangs under WSL mirrored networking —, mDNS reconnect, timeouts on every adb call, `./gradlew installDebug`, launch `se.trackky`, logcat by pid).
- [x] #10 `tools/trk` (Go) — Commands (subcommands of `trk`) — `dev doctor [--offline]` and `dev deps`: port of `doctor.sh` / `deps.sh` (same checks; Pi check now `ssh $PI_SSH docker compose version`).
- [x] #11 Config — Root `.env` (git-ignored, 0600) holds the deploy settings and secrets for the local stack; on the Pi it is `$PI_DIR/.env`. `deploy/.env` is no longer used. Root `.env.example` documents every key (`API_TOKEN`, `GRAFANA_ADMIN_PASSWORD`, `TRACKKY_HOST`, `HTTPS_PORT`, `HTTP_PORT`, `TRACKKY_HTTPS_SUFFIX`, `BIND_ADDR`, `LOG_LEVEL`, `TOMBSTONE_RETENTION_DAYS`, `BACKUP_KEEP`) with which are required.
- [x] #12 Config — `mise.toml [env]` gains `PI_DIR` (default `~/trackky`, kept literal); `PI_SSH` in `mise.local.toml`. mise never loads `.env` (secrets stay out of the shell environment).
- [x] #13 Compose and images — Local stack: `docker compose --env-file .env -f deploy/docker-compose.yml` always rebuilds (`pull_policy: build`) the server and Grafana images. Pi: same compose file with an override (or variables) so images come from `TRACKKY_TAG` and are never built or pulled.
- [x] #14 Compose and images — Grafana image bakes in dashboards and provisioning (no bind mounts from the repo). Its plugin stage runs on `$BUILDPLATFORM` so `--platform linux/arm64` builds on this x86 machine without QEMU (it does not today). Verify: both images build for `linux/arm64` here and `docker image inspect` shows `arm64`. `server:build|test|lint`, `docker:build`, `docker:build:pi`, `docker:up|down|logs`, `docker:test` (runs `scripts/smoke.sh` until 027b), `android:build|test|lint|install|logs|connect`, `pi:deploy|rollback|status|logs|setup`, `env:gen`, `tools:test|lint`, `dev:doctor`, `dev:deps`, and aggregates `build`, `test` (server + android + tools + remaining script tests), `lint`, `ci` (`lint` + `test` + `docker:test`). `trk` is run via `go run ./tools/trk` or a cached build. Remove the old task names and `scripts/test-all.sh` (its job moves into `test`/`ci`).
- [x] #15 Docs — `docs/pi-setup.md`: Pi needs only Docker + compose, ssh key login, zstd, rsync; first time `mise run pi:setup`, then `mise run pi:deploy`; rollback; backups; troubleshooting.
- [x] #16 Docs — `CLAUDE.md` Layout and Running things list the new tasks and that tooling logic goes in `tools/trk` with Go tests, not shell.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit bfc25e7
<!-- SECTION:FINAL_SUMMARY:END -->
