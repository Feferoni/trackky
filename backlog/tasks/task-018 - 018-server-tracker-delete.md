---
id: TASK-018
title: 018 server-tracker-delete
status: Done
assignee: []
created_date: '2026-12-20T13:54:57Z'
labels: []
dependencies: []
references:
  - docs/tasks/018-server-tracker-delete.md
ordinal: 18000
workflow_history:
  - at: '2026-12-20T13:54:57Z'
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Let a tracker be deleted for good: the sync API carries a tracker tombstone, the server hides the
tracker and all its events from Grafana immediately, and a nightly cleanup removes tombstoned rows
(trackers and events) after a retention period, so nothing of a deleted tracker remains.
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit d5befb9
<!-- SECTION:FINAL_SUMMARY:END -->
