# 024 android-custom-icons

## Goal
Let the user upload their own image as a tracker icon, stored on the phone and used by the app,
widget and tiles. (Syncing the image to the server is a later task.)

## Scope
- In: `android/app/src/main/**/icons/**`, `ui/trackers/**` (icon picker), `data/**` (file lifecycle),
  widget and tile icon rendering (only to support custom icons), strings, tests under
  `android/app/src/test/**`.
- Out: server and sync API (icon keys already allow `[a-z0-9_]{1,64}`), new dependencies unless clearly
  required (then stop and report).

## Acceptance criteria
- The editor's icon picker has an "Upload" option that opens the system Photo Picker
  (`PickVisualMedia`, images only, no storage permission), then a simple square crop in Compose.
- The image is decoded with `ImageDecoder` (with a size limit on input, e.g. 20 MB / 8000 px), cropped,
  scaled to 192×192 and re-encoded as PNG into app-private storage (`filesDir/icons/<key>.png`); this
  strips EXIF/location. Key format `custom_<32 hex>` fits the server's icon rule.
- `TrackerIcon(key)` renders custom keys from the file, with a fallback icon if the file is missing
  (e.g. on another device after sync). Widget uses the bitmap; Quick Settings tiles use
  `Icon.createWithBitmap` (shown monochrome by the system, documented in a string or help text).
- Deleting a tracker or replacing its icon removes the old file; orphaned files are cleaned on app start.
- Icon files are excluded from cloud backup only if the tracker data is (keep the same rule as the DB).
- Logging: upload success / failure (size and reason, never the image or its URI).
- Tests: decode → crop → 192 px PNG with no EXIF; too-large and non-image input rejected; key format;
  fallback when file missing; cleanup on delete / replace / orphan; picker UI flow (Robolectric with a
  fake picker result).

## Verify
```sh
cd android && ./gradlew lint ktlintCheck testDebugUnitTest assembleDebug
cd .. && ./scripts/test-all.sh
```

## Depends on
020, 023
