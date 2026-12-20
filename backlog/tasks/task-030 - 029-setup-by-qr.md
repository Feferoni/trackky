---
id: TASK-030
title: 029 setup-by-qr
status: Done
assignee: []
created_date: '2026-12-20T13:54:59Z'
updated_date: '2026-12-20T13:58:11Z'
field_updated_at:
  labels: '2026-12-20T13:58:11.651Z'
  content: '2026-12-20T13:58:11.880Z'
labels:
  - android
  - tools
  - docs
dependencies:
  - TASK-016
  - TASK-022
  - TASK-027
references:
  - docs/tasks/029-setup-by-qr.md
ordinal: 30000
workflow_history:
  - at: '2026-12-20T13:54:59Z'
    status: Done
  - at: '2026-12-20T13:58:11Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Set up sync on the phone in one step instead of typing the host, port and a 64-character token and
checking a fingerprint by eye. The PC prints a QR code (or pushes the same link over adb) holding the
server URL, the token and the root CA fingerprint. The app reads it, asks the user to confirm, and
connects.

### Scope
- In:
  - `tools/trk/**` (`pi qr`, `android setup`) and `mise.toml` (tasks `pi:qr`, `android:setup`);
  - `android/app/src/main/**/sync/**` (setup-link parser, apply flow);
  - the Sync tab in `android/app/src/main/**/ui/settings/**`;
  - a new setup activity / screen and a scanner screen;
  - `AndroidManifest.xml` (camera permission, the deep link);
  - `android/gradle/libs.versions.toml`, `android/app/build.gradle.kts` and
    `android/gradle/verification-metadata.xml` (new dependencies);
  - strings and tests under `android/app/src/test/**`;
  - `docs/pi-setup.md` (the new setup step).
- Out: the server and the sync API. Do not change how the token is stored (Keystore and Tink stay).

### Notes from task 016 (commit 054d986)
- `ChainFetcher.discover(host, port): Discovery(chain, root: X509Certificate?)` (implemented by `TlsProbe`)
  fetches `/trackky-ca.crt`. It blocks and throws `IOException` / `RootTooLargeException`, so call it on
  `Dispatchers.IO`.
- The root-vs-chain check is private `SyncServices.rootProblem`: `TlsProbe.isSelfSigned(root)` plus
  `PinnedTrustManager(root, clock).checkServerTrusted(chain, ...)`. Extract it into a public
  `SyncServices.pinFromSetupLink(expectedFingerprint)` (or similar) that does the following:
  1. call `discover`;
  2. require `root != null` (no fallback pin for QR setup);
  3. run the same checks;
  4. compare `Fingerprint.of(root)` with the link's `ca`, normalizing case and colons;
  5. call `pins.set(root, fallback = false)`;
  6. lift the sync block, as `acceptPin` does.
- Save the address before pinning: `save()` clears the pin when the origin changes.
- Fingerprint format: `Fingerprint.of` gives uppercase hex pairs separated by colons, the same as `trk pi ca`
  (`tools/trk/internal/pi/ca.go`; reuse it for `trk pi qr`). The link's `ca` is 64 hex chars without colons.
- `docs/pi-setup.md` still tells users to compare fingerprints with openssl. Point it to
  `mise run pi:ca` (and to the QR flow) as part of this task.
- Task 022 (commit 80ac498): `SettingsViewModel.onAddress(fullUrl)` splits into scheme, host and port;
  `SyncServices.save(address, allowPlainHttp, newToken)` takes the full URL string.

