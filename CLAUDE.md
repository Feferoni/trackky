# CLAUDE.md

trackky: tap-to-log tracker. Android app (`android/`, Kotlin + Compose + Room) syncs to a
Go server (`server/`, SQLite) on a Raspberry Pi; Grafana (`deploy/grafana/`) visualizes the
data. Everything runs on the home LAN via docker-compose (`deploy/`) behind Caddy (TLS).

## Layout

- `server/` Go module (`go 1.27`), pure-Go SQLite (`modernc.org/sqlite`, no cgo)
- `android/` Gradle project, minSdk 29
- `tools/trk/` Go module: the build, deploy and developer tool (`trk`); all tooling logic lives here, with
  table-driven Go tests behind one injectable command runner, not in shell scripts
- `deploy/` docker-compose (`docker-compose.yml` runtime, `docker-compose.build.yml` local builds), Caddyfile,
  Grafana image (dashboards and provisioning baked in), systemd units
- `.env` (git-ignored, mode 600) secrets and deploy settings for the local stack; `.env.example` documents
  every key. On the Pi it is `$PI_REPO/deploy/.env` (the stack runs from the checkout's `deploy/`; setup never moves or regenerates it). mise never loads it.
- `contract/` shared JSON fixtures for the sync API, checked by Go AND Kotlin tests
- `backlog/` the tasks (Backlog.md, one Markdown file per task; change tasks only through the `backlog` CLI);
  `backlog/docs/` the docs, shown on the board too: `api.md` the sync API spec, `pi-setup.md` the Pi runbook,
  `android-release.md` (edit them as normal files; keep the short header block at the top);
  `e2e/` Go end-to-end tests (build tag `e2e`, `mise run docker:test`); `scripts/` the pre-push hook
- `mise.toml` pinned tools (go, java 21, shellcheck, staticcheck, govulncheck), non-secret settings
  (`ANDROID_HOME`, `PI_REPO` = the Pi's checkout, `PI_SSH`) and all tasks; personal overrides in git-ignored `mise.local.toml`

## Running things

Use `mise run <task>` (list them with `mise tasks`). Task names say where they act:
`server:build|test|lint`, `android:test|lint|connect|keystore`, and per variant `android:` + `build|install|setup|logs` + `:debug|:release`, `docker:build|build:pi|up|down|logs|test`,
`pi:setup|deploy|rollback|status|logs`, `full:deploy:debug|release` (phone and signing checks, `pi:deploy`, then
`android:install:<variant>`, in that order), `env:gen`, `tools:build|test|lint`, `dev:doctor|deps`, and the aggregates
`build`, `test`, `lint`, `ci`. Build on the PC and ship: first `mise run pi:setup`, then `mise run pi:deploy`
(arm64 images are built here, sent over ssh, started on the Pi, health-checked; `pi:rollback` undoes it).
The Pi never builds and never pulls our images. New tooling logic goes into `tools/trk` with Go tests.
Run ad-hoc tool commands with `mise exec -- <cmd>` so the pinned versions are used.

## Tasks (Backlog.md, `backlog/`)

Tasks are Backlog.md cards (`TASK-NNN`). Use the pinned CLI: `mise exec -- backlog ...` (`backlog task view TASK-NNN`,
`backlog task list --ready`, `backlog task flow`). Never edit files under `backlog/` by hand. Cards up to TASK-047
were converted from the old `docs/tasks/NNN-name.md` files; their titles keep the old number (e.g. TASK-046 is "044").
Machine facts, API details agents must respect and how work is run: the doc "Environment facts and working rules"
(`backlog doc list`).

A card has:
- Description: goal (1-2 sentences), context, files in scope / explicitly out of scope
- Acceptance criteria: testable, one checkbox each
- Definition of Done: the Verify commands (exact, e.g. `CAP_MEM=8G capped mise run android:test`)
- Dependencies: other cards; labels by area (android, server, grafana, tools, deploy, docs)

An agent working a card: set it In Progress when starting (`backlog task edit TASK-NNN -s "In Progress"`), check each
acceptance criterion and DoD item as it is met, write a short final summary with the commit hash, then set it Done.
Commit the card's file under `backlog/` together with the work. Cards labelled `you` are for the user; leave them.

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
- `mise run test` runs the unit suites (server, Android, tools); `mise run ci` adds lint and the
  docker tests. `mise run docker:test` runs `e2e/` (real compose stack per test: own project name,
  ports and temp env; builds the images, needs Docker; `-tags e2e`). No test logic in shell. Run Go
  tests under `capped` with an explicit `-timeout`.
- Inject time (`Clock` interface in Go and Kotlin). No sleeps, no dependence on the real
  date or the machine's time zone in tests.
- Sync API changes update `backlog/docs/api.md` and the `contract/` fixtures in the same change.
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
- LAN or your own Tailscale tailnet only, no port forwarding. TLS via Caddy `tls internal`; the app pins the cert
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

<!-- BACKLOG.MD GUIDELINES START -->
<!-- backlog.md-instructions-version: 2.0.0 -->
<h2>Backlog.md</h2>
<p>This project uses Backlog.md for tasks (plans, acceptance criteria, Q&amp;A), drafts, milestones, docs and project decisions.</p>
<ul>
<li><code>backlog agent-instructions</code> — Start here for Backlog work.</li>
<li><code>backlog &lt;command&gt; --help</code> — Commands and options (record changes via CLI only).</li>
</ul>
<!-- BACKLOG.MD GUIDELINES END -->
