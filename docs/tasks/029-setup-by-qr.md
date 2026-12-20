# 029 setup-by-qr

## Goal
Set up sync on the phone in one step instead of typing the host, port and a 64-character token and
checking a fingerprint by eye. The PC prints a QR code (or pushes the same link over adb) holding the
server URL, the token and the root CA fingerprint. The app reads it, asks the user to confirm, and
connects.

## Scope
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

## Acceptance criteria
### Setup link (shared format)
- **Format:** `trackky://setup?v=1&url=<urlencoded https://host:port>&token=<hex>&ca=<sha256 hex>`.
- **Parsing, in one Kotlin parser:**
  - Reject an unknown `v`, a missing or extra field, or a token that isn't 64 hex characters.
  - Reject a `ca` that isn't 64 hex characters, and any `url` that is not https.
  - `http://` is allowed only to a private address and only when the link has no `ca`; it reuses
    the existing plain-HTTP rule and the opt-in.
- **Spec:** document the format in `docs/pi-setup.md`.

### PC side (`trk`)
- **`trk pi qr`** (`mise run pi:qr`):
  - builds the link from the deploy settings (host and port from the root `.env`, read by `trk` itself
    and never echoed) and the token;
  - takes the root fingerprint over ssh exactly as `trk pi ca` from 016 does;
  - prints the QR code in the terminal. Prints the link as text only with `--show-link`.
  - The token is never written to disk, logs or `--verbose` output.
  - **QR encoding:** either a small in-tree encoder with tests, or one pinned, vetted dependency such
    as `rsc.io/qr`. Note the choice in the commit; `govulncheck` must stay clean.
- **`trk android setup`** (`mise run android:setup`):
  - sends the same link to the connected phone with
    `adb shell am start -a android.intent.action.VIEW -d '<link>' se.trackky`;
  - fails clearly if no device is connected.
- **Tests:** link building, field encoding, and the QR round trip (encode, then decode with a test
  decoder, or check against known vectors). The adb invocation goes through the fake runner and must
  not leak the token in progress output.

### Phone side
- **Two entry points, one flow:**
  1. a "Scan QR code" button in the Sync tab opens a camera scanner (CameraX + zxing-core; no ML Kit,
     no Google Play services);
  2. a `trackky://setup` deep link (an exported activity with only that intent filter).
- **Confirm screen:** both lead to the same screen, showing the host, port and CA fingerprint (never the
  token). The user must tap Confirm. Nothing is saved on Cancel. A deep link from another app can
  therefore never change settings silently.
- **After Confirm:**
  1. Fetch `/trackky-ca.crt` (016) and check that its SHA-256 equals `ca`. On a mismatch, refuse with a
     clear error and save nothing.
  2. Save the address, the token (through the existing encrypted store) and the root pin.
  3. Request the local-network permission if missing (017).
  4. Run a test sync, then show the result.
- **Camera permission:** requested only when the user taps Scan. If it is denied, show text explaining
  how to use `mise run android:setup` instead.
- **Data handling:** the scanner screen and the deep-link intent do not keep the raw link in saved
  state, logs or diagnostics, and the intent data is cleared after parsing. Logs say "setup link
  accepted for host X" or the reason it was rejected.
- **Tests:**
  - every parser rule above;
  - confirm/cancel (Robolectric);
  - a fingerprint mismatch saves nothing (MockWebServer with `HeldCertificate`);
  - a successful setup stores the pin and token and schedules sync;
  - the token never appears in UI state or logs (Timber test tree).

## Verify
```sh
mise run android:test
mise run android:lint
mise run tools:test
mise run tools:lint
```

## Depends on
016 (root CA endpoint and `trk pi ca`), 022 (Sync tab), 027a (`trk`)

## Notes from task 016 (commit 054d986)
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
