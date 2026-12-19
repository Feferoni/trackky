# 017 android-local-network-permission

## Goal
On Android 17 (API 37) an app that targets API 37 needs the runtime permission
`android.permission.ACCESS_LOCAL_NETWORK` to reach hosts on the home network; without it the
system silently drops the connection and sync fails with `SocketTimeoutException`. Declare,
request and handle that permission so sync to the Pi works, and so a missing permission is
reported as such instead of as "offline".

Found on a Pixel 9a, Android 17 / SDK 37: `adb shell` reaches 192.168.1.250:1337, but the app
times out connecting to it; the app holds only `INTERNET`.

## Scope
- In: `android/app/src/main/AndroidManifest.xml`, `android/app/src/main/**/sync/**`,
  `**/ui/settings/**`, `**/diagnostics/**` (only to add an outcome/error class), `res/values/strings.xml`,
  and tests under `android/app/src/test/**` (including `ManifestExportsTest` if it checks permissions).
- Out: server, `deploy/`, TLS pinning changes (task 016), new dependencies. If one is needed, stop and report.

## Acceptance criteria
- Before writing code, confirm the permission's exact name, protection level and the API
  level that enforces it from the compileSdk platform (`android.jar` / `Manifest.permission`),
  and note it in the commit message. Do not guess.
- The manifest declares `ACCESS_LOCAL_NETWORK` (with `maxSdkVersion` / `tools` attributes only
  if the platform requires them). minSdk stays 29; code that touches the permission is gated on
  `Build.VERSION.SDK_INT`, and on older versions behaves as granted.
- Settings: "Test connection", "Sync now" and switching sync on first check the permission; if
  it is missing they request it (Activity Result API). On denial: a clear message explaining why
  it is needed and a button that opens the app's system settings page. No network call is made
  without the permission.
- Background sync (worker, triggered by app, widget or tile): if the permission is missing, no
  request is made; the attempt is recorded with a distinct outcome/error class (e.g.
  `permission` / `local_network_denied`), not `offline`, is logged via Timber, and scheduled
  runs are blocked like auth/TLS/config errors until the permission is granted (re-checked on
  app start and when Settings resumes). Never prompt from the background.
- Diagnostics and the Settings "last error" show the new outcome in plain words.
- The permission check goes through a small injectable interface so it is testable on the JVM.
- Tests: granted → sync proceeds; denied → no HTTP request reaches MockWebServer, outcome is the
  new class, scheduled work is blocked, then unblocked once granted; Settings UI shows the
  rationale and the settings button on denial (Robolectric); below API 37 no request is made;
  manifest declares the permission.

## Verify
```sh
cd android && ./gradlew lint ktlintCheck testDebugUnitTest assembleDebug
cd .. && ./scripts/test-all.sh
```
Manual (main session, on the phone): `./gradlew installDebug`, Settings → server
`https://192.168.1.250:1337` → Test connection → permission prompt → allow → fingerprint dialog.

## Depends on
010
