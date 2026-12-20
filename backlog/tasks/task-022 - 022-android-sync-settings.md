---
id: TASK-022
title: 022 android-sync-settings
status: Done
assignee: []
created_date: '2026-12-20T13:54:58Z'
updated_date: '2026-12-20T13:58:08Z'
field_updated_at:
  labels: '2026-12-20T13:58:07.927Z'
  content: '2026-12-20T13:58:08.153Z'
labels:
  - android
dependencies:
  - TASK-019
references:
  - docs/tasks/022-android-sync-settings.md
ordinal: 66000
workflow_history:
  - at: '2026-12-20T13:54:58Z'
    status: Done
  - at: '2026-12-20T13:58:08Z'
    checked: {ac: [1, 2, 3, 4, 5]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Make the Sync settings tab easier to use: separate Host and Port fields, a show/hide toggle for the
token, and a choice of how often to sync.

### Scope
- In: `android/app/src/main/**/ui/settings/**`, `sync/**` (address model, scheduler interval), strings,
  tests under `android/app/src/test/**`.
- Out: TLS pinning behaviour (016), server, other Settings tabs.

### Verify
```sh
cd android && ./gradlew lint ktlintCheck testDebugUnitTest assembleDebug
cd .. && ./scripts/test-all.sh
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 Address: scheme (https by default; http only with "Allow plain HTTP" and the existing private-host rule), Host field and Port field. Empty port = default (443 for https, 80 for http). Port validated 1–65535. Existing stored URLs migrate to host + port without user action. Changing host or port still clears the pin and cursor (as today).
- [x] #2 Token: masked by default with an eye button to show / hide while editing; pasting works; the token is never placed in UI state that is saved to disk or logged; it is hidden again when leaving the screen.
- [x] #3 Sync interval: 15 min, 30 min, 1 h, 6 h, Manual only (no periodic work). Changing it reschedules the periodic work (unique name, UPDATE policy); sync after a tap and on app start stay. Stored in DataStore.
- [x] #4 Logging: interval change and address change (host only, never the token).
- [x] #5 Tests: host/port parsing and defaults, migration of an old full URL, port validation, plain-HTTP rule still enforced, token toggle (Robolectric) and no token in saved state, interval → WorkManager request (work-testing), Manual cancels periodic work.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 80ac498
<!-- SECTION:FINAL_SUMMARY:END -->
