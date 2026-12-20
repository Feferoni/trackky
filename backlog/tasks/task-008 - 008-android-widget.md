---
id: TASK-008
title: 008 android-widget
status: Done
assignee: []
created_date: '2026-12-20T13:54:55Z'
updated_date: '2026-12-20T13:58:02Z'
field_updated_at:
  labels: '2026-12-20T13:58:01.870Z'
  content: '2026-12-20T13:58:02.086Z'
labels:
  - android
dependencies:
  - TASK-006
references:
  - docs/tasks/008-android-widget.md
ordinal: 85000
workflow_history:
  - at: '2026-12-20T13:54:55Z'
    status: Done
  - at: '2026-12-20T13:58:02Z'
    checked: {ac: [1, 2, 3, 4, 5]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
A home-screen widget (Jetpack Glance) with a tap button per tracker that shows today's count.

### Scope
- In: `android/app/src/main/**/widget/**`, widget XML/metadata, manifest receiver entry.
- Out: Quick Settings tile (009), repository changes beyond what the widget needs.

### Verify
```
cd android && ./gradlew lint ktlintCheck testDebugUnitTest
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 A resizable widget; the user picks trackers in a configuration screen (default: all active).
- [x] #2 A tap logs via the shared repository with source `widget`, without opening the app, and the count updates within a second.
- [x] #3 Counts refresh after any change from the app, the tile or sync, and at local midnight.
- [x] #4 Only the widget receiver is exported, as Glance requires.
- [x] #5 Tests: the tap action handler is a plain class with unit tests; widget state mapping is unit-tested; Glance `runGlanceAppWidgetUnitTest` for rendering.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit f524c4f
<!-- SECTION:FINAL_SUMMARY:END -->
