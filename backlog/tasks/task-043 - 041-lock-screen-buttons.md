---
id: TASK-043
title: 041 lock-screen buttons
status: Done
assignee: []
created_date: '2026-12-20T13:55:02Z'
updated_date: '2026-12-20T13:58:39Z'
field_updated_at:
  labels: '2026-12-20T13:58:17.321Z'
  content: '2026-12-20T13:58:39.187Z'
labels:
  - android
  - server
  - grafana
  - docs
dependencies:
  - TASK-042
references:
  - docs/tasks/041-lock-screen-buttons.md
ordinal: 22000
workflow_history:
  - at: '2026-12-20T13:55:02Z'
    status: Done
  - at: '2026-12-20T13:58:39Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40], dod: [1, 2, 3, 4, 5]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
The user picks trackers whose icons show as tap buttons on the lock screen, the way Spotify's player sits there.
Tapping one logs an event without unlocking, and the buttons show today's count and the last tap time.

### How (design decided, don't swap it)
An ongoing notification with a custom layout (`RemoteViews`, `DecoratedCustomViewStyle`), visible on the lock screen.
- **Not a MediaSession/media-style player.** It would fight the real music player for the lock-screen media slot and
  the headset buttons, and it pretends to play audio.
- **No foreground service.** The notification is posted and updated on demand, so it costs no battery.
- Tapping logs without unlocking, the same choice the tile made (`TrackkyTileService.kt`: logging is harmless).

### Scope
- **In:**
  - `android/**`;
  - `server/internal/api/validate.go` and its tests (allow the new source);
  - `server/internal/store/**`: a new migration `005_*.sql` that rebuilds `events` with
    `source IN ('app','widget','tile','notification')`. SQLite can't alter a CHECK in place, so follow
    `003_tracker_delete.sql`: drop and recreate the dependent views (`events_local`, `daily_counts`,
    `last_event_per_day`) and keep every index. Add a store test showing that 005 applies to a database with data
    in it, all old rows and views survive unchanged, and a `notification` event inserts;
  - `docs/api.md` and the `contract/` fixtures for the new source;
  - `deploy/grafana/**`, only if a dashboard or query lists sources by name.
