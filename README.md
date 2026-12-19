# trackky

trackky is a tap-to-log tracker. An Android app (Kotlin, Compose, Room) records events
and syncs them to a Go server (SQLite) running on a Raspberry Pi on the home LAN. Grafana
visualizes the data. Everything runs via docker-compose behind Caddy (TLS).

## Layout

- `server/` Go sync server
- `android/` Android app
- `deploy/` docker-compose, Caddy, Grafana provisioning
- `contract/` shared JSON fixtures checked by Go and Kotlin tests
- `docs/` API spec and task files, see [docs/tasks/](docs/tasks/)
- `scripts/` test and smoke scripts

## Tests

```
./scripts/test-all.sh           # every suite the machine has tools for
./scripts/test-all.sh --smoke   # also run the docker smoke test
./scripts/install-hooks.sh      # run test-all.sh before every git push
```

Suites that cannot run (missing Go module, Android SDK, docker) print `SKIPPED`.
