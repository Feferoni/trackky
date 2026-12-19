# 008 android-widget

## Goal
A home-screen widget (Jetpack Glance) with a tap button per tracker that shows today's count.

## Scope
- In: `android/app/src/main/**/widget/**`, widget XML/metadata, manifest receiver entry.
- Out: Quick Settings tile (009), repository changes beyond what the widget needs.

## Acceptance criteria
- A resizable widget; the user picks trackers in a configuration screen (default: all active).
- A tap logs via the shared repository with source `widget`, without opening the app, and
  the count updates within a second.
- Counts refresh after any change from the app, the tile or sync, and at local midnight.
- Only the widget receiver is exported, as Glance requires.
- Tests: the tap action handler is a plain class with unit tests; widget state mapping is
  unit-tested; Glance `runGlanceAppWidgetUnitTest` for rendering.

## Verify
```
cd android && ./gradlew lint ktlintCheck testDebugUnitTest
```

## Depends on
006
