---
id: TASK-059
title: pi:deploy does not reload Caddy when the Caddyfile changes
status: Done
assignee: []
created_date: '2026-12-20T16:30:16Z'
updated_date: '2026-12-20T19:07:23Z'
field_updated_at:
  status: '2026-12-20T19:07:23.175Z'
  content: '2026-12-20T19:07:23.175Z'
labels:
  - tools
  - deploy
dependencies: []
modified_files:
  - tools/trk/internal/pi/pi.go
  - tools/trk/internal/pi/pi_test.go
  - tools/trk/internal/cli/cli_test.go
  - .gitignore
priority: high
type: bug
ordinal: 93000
workflow_history:
  - at: '2026-12-20T16:30:16Z'
    status: To Do
  - at: '2026-12-20T19:05:20Z'
    from: To Do
    status: In Progress
  - at: '2026-12-20T19:07:23Z'
    from: In Progress
    status: Done
    checked: {ac: [1, 2, 3], dod: [1, 2]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Bug: after the TASK-058 deploy (7ebe8a8) the caddy container was not recreated: docker compose only recreates a service when its config or image changes, and the Caddyfile is a bind-mounted file, so its new content was not loaded and /trackky-admin/ went to Grafana. Fixed by hand on 2026-12-20 with docker compose restart caddy on the Pi.

Fix in tools/trk (pi deploy): after the stack is up, reload or restart caddy when the shipped Caddyfile differs from the running one (e.g. compare a hash, or always run caddy reload); verify the new routes answer before reporting healthy. A bug fix starts with a failing test. In scope: tools/trk/internal/pi, its tests. Out of scope: deploy/Caddyfile content.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 A failing test first shows that pi:deploy leaves Caddy on the old Caddyfile
- [x] #2 pi:deploy reloads or restarts Caddy when the Caddyfile changed, and says so in its output
- [x] #3 The deploy health check fails if the reload fails
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 CAP_MEM=6G capped mise run tools:test passes
- [x] #2 CAP_MEM=6G capped mise run tools:lint passes
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Deploy now compares the shipped Caddyfile fingerprint (sha256) with the one last applied (deploy/.caddy-applied on the Pi), after compose up and before the health probe. If it differs it runs caddy reload inside the container (or restarts caddy if the container still sees an older file), records the fingerprint, and prints 'caddy config changed: reloaded'. A failed reload fails the deploy (diagnostics and rollback hint). The Caddyfile is now rsynced --inplace so the bind-mounted file is updated in the container too. Tests: pi_test.go (changed, unchanged, restart, failing reload, bad output).
<!-- SECTION:FINAL_SUMMARY:END -->
