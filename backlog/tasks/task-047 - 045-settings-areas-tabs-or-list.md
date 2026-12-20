---
id: TASK-047
title: 045 settings areas (tabs or list)
status: Done
assignee: []
created_date: '2026-12-20T13:55:02Z'
updated_date: '2026-12-20T13:58:19Z'
field_updated_at:
  labels: '2026-12-20T13:58:18.828Z'
  content: '2026-12-20T13:58:19.085Z'
labels:
  - android
dependencies:
  - TASK-044
references:
  - docs/tasks/045-settings-areas.md
ordinal: 47000
workflow_history:
  - at: '2026-12-20T13:55:02Z'
    status: Done
  - at: '2026-12-20T13:58:19Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 41, 42]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Settings is grouped into four areas: Trackers, Display, Connection and Info. Each area is a page of headed sections.
A setting chooses how the areas are reached: as tabs (the default) or as a list that opens each area as its own
page. No setting is lost or changes what it does; only where it is shown changes.

### Today
- `SettingsTabs.kt` has six tabs: Trackers, Tiles, Lock screen, Display, Sync and Diagnostics.
  `Navigation.kt` maps each one to a route composable.
- **Trackers** lists only hidden trackers (with Unhide). Edit, Hide, Delete and Move earlier/later exist only in
  Home's long-press menu (`MainScreen.kt` / `MainViewModel.kt`).
- **Sync** (`SettingsScreen.kt`) is one long page. It has, in this order:
  - Scan QR, host, port, the remote address, Allow plain HTTP and the token;
  - the sync switch and "Sync every";
  - Save, Test connection and Sync now;
  - Status, the "Nearby devices" permission notice and the trusted certificate with Re-pin.
  - The sync switch and the interval already apply at once (`onEnabled`, `onInterval`). Save stores only the
    address and token.
- **Diagnostics** (`DiagnosticsScreen.kt`) shows:
  - app, version, Android, device and device id;
  - the counts;
  - the entries not yet synced;
  - the last sync;
  - the recent log, with Refresh and Share logs.
- Deep links name tabs by key:
  - the tile's "open tile settings" route `tiles` gives `SettingsTab.TILES`;
  - setup's `SettingsTab.SYNC.key` (`SetupActivities.kt`);
  - `Routes.settings(tab)`.

### The new layout
```
Trackers                         Display                     Connection                 Info
  # Active   [+ New tracker]       # General                   # Connection info          # App info
    ☕ Coffee   ↑ ↓ ⋮                Time format (042)            [Scan QR code]             version, Android, device,
  # Hidden                           Currency (043 adds it)       host, port, remote,        device id, counts,
    💧 Water [Unhide] ⋮              Settings layout: Tabs|List   plain HTTP, token,         entries not yet synced
                                   # Lock screen                  trusted certificate,     # Logs
                                     (041's settings)             [Save] [Test connection]   [Refresh] [Share logs]
                                   # Tiles                      # Sync                       recent log
                                     (the tile slots)             sync switch, Sync every,
                                                                  [Sync now], Status
```
- **Tabs mode (default):** a tab row with the four areas; the selected area's page is below it.
- **List mode:** Settings opens on a list of the four areas, each with a one-line summary:
  - Trackers: "4 active, 1 hidden";
  - Display: "Time, currency, lock screen, tiles";
  - Connection: "Synced 2 min ago", "Sync off" or "Not set up";
  - Info: "Version f2aed34".
  - Tapping an area opens its page. Back (the system gesture and a top-bar arrow) returns to the list.
- **Page layout in both modes:** each section starts with a heading (`titleLarge`), and its content follows.
  Sections are separated by a divider. The page scrolls as a whole.

### Scope
- **In:** `android/**`.
- **Out:**
  - the server, the contract and Grafana;
  - new settings (043 adds currency later; this task only leaves a place for it in Display → General);
  - the setup wizard's own screens, apart from where it links into Settings.

