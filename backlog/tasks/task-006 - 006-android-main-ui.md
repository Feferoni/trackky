---
id: TASK-006
title: 006 android-main-ui
status: Done
assignee: []
created_date: '2026-12-20T13:54:55Z'
updated_date: '2026-12-20T13:58:01Z'
field_updated_at:
  labels: '2026-12-20T13:58:00.970Z'
  content: '2026-12-20T13:58:01.198Z'
labels:
  - android
dependencies:
  - TASK-005
references:
  - docs/tasks/006-android-main-ui.md
ordinal: 83000
workflow_history:
  - at: '2026-12-20T13:54:55Z'
    status: Done
  - at: '2026-12-20T13:58:01Z'
    checked: {ac: [1, 2, 3, 4, 5, 6]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
The main screen: one large button per tracker showing today's count, a quick undo, and today's
list of events.

### Scope
- In: `android/app/src/main/**/ui/main/**`, navigation setup, strings, theme.
- Out: tracker editing (007), widget (008), tile (009), settings and sync (010).

### Verify
```
cd android && ./gradlew lint ktlintCheck testDebugUnitTest
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 A grid of tracker buttons (icon, name, today's count) in sort order, excluding archived trackers. A tap logs an event with source `app`, shows haptic feedback and updates the count immediately.
- [x] #2 A snackbar with "Undo" after each tap; undo soft-deletes that event.
- [x] #3 Today's events listed newest first with local time and tracker; long-press deletes with confirmation.
- [x] #4 Counts and the list roll over at local midnight without restarting the app.
- [x] #5 Dark and light themes, dynamic color on Android 12+, content descriptions on all buttons.
- [x] #6 Tests: ViewModel unit tests (fake repository + fake clock); Compose UI tests for tap increments count, undo, midnight rollover.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 35708cc
<!-- SECTION:FINAL_SUMMARY:END -->
