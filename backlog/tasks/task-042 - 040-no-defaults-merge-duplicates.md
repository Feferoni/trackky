---
id: TASK-042
title: 040 no-defaults-merge-duplicates
status: Done
assignee: []
created_date: '2026-12-20T13:55:01Z'
labels: []
dependencies: []
references:
  - docs/tasks/040-no-defaults-merge-duplicates.md
ordinal: 42000
workflow_history:
  - at: '2026-12-20T13:55:02Z'
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
1. A fresh install starts with **no trackers**. The app no longer ships the default "Snus" and "Nicotine-free snus". A
   new install that is set up for sync gets the user's trackers from the server, so seeding isn't needed.
2. Two live trackers with the same name can never stay side by side. When sync brings in a tracker whose name clashes
   with a live one, the app merges them deterministically, so every device ends up with the same result.
3. Updating the app never adds, removes or renames trackers. The user's own trackers, order, icons, colours, hidden
   flags and events are kept as they are.
Background: on 2026-12-20 a second install (new device id) seeded the defaults and synced them, so the phone showed two
"Snus" and two "Nicotine-free snus". The duplicates on the server are `84ce6732…` and `994611f9…`, both with 0 events,
created by device `e7a5d596…`.
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit a6f5a46
<!-- SECTION:FINAL_SUMMARY:END -->
