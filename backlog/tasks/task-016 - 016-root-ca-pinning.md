---
id: TASK-016
title: 016 root-ca-pinning
status: Done
assignee: []
created_date: '2026-12-20T13:54:57Z'
labels: []
dependencies: []
references:
  - docs/tasks/016-root-ca-pinning.md
ordinal: 16000
workflow_history:
  - at: '2026-12-20T13:54:57Z'
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Pin Caddy's long-lived local root CA in the app instead of whatever certificate the server happens to
send last. Today Caddy sends only the leaf and the intermediate, so the app pins the intermediate,
which Caddy replaces every few days. When that happens sync breaks until the user re-pins.
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 054d986
<!-- SECTION:FINAL_SUMMARY:END -->
