---
id: TASK-039
title: 038 setup-insets
status: Done
assignee: []
created_date: '2026-12-20T13:55:01Z'
updated_date: '2026-12-20T13:58:38Z'
field_updated_at:
  labels: '2026-12-20T13:58:15.646Z'
  content: '2026-12-20T13:58:38.240Z'
labels:
  - android
dependencies:
  - TASK-030
references:
  - docs/tasks/038-setup-insets.md
ordinal: 39000
workflow_history:
  - at: '2026-12-20T13:55:01Z'
    status: Done
  - at: '2026-12-20T13:58:38Z'
    checked: {ac: [1, 2, 3, 4], dod: [1, 2]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
The setup screens (the QR scanner, the camera-denied screen and the confirm screen) keep their text and buttons clear of
the display cutout (camera hole), the status bar and the navigation bar. On a Pixel 9a, the scanner's hint text is
drawn under the front camera.

### Scope
- In: `android/app/src/main/kotlin/se/trackky/ui/setup/**` (`SetupActivities.kt`, `SetupScreen.kt`, `QrScannerView.kt`)
  and tests under `android/app/src/test/kotlin/se/trackky/ui/setup/`.
- Out: the main app's screens and the Settings screen.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 Scanner: the camera preview still fills the whole screen, edge to edge, behind the bars. The hint text is placed in the top area below the safe-drawing insets: `WindowInsets.safeDrawing`, which covers the cutout and the status bar, plus 16 dp. It gets a readable background (a scrim, or a surface with alpha) so it stays legible over any camera image.
- [x] #2 The camera-denied column and the confirm/result screen (`SetupScreen`) pad by `WindowInsets.safeDrawing`, so nothing sits under the cutout or the gesture bar. Long content stays scrollable.
- [x] #3 Both activities draw edge to edge in the same way, with `enableEdgeToEdge()` or the existing equivalent, so the insets are reported consistently on every API level from 29 to 37.
- [x] #4 Robolectric Compose tests give the screens fake insets: a top cutout or status bar of, say, 48 dp, and a bottom bar of 32 dp. They assert that the hint text's top edge and the confirm and cancel buttons' bounds lie inside the safe area, while the preview container still starts at y = 0.
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 `cd android && ./gradlew --stop; CAP_MEM=8G ~/.local/bin/capped ~/.local/bin/mise run android:test`
- [x] #2 `~/.local/bin/mise run android:lint`
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 1d52e03
<!-- SECTION:FINAL_SUMMARY:END -->
