---
id: TASK-044
title: 042 time-format setting
status: Done
assignee: []
created_date: '2026-12-20T13:55:02Z'
updated_date: '2026-12-20T13:58:39Z'
field_updated_at:
  labels: '2026-12-20T13:58:17.725Z'
  content: '2026-12-20T13:58:39.420Z'
labels:
  - android
dependencies:
  - TASK-043
references:
  - docs/tasks/042-time-format-setting.md
ordinal: 44000
workflow_history:
  - at: '2026-12-20T13:55:02Z'
    status: Done
  - at: '2026-12-20T13:58:39Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24], dod: [1, 2]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
The user chooses how times of day are shown: 24-hour `14:32`, 12-hour `2:32 PM`, or the phone's own "Use 24-hour
format" setting. One formatter is used everywhere a time is shown, so every screen agrees.

### Today (the bug)
- Home (`MainScreen.kt` `timeFormatter`), the widget (`TrackerWidget.kt`), History (`FilterSheet.kt`) and the 041
  lock-screen notification use `ofLocalizedTime/DateTime(FormatStyle.SHORT)`. That follows the *language*
  (en-US gives `2:32 PM`) and ignores Android's 24-hour switch.
- The time picker in `FilterSheet.kt` uses `DateFormat.is24HourFormat`, so the app disagrees with itself.
- `SettingsViewModel.kt` hardcodes `yyyy-MM-dd HH:mm:ss` for the last sync.

### Scope
- **In:** `android/**`.
- **Out:**
  - the sync wire format and the Diagnostics log file: they stay ISO-8601 UTC, since they're for machines and
    troubleshooting, not display;
  - Grafana, which has its own per-user time settings;
  - the server.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 **Settings → "Display" section:** "Time format" with three choices — "Phone setting (now 24-hour)": shows what the phone currently uses; this is the default;
- [x] #2 **Settings → "Display" section:** "Time format" with three choices — "24-hour (14:32)";
- [x] #3 **Settings → "Display" section:** "Time format" with three choices — "12-hour (2:32 PM)".
- [x] #4 **Settings → "Display" section:** "Time format" with three choices — The choice is stored in the app's preferences and kept across updates. Diagnostics lists it.
- [x] #5 **One `TimeFormatter`** (or similarly named) in a shared... — `time(instant)` gives `HH:mm` or `h:mm a`; the AM/PM text follows the locale;
- [x] #6 **One `TimeFormatter`** (or similarly named) in a shared... — `dateTime(instant)` gives the localized date plus that time;
- [x] #7 **One `TimeFormatter`** (or similarly named) in a shared... — "Phone setting" reads `DateFormat.is24HourFormat(context)` each time it formats, so a change in Android's settings shows without restarting the app.
- [x] #8 **Every place that shows a time to the user uses it:** — Home's "last" times, the widget, History rows and its filter sheet;
- [x] #9 **Every place that shows a time to the user uses it:** — the time picker's 24-hour mode;
- [x] #10 **Every place that shows a time to the user uses it:** — Settings' last-sync time;
- [x] #11 **Every place that shows a time to the user uses it:** — the 041 lock-screen notification ("last 14:32");
- [x] #12 **Every place that shows a time to the user uses it:** — any other displayed time a grep turns up.
- [x] #13 **Every place that shows a time to the user uses it:** — No `ofLocalizedTime`, `FormatStyle.SHORT` time or hand-written `HH:mm` pattern is left in UI code.
- [x] #14 **Changing the setting updates everything:** — open screens immediately;
- [x] #15 **Changing the setting updates everything:** — the widgets and the lock-screen notification right away, through the same refresh calls an event uses.
- [x] #16 Dates (History day headers and the like) stay localized; only the time part changes.
- [x] #17 Test: Formatter table test, with a fixed instant and zone — 24h, 12h, and Phone setting with is24 true and false;
- [x] #18 Test: Formatter table test, with a fixed instant and zone — midnight and noon: `00:05` and `12:05 AM`, `12:00` and `12:00 PM`;
- [x] #19 Test: Formatter table test, with a fixed instant and zone — locales en-US, sv-SE and de-DE for the AM/PM text;
- [x] #20 Test: Formatter table test, with a fixed instant and zone — `dateTime` keeps the localized date.
- [x] #21 Test: Settings ViewModel: the default is Phone setting, a choice persists, and the label shows the current phone mode.
- [x] #22 Test: A Robolectric test for Home and the widget renders `14:32` under 24h and `2:32 PM` under 12h, from the same event.
- [x] #23 Test: The 041 notification builder test checks both modes.
- [x] #24 Test: A source-scan test (or lint rule) that fails if UI code under `se/trackky/ui`, `widget` or `notification` (whatever 041 named it) uses `ofLocalizedTime` or a hard-coded `HH:mm`/`h:mm` pattern outside the formatter.
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 `CAP_MEM=8G capped mise run android:test`
- [x] #2 `CAP_MEM=8G capped mise run android:lint`
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 909a082
<!-- SECTION:FINAL_SUMMARY:END -->
