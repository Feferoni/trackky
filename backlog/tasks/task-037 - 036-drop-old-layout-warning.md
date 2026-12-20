---
id: TASK-037
title: 036 drop-old-layout-warning
status: Done
assignee: []
created_date: '2026-12-20T13:55:01Z'
labels: []
dependencies: []
references:
  - docs/tasks/036-drop-old-layout-warning.md
ordinal: 37000
workflow_history:
  - at: '2026-12-20T13:55:01Z'
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Remove the "old settings file ~/trackky/.env" warning that task 034 added to `pi:setup` and `pi:deploy`. It was a
one-off safety net for a single migration mistake on one Pi. The build tool shouldn't carry that history, and its hint
("copy it over") points at the wrong file.
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit ef0f54b
<!-- SECTION:FINAL_SUMMARY:END -->
