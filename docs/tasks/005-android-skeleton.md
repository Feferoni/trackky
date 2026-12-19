# 005 android-skeleton

## Goal
An Android project that builds, stores trackers and events in Room, and has the test and lint
setup that later Android tasks rely on.

## Scope
- In: `android/**` (Gradle wrapper, version catalog, `app` module, data layer, DI, an empty
  main screen that compiles).
- Out: real UI (006, 007), widget (008), tile (009), sync (010), diagnostics (011).

## Acceptance criteria
- Kotlin, Jetpack Compose with Material 3, Room with KSP, minSdk 29, target/compile the
  current stable SDK; versions in `gradle/libs.versions.toml`; Gradle dependency
  verification (`verification-metadata.xml`) enabled.
- Package `se.trackky` (or similar, no real brand); app name "trackky".
- Entities:
  - `Tracker(id uuid, name, icon, color, sortOrder, archived, createdAt, updatedAt)`
  - `Event(id uuid, trackerId, timestampUtc, utcOffsetMinutes, source, deleted, synced, createdAt, updatedAt)`
  - Indexes on `(trackerId, timestampUtc)` and `synced`.
- Room `exportSchema = true` to `android/app/schemas`; `MigrationTestHelper` test in place.
- Two default trackers ("Snus", "Nicotine-free snus") are created on first run, once only.
- `Clock` interface with a system and a fake implementation; a repository API that is
  single-sourced for app, widget and tile: `logEvent(trackerId, source)`,
  `undoLast(trackerId)`, `todayCount(trackerId): Flow<Int>`. "Today" uses the device's
  current zone and each event's stored offset.
- Tests: DAO tests (Robolectric or instrumented-free in-memory Room), repository tests for
  day boundaries/DST with the fake clock, default-tracker seeding runs once.
- Lint (warnings as errors) and ktlint configured; `allowBackup` with
  `dataExtractionRules` that exclude secrets; nothing exported besides the launcher.

## Verify
```
cd android && ./gradlew lint ktlintCheck testDebugUnitTest assembleDebug
```

## Depends on
001
