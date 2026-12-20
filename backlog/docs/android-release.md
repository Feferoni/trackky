---
id: doc-004
title: Android release app
created_date: '2026-12-20T14:30:00Z'
---
# Android release build

A signed, minified (R8) build that is installed on the phone for daily use. The debug build stays for development and
installs next to it.

| | package | label | signed with |
|---|---|---|---|
| release | `se.trackky` | trackky | your release key (outside the repo) |
| debug | `se.trackky.debug` | trackky (debug) | the Android debug key |

Widgets, tiles, the diagnostics FileProvider and WorkManager all use the running app's own package, so both can be
installed side by side. They have separate data, settings and tokens. Both register the `trackky://setup` link; when
a phone offers a chooser, pick the one you want, or use `trk android setup --release`, which names the package.

## 1. Create the signing key (once)

```sh
mise run android:keystore          # trk android keystore [--prompt] [--alg RSA]
```

- Creates `~/.config/trackky/trackky-release.jks` (EC P-256, valid for 30 years; `--alg RSA` gives RSA 4096) with
  `keytool`, and `~/.config/trackky/release.properties` (mode 600) with the keystore path, alias and passwords.
- The password is generated and never printed. With `--prompt` it is read from one line of stdin instead.
- It refuses to overwrite an existing keystore or properties file.
- **Back both files up now** (password manager, encrypted drive; never the repo). If the keystore is lost, every
  release install has to be uninstalled before an update signed with a new key can be installed. Uninstalling wipes
  the app's local data; the server still has everything (see below).

Gradle reads the signing settings from `release.properties` (it must not be readable by group or others), or from the
environment: `TRACKKY_KEYSTORE`, `TRACKKY_KEYSTORE_PASSWORD`, `TRACKKY_KEY_ALIAS` and `TRACKKY_KEY_PASSWORD` (the
last defaults to the keystore password). Nothing is read from files in the repo (`*.jks` and `*.keystore` are
git-ignored). Without a configuration `assembleRelease` fails with a message saying what to do; debug builds, tests
and lint do not need it.

## 2. Build and install

```sh
mise run android:build:release     # signed APK: android/app/build/outputs/apk/release/app-release.apk
mise run android:install:release   # build, install over wireless adb, launch
mise run full:deploy:release       # pi:deploy, then android:install:release (checks phone and signing first)
```

`versionCode` is the number of commits (`git rev-list --count HEAD`) and `versionName` is `git describe --tags --always
--dirty`. Both show in Diagnostics and `versionName` is sent as `X-Client-Version`. Updating over an installed release
works as long as the key is the same and `versionCode` has not gone down.

R8 minification and resource shrinking are on for release. The keep rules in `android/app/proguard-rules.pro` only
cover what the libraries' own consumer rules miss.

## 3. Moving from the debug app

The old debug app (package `se.trackky`, debug key) cannot be updated by the release app: the key differs, and
Android refuses to install over it. The server holds all data, so move over with a sync:

1. In the old debug app, tap **Sync now** (Settings, Sync) and check that Diagnostics shows nothing left to send.
   Everything not synced is lost in step 2.
2. Uninstall the old debug app. It has the same package as the release app but another signing key, so the release
   app cannot be installed over it (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). The server keeps the data. (The new debug
   variant is `se.trackky.debug` and does not conflict.)
3. `mise run android:install:release`.
4. Set up the release app: scan the QR from `mise run pi:qr`, or `trk android setup --release`, or enter the address,
   token and certificate by hand (see `backlog/docs/pi-setup.md`).
5. Sync. The first sync has no cursor, so it pulls every tracker (order, hidden and deleted state) and every event
   back, and downloads the custom icons afterwards. `RestoreFromServerTest` covers the pull into an empty database.
   Check the tracker list and today's counts against what you remember.

Caveats: custom icons made before task 028 have random keys and are not synced; the app log does not move.

## 4. Check on the phone

1. Install the release build, set it up and sync.
2. Tap a tracker in the app, from the home-screen widget and from a Quick Settings tile; each shows up as an event with
   source `app`, `widget` and `tile`.
3. Sync, open Diagnostics (version should be the git version, build type `release`) and share the logs.
4. Reboot the phone, open the app and sync again: the token must still decrypt (Android Keystore key survives).

## Troubleshooting

- `INSTALL_FAILED_UPDATE_INCOMPATIBLE`: the installed app has a different signing key (the old debug app, or a
  release app signed with another key). Uninstall it, then install.
- R8 problems show as crashes only in release (missing class or serialization errors in logcat,
  `mise run android:logs:release`). Add the narrowest keep rule to `android/app/proguard-rules.pro`.
