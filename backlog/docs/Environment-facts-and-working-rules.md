---
id: doc-001
title: Environment facts and working rules
created_date: '2026-12-20T14:01:05Z'
---
### Environment facts
- Tools are pinned in `mise.toml` (go 1.27.5, java temurin 21, shellcheck 0.12.0, staticcheck 0.8.2, govulncheck 1.11.0). mise lives in ~/.local/bin and is not activated in non-interactive shells: use `~/.local/bin/mise run <task>` or `mise exec -- <cmd>`. Run `mise trust` once per checkout. `mise run dev:doctor -- --offline` checks the machine. `PI_SSH` goes in the git-ignored `mise.local.toml` (see `mise.local.toml.example`).
- Android SDK: ~/Android/Sdk (`android/local.properties` points there and is git-ignored). Under mise Gradle runs on the pinned Temurin 21; without mise it falls back to the system JDKs (JDK 25 has no javac, keep JDK 21 installed).
- No emulator. UI tests run on the JVM with Robolectric.
- Docker 29 works without sudo (docker.io, compose v2, buildx; no QEMU, so arm64 images are cross-compiled).
- Permission rules deny reading `**/.env` and `**/.env.*`, and that includes the root `.env.example`. The user edits that file; agents may only write it.
- Build and deploy (task 027a): `tools/trk` (Go) is the one tool; `mise run pi:setup` once, then `mise run pi:deploy` builds arm64 images on the PC (no QEMU: both Dockerfiles cross-compile), ships them with `docker save | zstd | ssh`, and starts them on the Pi from the checkout's `deploy/` folder (`$PI_REPO/deploy`, settings in `$PI_REPO/deploy/.env`, release tag in `release.env`). The Pi never builds. Local stack: `mise run docker:up` with the root `.env`. The local machine needs zstd and rsync for deploys (`dev:doctor` warns).
- Docker tests are Go (`e2e/`); no shell test harness remains. Run Go tests under memory caps (`capped go test ...` with `-timeout`).

### API details later tasks must respect (see backlog/docs/api.md)
- Timestamps are RFC 3339 UTC with milliseconds (`…T12:34:56.789Z`). UUIDs are lowercase. Icon keys match `[a-z0-9_]{1,64}`.
- A sync request is atomic: one invalid event gives a 422 and nothing is stored. Paging is 5000 rows per kind, signalled by `has_more`.
- The rate limit is 5 auth failures per IP per minute.
- Server schema is 5; 006 comes with 043. Views: `events_local`, `daily_counts`, `last_event_per_day` (043 adds `tracker_fields` and `daily_cost`). `weekday` is 0 for Sunday.

### How the work is run
- Each task goes to a Sonnet subagent, one task per agent. The prompt names CLAUDE.md, the task file, the files in scope, and the machine facts above.
- The subagent commits its own work once Verify passes, following the Commits section of CLAUDE.md. The main session re-runs Verify and reviews the result. Nobody pushes except the user.
