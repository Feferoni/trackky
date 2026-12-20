---
id: TASK-034
title: 032 setup-link-from-pi-env
status: Done
assignee: []
created_date: '2026-12-20T13:55:00Z'
labels: []
dependencies: []
references:
  - docs/tasks/032-setup-link-from-pi-env.md
ordinal: 34000
workflow_history:
  - at: '2026-12-20T13:55:00Z'
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
`trk pi qr` and `trk android setup` build the setup link from the **Pi's** `$PI_DIR/.env`, read over ssh, not the PC's
root `.env`. The Pi is the source of truth for `TRACKKY_HOST`, `API_TOKEN` and `HTTPS_PORT`. Today a PC with no or an
old `.env` fails with "has no [TRACKKY_HOST API_TOKEN]". Worse, the error tells the user to run `env:gen`, which would
make a token that doesn't match the Pi's.
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 328ab78
<!-- SECTION:FINAL_SUMMARY:END -->
