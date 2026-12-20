---
id: TASK-040
title: 039 security-check
status: Done
assignee: []
created_date: '2026-12-20T13:55:01Z'
labels: []
dependencies: []
references:
  - docs/tasks/039-security-check.md
ordinal: 40000
workflow_history:
  - at: '2026-12-20T13:55:01Z'
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
One read-only command checks the security setup of the whole system: the PC, the Pi and the phone. It reports every
check as PASS, WARN or FAIL, with a hint saying where to fix it (task 037's hint format). It changes nothing and never
prints a secret.
`mise run security:check` runs all sections. `-- --only pc|pi|phone` limits it to one. The exit code is 1 if any check
FAILs, otherwise 0; WARNs don't fail it.
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 7147b05
<!-- SECTION:FINAL_SUMMARY:END -->