### Verify
```sh
mise run android:test
mise run android:lint
mise run tools:test
mise run tools:lint
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 Setup link (shared format) — **Format:** `trackky://setup?v=1&url=<urlencoded https://host:port>&token=<hex>&ca=<sha256 hex>`.
- [x] #2 Setup link (shared format) — **Parsing, in one Kotlin parser:** — Reject an unknown `v`, a missing or extra field, or a token that isn't 64 hex characters.
- [x] #3 Setup link (shared format) — **Parsing, in one Kotlin parser:** — Reject a `ca` that isn't 64 hex characters, and any `url` that is not https.
- [x] #4 Setup link (shared format) — **Parsing, in one Kotlin parser:** — `http://` is allowed only to a private address and only when the link has no `ca`; it reuses the existing plain-HTTP rule and the opt-in.
- [x] #5 Setup link (shared format) — **Spec:** document the format in `docs/pi-setup.md`.
- [x] #6 PC side (`trk`) — **`trk pi qr`** (`mise run pi:qr`) — builds the link from the deploy settings (host and port from the root `.env`, read by `trk` itself and never echoed) and the token;
- [x] #7 PC side (`trk`) — **`trk pi qr`** (`mise run pi:qr`) — takes the root fingerprint over ssh exactly as `trk pi ca` from 016 does;
- [x] #8 PC side (`trk`) — **`trk pi qr`** (`mise run pi:qr`) — prints the QR code in the terminal. Prints the link as text only with `--show-link`.
- [x] #9 PC side (`trk`) — **`trk pi qr`** (`mise run pi:qr`) — The token is never written to disk, logs or `--verbose` output.
- [x] #10 PC side (`trk`) — **`trk pi qr`** (`mise run pi:qr`) — **QR encoding:** either a small in-tree encoder with tests, or one pinned, vetted dependency such as `rsc.io/qr`. Note the choice in the commit; `govulncheck` must stay clean.
- [x] #11 PC side (`trk`) — **`trk android setup`** (`mise run android:setup`) — sends the same link to the connected phone with `adb shell am start -a android.intent.action.VIEW -d '<link>' se.trackky`;
- [x] #12 PC side (`trk`) — **`trk android setup`** (`mise run android:setup`) — fails clearly if no device is connected.
- [x] #13 PC side (`trk`) — **Tests:** link building, field encoding, and the QR round trip (encode, then decode with a test decoder, or check against known vectors). The adb invocation goes through the fake runner and must not leak the token in progress output.
- [x] #14 Phone side — **Two entry points, one flow:** — a "Scan QR code" button in the Sync tab opens a camera scanner (CameraX + zxing-core; no ML Kit, no Google Play services);
- [x] #15 Phone side — **Two entry points, one flow:** — a `trackky://setup` deep link (an exported activity with only that intent filter).
- [x] #16 Phone side — **Confirm screen:** both lead to the same screen, showing the host, port and CA fingerprint (never the token). The user must tap Confirm. Nothing is saved on Cancel. A deep link from another app can therefore never change settings silently.
- [x] #17 Phone side — **After Confirm:** — Fetch `/trackky-ca.crt` (016) and check that its SHA-256 equals `ca`. On a mismatch, refuse with a clear error and save nothing.
- [x] #18 Phone side — **After Confirm:** — Save the address, the token (through the existing encrypted store) and the root pin.
- [x] #19 Phone side — **After Confirm:** — Request the local-network permission if missing (017).
- [x] #20 Phone side — **After Confirm:** — Run a test sync, then show the result.
- [x] #21 Phone side — **Camera permission:** requested only when the user taps Scan. If it is denied, show text explaining how to use `mise run android:setup` instead.
- [x] #22 Phone side — **Data handling:** the scanner screen and the deep-link intent do not keep the raw link in saved state, logs or diagnostics, and the intent data is cleared after parsing. Logs say "setup link accepted for host X" or the reason it was rejected.
- [x] #23 Phone side — **Tests:** — every parser rule above;
- [x] #24 Phone side — **Tests:** — confirm/cancel (Robolectric);
- [x] #25 Phone side — **Tests:** — a fingerprint mismatch saves nothing (MockWebServer with `HeldCertificate`);
- [x] #26 Phone side — **Tests:** — a successful setup stores the pin and token and schedules sync;
- [x] #27 Phone side — **Tests:** — the token never appears in UI state or logs (Timber test tree).
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 91a2f9c
<!-- SECTION:FINAL_SUMMARY:END -->
