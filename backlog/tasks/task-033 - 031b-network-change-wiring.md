---
id: TASK-033
title: 031b network-change-wiring
status: Done
assignee: []
created_date: '2026-12-20T13:55:00Z'
updated_date: '2026-12-20T13:58:36Z'
field_updated_at:
  labels: '2026-12-20T13:58:12.998Z'
  content: '2026-12-20T13:58:36.835Z'
labels:
  - android
dependencies:
  - TASK-032
references:
  - docs/tasks/031b-network-change-wiring.md
ordinal: 33000
workflow_history:
  - at: '2026-12-20T13:55:00Z'
    status: Done
  - at: '2026-12-20T13:58:36Z'
    checked: {ac: [1, 2, 3], dod: [1, 2]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Turn on the network-change reset from task 031. `AndroidNetworkId` and `DefaultApiFactory(networkId = …)` exist and are
tested, but the app doesn't use them yet. So the address that worked last is never cleared when the phone moves between
Wi-Fi and mobile data.

### Scope
- In: `android/app/src/main/AndroidManifest.xml` (add `android.permission.ACCESS_NETWORK_STATE`, a normal install-time
  permission), `android/app/src/main/kotlin/se/trackky/TrackkyApp.kt` (pass `networkId = AndroidNetworkId(app)` to
  `DefaultApiFactory`), and tests, including `ManifestExportsTest` or a manifest permission test if one checks the
  permission list.
- Out: everything else.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 The manifest declares `ACCESS_NETWORK_STATE`, and a test asserts it. No other new permissions.
- [x] #2 The app's `DefaultApiFactory` gets a real `AndroidNetworkId`. A Robolectric test checks the wiring: the factory in the app container has a network id provider that isn't the constant default.
- [x] #3 `AndroidNetworkId` handles no active network and a `SecurityException` by returning a stable fallback id, never crashing. Unit tests cover both, with Robolectric's shadow `ConnectivityManager`.
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 `cd android && ./gradlew --stop; CAP_MEM=8G ~/.local/bin/capped ~/.local/bin/mise run android:test`
- [x] #2 `~/.local/bin/mise run android:lint`
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 158830e
<!-- SECTION:FINAL_SUMMARY:END -->
