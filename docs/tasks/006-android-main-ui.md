# 006 android-main-ui

## Goal
The main screen: one large button per tracker showing today's count, a quick undo, and today's
list of events.

## Scope
- In: `android/app/src/main/**/ui/main/**`, navigation setup, strings, theme.
- Out: tracker editing (007), widget (008), tile (009), settings and sync (010).

## Acceptance criteria
- A grid of tracker buttons (icon, name, today's count) in sort order, excluding archived
  trackers. A tap logs an event with source `app`, shows haptic feedback and updates the
  count immediately.
- A snackbar with "Undo" after each tap; undo soft-deletes that event.
- Today's events listed newest first with local time and tracker; long-press deletes with
  confirmation.
- Counts and the list roll over at local midnight without restarting the app.
- Dark and light themes, dynamic color on Android 12+, content descriptions on all buttons.
- Tests: ViewModel unit tests (fake repository + fake clock); Compose UI tests for tap
  increments count, undo, midnight rollover.

## Verify
```
cd android && ./gradlew lint ktlintCheck testDebugUnitTest
```

## Depends on
005
