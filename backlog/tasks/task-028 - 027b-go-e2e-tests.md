---
id: TASK-028
title: 027b go-e2e-tests
status: Done
assignee: []
created_date: '2026-12-20T13:54:59Z'
labels: []
dependencies: []
references:
  - docs/tasks/027b-go-e2e-tests.md
ordinal: 28000
workflow_history:
  - at: '2026-12-20T13:54:59Z'
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Replace the remaining shell test harness with Go tests: the Docker smoke and backup tests become Go
end-to-end tests run by `mise run docker:test`, so no test logic is written in shell.
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 883bdf6
<!-- SECTION:FINAL_SUMMARY:END -->
