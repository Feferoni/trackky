---
id: TASK-015
title: 015 android-release
status: Done
assignee: []
created_date: '2026-12-20T13:54:57Z'
updated_date: '2026-12-20T13:58:04Z'
field_updated_at:
  labels: '2026-12-20T13:58:04.745Z'
  content: '2026-12-20T13:58:04.958Z'
labels:
  - android
  - tools
  - docs
dependencies:
  - TASK-027
  - TASK-021
  - TASK-022
  - TASK-024
references:
  - docs/tasks/015-android-release.md
ordinal: 15000
workflow_history:
  - at: '2026-12-20T13:54:57Z'
    status: Done
  - at: '2026-12-20T13:58:04Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
A signed, minified (R8) release build of the app that can be installed on the phone and used every day.
Its signing key lives outside the repo.

### Scope
- In:
  - `android/app/build.gradle.kts`, `android/app/proguard-rules.pro`,
    `android/gradle/libs.versions.toml` and `android/gradle/verification-metadata.xml`, only if needed;
  - `tools/trk/**` (`android keystore`, `android release`) and `mise.toml` (tasks `android:release`,
    `android:install:release`);
  - `.gitignore`;
  - `docs/pi-setup.md` or a new `docs/android-release.md`.
- Out: app features, the server and deploy.

### Verify
```sh
mise run android:test
mise run android:lint
cd android && ./gradlew lintRelease assembleRelease   # with a throwaway keystore from `trk android keystore` in a temp HOME
mise run tools:test
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 **Signing:** — Configured from `~/.config/trackky/release.properties` (keystore path, alias, passwords; mode 0600) or from env vars `TRACKKY_KEYSTORE*`. Never from files in the repo.
- [x] #2 **Signing:** — With no config, the release build fails with a clear message; the debug build still works.
- [x] #3 **Signing:** — `.gitignore` covers `*.jks` and `*.keystore`.
- [x] #4 **`trk android keystore`:** — creates the keystore with `keytool` (RSA 4096 or EC P-256, validity 30 years) and writes `release.properties` with mode 0600;
- [x] #5 **`trk android keystore`:** — prompts for, or generates, passwords and never prints them;
- [x] #6 **`trk android keystore`:** — refuses to overwrite an existing keystore;
- [x] #7 **`trk android keystore`:** — tells the user to back up the keystore (losing it means users must uninstall to update).
- [x] #8 **IDs:** — Release keeps `applicationId` `se.trackky`. Debug gets `applicationIdSuffix ".debug"` and its own label "trackky (debug)", so both can be installed side by side.
- [x] #9 **IDs:** — Widgets, tiles, the FileProvider authority and WorkManager use `${applicationId}`, never a hard-coded package, so both variants work.
- [x] #10 **R8:** — `isMinifyEnabled` and `isShrinkResources` are on for release.
- [x] #11 **R8:** — Keep rules cover kotlinx-serialization, Room, Tink, Glance receivers, TileService and WorkManager workers. Rely on the libraries' consumer rules where they exist, and add only what is proven missing.
- [x] #12 **R8:** — `lintRelease` and `assembleRelease` pass.
- [x] #13 **R8:** — A JVM or Robolectric test (or the release unit-test variant) exercises serialization of the wire types under the release configuration, if feasible. Otherwise document the manual check below.
- [x] #14 **Version:** `versionCode` and `versionName` come from git (commit count, `git describe`), shown in Diagnostics and sent as `X-Client-Version`.
- [x] #15 **Moving from the debug build:** document the steps — sync;
- [x] #16 **Moving from the debug build:** document the steps — install release;
- [x] #17 **Moving from the debug build:** document the steps — set up (029 QR or by hand);
- [x] #18 **Moving from the debug build:** document the steps — sync pulls trackers and events back;
- [x] #19 **Moving from the debug build:** document the steps — uninstall the old debug app.
- [x] #20 **Moving from the debug build:** document the steps — A test must prove that a fresh database plus a full pull restores trackers (including order, hidden and deleted state) and events. Write that test if it does not exist yet.
- [x] #21 **Manual check, done by the main session on the phone:** — install the release build;
- [x] #22 **Manual check, done by the main session on the phone:** — tap from the app, the widget and a tile;
- [x] #23 **Manual check, done by the main session on the phone:** — sync, look at Diagnostics, share logs;
- [x] #24 **Manual check, done by the main session on the phone:** — reboot, then check the token still decrypts.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 723fa19
<!-- SECTION:FINAL_SUMMARY:END -->
