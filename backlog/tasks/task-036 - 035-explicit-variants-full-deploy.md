---
id: TASK-036
title: 035 explicit-variants-full-deploy
status: Done
assignee: []
created_date: '2026-12-20T13:55:00Z'
labels: []
dependencies: []
references:
  - docs/tasks/035-explicit-variants-full-deploy.md
ordinal: 36000
workflow_history:
  - at: '2026-12-20T13:55:00Z'
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Every Android task name says which variant it acts on (`:debug` or `:release`), and one command ships everything:
`mise run full:deploy:debug` or `full:deploy:release` deploys the Pi, then installs that app on the phone.
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 88e3497
<!-- SECTION:FINAL_SUMMARY:END -->
