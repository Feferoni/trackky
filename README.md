# trackky

trackky is a tap-to-log tracker. An Android app (Kotlin, Compose, Room) records events
and syncs them to a Go server (SQLite) running on a Raspberry Pi on the home LAN. Grafana
visualizes the data. Everything runs via docker-compose behind Caddy (TLS).

## Layout

- `server/` Go sync server
- `android/` Android app
- `deploy/` docker-compose, Caddy, Grafana image, admin page image (`deploy/admin`), systemd units
- `tools/trk/` the Go build, deploy and developer tool (tested; replaces the old shell scripts)
- `contract/` shared JSON fixtures checked by Go and Kotlin tests
- `backlog/` the task board ([Backlog.md](https://github.com/MrLesk/Backlog.md)): one Markdown file per task
- `backlog/docs/` the docs: sync API spec (`api.md`), Pi runbook (`pi-setup.md`), release app (`android-release.md`)
- `e2e/` Go end-to-end tests of the compose stack (build tag `e2e`); `scripts/` the pre-push hook

## Setup: what goes where

Three machines are involved. Almost everything is run **from the PC**, inside the git checkout. `trk` reaches the Pi
over ssh and the phone over adb.

| Machine | Directory | What lives there |
|---|---|---|
| **PC** | the git checkout, e.g. `/home/<you>/git/trackky` | The source code, the build tools (mise), ssh access to the Pi. Every `mise run …` below is run from here. |
| **PC** | `/home/<you>/.config/trackky/` | The release signing key |
| **Pi** | `/home/<pi-user>/git/trackky/` (`PI_REPO` in `mise.toml`, the one Pi setting) | A git clone of this repo. The stack runs from its `deploy/` folder: `.env`, `release.env`, `docker-compose.yml`, `Caddyfile`, `trk`. The database is in a Docker volume. **The real secrets are in `deploy/.env`.** The Pi never builds. |
| **Phone** | the app | The address, the token (encrypted) and the pinned CA |

### Settings files

| File | Machine | Needed for | Who writes it | Secrets? |
|---|---|---|---|---|
| `mise.local.toml` | PC, `<checkout>/mise.local.toml` | everything that talks to the Pi | **you**, once: copy `mise.local.toml.example` and set `PI_SSH` | no |
| `.env` | Pi, `/home/<pi-user>/git/trackky/deploy/.env` (hidden: `ls -a`) | the stack on the Pi | **you** create it, or run `mise run pi:setup -- --generate-env` once; setup never moves or overwrites it; **you** edit it for optional keys | **yes** (mode 600) |
| `.env` | PC, `<checkout>/.env` | only a local test stack (`docker:up`) | `mise run env:gen` | yes, but a separate test token |
| `release.properties` + `trackky-release.jks` | PC, `/home/<you>/.config/trackky/` | signing the release app | `mise run android:keystore`, once; **back both up** | **yes** |

The Pi's `.env` is the source of truth for the server. `pi:qr` and `android:setup:<debug|release>` read the token from there over ssh,
so the PC never needs a copy. Never run `env:gen` to "fix" a Pi problem: it makes a new token that the phone and
Pi don't know.

### Keys in the Pi's `/home/<pi-user>/git/trackky/deploy/.env`

| Key | Required | What to put there |
|---|---|---|
| `TRACKKY_HOST` | yes | The Pi's LAN IP, e.g. `192.168.1.250` (give it a DHCP reservation). Generated from `PI_SSH`. |
| `API_TOKEN` | yes | Generated. The app gets it from the QR code. |
| `GRAFANA_ADMIN_PASSWORD` | yes | Generated. Grafana login is `admin` with this password. Read it with `ssh <pi> grep GRAFANA /home/<pi-user>/git/trackky/deploy/.env`. |
| `HTTPS_PORT` | no (443) | The port the phone and browser use, e.g. `1337`. |
| `TRACKKY_HTTPS_SUFFIX` | no | Set to `:1337` when `HTTPS_PORT` isn't 443, so the http redirect lands on the right port. |
| `HTTP_PORT` | no (80) | The port of the http→https redirect. |
| `TRACKKY_REMOTE_HOST` | no | Remote access over Tailscale: the Pi's **MagicDNS name**, e.g. `raspberrypi.tail1234.ts.net`. Use the name, not the `100.x` IP: TLS needs a name. |
| `BIND_ADDR` | no (`0.0.0.0`) | Set to the Pi's LAN IP to publish the ports on that interface only. |
| `LOG_LEVEL` | no (`info`) | `debug`, `info`, `warn` or `error`. |
| `TOMBSTONE_RETENTION_DAYS` | no (30) | How long deleted trackers and events are kept for sync before cleanup. |
| `BACKUP_KEEP` | no (14) | How many nightly database backups to keep. |

After editing it, run `mise run pi:deploy` from the PC so the stack picks the change up.

### First-time setup, step by step

| # | Where | Command | What it does |
|---|---|---|---|
| 1 | PC | `cp mise.local.toml.example mise.local.toml`, then set `PI_SSH = "user@192.168.1.250"` | Tells `trk` where the Pi is. Use an ssh key, not a password. |
| 2 | PC | `mise trust && mise install` | Installs the pinned Go, Java and linters. |
| 3 | PC | `mise run dev:doctor` | Checks Docker, the Android SDK, ssh to the Pi, and zstd and rsync. |
| 4 | Pi | `sudo loginctl enable-linger $USER` | Lets the nightly backup timer run without a login. If it fails, run `sudo touch /var/lib/systemd/linger/$USER`. |
| 4b | Pi | `git clone <repo-url> ~/git/trackky` | The checkout `PI_REPO` points at (default `~/git/trackky`). The stack runs from its `deploy/` folder. |
| 5 | PC | `mise run pi:setup -- --generate-env` | Checks the Pi, **creates** `/home/<pi-user>/git/trackky/deploy/.env` with fresh secrets if it is missing, then installs the backup timer. Without `--generate-env` it stops when `.env` is missing; it never moves, copies or overwrites an existing one. Skip the flag if you already have an `.env` there. |
| 6 | Pi | `$EDITOR /home/<pi-user>/git/trackky/deploy/.env` | Optional keys only: `HTTPS_PORT`, `TRACKKY_HTTPS_SUFFIX`, `TRACKKY_REMOTE_HOST`. |
| 7 | PC | `mise run pi:deploy` | Builds the arm64 images here, ships them, starts them and checks health. |
| 8 | PC | `mise run pi:status` | Shows the release and container state, and a health line for each address. |
| 9 | PC | `mise run android:keystore` | Creates the release signing key, once. Back up `/home/<you>/.config/trackky/` somewhere safe. |
| 10 | PC | `mise run android:connect`, then `mise run android:install:release` | Pairs with the phone over wireless adb and installs the app. |
| 11 | PC + phone | `mise run pi:qr`, then in the app **Settings → Sync → Scan QR code** | Sets the address, token and CA on the phone. Compare the fingerprint on screen with `mise run pi:ca`, then tap Confirm. |
| 11b | PC | `mise run android:setup:release` (`:debug` for the debug app) | Same as step 11 but over adb, with no camera. |
| 12 | PC | `mise run ca:install:windows` (WSL) and/or `mise run android:ca` | Optional: trusts trackky's own certificate in Windows and in the phone's browser, so the admin page and Grafana open without a warning. The admin page has the same steps and a download link and QR code at `/trackky-admin/certificate`, no login needed. |

### Everyday commands

| Want to… | Where | Command |
|---|---|---|
| ship a new server/Grafana version | PC | `mise run pi:deploy` (then `pi:rollback` if it misbehaves) |
| see what runs on the Pi | PC | `mise run pi:status`, `mise run pi:logs [service]` |
| update the app on the phone | PC | `mise run android:install:release` |
| deploy the Pi **and** update the phone, in one go | PC | `mise run full:deploy:release` (`full:deploy:debug` for the debug app; `-- --dirty --skip-tests` go to `pi:deploy`) |
| check the security setup (PC, Pi, phone; changes nothing) | PC | `mise run security:check` (`-- --only pc\|pi\|phone`, `-- --json`); exit 1 on a FAIL |
| read the app's log live | PC | `mise run android:logs:release` |
| trust the trackky certificate (no browser warnings) | PC + phone | `mise run ca:install:windows` (from WSL; one Windows dialog), `mise run android:ca` (then three taps on the phone); both accept `-- --sha256 <fingerprint>` to check it against the admin page's Certificate page |
| re-pin after the CA changed | PC + phone | `mise run pi:ca` and compare it with Settings → Sync, or re-scan `pi:qr` |
| run all tests | PC | `mise run test` (unit) or `mise run ci` (adds lint and docker e2e) |
| open the dashboards | browser | `https://<TRACKKY_HOST>:<HTTPS_PORT>/`, login `admin` |

Details, including backups and restore, Tailscale and troubleshooting, are in [backlog/docs/pi-setup.md](backlog/docs/pi-setup.md). The
release app is covered in [backlog/docs/android-release.md](backlog/docs/android-release.md).

## Tasks

```
mise tasks                      # every task, grouped by where it acts (server:, android:, docker:, pi:, ...)
mise run test                   # unit tests: server, Android, tools
mise run ci                     # lint + test + docker e2e tests
mise run env:gen                # write .env with fresh secrets
mise run pi:setup               # first time: prepare the Pi (see backlog/docs/pi-setup.md)
mise run pi:deploy              # build arm64 images here, ship them, start them, check health
./scripts/install-hooks.sh      # run `mise run test` before every git push
```

## Task board

Work is planned as [Backlog.md](https://github.com/MrLesk/Backlog.md) tasks in `backlog/`, one Markdown file per task
(description, acceptance criteria, Verify commands as Definition of Done, dependencies). The `backlog` CLI is pinned in
`mise.toml`; change tasks only through it.

```
mise run backlog:web            # board in the browser: http://localhost:6420 (listens on localhost only)
mise run backlog:board          # board in the terminal
mise exec -- backlog task list --ready      # what can be started now
mise exec -- backlog task view TASK-046     # one task in full
mise exec -- backlog task create "Title" -d "Goal" --ac "criterion" --dep TASK-045
```
Cards labelled `you` are things only you can do (secrets, the phone, pushing). Backlog never commits or fetches by
itself here (`auto_commit: false`, `remote_operations: false` in `backlog/config.yml`).
