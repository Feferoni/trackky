---
id: TASK-010
title: 010 android-sync
status: Done
assignee: []
created_date: '2026-12-20T13:54:56Z'
updated_date: '2026-12-20T13:58:02Z'
field_updated_at:
  labels: '2026-12-20T13:58:02.732Z'
  content: '2026-12-20T13:58:02.947Z'
labels:
  - android
dependencies:
  - TASK-002
  - TASK-006
references:
  - docs/tasks/010-android-sync.md
ordinal: 10000
workflow_history:
  - at: '2026-12-20T13:54:56Z'
    status: Done
  - at: '2026-12-20T13:58:02Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Sync trackers and events with the Pi server in the background, configured from a Settings
screen, securely and traceably.

### Scope
- In: `android/app/src/main/**/sync/**`, `**/ui/settings/**`, network security config,
  Kotlin contract tests that read `contract/*.json`.
- Out: server changes (002); if the API needs changing, stop and report.

### Verify
```
cd android && ./gradlew lint ktlintCheck testDebugUnitTest
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 Settings: a server address (validated `https://` URL, or `http://` only if "Allow plain HTTP" is on and the host is a private IPv4/IPv6 address or `.local`), token (masked input), sync on/off, "Test connection" (`GET /api/health`), "Sync now", last success time, last error with its request ID.
- [x] #2 TLS pinning: on the first "Test connection" over https the app shows the certificate's SHA-256 fingerprint; after the user accepts it, only that cert is trusted. A mismatch fails with a clear error and an option to re-pin.
- [x] #3 The token is stored encrypted (Android Keystore + Tink-backed DataStore) and excluded from backups.
- [x] #4 WorkManager: expedited one-off sync after a tap (network constraint), periodic every 15 min, on app start; unique work so syncs never overlap; exponential backoff.
- [x] #5 Each attempt sends `X-Request-ID`, `X-Client-Version`, `device_id` (a random id kept per install); events are sent in batches of at most 500; accepted ids are marked synced; pulled changes are merged with the same last-write-wins rule as the server.
- [x] #6 Errors are classified as network, auth, tls, server or bad_request. Auth and TLS errors stop retries until settings change.
- [x] #7 Tests: contract tests parse `contract/` fixtures; MockWebServer tests for success, duplicate resend, 401, 429, 500, timeout, malformed body, cert-pin mismatch; WorkManager `TestDriver` tests; URL/host validation unit tests; the token never appears in logs.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit a5bdf48
<!-- SECTION:FINAL_SUMMARY:END -->
