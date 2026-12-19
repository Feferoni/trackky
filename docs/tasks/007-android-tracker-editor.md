# 007 android-tracker-editor

## Goal
Create, edit, reorder and archive trackers with a name, an icon and a color.

## Scope
- In: `android/app/src/main/**/ui/trackers/**`, an icon allow-list, navigation entry.
- Out: main screen behavior (006), sync (010).

## Acceptance criteria
- An icon picker with a curated, searchable allow-list of Material Symbols (bundled, no
  network). The icon id is stored and matches the server's `[a-z0-9_]{1,64}` rule.
- Name 1-64 chars (trimmed, must be unique among active trackers), color from a palette.
- Reorder by drag; archive instead of delete (history stays); restore archived trackers.
- Every edit bumps `updatedAt` so it syncs.
- Tests: validation unit tests; ViewModel tests; Compose UI test for create -> appears on
  the main screen.

## Verify
```
cd android && ./gradlew lint ktlintCheck testDebugUnitTest
```

## Depends on
005, 006 (shares navigation, so run after 006)