### Verify
```
CAP_MEM=8G capped mise run android:test
CAP_MEM=8G capped mise run android:lint
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 **Areas and sections exactly as in the layout above.** Every control on today's six tabs appears once, in the section the layout names. Nothing is dropped.
- [x] #2 **Areas and sections exactly as in the layout above.**... — "Last sync" is shown only in Connection → Sync → Status. Diagnostics' separate "Last sync" block goes away.
- [x] #3 **Areas and sections exactly as in the layout above.**... — The shared Diagnostics file keeps its last-sync line.
- [x] #4 **Areas and sections exactly as in the layout above.**... — The "Nearby devices" permission notice is shown at the top of the Connection page when the permission is missing.
- [x] #5 **Connection info has its own Save and Test connection.** They act on the address, the token and plain HTTP as today. The Sync section has no Save: the switch and the interval keep applying at once. Sync now and Status stay in Sync.
- [x] #6 **Connection info has its own Save and Test connection.**... — Unsaved address edits are kept when switching to another section or area and back.
- [x] #7 **Connection info has its own Save and Test connection.**... — The existing "unsaved changes" behaviour, if any, is unchanged.
- [x] #8 **Trackers area does everything Home's long-press menu does:** — **Active:** every active tracker in Home's order, with Move earlier and Move later (↑ ↓, disabled at the ends). Its ⋮ menu has Edit, Hide and Delete; tapping the row opens Edit. There is a "New tracker" button.
- [x] #9 **Trackers area does everything Home's long-press menu does:** — **Hidden:** as today (Unhide, and the duplicate-name error from 040). The ⋮ menu has Edit and Delete.
- [x] #10 **Trackers area does everything Home's long-press menu does:** — Delete asks for confirmation with Home's dialog and wording.
- [x] #11 **Trackers area does everything Home's long-press menu does:** — Both screens use the same view-model and DAO calls. No second copy of reorder, hide or delete logic exists. A change in one shows in the other at once, through Room's Flow.
- [x] #12 **Trackers area does everything Home's long-press menu does:** — The empty states: no active trackers gives the Home empty hint plus the button, and the hidden text is as today.
- [x] #13 **Settings layout setting** under Display → General: "Tabs" (default) and "List".
- [x] #14 **Settings layout setting** under Display → General — It is stored in `trackky_display` next to the time format, kept across updates, excluded from backup like the rest of that file, and listed in Diagnostics.
- [x] #15 **Settings layout setting** under Display → General — Switching it takes effect at once. In list mode you land on that area's page (Display), not on the list root.
- [x] #16 **Deep links land on the right section in both modes:** — the tile route goes to Display → Tiles;
- [x] #17 **Deep links land on the right section in both modes:** — setup goes to Connection → Connection info;
- [x] #18 **Deep links land on the right section in both modes:** — a link to an area opens that area's page in list mode too;
- [x] #19 **Deep links land on the right section in both modes:** — section targets scroll that section's heading into view.
- [x] #20 **Deep links land on the right section in both modes:** — Old tab keys still resolve: `trackers`, `tiles`, `lockscreen`, `display`, `sync` and `diagnostics` map to their new area and section, so an old pinned shortcut or saved state never crashes.
- [x] #21 **State:** the chosen area, in tabs mode, and the list or page position, in list mode, survive rotation and process death (`rememberSaveable` or the nav back stack). Leaving Settings and coming back keeps the area as today (`NavigationTest.settings_keepsItsTab_whenSwitchingAwayAndBack` keeps passing, adapted to the new areas).
- [x] #22 **Tracing:** the log gets `Settings area: <key>` and `Settings layout: tabs|list` (Timber, as today's tab log).
- [x] #23 **Accessibility:** — Section headings have `semantics { heading() }`.
- [x] #24 **Accessibility:** — Every icon-only button (↑ ↓ ⋮) has a content description that names the tracker.
- [x] #25 **Strings:** all new text is in `strings.xml`, with no hard-coded UI strings. Unused old tab strings are removed.
- [x] #26 Test: **Layout setting store:** the default is tabs, the value persists, garbage in the file falls back to tabs.
- [x] #27 Test: **Tabs mode:** four tabs in order. Each area shows its section headings in order. Every control test tag that existed before (address fields, token, sync switch, interval, Save, Test, Sync now, re-pin, lock-screen and tile controls, Refresh, Share) is found in its new area.
- [x] #28 Test: **List mode:** — the root shows four rows with their summaries;
- [x] #29 Test: **List mode:** — tapping opens the page, and back returns to the root;
- [x] #30 Test: **List mode:** — switching the setting from tabs to list leaves you on Display.
- [x] #31 Test: **Deep links:** a table of the old keys, the tile route and the setup route against the expected area and section, in both modes. An unknown key opens the default area and does not crash.
- [x] #32 Test: **Trackers area:** — reorder up and down, with the ends disabled;
- [x] #33 Test: **Trackers area:** — Hide moves the tracker to Hidden, and Unhide moves it back;
- [x] #34 Test: **Trackers area:** — Delete with confirm and with cancel;
- [x] #35 Test: **Trackers area:** — Edit opens the editor;
- [x] #36 Test: **Trackers area:** — a change made on Home shows in the Trackers area.
- [x] #37 Test: **Connection:** — Save and Test act only on the address and token;
- [x] #38 Test: **Connection:** — the sync switch and the interval apply without Save;
- [x] #39 Test: **Connection:** — unsaved edits survive switching areas;
- [x] #40 Test: **Connection:** — the permission notice shows when the permission is missing.
- [x] #41 Test: **Diagnostics file** still contains the last sync and now also the settings layout.
- [x] #42 Test: **Existing tests** in `NavigationTest`, the settings, lock-screen, tile and diagnostics tests are updated to the new structure, not deleted. Each failure path they covered is still covered.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 5d388bc
<!-- SECTION:FINAL_SUMMARY:END -->
