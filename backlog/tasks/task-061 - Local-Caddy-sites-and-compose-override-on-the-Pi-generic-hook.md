---
id: TASK-061
title: Local Caddy sites and compose override on the Pi (generic hook)
status: To Do
assignee: []
created_date: '2026-12-20T19:01:56Z'
labels:
  - tools
  - deploy
dependencies:
  - TASK-059
priority: medium
type: feature
ordinal: 95000
workflow_history:
  - at: '2026-12-20T19:01:57Z'
    status: To Do
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Goal: let the Pi owner put extra HTTPS sites behind trackky's Caddy (same internal CA, auto-renewed) without changing the repo, e.g. to proxy another service on the Pi. Generic: nothing about any specific service in the repo.

Design:
- Caddyfile: import /etc/caddy/sites/*.caddy (top level, after the trackky sites). Must start fine when the folder is empty or has no matching file (verify).
- docker-compose.yml: caddy mounts ./caddy.d:/etc/caddy/sites:ro and gets extra_hosts host.docker.internal:host-gateway, so local sites can reach services on the host network.
- Optional local compose file deploy/docker-compose.local.yml (for example extra published ports for caddy): when it exists, every compose call adds -f docker-compose.local.yml after docker-compose.yml: tools/trk/internal/stack (stack.go, Files) and tools/trk/internal/pi (pi.go compose command line).
- git-ignore deploy/caddy.d/ contents and deploy/docker-compose.local.yml. pi:setup creates caddy.d (mode 0755, files readable by Caddy's uid 10001). pi:deploy ships the bundle WITHOUT ever overwriting or deleting caddy.d/ or docker-compose.local.yml, and says in its output when local sites or a local compose file are in use.
- After deploy, Caddy is reloaded when the Caddyfile or caddy.d changed (this is TASK-059; build on it). Add mise task pi:caddy:reload (trk) for after editing caddy.d by hand: validate (caddy validate) then reload, clear error if validation fails, no restart on a bad config.
- The security checks (pi security / docker:test stack checks) still pass: Caddy stays non-root, read-only, no caps.

In scope: deploy/Caddyfile, deploy/docker-compose.yml, .gitignore, tools/trk (stack, pi, cli), mise.toml, e2e/ (a test with a dummy local site proxying to a test container and an empty caddy.d), backlog/docs/pi-setup.md (how to add a local site, with a generic reverse-proxy example and the trusted_proxies note for apps behind a proxy). Out of scope: server/, android/, any service-specific config.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [ ] #1 Caddy imports /etc/caddy/sites/*.caddy and starts with an empty or missing-match folder
- [ ] #2 Caddy can reach host-network services via host.docker.internal
- [ ] #3 When deploy/docker-compose.local.yml exists, every trk compose call includes it; when absent, nothing changes
- [ ] #4 pi:deploy never overwrites or deletes caddy.d or docker-compose.local.yml, and reports when they are in use
- [ ] #5 mise run pi:caddy:reload validates then reloads Caddy, and refuses a bad config without restarting
- [ ] #6 e2e covers a local site through Caddy and an empty caddy.d; stack hardening checks still pass
- [ ] #7 pi-setup.md documents adding a local site with a generic example
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [ ] #1 CAP_MEM=6G capped mise run tools:test passes
- [ ] #2 CAP_MEM=6G capped mise run tools:lint passes
- [ ] #3 CAP_MEM=8G capped mise run docker:test passes
<!-- DOD:END -->
