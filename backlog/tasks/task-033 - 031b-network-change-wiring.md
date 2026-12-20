---
id: TASK-033
title: 031b network-change-wiring
status: Done
assignee: []
created_date: '2026-12-20T13:55:00Z'
labels: []
dependencies: []
references:
  - docs/tasks/031b-network-change-wiring.md
ordinal: 33000
workflow_history:
  - at: '2026-12-20T13:55:00Z'
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Turn on the network-change reset from task 031. `AndroidNetworkId` and `DefaultApiFactory(networkId = …)` exist and are
tested, but the app doesn't use them yet. So the address that worked last is never cleared when the phone moves between
Wi-Fi and mobile data.
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 158830e
<!-- SECTION:FINAL_SUMMARY:END -->
