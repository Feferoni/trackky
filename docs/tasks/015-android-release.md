# 015 android-release

## Goal
A signed, minified (R8) release build of the app that can be installed on the phone and used every day.
Its signing key lives outside the repo.

## Scope
- In:
  - `android/app/build.gradle.kts`, `android/app/proguard-rules.pro`,
    `android/gradle/libs.versions.toml` and `android/gradle/verification-metadata.xml`, only if needed;
  - `tools/trk/**` (`android keystore`, `android release`) and `mise.toml` (tasks `android:release`,
    `android:install:release`);
  - `.gitignore`;
  - `docs/pi-setup.md` or a new `docs/android-release.md`.
- Out: app features, the server and deploy.

## Acceptance criteria
- **Signing:**
  - Configured from `~/.config/trackky/release.properties` (keystore path, alias, passwords; mode
    0600) or from env vars `TRACKKY_KEYSTORE*`. Never from files in the repo.
  - With no config, the release build fails with a clear message; the debug build still works.
  - `.gitignore` covers `*.jks` and `*.keystore`.
- **`trk android keystore`:**
  - creates the keystore with `keytool` (RSA 4096 or EC P-256, validity 30 years) and writes
    `release.properties` with mode 0600;
  - prompts for, or generates, passwords and never prints them;
  - refuses to overwrite an existing keystore;
  - tells the user to back up the keystore (losing it means users must uninstall to update).
- **IDs:**
  - Release keeps `applicationId` `se.trackky`. Debug gets `applicationIdSuffix ".debug"` and its own
    label "trackky (debug)", so both can be installed side by side.
  - Widgets, tiles, the FileProvider authority and WorkManager use `${applicationId}`, never a
    hard-coded package, so both variants work.
- **R8:**
  - `isMinifyEnabled` and `isShrinkResources` are on for release.
  - Keep rules cover kotlinx-serialization, Room, Tink, Glance receivers, TileService and WorkManager
    workers. Rely on the libraries' consumer rules where they exist, and add only what is proven
    missing.
  - `lintRelease` and `assembleRelease` pass.
  - A JVM or Robolectric test (or the release unit-test variant) exercises serialization of the wire
    types under the release configuration, if feasible. Otherwise document the manual check below.
- **Version:** `versionCode` and `versionName` come from git (commit count, `git describe`), shown in
  Diagnostics and sent as `X-Client-Version`.
- **Moving from the debug build:** document the steps:
  1. sync;
  2. install release;
  3. set up (029 QR or by hand);
  4. sync pulls trackers and events back;
  5. uninstall the old debug app.
  - A test must prove that a fresh database plus a full pull restores trackers (including order,
    hidden and deleted state) and events. Write that test if it does not exist yet.
- **Manual check, done by the main session on the phone:**
  - install the release build;
  - tap from the app, the widget and a tile;
  - sync, look at Diagnostics, share logs;
  - reboot, then check the token still decrypts.

## Verify
```sh
mise run android:test
mise run android:lint
cd android && ./gradlew lintRelease assembleRelease   # with a throwaway keystore from `trk android keystore` in a temp HOME
mise run tools:test
```

## Depends on
027a (`trk`), 021, 022, 024 (feature work done first so R8 rules cover it)
