# 038 setup-insets

## Goal
The setup screens (the QR scanner, the camera-denied screen and the confirm screen) keep their text and buttons clear of
the display cutout (camera hole), the status bar and the navigation bar. On a Pixel 9a, the scanner's hint text is
drawn under the front camera.

## Scope
- In: `android/app/src/main/kotlin/se/trackky/ui/setup/**` (`SetupActivities.kt`, `SetupScreen.kt`, `QrScannerView.kt`)
  and tests under `android/app/src/test/kotlin/se/trackky/ui/setup/`.
- Out: the main app's screens and the Settings screen.

## Acceptance criteria
- Scanner: the camera preview still fills the whole screen, edge to edge, behind the bars. The hint text is placed in
  the top area below the safe-drawing insets: `WindowInsets.safeDrawing`, which covers the cutout and the status bar,
  plus 16 dp. It gets a readable background (a scrim, or a surface with alpha) so it stays legible over any camera image.
- The camera-denied column and the confirm/result screen (`SetupScreen`) pad by `WindowInsets.safeDrawing`, so nothing
  sits under the cutout or the gesture bar. Long content stays scrollable.
- Both activities draw edge to edge in the same way, with `enableEdgeToEdge()` or the existing equivalent, so the insets
  are reported consistently on every API level from 29 to 37.
- Robolectric Compose tests give the screens fake insets: a top cutout or status bar of, say, 48 dp, and a bottom bar of
  32 dp. They assert that the hint text's top edge and the confirm and cancel buttons' bounds lie inside the safe area,
  while the preview container still starts at y = 0.

## Verify
- `cd android && ./gradlew --stop; CAP_MEM=8G ~/.local/bin/capped ~/.local/bin/mise run android:test`
- `~/.local/bin/mise run android:lint`

## Depends on
029
