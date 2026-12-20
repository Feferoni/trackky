# Task status

Last updated 2026-12-20 (after task 045). Task specs are in this folder; project rules are in /CLAUDE.md.

## Done
| Task | Commit | Notes |
|---|---|---|
| 001 repo-skeleton | 297469a | `scripts/test-all.sh` runs the Go and Android suites, plus the smoke test with `--smoke`. The pre-push hook is not installed yet (`scripts/install-hooks.sh`). |
| 002 server-api | 57afb31, 1360a05 | Go 1.27. Follow-up fixes are included: `utc_offset_minutes` is required, and 401/429 attempts are written to `sync_log` (flood-guarded). |
| 005 android-skeleton | bd3faaf | Package `se.trackky`. Repository API: `logEvent`, `undoLast`, `todayCount`, `trackers`. |
| 006 android-main-ui | 35708cc | NavHost; add new screens via `overflowEntries` in `ui/nav/Navigation.kt`. Repository has `todayEvents` and `deleteEvent`. The `TrackkyData` interface lets tests use fakes. |
| 007 android-tracker-editor | 24152dd | 70 bundled Material Symbols in `se.trackky.icons` (`TrackerIcons`, `TrackerIcon(key)` composable to reuse in the widget and tile). Name uniqueness is enforced in a DAO transaction. Default icons are `package_2` and `eco`. |
| 003 server-docker | d1a1f92 + follow-up | Caddy runs as uid 10001 on 8443/8080 inside the container, after a one-shot `caddy-init` that chowns its volume. `API_TOKEN`, `GRAFANA_ADMIN_PASSWORD` and `TRACKKY_HOST` are required. Smoke test uses ports 18443/18080. |
| 008 android-widget | f524c4f | Glance widget; `WidgetUpdater`/`CompositeUpdater` refresh widget and tiles. |
| 004 grafana-dashboards | b6856a6 | Grafana 13.4.0 + frser-sqlite-datasource 4.1.3 baked in; reads the WAL DB with `mode=ro` from a read-only mount. |
| 009 qs-tile | 863ba50 | 3 tile slots. |
| 012 pi-setup | b27745b | `docs/pi-setup.md`, backup/restore scripts, systemd backup timer, `gen-env.sh`. |
| 011 android-diagnostics | 59fb9fe | Timber rolling log, Diagnostics screen, share via FileProvider. |
| 010 android-sync | a5bdf48 | okhttp 5.5.1, tink-android 1.24.0, kotlinx-serialization 1.13.0. Settings screen pins the LAST cert of the served chain. Open issue: Caddy usually does not send its root, so the app would pin the rotating intermediate (needs a follow-up task). R8 release not run on a device. |
| 027b go-e2e-tests | 883bdf6 | `e2e/` (own module, build tag `e2e`, stdlib only) replaces `smoke.sh`/`test-backup.sh`; `mise run docker:test` builds the images once and runs `TestEnvGen`, `TestComposeConfigRequiredVariables`, `TestStack`, `TestBackupRestore` (~1-2 min, one compose project and port set each, `down -v` on cleanup/Ctrl-C/timeout). `e2e:lint` is part of `lint`. |
| 028 icon-sync | 02dd182 | `PUT/GET/HEAD /api/icons/{key}`, key = `custom_` + first 32 hex of SHA-256 of the uploaded PNG; server re-encodes and stores in `icons` (migration 004). The app uploads/downloads after each sync (`sync/IconSync.kt`). Icons made before 028 have random keys and are not synced; icons over 64 KB are not uploaded. |
| 014 phone-pi-scripts | 54645b7 | Superseded by 027a (scripts removed). |
| 017 local-network-permission | fbd6e48 | Android 17 `ACCESS_LOCAL_NETWORK`. |
| 018 tracker-delete-api | d5befb9 | |
| 019 bottom-nav | 1e5013d | |
| 020 home-grid | cd76c19 | |
| 021 history | 9b7bf46 | |
| 022 sync-settings | 80ac498 | Host/port fields, token toggle, `SyncInterval`. |
| 023 widget-fix | 292570e | Per-tracker widgets. |
| 024 uploaded-icons | 3134190 | |
| 025 tracker-tombstones | b918317 | |
| 026 mise | dfa3a53 | |
| 027a build-and-deploy | bfc25e7 | `tools/trk`, compose split, `pi:*` tasks. |
| 016 root-ca-pinning | 054d986 | Pins Caddy's root; `/trackky-ca.crt`; `trk pi ca`. Fixes the 010 open issue. |
| 029 setup-by-qr | 91a2f9c | `pi:qr`, `android:setup`, camera scan. Camera and adb paths not yet tried on the phone. |
| 030 deploy-health-host | ef175f4 | Proven on a real deploy. Also sets `XDG_RUNTIME_DIR` for `systemctl --user` over ssh. |
| 015 android-release | 723fa19 | Debug is now `se.trackky.debug`. Release migration is manual: `docs/android-release.md`. |
| 032 setup-link-from-pi-env | 328ab78 | `pi:qr` reads the Pi's `.env`; proven against the Pi. |
| 031 remote-address | ba3639c | Optional Tailscale address with fallback. Deployed (e97e690); `TRACKKY_REMOTE_HOST` not yet set on the Pi. |
| 031b network-change-wiring | 158830e | |
| 034 one-pi-setting | 454331a | One Pi setting (`PI_REPO`); the stack runs from `$PI_REPO/deploy`. `PI_DIR` is gone. |
| 035 explicit-variants-full-deploy | 88e3497, 4eccf21 | `android:*:debug\|release` task names; `full:deploy:debug\|release`. |
| 036 drop-old-layout-warning | ef0f54b, 6e355d1, 0ccf7a3 | Old-folder warning and tests removed; tests assert compose runs in the deploy folder. |
| 037 say-where-to-run | bcead93 | Hints say where to run each command. |
| 038 setup-insets | 1d52e03 | Setup screens stay clear of the camera cutout. |
| 039 security-check | 7147b05 | Read-only security check of PC, Pi and phone. |
| 039b security-check-real-pi | 4da7898 | Fixes from the first real Pi run. |
| 040 no-defaults-merge-duplicates | a6f5a46 | No default trackers; duplicate names merged after sync. |
| 041 lock-screen-buttons | f2aed34 | Lock-screen tracker buttons; events `source` migration (server schema 5). |
| 042 time-format-setting | 909a082 | Time-format setting. |
| 045 settings-areas | 5d388bc | Settings split into areas, as tabs or a list. |

