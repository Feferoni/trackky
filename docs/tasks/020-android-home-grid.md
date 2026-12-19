# 020 android-home-grid

## Goal
Make Home a grid of tracker boxes with an "add tracker" box, long-press drag to reorder, and a
long-press menu with Edit, Hide and Delete (deleting wipes the tracker and all its events, synced).

## Scope
- In: `android/app/src/main/**/ui/main/**`, `ui/trackers/**` (editor reuse), `data/**` (tracker
  delete, Room migration 1→2, DAO), `sync/**` (send/merge tracker tombstones), strings, exported Room
  schema `android/app/schemas/**`, tests under `android/app/src/test/**`.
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
    confirm the tracker and all its events are tombstoned locally (hidden everywhere: Home, History,
    widget, tiles), then synced with the `deleted` flag from task 018. Local tombstones are purged after
    a successful sync once the server has them.
- Room migration 1→2 adds what's needed (e.g. `deleted` on trackers); migration test with exported
  schemas; pulled tracker tombstones from the server delete locally too.
- Widget and tiles refresh after reorder, hide and delete.
- Logging: reorder, hide, delete (with tracker id and event count only).
- Tests: drag reorder updates order (ViewModel + Robolectric), menu actions, delete dialog confirm and
  cancel, cascade delete, tombstone sync request matches `contract/` fixtures, pulled tombstone applies,
  migration 1→2.

## Verify
```sh
cd android && ./gradlew lint ktlintCheck testDebugUnitTest assembleDebug
cd .. && ./scripts/test-all.sh
```

## Depends on
018, 019
