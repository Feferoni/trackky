# 012 pi-setup

## Goal
A tested runbook and scripts to set up the Pi securely and back up the data.

## Scope
- In: `docs/pi-setup.md`, `deploy/scripts/gen-env.sh`, `deploy/scripts/backup.sh`,
  `deploy/scripts/restore.sh`, `deploy/systemd/` timer units (or a cron example),
  `scripts/test-backup.sh`.
- Out: compose services (003), Grafana content (004).

## Acceptance criteria
- `gen-env.sh` creates `deploy/.env` from `.env.example` with a 32-byte random API token and
  Grafana admin password (`openssl rand`), mode 600, and refuses to overwrite an existing file.
- `docs/pi-setup.md`: OS updates, Docker install, a DHCP reservation, `ufw` (deny incoming,
  allow 443/80 from the LAN subnet and SSH), `git clone`, `gen-env.sh`, `docker compose up -d`,
  trusting the cert on the phone via pinning, viewing logs (`docker compose logs`,
  filtered by request id), updating, and an optional Tailscale section.
- `backup.sh` uses SQLite's online backup (via the server binary's `-backup <path>` flag or
  `sqlite3 .backup` inside a container), keeps 14 daily copies, and logs the result; a
  systemd timer runs it nightly.
- `restore.sh` stops the server, restores a chosen backup, then starts it and checks health.
- `scripts/test-backup.sh`: seed -> backup -> delete DB -> restore -> row counts equal.
- shellcheck clean.

## Verify
```
shellcheck deploy/scripts/*.sh scripts/test-backup.sh
./scripts/test-backup.sh
```

## Depends on
003
