# 039b security-check fixes from the first real Pi run

## Goal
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

## Scope
- In: `tools/trk/internal/security/**` and its tests, `docs/pi-setup.md` (the security-check section: one line each for
  the changed checks, and a troubleshooting line for the docker-group case).
- Out: everything else. No sudo anywhere in trk. trk still changes nothing on the Pi.

## Acceptance criteria
- `pi.tls.chain`:
  - FAIL if the leaf doesn't verify against Caddy's root for the host, or has expired.
  - FAIL if the leaf has less than 1 hour left (renewal has stopped).
  - Otherwise PASS. The message shows the time left, e.g. "valid for 11 h more, renewed by Caddy".
  - The 7-day rule stays only for the root (`pi.ca.root`) and, if it is checked, the intermediate.
  - Table tests cover: a 12-hour leaf with 11 h left (PASS), 30 min left (FAIL), expired (FAIL), wrong root (FAIL).
- `pi.ssh.password` is decided from the PC with the probe above, run through the runner with its timeout and the
  configured user and host (respect `PI_SSH`, which may contain `user@`):
  - PASS if the offered methods don't include `password` or `keyboard-interactive`, with the methods in the message.
  - WARN "sshd allows password login" if they do.
  - Fall back to the current sshd_config reading only if the probe output can't be parsed; then WARN "unknown" as
    today.
  - The probe must never send a password: `BatchMode=yes` and `PreferredAuthentications=none` are both asserted in a
    test. The read-only allow-list test covers the new command.
- `pi.backup`:
  - When the last run failed, the message includes the reason: the last `trk:` error line, from
    `systemctl --user status trackky-backup.service --no-pager -n 20` or `journalctl --user`, cut to one line,
    never more than 200 characters, and with no secret in it (run the existing secret-leak test over this path too).
  - The check compares the docker group's gid (`getent group docker`) with the `Groups:` of the user manager's
    MainPID (`systemctl show user@$(id -u).service -p MainPID --value`). If the user is in `docker` but the manager is
    not, FAIL with "the systemd user manager started before you joined the docker group, so timer backups can't reach
    Docker". The hint is a 037-style Pi line: `sudo systemctl restart user@$(id -u).service   # or reboot`.
  - "Last run failed" and "older than 48 hours" are separate messages.
  - Table tests cover: healthy; failed with the docker.sock line (reason shown); manager missing the docker group
    (FAIL with that hint); timer never ran; last run 3 days ago.
- All existing tests still pass. The healthy fake world still passes every check.

## Verify
- `CAP_MEM=6G capped mise run tools:test`
- `mise run tools:lint`
- `mise run security:check -- --only pc` (exit 0)

## Depends on
039
