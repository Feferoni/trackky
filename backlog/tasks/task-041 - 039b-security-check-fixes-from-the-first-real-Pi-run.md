---
id: TASK-041
title: 039b security-check fixes from the first real Pi run
status: Done
assignee: []
created_date: '2026-12-20T13:55:01Z'
labels: []
dependencies: []
references:
  - docs/tasks/039b-security-check-real-pi.md
ordinal: 41000
workflow_history:
  - at: '2026-12-20T13:55:01Z'
    status: Done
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
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 4da7898
<!-- SECTION:FINAL_SUMMARY:END -->
