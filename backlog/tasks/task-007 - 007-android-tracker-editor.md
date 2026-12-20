---
id: TASK-007
title: 007 android-tracker-editor
status: Done
assignee: []
created_date: '2026-12-20T13:54:55Z'
updated_date: '2026-12-20T13:58:01Z'
field_updated_at:
  labels: '2026-12-20T13:58:01.427Z'
  content: '2026-12-20T13:58:01.648Z'
labels:
  - android
dependencies:
  - TASK-005
  - TASK-006
references:
  - docs/tasks/007-android-tracker-editor.md
ordinal: 84000
workflow_history:
  - at: '2026-12-20T13:54:55Z'
    status: Done
  - at: '2026-12-20T13:58:01Z'
    checked: {ac: [1, 2, 3, 4, 5]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Create, edit, reorder and archive trackers with a name, an icon and a color.

### Scope
- In: `android/app/src/main/**/ui/trackers/**`, an icon allow-list, navigation entry.
- Out: main screen behavior (006), sync (010).

### Verify
```
cd android && ./gradlew lint ktlintCheck testDebugUnitTest
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 An icon picker with a curated, searchable allow-list of Material Symbols (bundled, no network). The icon id is stored and matches the server's `[a-z0-9_]{1,64}` rule.
- [x] #2 Name 1-64 chars (trimmed, must be unique among active trackers), color from a palette.
- [x] #3 Reorder by drag; archive instead of delete (history stays); restore archived trackers.
- [x] #4 Every edit bumps `updatedAt` so it syncs.
- [x] #5 Tests: validation unit tests; ViewModel tests; Compose UI test for create -> appears on the main screen.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 24152dd
<!-- SECTION:FINAL_SUMMARY:END -->
