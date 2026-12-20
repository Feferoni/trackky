# trackky

trackky is a tap-to-log tracker. An Android app (Kotlin, Compose, Room) records events
and syncs them to a Go server (SQLite) running on a Raspberry Pi on the home LAN. Grafana
visualizes the data. Everything runs via docker-compose behind Caddy (TLS).

## Layout

- `server/` Go sync server
- `android/` Android app
- `deploy/` docker-compose, Caddy, Grafana image, systemd units
- `tools/trk/` the Go build, deploy and developer tool (tested; replaces the old shell scripts)
- `contract/` shared JSON fixtures checked by Go and Kotlin tests
- `docs/` API spec and task files, see [docs/tasks/](docs/tasks/)
- `e2e/` Go end-to-end tests of the compose stack (build tag `e2e`); `scripts/` the pre-push hook

## Tasks

```
mise tasks                      # every task, grouped by where it acts (server:, android:, docker:, pi:, ...)
mise run test                   # unit tests: server, Android, tools
mise run ci                     # lint + test + docker e2e tests
mise run env:gen                # write .env with fresh secrets
mise run pi:setup               # first time: prepare the Pi (see docs/pi-setup.md)
mise run pi:deploy              # build arm64 images here, ship them, start them, check health
./scripts/install-hooks.sh      # run `mise run test` before every git push
```
