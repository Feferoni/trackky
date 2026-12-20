---
id: TASK-059
title: pi:deploy does not reload Caddy when the Caddyfile changes
status: To Do
assignee: []
created_date: '2026-12-20T16:30:16Z'
labels:
  - tools
  - deploy
dependencies: []
priority: high
type: bug
ordinal: 93000
workflow_history:
  - at: '2026-12-20T16:30:16Z'
    status: To Do
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Bug: after the TASK-058 deploy (7ebe8a8) the caddy container was not recreated: docker compose only recreates a service when its config or image changes, and the Caddyfile is a bind-mounted file, so its new content was not loaded and /trackky-admin/ went to Grafana. Fixed by hand on 2026-12-20 with docker compose restart caddy on the Pi.

Fix in tools/trk (pi deploy): after the stack is up, reload or restart caddy when the shipped Caddyfile differs from the running one (e.g. compare a hash, or always run caddy reload); verify the new routes answer before reporting healthy. A bug fix starts with a failing test. In scope: tools/trk/internal/pi, its tests. Out of scope: deploy/Caddyfile content.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [ ] #1 A failing test first shows that pi:deploy leaves Caddy on the old Caddyfile
- [ ] #2 pi:deploy reloads or restarts Caddy when the Caddyfile changed, and says so in its output
- [ ] #3 The deploy health check fails if the reload fails
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [ ] #1 CAP_MEM=6G capped mise run tools:test passes
- [ ] #2 CAP_MEM=6G capped mise run tools:lint passes
<!-- DOD:END -->
