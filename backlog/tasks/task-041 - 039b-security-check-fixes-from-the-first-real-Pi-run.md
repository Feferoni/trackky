---
id: TASK-041
title: 039b security-check fixes from the first real Pi run
status: Done
assignee: []
created_date: '2026-12-20T13:55:01Z'
updated_date: '2026-12-20T13:58:38Z'
field_updated_at:
  labels: '2026-12-20T13:58:16.497Z'
  content: '2026-12-20T13:58:38.710Z'
labels:
  - tools
  - docs
dependencies:
  - TASK-040
references:
  - docs/tasks/039b-security-check-real-pi.md
ordinal: 52000
workflow_history:
  - at: '2026-12-20T13:55:01Z'
    status: Done
  - at: '2026-12-20T13:58:38Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14], dod: [1, 2, 3]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
The first real `trk security check --only pi` gave one false FAIL and one WARN it could have answered itself. It also
missed the cause of a real backup failure. Make those three checks report the truth, and say why a backup failed.

What the real run showed (2026-12-20):
- `pi.tls.chain` FAIL "expires within 7 days" for both hosts. Caddy `tls internal` leaf certificates last 12 hours by
  design (notBefore 04:55, notAfter 16:55, issuer "Caddy Local Authority - ECC Intermediate") and renew themselves at
  about two thirds of that. The 7-day rule only makes sense for the root (and intermediate).
- `pi.ssh.password` WARN "unknown: cannot be read without sudo". From the PC,
  `ssh -o BatchMode=yes -o PreferredAuthentications=none -o ConnectTimeout=5 <user>@<pi> true` prints
  `Permission denied (publickey).`: the server lists the methods it offers, without a password being sent.
- `pi.backup` WARN, and it was real: every timer run failed with `permission denied while trying to connect to the
  docker API at unix:///var/run/docker.sock`. The systemd user manager (`user@1000.service`) had been running since
  boot, from before the user joined the `docker` group, so its `/proc/<pid>/status` `Groups:` line lacked the docker
  gid while ssh sessions had it. `sudo systemctl restart user@1000.service` fixed it (done by hand already). The check
  only said "older than 48 hours or its last run failed".

### Scope
- In: `tools/trk/internal/security/**` and its tests, `docs/pi-setup.md` (the security-check section: one line each for
  the changed checks, and a troubleshooting line for the docker-group case).
- Out: everything else. No sudo anywhere in trk. trk still changes nothing on the Pi.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 `pi.tls.chain` — FAIL if the leaf doesn't verify against Caddy's root for the host, or has expired.
- [x] #2 `pi.tls.chain` — FAIL if the leaf has less than 1 hour left (renewal has stopped).
- [x] #3 `pi.tls.chain` — Otherwise PASS. The message shows the time left, e.g. "valid for 11 h more, renewed by Caddy".
- [x] #4 `pi.tls.chain` — The 7-day rule stays only for the root (`pi.ca.root`) and, if it is checked, the intermediate.
- [x] #5 `pi.tls.chain` — Table tests cover: a 12-hour leaf with 11 h left (PASS), 30 min left (FAIL), expired (FAIL), wrong root (FAIL).
- [x] #6 `pi.ssh.password` is decided from the PC with the probe... — PASS if the offered methods don't include `password` or `keyboard-interactive`, with the methods in the message.
- [x] #7 `pi.ssh.password` is decided from the PC with the probe... — WARN "sshd allows password login" if they do.
- [x] #8 `pi.ssh.password` is decided from the PC with the probe... — Fall back to the current sshd_config reading only if the probe output can't be parsed; then WARN "unknown" as today.
- [x] #9 `pi.ssh.password` is decided from the PC with the probe... — The probe must never send a password: `BatchMode=yes` and `PreferredAuthentications=none` are both asserted in a test. The read-only allow-list test covers the new command.
- [x] #10 `pi.backup` — When the last run failed, the message includes the reason: the last `trk:` error line, from `systemctl --user status trackky-backup.service --no-pager -n 20` or `journalctl --user`, cut to one line, never more than 200 characters, and with no secret in it (run the existing secret-leak test over this path too).
- [x] #11 `pi.backup` — The check compares the docker group's gid (`getent group docker`) with the `Groups:` of the user manager's MainPID (`systemctl show user@$(id -u).service -p MainPID --value`). If the user is in `docker` but the manager is not, FAIL with "the systemd user manager started before you joined the docker group, so timer backups can't reach Docker". The hint is a 037-style Pi line: `sudo systemctl restart user@$(id -u).service   # or reboot`.
- [x] #12 `pi.backup` — "Last run failed" and "older than 48 hours" are separate messages.
- [x] #13 `pi.backup` — Table tests cover: healthy; failed with the docker.sock line (reason shown); manager missing the docker group (FAIL with that hint); timer never ran; last run 3 days ago.
- [x] #14 All existing tests still pass. The healthy fake world still passes every check.
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 `CAP_MEM=6G capped mise run tools:test`
- [x] #2 `mise run tools:lint`
- [x] #3 `mise run security:check -- --only pc` (exit 0)
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 4da7898
<!-- SECTION:FINAL_SUMMARY:END -->
