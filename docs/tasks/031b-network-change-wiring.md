# 031b network-change-wiring

## Goal
Turn on the network-change reset from task 031. `AndroidNetworkId` and `DefaultApiFactory(networkId = …)` exist and are
tested, but the app doesn't use them yet. So the address that worked last is never cleared when the phone moves between
Wi-Fi and mobile data.

## Scope
- In: `android/app/src/main/AndroidManifest.xml` (add `android.permission.ACCESS_NETWORK_STATE`, a normal install-time
  permission), `android/app/src/main/kotlin/se/trackky/TrackkyApp.kt` (pass `networkId = AndroidNetworkId(app)` to
  `DefaultApiFactory`), and tests, including `ManifestExportsTest` or a manifest permission test if one checks the
  permission list.
- Out: everything else.

## Acceptance criteria
- The manifest declares `ACCESS_NETWORK_STATE`, and a test asserts it. No other new permissions.
- The app's `DefaultApiFactory` gets a real `AndroidNetworkId`. A Robolectric test checks the wiring: the factory
  in the app container has a network id provider that isn't the constant default.
- `AndroidNetworkId` handles no active network and a `SecurityException` by returning a stable fallback id, never crashing.
  Unit tests cover both, with Robolectric's shadow `ConnectivityManager`.

## Verify
- `cd android && ./gradlew --stop; CAP_MEM=8G ~/.local/bin/capped ~/.local/bin/mise run android:test`
- `~/.local/bin/mise run android:lint`

## Depends on
031
