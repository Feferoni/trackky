# 009 android-qs-tile

## Goal
Quick Settings tiles (reachable from the lockscreen) that log a tracker event with one tap.

## Scope
- In: `android/app/src/main/**/tile/**`, manifest `TileService` entries, tile settings.
- Out: widget (008).

## Acceptance criteria
- A fixed set of tile services (for example 3 slots); each slot is mapped to a tracker in
  the app. Label = tracker name, icon = tracker icon, subtitle = today's count.
- A tap logs via the shared repository with source `tile`, without unlocking (no
  `unlockAndRun`, since logging is harmless), then refreshes the tile.
- Tiles are exported only with `android.permission.BIND_QUICK_SETTINGS_TILE`.
- An unmapped slot shows as unavailable and explains how to set it up.
- Tests: the tile action handler and the slot -> tracker mapping are plain classes with
  unit tests.

## Verify
```
cd android && ./gradlew lint ktlintCheck testDebugUnitTest
```

## Depends on
006
