---
id: TASK-011
title: 011 android-diagnostics
status: Done
assignee: []
created_date: '2026-12-20T13:54:56Z'
updated_date: '2026-12-20T13:58:03Z'
field_updated_at:
  labels: '2026-12-20T13:58:03.172Z'
  content: '2026-12-20T13:58:03.387Z'
labels:
  - android
dependencies:
  - TASK-005
  - TASK-010
references:
  - docs/tasks/011-android-diagnostics.md
ordinal: 78000
workflow_history:
  - at: '2026-12-20T13:54:56Z'
    status: Done
  - at: '2026-12-20T13:58:03Z'
    checked: {ac: [1, 2, 3, 4, 5]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Local logging and a Diagnostics screen so problems on the phone can be traced and shared.

### Scope
- In: `android/app/src/main/**/diagnostics/**`, `**/ui/diagnostics/**`, Timber setup,
  a `FileProvider` for sharing.
- Out: sync logic itself (010), which only calls the logging API.

### Verify
```
cd android && ./gradlew lint ktlintCheck testDebugUnitTest
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 A Timber file tree: a rolling log in app-private storage, about 1 MB in total across 2 files, one line per entry with timestamp, level, tag and message; it never blocks the UI thread.
- [x] #2 An uncaught-exception handler writes the stack trace to the log, then defers to the default handler.
- [x] #3 A redaction filter removes anything that looks like the token or an `Authorization` header before writing.
- [x] #4 Diagnostics screen: app/build/Android version, device id, DB counts (trackers, events, unsynced), list of unsynced events, last sync result in full, recent log (tail), "Share logs" -> zip through `FileProvider` with an `ACTION_SEND` chooser.
- [x] #5 Tests: rotation at the size limit; redaction; the crash handler writes and then chains; the zip contents.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 59fb9fe
<!-- SECTION:FINAL_SUMMARY:END -->
