# CLAUDE.md

trackky: tap-to-log tracker. Android app (`android/`, Kotlin + Compose + Room) syncs to a
Go server (`server/`, SQLite) on a Raspberry Pi; Grafana (`deploy/grafana/`) visualizes the
data. Everything runs on the home LAN via docker-compose (`deploy/`) behind Caddy (TLS).

## Layout

- `server/` Go module (`go 1.27`), pure-Go SQLite (`modernc.org/sqlite`, no cgo)
- `android/` Gradle project, minSdk 29
- `deploy/` docker-compose, Caddyfile, Grafana provisioning, `.env.example`
- `contract/` shared JSON fixtures for the sync API, checked by Go AND Kotlin tests
- `docs/api.md` the sync API spec; `docs/tasks/` task files; `scripts/` test, smoke, phone and Pi scripts
- `mise.toml` pinned tools (go, java 21, shellcheck, staticcheck, govulncheck), non-secret settings
  (`ANDROID_HOME`, `PI_SSH`, `PI_REPO`) and all tasks; personal overrides in git-ignored `mise.local.toml`

## Running things

Use `mise run <task>` (list them with `mise tasks`): `test`, `test:smoke`, `lint`, `ci`, `server:up`,
`server:down`, `phone`, `phone:logs`, `phone:connect`, `pi:update`, `pi:status`, `pi:logs`, `doctor`
(checks the machine, `--offline` skips network), `deps` (report-only: vulnerabilities and newer versions).
Run ad-hoc tool commands with `mise exec -- <cmd>` so the pinned versions are used.

## Task file format (docs/tasks/NNN-name.md)

- Goal (1-2 sentences)
- Files in scope / explicitly out of scope
- Acceptance criteria (testable, bullet list)
- Verify: exact commands (e.g. `cmake --build build && ctest --test-dir build -R foo`)
- Depends on: task IDs

Work only on files in scope. If a task needs something out of scope, stop and say so.

## Commits
- A subagent that finished a task commits its own work, once its Verify commands pass.
- Stage only the files you changed, by explicit path (`git add <paths>`), never `git add -A` or
  `git add .`: other agents may be working in the same tree at the same time.
- Before committing, check `git diff --cached --name-only`: no `.env`, `local.properties`,
  keystores, `*.db` or build output.
- One commit per task (follow-up fixes may be a separate commit). Subject like
  `Add home-screen widget (task 008)`, then a short bullet list of what changed. No AI
  attribution lines (no Co-Authored-By, no "Generated with").
- If the commit fails on `index.lock`, wait a moment and retry; never delete the lock file.
- Never push, amend, rebase or touch commits you did not make. Pushing is up to the user.
- Report the commit hash.

## Rules for every task

### Testing
- A task is done only when its tests exist, pass, and its Verify commands exercise the new
  behavior. A bug fix starts with a failing test.
- `./scripts/test-all.sh` runs every suite that the machine has tools for.
- Inject time (`Clock` interface in Go and Kotlin). No sleeps, no dependence on the real
  date or the machine's time zone in tests.
- Sync API changes update `docs/api.md` and the `contract/` fixtures in the same change.
- Test failure paths (offline, wrong token, server down, duplicates, malformed input),
  not only the happy path.
- Go: table-driven tests, `go test -race ./...`, `go vet`, `staticcheck`, `govulncheck`.
- Android: JVM unit tests for logic, Room DAO + migration tests (exported schemas),
  MockWebServer for networking, Lint and ktlint with warnings as errors.

### Tracing and troubleshooting
- Every sync request carries `X-Request-ID` (UUID) and `X-Client-Version`; the server logs
  the ID and echoes it in the response and in error bodies.
- Server logs: JSON via `log/slog`, level from `LOG_LEVEL`; include request ID, device,
  method, path, status, duration and counts. Errors are JSON `{error, code, request_id}`
  with a stable `code`.
- Server writes one `sync_log` row per sync attempt; startup logs version, commit, masked
  config, DB path and migrations applied; bad config exits with a clear message.
- App: rolling local log (Timber) of taps, widget/tile actions, syncs (with request ID)
  and crashes; Diagnostics screen can share logs.
- Rows carry `created_at`, `updated_at`, and events carry `source` (app, widget, tile).

### Security
- LAN only, no port forwarding. TLS via Caddy `tls internal`; the app pins the cert
  fingerprint after the user confirms it. Plain `http://` only when the user opts in, and
  only to private IP ranges (enforced in code).
- API token: 32 random bytes, from `.env` (git-ignored), compared in constant time.
  Never log secrets or request bodies; mask them in config output.
- Validate every input (UUIDs, sane timestamps, lengths, icon allow-list); cap bodies at
  1 MB; parameterized SQL only; set server timeouts; rate-limit auth failures per IP.
- On the phone, encrypt the token with an Android Keystore key, exclude it from
  backups, and keep it out of logs and shared diagnostics.
- Containers: non-root, read-only rootfs, `no-new-privileges`, `cap_drop: [ALL]`, images
  pinned by digest; only Caddy publishes ports; Grafana mounts the DB read-only.
- Android: export only what the system needs (widget receiver, tile service); R8 for
  release; signing keys never in the repo.
- No third-party analytics or crash SDKs. Minimal dependencies, pinned versions.
