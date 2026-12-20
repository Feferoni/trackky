---
id: TASK-005
title: 005 android-skeleton
status: Done
assignee: []
created_date: '2026-12-20T13:54:55Z'
updated_date: '2026-12-20T13:58:00Z'
field_updated_at:
  labels: '2026-12-20T13:58:00.533Z'
  content: '2026-12-20T13:58:00.747Z'
labels:
  - android
dependencies:
  - TASK-001
references:
  - docs/tasks/005-android-skeleton.md
ordinal: 82000
workflow_history:
  - at: '2026-12-20T13:54:55Z'
    status: Done
  - at: '2026-12-20T13:58:00Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
An Android project that builds, stores trackers and events in Room, and has the test and lint
setup that later Android tasks rely on.

### Scope
- In: `android/**` (Gradle wrapper, version catalog, `app` module, data layer, DI, an empty
  main screen that compiles).
- Out: real UI (006, 007), widget (008), tile (009), sync (010), diagnostics (011).

### Verify
```
cd android && ./gradlew lint ktlintCheck testDebugUnitTest assembleDebug
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 Kotlin, Jetpack Compose with Material 3, Room with KSP, minSdk 29, target/compile the current stable SDK; versions in `gradle/libs.versions.toml`; Gradle dependency verification (`verification-metadata.xml`) enabled.
- [x] #2 Package `se.trackky` (or similar, no real brand); app name "trackky".
- [x] #3 Entities — `Tracker(id uuid, name, icon, color, sortOrder, archived, createdAt, updatedAt)`
- [x] #4 Entities — `Event(id uuid, trackerId, timestampUtc, utcOffsetMinutes, source, deleted, synced, createdAt, updatedAt)`
- [x] #5 Entities — Indexes on `(trackerId, timestampUtc)` and `synced`.
- [x] #6 Room `exportSchema = true` to `android/app/schemas`; `MigrationTestHelper` test in place.
- [x] #7 Two default trackers ("Snus", "Nicotine-free snus") are created on first run, once only.
- [x] #8 `Clock` interface with a system and a fake implementation; a repository API that is single-sourced for app, widget and tile: `logEvent(trackerId, source)`, `undoLast(trackerId)`, `todayCount(trackerId): Flow<Int>`. "Today" uses the device's current zone and each event's stored offset.
- [x] #9 Tests: DAO tests (Robolectric or instrumented-free in-memory Room), repository tests for day boundaries/DST with the fake clock, default-tracker seeding runs once.
- [x] #10 Lint (warnings as errors) and ktlint configured; `allowBackup` with `dataExtractionRules` that exclude secrets; nothing exported besides the launcher.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit bd3faaf
<!-- SECTION:FINAL_SUMMARY:END -->
