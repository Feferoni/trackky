---
id: TASK-019
title: 019 android-nav-shell
status: Done
assignee: []
created_date: '2026-12-20T13:54:57Z'
updated_date: '2026-12-20T13:58:06Z'
field_updated_at:
  labels: '2026-12-20T13:58:06.579Z'
  content: '2026-12-20T13:58:06.809Z'
labels:
  - android
dependencies:
  - TASK-006
  - TASK-007
  - TASK-009
  - TASK-010
  - TASK-011
  - TASK-017
references:
  - docs/tasks/019-android-nav-shell.md
ordinal: 74000
workflow_history:
  - at: '2026-12-20T13:54:57Z'
    status: Done
  - at: '2026-12-20T13:58:06Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Replace the top app bar and overflow menu with a bottom navigation bar (Home, History, Settings),
and make Settings a tabbed screen (Trackers, Tiles, Sync, Diagnostics) that hosts the existing screens.

### Scope
- In: `android/app/src/main/**/ui/nav/**`, `ui/main/**` (remove the top bar only), `ui/settings/**`
  (wrap into a tab), `ui/diagnostics/**` and `tile/TileSettings*` (only to host them in a tab),
  `ui/trackers/**` (hidden-trackers list), a placeholder `ui/history/**` screen, `MainActivity`
  (route handling), strings, tests under `android/app/src/test/**`.
- Out: Home grid redesign (020), History behaviour (021), sync settings fields (022), widget, server.

### Verify
```sh
cd android && ./gradlew lint ktlintCheck testDebugUnitTest assembleDebug
cd .. && ./scripts/test-all.sh
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 No top app bar anywhere on the three top-level screens. A Material 3 `NavigationBar` at the bottom with Home, History, Settings (icon + label); the selected item is highlighted; back from History or Settings returns to Home; state of each tab survives switching (saveState/restoreState).
- [x] #2 Home shows today's tracker grid as it does now (redesign is task 020). History is a placeholder that lists today's events like the current main screen (task 021 replaces it).
- [x] #3 Settings has a `TabRow` (scrollable if needed): Trackers, Tiles, Sync, Diagnostics.
- [x] #4 Settings has a `TabRow` (scrollable if needed) — Trackers: lists hidden (archived) trackers with an "Unhide" button each, and an empty state.
- [x] #5 Settings has a `TabRow` (scrollable if needed) — Tiles, Sync, Diagnostics: the existing screens, without their own top bars or back buttons.
- [x] #6 Sub-screens (tracker editor) still open full screen with a back arrow.
- [x] #7 `MainActivity` `EXTRA_ROUTE` still only accepts the allow-listed routes; the tile's "open tile settings" now lands on Settings → Tiles. Test it.
- [x] #8 Navigation and tab changes are logged at debug level (Timber), no user data.
- [x] #9 Tests (Robolectric): bottom bar switches screens and keeps state; Settings tabs show the right content; unhide moves a tracker back to Home; deep link to Tiles; unknown route ignored.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 1e5013d
<!-- SECTION:FINAL_SUMMARY:END -->
