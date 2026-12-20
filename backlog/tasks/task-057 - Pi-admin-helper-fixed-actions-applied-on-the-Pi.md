---
id: TASK-057
title: 'Pi admin helper: fixed actions applied on the Pi'
status: Done
assignee: []
created_date: '2026-12-20T15:56:23Z'
updated_date: '2026-12-20T16:05:41Z'
field_updated_at:
  status: '2026-12-20T16:05:41.622Z'
  content: '2026-12-20T16:05:41.622Z'
labels:
  - tools
  - deploy
  - security
dependencies: []
priority: high
type: feature
ordinal: 91000
workflow_history:
  - at: '2026-12-20T15:56:23Z'
    status: To Do
  - at: '2026-12-20T15:57:04Z'
    from: To Do
    status: In Progress
  - at: '2026-12-20T16:05:41Z'
    from: In Progress
    status: Done
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8], dod: [1, 2]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Goal: a small helper on the Pi (systemd, outside Docker) that carries out admin requests from the admin web page (next card). It is the only part with Docker and .env power, and it runs only a fixed list of actions.

Design (decided by the user): split design. The web page runs in a hardened container and can only drop a request file into a spool directory; this helper validates each request and runs one of the fixed actions. Port and host changes auto-revert unless confirmed. Every .env change keeps a dated backup.

Lives in tools/trk (reuse internal/envfile, setuplink, stack, runner): a trk subcommand, e.g. 'trk pi agent', built for linux/arm64 and shipped by pi:deploy. Injected runner and Clock; table-driven tests; no shell logic.

Spool: a host directory (e.g. ~/git/trackky/deploy/admin-spool/{requests,results}), requests writable by the admin container's uid only, results read-only for it. Requests are small JSON with a UUID id; one result JSON per request (status, message, request id). Malformed, unknown, oversized (>16 KiB) or replayed requests are rejected and logged. Watch with polling or a systemd path unit (agent's choice; say which).

Fixed actions: status (container states, versions, health); restart the stack or one named service; regenerate API_TOKEN (32 random bytes); set the Grafana admin password (min 16 chars, also applied to Grafana's DB, which ignores env after first start); set the admin password (store a hash, not the password; mind that docker compose interpolates $ in .env values); set ports and hosts (HTTPS_PORT, HTTP_PORT, BIND_ADDR, TRACKKY_HOST, TRACKKY_REMOTE_HOST; validated: ports 1-65535 and not clashing, hosts as hostnames or IPs); confirm a pending change; publish setup-link data (host, port, token, CA fingerprint) to a file only the admin container can read.

Auto-revert: a change of ports or hosts backs up .env, applies, restarts, and starts a 2-minute timer (injected clock); without a confirm request, the backup is restored and the stack restarted. Survives a helper restart (pending state on disk).

Never: run arbitrary commands, put request bodies or secrets in logs, regenerate .env silently, touch anything outside the deploy directory.

In scope: tools/trk, deploy/systemd (new unit), deploy/docker-compose.yml (only the spool mount if needed), backlog/docs/pi-setup.md, mise.toml if a task is needed. Out of scope: the web page (next card), server/, android/.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 trk has a Pi helper command that processes request files from the spool and writes one result per request
- [x] #2 Only the fixed actions exist; unknown, malformed, oversized and replayed requests are rejected with a result and a log line, never executed
- [x] #3 Regenerating API_TOKEN, setting the Grafana and admin passwords, and setting ports and hosts each write a dated .env backup first and keep mode 600
- [x] #4 Port or host changes revert automatically after 2 minutes unless confirmed, including across a helper restart; tested with an injected clock
- [x] #5 The Grafana password change is applied to the running Grafana, not only to .env
- [x] #6 No secret appears in logs, results or test output; the setup-link file is readable only by the admin container's uid
- [x] #7 A systemd unit runs the helper; pi:setup installs it and pi:deploy ships the arm64 binary; pi-setup.md documents it
- [x] #8 Failure paths tested: docker command fails, .env missing or unreadable, disk full on backup, restart fails during revert
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 CAP_MEM=6G capped mise run tools:test passes
- [x] #2 CAP_MEM=6G capped mise run tools:lint passes
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Added 'trk pi agent' (tools/trk/internal/agent): a polling helper (2 s) that reads strict JSON requests from deploy/admin-spool/requests, runs one of 8 fixed actions (status, restart, regen_token, set_grafana_password, set_admin_password, set_ports, confirm, publish_setup_link) and writes one result per request. Dated 0600 .env backups before every change; ports/hosts changes revert after 2 min unless confirmed (state on disk, injected clock); Grafana password also applied via 'grafana cli admin reset-admin-password --password-from-stdin'; admin password stored as a dollar-free pbkdf2 hash; setup-link.json (0600) for the page. Systemd user unit trackky-admin-agent.service installed by pi:setup, restarted by pi:deploy; documented in pi-setup.md section 12. tools:test and tools:lint pass. Commit: 'Add Pi admin helper (TASK-057)' (see git log).
<!-- SECTION:FINAL_SUMMARY:END -->