## Next, in order
1. 043 tracker-fields-and-cost: in progress (migration `006`, `tracker_fields` and cost views).
2. 044 grafana-cost (depends on 043).
3. 013 end-to-end-check (needs phone + Pi).
4. User items:
   - Release switch: `mise run android:keystore`, then `mise run full:deploy:release` (the old `se.trackky` is already uninstalled).
   - Grafana admin password is only 3 characters (security check FAIL): set a strong one.
   - `git pull` on the Pi checkout.
   - Add `TRACKKY_REMOTE_HOST` to `.env.example` (agents can't read it).
   - Decide task 033 (web page for the setup QR code: Grafana-admin login via Caddy `forward_auth`, or one-time pairing codes).
   - Push: master is ahead of origin.
   - Delete the two pre-wipe Pi backups, or keep them.
- The Pi's user systemd has linger (done 2026-12-20); its backup timer runs daily.

## Environment facts
- Tools are pinned in `mise.toml` (go 1.27.5, java temurin 21, shellcheck 0.12.0, staticcheck 0.8.2, govulncheck 1.11.0). mise lives in ~/.local/bin and is not activated in non-interactive shells: use `~/.local/bin/mise run <task>` or `mise exec -- <cmd>`. Run `mise trust` once per checkout. `mise run dev:doctor -- --offline` checks the machine. `PI_SSH` goes in the git-ignored `mise.local.toml` (see `mise.local.toml.example`).
- Android SDK: ~/Android/Sdk (`android/local.properties` points there and is git-ignored). Under mise Gradle runs on the pinned Temurin 21; without mise it falls back to the system JDKs (JDK 25 has no javac, keep JDK 21 installed).
- No emulator. UI tests run on the JVM with Robolectric.
- Docker 29 works without sudo (docker.io, compose v2, buildx; no QEMU, so arm64 images are cross-compiled).
- Permission rules deny reading `**/.env` and `**/.env.*`, and that includes the root `.env.example`. The user edits that file; agents may only write it.
- Build and deploy (task 027a): `tools/trk` (Go) is the one tool; `mise run pi:setup` once, then `mise run pi:deploy` builds arm64 images on the PC (no QEMU: both Dockerfiles cross-compile), ships them with `docker save | zstd | ssh`, and starts them on the Pi from the checkout's `deploy/` folder (`$PI_REPO/deploy`, settings in `$PI_REPO/deploy/.env`, release tag in `release.env`). The Pi never builds. Local stack: `mise run docker:up` with the root `.env`. The local machine needs zstd and rsync for deploys (`dev:doctor` warns).
- Docker tests are Go (`e2e/`); no shell test harness remains. Run Go tests under memory caps (`capped go test ...` with `-timeout`).

## API details later tasks must respect (see docs/api.md)
- Timestamps are RFC 3339 UTC with milliseconds (`…T12:34:56.789Z`). UUIDs are lowercase. Icon keys match `[a-z0-9_]{1,64}`.
- A sync request is atomic: one invalid event gives a 422 and nothing is stored. Paging is 5000 rows per kind, signalled by `has_more`.
- The rate limit is 5 auth failures per IP per minute.
- Server schema is 5; 006 comes with 043. Views: `events_local`, `daily_counts`, `last_event_per_day` (043 adds `tracker_fields` and `daily_cost`). `weekday` is 0 for Sunday.

## How the work is run
- Each task goes to a Sonnet subagent, one task per agent. The prompt names CLAUDE.md, the task file, the files in scope, and the machine facts above.
- The subagent commits its own work once Verify passes, following the Commits section of CLAUDE.md. The main session re-runs Verify and reviews the result. Nobody pushes except the user.
