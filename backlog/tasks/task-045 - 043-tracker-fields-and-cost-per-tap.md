---
id: TASK-045
title: 043 tracker fields and cost per tap
status: Done
assignee: []
created_date: '2026-12-20T13:55:02Z'
labels: []
dependencies: []
references:
  - docs/tasks/043-tracker-fields-and-cost.md
ordinal: 45000
workflow_history:
  - at: '2026-12-20T13:55:02Z'
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Each tracker can carry the user's own fields (e.g. Snus: "Pouches per box" 20, "Price per box" 46 SEK; Coffee:
"Cost per coffee" 5 SEK). A tracker can say how its cost per tap is worked out from those fields. Every new event
stores what it cost at the moment it was logged, so Grafana (task 044) can sum the cost per day. The currency is a
setting in Settings → Display, next to the time format from 042.
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit ffc1782
<!-- SECTION:FINAL_SUMMARY:END -->
