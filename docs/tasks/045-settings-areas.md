# 045 settings areas (tabs or list)

## Goal
Settings is grouped into four areas: Trackers, Display, Connection and Info. Each area is a page of headed sections.
A setting chooses how the areas are reached: as tabs (the default) or as a list that opens each area as its own
page. No setting is lost or changes what it does; only where it is shown changes.

## Today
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

## The new layout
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

## Scope
- **In:** `android/**`.
- **Out:**
  - the server, the contract and Grafana;
  - new settings (043 adds currency later; this task only leaves a place for it in Display → General);
  - the setup wizard's own screens, apart from where it links into Settings.

## Acceptance criteria
- **Areas and sections exactly as in the layout above.** Every control on today's six tabs appears once, in the
  section the layout names. Nothing is dropped.
  - "Last sync" is shown only in Connection → Sync → Status. Diagnostics' separate "Last sync" block goes away.
  - The shared Diagnostics file keeps its last-sync line.
  - The "Nearby devices" permission notice is shown at the top of the Connection page when the permission is missing.
- **Connection info has its own Save and Test connection.** They act on the address, the token and plain HTTP as
  today. The Sync section has no Save: the switch and the interval keep applying at once. Sync now and Status stay
  in Sync.
  - Unsaved address edits are kept when switching to another section or area and back.
  - The existing "unsaved changes" behaviour, if any, is unchanged.
- **Trackers area does everything Home's long-press menu does:**
  - **Active:** every active tracker in Home's order, with Move earlier and Move later (↑ ↓, disabled at the ends).
    Its ⋮ menu has Edit, Hide and Delete; tapping the row opens Edit. There is a "New tracker" button.
  - **Hidden:** as today (Unhide, and the duplicate-name error from 040). The ⋮ menu has Edit and Delete.
  - Delete asks for confirmation with Home's dialog and wording.
  - Both screens use the same view-model and DAO calls. No second copy of reorder, hide or delete logic exists.
    A change in one shows in the other at once, through Room's Flow.
  - The empty states: no active trackers gives the Home empty hint plus the button, and the hidden text is as today.
- **Settings layout setting** under Display → General: "Tabs" (default) and "List".
  - It is stored in `trackky_display` next to the time format, kept across updates, excluded from backup like the
    rest of that file, and listed in Diagnostics.
  - Switching it takes effect at once. In list mode you land on that area's page (Display), not on the list root.
- **Deep links land on the right section in both modes:**
  - the tile route goes to Display → Tiles;
  - setup goes to Connection → Connection info;
  - a link to an area opens that area's page in list mode too;
  - section targets scroll that section's heading into view.
  - Old tab keys still resolve: `trackers`, `tiles`, `lockscreen`, `display`, `sync` and `diagnostics` map to their
    new area and section, so an old pinned shortcut or saved state never crashes.
- **State:** the chosen area, in tabs mode, and the list or page position, in list mode, survive rotation and
  process death (`rememberSaveable` or the nav back stack). Leaving Settings and coming back keeps the area as today
  (`NavigationTest.settings_keepsItsTab_whenSwitchingAwayAndBack` keeps passing, adapted to the new areas).
- **Tracing:** the log gets `Settings area: <key>` and `Settings layout: tabs|list` (Timber, as today's tab log).
- **Accessibility:**
  - Section headings have `semantics { heading() }`.
  - Every icon-only button (↑ ↓ ⋮) has a content description that names the tracker.
- **Strings:** all new text is in `strings.xml`, with no hard-coded UI strings. Unused old tab strings are removed.

## Tests (Robolectric, JVM)
- **Layout setting store:** the default is tabs, the value persists, garbage in the file falls back to tabs.
- **Tabs mode:** four tabs in order. Each area shows its section headings in order. Every control test tag that
  existed before (address fields, token, sync switch, interval, Save, Test, Sync now, re-pin, lock-screen and tile
  controls, Refresh, Share) is found in its new area.
- **List mode:**
  - the root shows four rows with their summaries;
  - tapping opens the page, and back returns to the root;
  - switching the setting from tabs to list leaves you on Display.
- **Deep links:** a table of the old keys, the tile route and the setup route against the expected area and section,
  in both modes. An unknown key opens the default area and does not crash.
- **Trackers area:**
  - reorder up and down, with the ends disabled;
  - Hide moves the tracker to Hidden, and Unhide moves it back;
  - Delete with confirm and with cancel;
  - Edit opens the editor;
  - a change made on Home shows in the Trackers area.
- **Connection:**
  - Save and Test act only on the address and token;
  - the sync switch and the interval apply without Save;
  - unsaved edits survive switching areas;
  - the permission notice shows when the permission is missing.
- **Diagnostics file** still contains the last sync and now also the settings layout.
- **Existing tests** in `NavigationTest`, the settings, lock-screen, tile and diagnostics tests are updated to the
  new structure, not deleted. Each failure path they covered is still covered.

## Verify
```
CAP_MEM=8G capped mise run android:test
CAP_MEM=8G capped mise run android:lint
```

## Depends on
042 (Settings → Display, `trackky_display`). 043 comes after this task and puts currency in Display → General.