- **Out:** everything else. No new dependencies. No ssh, adb or deploys.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 **Settings → "Lock screen" section:** — a switch to turn it on;
- [x] #2 **Settings → "Lock screen" section:** — pick 1 to 6 trackers and their order (archived and deleted trackers can't be picked);
- [x] #3 **Settings → "Lock screen" section:** — a switch "Show counts on the lock screen", on by default. When off, only the icons and colours show.
- [x] #4 **Settings → "Lock screen" section:** — Turning it on asks for `POST_NOTIFICATIONS` (Android 13+) when it isn't granted yet. If that is denied, the section says so and links to the app's notification settings.
- [x] #5 **Settings → "Lock screen" section:** — The choices are kept in the app's preferences, survive updates and are excluded from backups like the rest of the settings.
- [x] #6 **The notification:** — Its own channel, "Lock screen buttons", importance DEFAULT, with no sound, vibration or badge, and `setOnlyAlertOnce`. This puts it in the lock screen's alerting section, which still shows when Pixel's "hide silent notifications" is on.
- [x] #7 **The notification:** — `VISIBILITY_PUBLIC`, `setOngoing(true)`, category STATUS, never a heads-up.
- [x] #8 **The notification:** — Collapsed: one row of the chosen trackers as round icon buttons in their colours (the tracker icons the app already uses), at least 48 dp touch targets.
- [x] #9 **The notification:** — Expanded: the same buttons, larger, with the name, today's count and "last 14:32" under each (24-hour, the phone's time zone). Counts are hidden when the setting is off.
- [x] #10 **The notification:** — Tapping the body opens the app.
- [x] #11 **A button tap:** — an explicit, non-exported `BroadcastReceiver` through a `PendingIntent` with `FLAG_IMMUTABLE`, with the tracker id as an extra;
- [x] #12 **A button tap:** — the receiver checks that the id is a live tracker, logs the event with the new source `notification` through the same code path as tile and widget taps, and requests a sync like they do;
- [x] #13 **A button tap:** — it updates the notification (count and last time) and gives short feedback: the tapped button shows a check for about 2 seconds, scheduled without blocking the receiver (`goAsync` and a coroutine; no sleeps in tests, inject the `Clock`);
- [x] #14 **A button tap:** — Timber-logs the tap with the tracker id and `source=notification`, like the tile does.
- [x] #15 **A button tap:** — `setAuthenticationRequired` is not set (Android 12+), so a tap works while locked.
- [x] #16 **It stays current:** — the notification refreshes whenever a tracker is added, renamed, archived, deleted, merged (task 040) or has an event logged from anywhere, and when a sync brings changes;
- [x] #17 **It stays current:** — a chosen tracker that is gone drops out of the list; with none left, the notification is removed and Settings shows that.
- [x] #18 **It comes back:** — after a reboot (`BOOT_COMPLETED`) and after an app update (`MY_PACKAGE_REPLACED`), through one receiver that is exported only because the system needs it and handles only those two actions;
- [x] #19 **It comes back:** — also when the app is opened.
- [x] #20 **It comes back:** — Android 14+ lets the user swipe it away while unlocked. It must not re-post itself on dismiss (no `deleteIntent` loop). It comes back at the next app open or reboot, and Settings explains this in one line.
- [x] #21 **Event source `notification`:** — added to the Kotlin `EventSource` enum and the server's allow-list in `validate.go`;
- [x] #22 **Event source `notification`:** — documented in `docs/api.md`, with a contract fixture that uses it, checked by the Go and Kotlin tests;
- [x] #23 **Event source `notification`:** — Grafana shows it wherever sources are listed.
- [x] #24 **Event source `notification`:** — The server must be deployed before the app sends it. Note this in api.md's changelog; `full:deploy:*` already deploys the Pi first.
- [x] #25 **Diagnostics:** the shared report lists whether the lock-screen buttons are on, how many trackers are chosen, and whether notification permission is granted (no tracker names).
- [x] #26 Test: Robolectric — the builder makes the right channel, visibility, ongoing flag and actions for 1 and 6 trackers;
- [x] #27 Test: Robolectric — counts hidden when the setting is off;
- [x] #28 Test: Robolectric — a deleted tracker drops out;
- [x] #29 Test: Robolectric — none left removes the notification.
- [x] #30 Test: **Receiver:** — a tap logs one event with source `notification`;
- [x] #31 Test: **Receiver:** — an unknown or tombstoned id logs nothing and only refreshes;
- [x] #32 Test: **Receiver:** — a double tap logs two events;
- [x] #33 Test: **Receiver:** — the PendingIntents are immutable and explicit.
- [x] #34 Test: **Boot/update receiver:** re-posts when on, does nothing when off, and ignores other actions.
- [x] #35 Test: **Settings ViewModel:** — 1–6 picks, and the order is kept;
- [x] #36 Test: **Settings ViewModel:** — the permission-denied state.
- [x] #37 Test: **Server:** — a table case that accepts `notification` and still rejects an unknown source;
- [x] #38 Test: **Server:** — the migration test above;
- [x] #39 Test: **Server:** — `TestContractEndToEnd` passes with a `notification` event in the contract fixture.
- [x] #40 Test: `android:lint` stays clean. The manifest lint or test checks that the button receiver is not exported.
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 `CAP_MEM=8G capped mise run android:test`
- [x] #2 `CAP_MEM=8G capped mise run android:lint`
- [x] #3 `CAP_MEM=6G capped mise run server:test`
- [x] #4 `mise run server:lint`
- [x] #5 `CAP_MEM=8G capped mise run docker:test` (the e2e stack starts on the new schema)
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit f2aed34
<!-- SECTION:FINAL_SUMMARY:END -->
