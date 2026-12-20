---
id: TASK-031
title: 030 deploy-health-host
status: Done
assignee: []
created_date: '2026-12-20T13:54:59Z'
labels: []
dependencies: []
references:
  - docs/tasks/030-deploy-health-host.md
ordinal: 31000
workflow_history:
  - at: '2026-12-20T13:54:59Z'
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
`trk pi deploy` must report a healthy release as healthy. Today its Caddy check curls
`https://127.0.0.1:<port>/api/health`. Caddy only has a site for `TRACKKY_HOST` (e.g. `192.168.1.250`), so a request for
host `127.0.0.1` gets an empty 200. `curl -f` exits 0 with no body, and the check fails after 30 s with
"caddy is not serving /api/health on the Pi", even though the stack is fine. This was seen on the first real deploy of
91a2f9c on 2026-12-20.
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit ef175f4
<!-- SECTION:FINAL_SUMMARY:END -->
