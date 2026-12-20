---
id: TASK-009
title: 009 android-qs-tile
status: Done
assignee: []
created_date: '2026-12-20T13:54:56Z'
updated_date: '2026-12-20T13:58:02Z'
field_updated_at:
  labels: '2026-12-20T13:58:02.302Z'
  content: '2026-12-20T13:58:02.518Z'
labels:
  - android
dependencies:
  - TASK-006
references:
  - docs/tasks/009-android-qs-tile.md
ordinal: 76000
workflow_history:
  - at: '2026-12-20T13:54:56Z'
    status: Done
  - at: '2026-12-20T13:58:02Z'
    checked: {ac: [1, 2, 3, 4, 5]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Quick Settings tiles (reachable from the lockscreen) that log a tracker event with one tap.

### Scope
- In: `android/app/src/main/**/tile/**`, manifest `TileService` entries, tile settings.
- Out: widget (008).

### Verify
```
cd android && ./gradlew lint ktlintCheck testDebugUnitTest
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 A fixed set of tile services (for example 3 slots); each slot is mapped to a tracker in the app. Label = tracker name, icon = tracker icon, subtitle = today's count.
- [x] #2 A tap logs via the shared repository with source `tile`, without unlocking (no `unlockAndRun`, since logging is harmless), then refreshes the tile.
- [x] #3 Tiles are exported only with `android.permission.BIND_QUICK_SETTINGS_TILE`.
- [x] #4 An unmapped slot shows as unavailable and explains how to set it up.
- [x] #5 Tests: the tile action handler and the slot -> tracker mapping are plain classes with unit tests.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 863ba50
<!-- SECTION:FINAL_SUMMARY:END -->
