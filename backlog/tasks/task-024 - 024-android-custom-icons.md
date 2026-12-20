---
id: TASK-024
title: 024 android-custom-icons
status: Done
assignee: []
created_date: '2026-12-20T13:54:58Z'
updated_date: '2026-12-20T13:58:09Z'
field_updated_at:
  labels: '2026-12-20T13:58:08.833Z'
  content: '2026-12-20T13:58:09.061Z'
labels:
  - android
dependencies:
  - TASK-020
  - TASK-023
references:
  - docs/tasks/024-android-custom-icons.md
ordinal: 68000
workflow_history:
  - at: '2026-12-20T13:54:58Z'
    status: Done
  - at: '2026-12-20T13:58:09Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Let the user upload their own image as a tracker icon, stored on the phone and used by the app,
widget and tiles. (Syncing the image to the server is a later task.)

### Scope
- In: `android/app/src/main/**/icons/**`, `ui/trackers/**` (icon picker), `data/**` (file lifecycle),
  widget and tile icon rendering (only to support custom icons), strings, tests under
  `android/app/src/test/**`.
- Out: server and sync API (icon keys already allow `[a-z0-9_]{1,64}`), new dependencies unless clearly
  required (then stop and report).

### Verify
```sh
cd android && ./gradlew lint ktlintCheck testDebugUnitTest assembleDebug
cd .. && ./scripts/test-all.sh
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 The editor's icon picker has an "Upload" option that opens the system Photo Picker (`PickVisualMedia`, images only, no storage permission), then a simple square crop in Compose.
- [x] #2 The image is decoded with `ImageDecoder` (with a size limit on input, e.g. 20 MB / 8000 px), cropped, scaled to 192×192 and re-encoded as PNG into app-private storage (`filesDir/icons/<key>.png`); this strips EXIF/location. Key format `custom_<32 hex>` fits the server's icon rule.
- [x] #3 `TrackerIcon(key)` renders custom keys from the file, with a fallback icon if the file is missing (e.g. on another device after sync). Widget uses the bitmap; Quick Settings tiles use `Icon.createWithBitmap` (shown monochrome by the system, documented in a string or help text).
- [x] #4 Deleting a tracker or replacing its icon removes the old file; orphaned files are cleaned on app start.
- [x] #5 Icon files are excluded from cloud backup only if the tracker data is (keep the same rule as the DB).
- [x] #6 Logging: upload success / failure (size and reason, never the image or its URI).
- [x] #7 Tests: decode → crop → 192 px PNG with no EXIF; too-large and non-image input rejected; key format; fallback when file missing; cleanup on delete / replace / orphan; picker UI flow (Robolectric with a fake picker result).
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 3134190
<!-- SECTION:FINAL_SUMMARY:END -->
