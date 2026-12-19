# 019 android-nav-shell

## Goal
Replace the top app bar and overflow menu with a bottom navigation bar (Home, History, Settings),
and make Settings a tabbed screen (Trackers, Tiles, Sync, Diagnostics) that hosts the existing screens.

## Scope
- In: `android/app/src/main/**/ui/nav/**`, `ui/main/**` (remove the top bar only), `ui/settings/**`
  (wrap into a tab), `ui/diagnostics/**` and `tile/TileSettings*` (only to host them in a tab),
  `ui/trackers/**` (hidden-trackers list), a placeholder `ui/history/**` screen, `MainActivity`
  (route handling), strings, tests under `android/app/src/test/**`.
- Out: Home grid redesign (020), History behaviour (021), sync settings fields (022), widget, server.

## Acceptance criteria
- No top app bar anywhere on the three top-level screens. A Material 3 `NavigationBar` at the bottom
  with Home, History, Settings (icon + label); the selected item is highlighted; back from History or
  Settings returns to Home; state of each tab survives switching (saveState/restoreState).
- Home shows today's tracker grid as it does now (redesign is task 020). History is a placeholder that
  lists today's events like the current main screen (task 021 replaces it).
- Settings has a `TabRow` (scrollable if needed): Trackers, Tiles, Sync, Diagnostics.
  - Trackers: lists hidden (archived) trackers with an "Unhide" button each, and an empty state.
  - Tiles, Sync, Diagnostics: the existing screens, without their own top bars or back buttons.
- Sub-screens (tracker editor) still open full screen with a back arrow.
- `MainActivity` `EXTRA_ROUTE` still only accepts the allow-listed routes; the tile's "open tile
  settings" now lands on Settings → Tiles. Test it.
- Navigation and tab changes are logged at debug level (Timber), no user data.
- Tests (Robolectric): bottom bar switches screens and keeps state; Settings tabs show the right
  content; unhide moves a tracker back to Home; deep link to Tiles; unknown route ignored.

## Verify
```sh
cd android && ./gradlew lint ktlintCheck testDebugUnitTest assembleDebug
cd .. && ./scripts/test-all.sh
```

## Depends on
006, 007, 009, 010, 011, 017
