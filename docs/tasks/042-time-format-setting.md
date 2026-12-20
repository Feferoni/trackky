# 042 time-format setting

## Goal
The user chooses how times of day are shown: 24-hour `14:32`, 12-hour `2:32 PM`, or the phone's own "Use 24-hour
format" setting. One formatter is used everywhere a time is shown, so every screen agrees.

## Today (the bug)
- Home (`MainScreen.kt` `timeFormatter`), the widget (`TrackerWidget.kt`), History (`FilterSheet.kt`) and the 041
  lock-screen notification use `ofLocalizedTime/DateTime(FormatStyle.SHORT)`. That follows the *language*
  (en-US gives `2:32 PM`) and ignores Android's 24-hour switch.
- The time picker in `FilterSheet.kt` uses `DateFormat.is24HourFormat`, so the app disagrees with itself.
- `SettingsViewModel.kt` hardcodes `yyyy-MM-dd HH:mm:ss` for the last sync.

## Scope
- **In:** `android/**`.
- **Out:**
  - the sync wire format and the Diagnostics log file: they stay ISO-8601 UTC, since they're for machines and
    troubleshooting, not display;
  - Grafana, which has its own per-user time settings;
  - the server.

## Acceptance criteria
- **Settings → "Display" section:** "Time format" with three choices:
  - "Phone setting (now 24-hour)": shows what the phone currently uses; this is the default;
  - "24-hour (14:32)";
  - "12-hour (2:32 PM)".
  - The choice is stored in the app's preferences and kept across updates. Diagnostics lists it.
- **One `TimeFormatter`** (or similarly named) in a shared place, with a `Clock`/zone and the setting injected:
  - `time(instant)` gives `HH:mm` or `h:mm a`; the AM/PM text follows the locale;
  - `dateTime(instant)` gives the localized date plus that time;
  - "Phone setting" reads `DateFormat.is24HourFormat(context)` each time it formats, so a change in Android's
    settings shows without restarting the app.
- **Every place that shows a time to the user uses it:**
  - Home's "last" times, the widget, History rows and its filter sheet;
  - the time picker's 24-hour mode;
  - Settings' last-sync time;
  - the 041 lock-screen notification ("last 14:32");
  - any other displayed time a grep turns up.
  - No `ofLocalizedTime`, `FormatStyle.SHORT` time or hand-written `HH:mm` pattern is left in UI code.
- **Changing the setting updates everything:**
  - open screens immediately;
  - the widgets and the lock-screen notification right away, through the same refresh calls an event uses.
- Dates (History day headers and the like) stay localized; only the time part changes.

## Tests
- Formatter table test, with a fixed instant and zone:
  - 24h, 12h, and Phone setting with is24 true and false;
  - midnight and noon: `00:05` and `12:05 AM`, `12:00` and `12:00 PM`;
  - locales en-US, sv-SE and de-DE for the AM/PM text;
  - `dateTime` keeps the localized date.
- Settings ViewModel: the default is Phone setting, a choice persists, and the label shows the current phone mode.
- A Robolectric test for Home and the widget renders `14:32` under 24h and `2:32 PM` under 12h, from the same event.
- The 041 notification builder test checks both modes.
- A source-scan test (or lint rule) that fails if UI code under `se/trackky/ui`, `widget` or `notification`
  (whatever 041 named it) uses `ofLocalizedTime` or a hard-coded `HH:mm`/`h:mm` pattern outside the formatter.

## Verify
- `CAP_MEM=8G capped mise run android:test`
- `CAP_MEM=8G capped mise run android:lint`

## Depends on
041
