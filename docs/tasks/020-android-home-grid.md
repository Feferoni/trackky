# 020 android-home-grid

## Goal
Make Home a grid of tracker boxes with an "add tracker" box, long-press drag to reorder, and a
long-press menu with Edit, Hide and Delete (deleting wipes the tracker and all its events, synced).

## Scope
- In: `android/app/src/main/**/ui/main/**`, `ui/trackers/**` (editor reuse; the Settings → Trackers tab
  becomes the hidden-trackers list only), `ui/history/**` only to stop sharing Home's today list, `data/**`
  (reorder helpers if needed), strings, tests under `android/app/src/test/**`.
- Already done by task 025: Room migration 1→2, tracker tombstones in sync, and
  `TrackkyData.deleteTracker(id)` (hides the tracker and its events at once, syncs, purges after ack).
  Use it; do not re-implement.
- Out: server (018 must be done first), navigation shell (019), History (021), widget (023).

## Acceptance criteria
- Home: an adaptive grid of boxes (icon, name, today's count, last time, tracker colour). Tap = log one
  event (`source = app`) with the existing undo snackbar. The last cell is a dashed "+ New tracker" box
  that opens the editor.
- Reorder: long-press and drag lifts the box; others make room; dropping saves `sort_order` for the
  affected trackers (bumping `updated_at`, synced). Drag is done in Compose without new dependencies
  unless one is clearly needed (then stop and report). Reorder is also possible with TalkBack via
  custom accessibility actions "Move earlier / Move later".
- Long-press and release without moving opens a menu: Edit, Hide, Delete.
  - Edit opens the existing editor. Hide archives (it then appears under Settings → Trackers).
  - Delete shows a plain confirmation dialog naming the tracker and the number of its entries; on
    confirm call `deleteTracker(id)` (task 025); the tracker disappears from Home, History, widget and tiles.
- Home no longer shows today's events list (History has it); Settings → Trackers shows only hidden
  trackers with Unhide (creating trackers moves to the + box).
- Widget and tiles refresh after reorder, hide and delete.
- Logging: reorder, hide, delete (with tracker id and event count only).
- Tests: drag reorder updates order (ViewModel + Robolectric), TalkBack move actions, menu actions,
  delete dialog confirm and cancel (calls deleteTracker once / never), + box opens the editor, Trackers
  tab lists only hidden trackers.

## Verify
```sh
cd android && ./gradlew lint ktlintCheck testDebugUnitTest assembleDebug
cd .. && ./scripts/test-all.sh
```

## Depends on
018, 019, 025
