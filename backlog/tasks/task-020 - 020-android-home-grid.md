---
id: TASK-020
title: 020 android-home-grid
status: Done
assignee: []
created_date: '2026-12-20T13:54:57Z'
updated_date: '2026-12-20T13:58:07Z'
field_updated_at:
  labels: '2026-12-20T13:58:07.035Z'
  content: '2026-12-20T13:58:07.254Z'
labels:
  - android
dependencies:
  - TASK-018
  - TASK-019
  - TASK-025
references:
  - docs/tasks/020-android-home-grid.md
ordinal: 20000
workflow_history:
  - at: '2026-12-20T13:54:58Z'
    status: Done
  - at: '2026-12-20T13:58:07Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Make Home a grid of tracker boxes with an "add tracker" box, long-press drag to reorder, and a
long-press menu with Edit, Hide and Delete (deleting wipes the tracker and all its events, synced).

### Scope
- In: `android/app/src/main/**/ui/main/**`, `ui/trackers/**` (editor reuse; the Settings → Trackers tab
  becomes the hidden-trackers list only), `ui/history/**` only to stop sharing Home's today list, `data/**`
  (reorder helpers if needed), strings, tests under `android/app/src/test/**`.
- Already done by task 025: Room migration 1→2, tracker tombstones in sync, and
  `TrackkyData.deleteTracker(id)` (hides the tracker and its events at once, syncs, purges after ack).
  Use it; do not re-implement.
- Out: server (018 must be done first), navigation shell (019), History (021), widget (023).

### Verify
```sh
cd android && ./gradlew lint ktlintCheck testDebugUnitTest assembleDebug
cd .. && ./scripts/test-all.sh
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 Home: an adaptive grid of boxes (icon, name, today's count, last time, tracker colour). Tap = log one event (`source = app`) with the existing undo snackbar. The last cell is a dashed "+ New tracker" box that opens the editor.
- [x] #2 Reorder: long-press and drag lifts the box; others make room; dropping saves `sort_order` for the affected trackers (bumping `updated_at`, synced). Drag is done in Compose without new dependencies unless one is clearly needed (then stop and report). Reorder is also possible with TalkBack via custom accessibility actions "Move earlier / Move later".
- [x] #3 Long-press and release without moving opens a menu: Edit, Hide, Delete.
- [x] #4 Long-press and release without moving opens a menu — Edit opens the existing editor. Hide archives (it then appears under Settings → Trackers).
- [x] #5 Long-press and release without moving opens a menu — Delete shows a plain confirmation dialog naming the tracker and the number of its entries; on confirm call `deleteTracker(id)` (task 025); the tracker disappears from Home, History, widget and tiles.
- [x] #6 Home no longer shows today's events list (History has it); Settings → Trackers shows only hidden trackers with Unhide (creating trackers moves to the + box).
- [x] #7 Widget and tiles refresh after reorder, hide and delete.
- [x] #8 Logging: reorder, hide, delete (with tracker id and event count only).
- [x] #9 Tests: drag reorder updates order (ViewModel + Robolectric), TalkBack move actions, menu actions, delete dialog confirm and cancel (calls deleteTracker once / never), + box opens the editor, Trackers tab lists only hidden trackers.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit cd76c19
<!-- SECTION:FINAL_SUMMARY:END -->
