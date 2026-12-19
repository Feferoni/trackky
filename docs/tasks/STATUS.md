# Task status

Last updated 2026-12-19. Task specs are in this folder; project rules are in /CLAUDE.md.

## Done
| Task | Commit | Notes |
|---|---|---|
| 001 repo-skeleton | 297469a | `scripts/test-all.sh` runs the Go and Android suites, plus the smoke test with `--smoke`. The pre-push hook is not installed yet (`scripts/install-hooks.sh`). |
| 002 server-api | 57afb31, 1360a05 | Go 1.27. Follow-up fixes are included: `utc_offset_minutes` is required, and 401/429 attempts are written to `sync_log` (flood-guarded). |
| 005 android-skeleton | bd3faaf | Package `se.trackky`. Repository API: `logEvent`, `undoLast`, `todayCount`, `trackers`. |
| 006 android-main-ui | 35708cc | NavHost; add new screens via `overflowEntries` in `ui/nav/Navigation.kt`. Repository has `todayEvents` and `deleteEvent`. The `TrackkyData` interface lets tests use fakes. |
| 007 android-tracker-editor | 24152dd | 70 bundled Material Symbols in `se.trackky.icons` (`TrackerIcons`, `TrackerIcon(key)` composable to reuse in the widget and tile). Name uniqueness is enforced in a DAO transaction. Default icons are `package_2` and `eco`. |
| 003 server-docker | d1a1f92 + follow-up | Caddy runs as uid 10001 on 8443/8080 inside the container, after a one-shot `caddy-init` that chowns its volume. `API_TOKEN`, `GRAFANA_ADMIN_PASSWORD` and `TRACKKY_HOST` are required. Smoke test uses ports 18443/18080. |

## Next, in order
1. 004 grafana-dashboards and 008 widget, in progress. 004 must solve Grafana reading the WAL database from a read-only mount.
2. 012 pi-setup.
3. 009 qs-tile, 011 diagnostics, 010 sync. Run Android tasks one at a time, because they share navigation, the manifest and `AppContainer`.
4. 013 end-to-end-check last.

## Environment facts
- Go 1.27.5 is in /usr/local/go. staticcheck and govulncheck are not installed; run them with `go run honnef.co/go/tools/cmd/staticcheck@latest ./...` and `go run golang.org/x/vuln/cmd/govulncheck@latest ./...`.
- Android SDK: ~/Android/Sdk (`android/local.properties` points there and is git-ignored). Gradle runs on JDK 25 but compiles with JDK 21 (/usr/lib/jvm/java-21-openjdk-amd64). JDK 25 has no javac, so keep JDK 21 installed.
- No emulator. UI tests run on the JVM with Robolectric.
- Docker 29 works without sudo (docker.io, compose v2, buildx; no QEMU, so arm64 images are cross-compiled).
- Permission rules deny reading `**/.env` and `**/.env.*`, and that includes `deploy/.env.example`. The user edits that file.

## API details later tasks must respect (see docs/api.md)
- Timestamps are RFC 3339 UTC with milliseconds (`…T12:34:56.789Z`). UUIDs are lowercase. Icon keys match `[a-z0-9_]{1,64}`.
- A sync request is atomic: one invalid event gives a 422 and nothing is stored. Paging is 5000 rows per kind, signalled by `has_more`.
- The rate limit is 5 auth failures per IP per minute.
- Views: `events_local`, `daily_counts`, `last_event_per_day`. `weekday` is 0 for Sunday.

## How the work is run
- Each task goes to a Sonnet subagent, one task per agent. The prompt names CLAUDE.md, the task file, the files in scope, and the machine facts above.
- The subagent commits its own work once Verify passes, following the Commits section of CLAUDE.md. The main session re-runs Verify and reviews the result. Nobody pushes except the user.
