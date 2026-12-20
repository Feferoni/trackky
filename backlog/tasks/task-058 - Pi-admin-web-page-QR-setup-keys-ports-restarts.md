---
id: TASK-058
title: 'Pi admin web page: QR setup, keys, ports, restarts'
status: Done
assignee: []
created_date: '2026-12-20T15:56:36Z'
updated_date: '2026-12-20T16:17:50Z'
field_updated_at:
  status: '2026-12-20T16:17:50.316Z'
  content: '2026-12-20T16:17:50.316Z'
labels:
  - tools
  - deploy
  - security
dependencies:
  - TASK-057
priority: high
type: feature
ordinal: 92000
workflow_history:
  - at: '2026-12-20T15:56:36Z'
    status: To Do
  - at: '2026-12-20T16:06:48Z'
    from: To Do
    status: In Progress
  - at: '2026-12-20T16:17:50Z'
    from: In Progress
    status: Done
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8], dod: [1, 2, 3]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Goal: a configuration web page served from the Pi at https://<host>:<port>/admin, for: the QR setup code for the phone (replaces the decided-on task 033 idea), regenerating the API token, setting the Grafana and admin passwords, setting ports and host names (with the confirm-or-revert flow), restarting the stack or a service, and a status overview (versions, health, container states).

Design (decided by the user): the page runs in its own hardened container (read-only rootfs, non-root, cap_drop ALL, no-new-privileges, no Docker socket, no .env mount), behind Caddy. It never acts itself: it writes requests into the spool and shows the results from the helper (TASK-057). It reads the setup-link file the helper publishes to render the QR.

Login: its own admin password (hash from the helper's .env key, passed in by compose; never the API token). Session cookie (Secure, HttpOnly, SameSite=Strict, short expiry), CSRF token on every form, auth failures rate-limited per IP, constant-time compare. Changing the token or a password asks for confirmation and shows the new value once; the QR page warns that the phone must re-scan after a token change. The confirm-or-revert flow shows a countdown and a Keep button reachable at the new address.

Code in tools/trk (reuse setuplink and qr code), built into its own image trackky-admin (pinned base by digest), added to docker-compose.yml, docker-compose.build.yml and pi:deploy. Server-rendered HTML, no JS frameworks or CDNs; a small inline script for the countdown is fine. Structured JSON logs with request IDs; no secrets in logs.

In scope: tools/trk, deploy/ (compose files, Caddyfile route /admin*), e2e/ (a test that logs in, rejects a wrong password and a missing CSRF token, and shows the QR), backlog/docs/pi-setup.md, README if it lists components. Out of scope: server/, android/.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 /admin requires the admin password; wrong passwords are rate-limited; forms without a valid CSRF token are rejected
- [x] #2 The page shows the phone setup QR code and link from the helper's setup-link data
- [x] #3 Buttons for regenerate API token, set Grafana password, set admin password, set ports and hosts, restart stack or service each write a request and show the helper's result
- [x] #4 A port or host change shows the countdown and a Keep button; not pressing it lets the helper revert
- [x] #5 The admin container is hardened like the others and has no Docker socket and no .env mount
- [x] #6 No secret in logs; new token and passwords are shown once and never logged
- [x] #7 e2e test covers login, wrong password, missing CSRF and the QR page
- [x] #8 pi-setup.md documents the page, the first admin password and how to recover over ssh
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 CAP_MEM=6G capped mise run tools:test passes
- [x] #2 CAP_MEM=6G capped mise run tools:lint passes
- [x] #3 CAP_MEM=8G capped mise run docker:test passes
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Added the admin page: tools/trk/internal/adminweb (server-rendered, sessions, CSRF, per-IP login limit, spool requests/results, QR from setup-link.json) and cmd/trackky-admin, image trackky-admin (deploy/admin/Dockerfile, pinned by digest), compose service trackky-admin (hardened, only the three spool mounts, runs as TRACKKY_ADMIN_UID/GID), Caddy route, build compose, pi:deploy/rollback/build:pi ship it. Page lives at /trackky-admin (/admin redirects) because Grafana owns /admin/*. e2e TestAdminPage covers login, wrong password, rate limit, missing CSRF, the QR page (test plays the helper by writing link and result files). tools:test, tools:lint, docker:test pass. Commit: 'Add Pi admin page (TASK-058)' (see git log).
<!-- SECTION:FINAL_SUMMARY:END -->
