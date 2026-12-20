---
id: TASK-021
title: 021 android-history
status: Done
assignee: []
created_date: '2026-12-20T13:54:58Z'
updated_date: '2026-12-20T13:58:07Z'
field_updated_at:
  labels: '2026-12-20T13:58:07.480Z'
  content: '2026-12-20T13:58:07.703Z'
labels:
  - android
dependencies:
  - TASK-019
references:
  - docs/tasks/021-android-history.md
ordinal: 21000
workflow_history:
  - at: '2026-12-20T13:54:58Z'
    status: Done
  - at: '2026-12-20T13:58:07Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
A History screen that lists all events grouped by day, with a filter (trackers and time range) and a
select mode for deleting many entries at once.

### Scope
- In: `android/app/src/main/**/ui/history/**`, `data/**` (paged / filtered event queries, bulk delete),
  strings, tests under `android/app/src/test/**`.
- Out: navigation shell (019), Home (020), sync protocol changes (bulk delete uses existing event tombstones).

### Verify
```sh
cd android && ./gradlew lint ktlintCheck testDebugUnitTest assembleDebug
cd .. && ./scripts/test-all.sh
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 List of non-deleted events, newest first, grouped under day headers ("Today", "Yesterday", then dates in the device locale). Each row: tracker icon, name, local time, source (app / widget / tile). Loads lazily (Paging or a windowed query) so 100k events stay smooth.
- [x] #2 Top bar (normal mode): title and a Filter button that is always visible. When a filter is active, a summary line with a clear (✕) button.
- [x] #3 Filter sheet: tracker chips (multi-select, archived trackers included), time presets (Today, 7 days, 30 days, All) and custom From / To date-time pickers. Validation: From ≤ To. The filter survives rotation and tab switches.
- [x] #4 Long-press a row → select mode with that row selected. In select mode: tap toggles a row; the top bar shows "N selected", Select all, Delete and Filter; ✕ or back leaves select mode.
- [x] #5 Select all selects every event the current filter matches (not only the visible ones); Delete asks for a plain confirmation ("Delete N entries?") and tombstones them in one transaction; they sync as deletes; widget and tiles refresh.
- [x] #6 Logging: filter changes (counts only), bulk delete (count only).
- [x] #7 Tests: grouping across midnight and time zones with an injected clock and zone; filter queries (trackers × range boundaries); select mode transitions; select all with a filter; bulk delete and its sync records; Robolectric UI for long-press, toggle, delete dialog.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 9b7bf46
<!-- SECTION:FINAL_SUMMARY:END -->
