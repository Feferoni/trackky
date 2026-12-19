# 021 android-history

## Goal
A History screen that lists all events grouped by day, with a filter (trackers and time range) and a
select mode for deleting many entries at once.

## Scope
- In: `android/app/src/main/**/ui/history/**`, `data/**` (paged / filtered event queries, bulk delete),
  strings, tests under `android/app/src/test/**`.
- Out: navigation shell (019), Home (020), sync protocol changes (bulk delete uses existing event tombstones).

## Acceptance criteria
- List of non-deleted events, newest first, grouped under day headers ("Today", "Yesterday", then dates
  in the device locale). Each row: tracker icon, name, local time, source (app / widget / tile). Loads
  lazily (Paging or a windowed query) so 100k events stay smooth.
- Top bar (normal mode): title and a Filter button that is always visible. When a filter is active, a
  summary line with a clear (✕) button.
- Filter sheet: tracker chips (multi-select, archived trackers included), time presets (Today, 7 days,
  30 days, All) and custom From / To date-time pickers. Validation: From ≤ To. The filter survives
  rotation and tab switches.
- Long-press a row → select mode with that row selected. In select mode: tap toggles a row; the top bar
  shows "N selected", Select all, Delete and Filter; ✕ or back leaves select mode.
- Select all selects every event the current filter matches (not only the visible ones); Delete asks for
  a plain confirmation ("Delete N entries?") and tombstones them in one transaction; they sync as
  deletes; widget and tiles refresh.
- Logging: filter changes (counts only), bulk delete (count only).
- Tests: grouping across midnight and time zones with an injected clock and zone; filter queries
  (trackers × range boundaries); select mode transitions; select all with a filter; bulk delete and
  its sync records; Robolectric UI for long-press, toggle, delete dialog.

## Verify
```sh
cd android && ./gradlew lint ktlintCheck testDebugUnitTest assembleDebug
cd .. && ./scripts/test-all.sh
```

## Depends on
019
