---
id: TASK-012
title: 012 pi-setup
status: Done
assignee: []
created_date: '2026-12-20T13:54:56Z'
updated_date: '2026-12-20T13:58:03Z'
field_updated_at:
  labels: '2026-12-20T13:58:03.622Z'
  content: '2026-12-20T13:58:03.849Z'
labels:
  - deploy
  - docs
  - scripts
dependencies:
  - TASK-003
references:
  - docs/tasks/012-pi-setup.md
ordinal: 12000
workflow_history:
  - at: '2026-12-20T13:54:56Z'
    status: Done
  - at: '2026-12-20T13:58:03Z'
    checked: {ac: [1, 2, 3, 4, 5, 6]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
A tested runbook and scripts to set up the Pi securely and back up the data.

### Scope
- In: `docs/pi-setup.md`, `deploy/scripts/gen-env.sh`, `deploy/scripts/backup.sh`,
  `deploy/scripts/restore.sh`, `deploy/systemd/` timer units (or a cron example),
  `scripts/test-backup.sh`.
- Out: compose services (003), Grafana content (004).

### Verify
```
shellcheck deploy/scripts/*.sh scripts/test-backup.sh
./scripts/test-backup.sh
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 `gen-env.sh` creates `deploy/.env` from `.env.example` with a 32-byte random API token and Grafana admin password (`openssl rand`), mode 600, and refuses to overwrite an existing file.
- [x] #2 `docs/pi-setup.md`: OS updates, Docker install, a DHCP reservation, `ufw` (deny incoming, allow 443/80 from the LAN subnet and SSH), `git clone`, `gen-env.sh`, `docker compose up -d`, trusting the cert on the phone via pinning, viewing logs (`docker compose logs`, filtered by request id), updating, and an optional Tailscale section.
- [x] #3 `backup.sh` uses SQLite's online backup (via the server binary's `-backup <path>` flag or `sqlite3 .backup` inside a container), keeps 14 daily copies, and logs the result; a systemd timer runs it nightly.
- [x] #4 `restore.sh` stops the server, restores a chosen backup, then starts it and checks health.
- [x] #5 `scripts/test-backup.sh`: seed -> backup -> delete DB -> restore -> row counts equal.
- [x] #6 shellcheck clean.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit b27745b
<!-- SECTION:FINAL_SUMMARY:END -->
