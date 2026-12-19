# 010 android-sync

## Goal
Sync trackers and events with the Pi server in the background, configured from a Settings
screen, securely and traceably.

## Scope
- In: `android/app/src/main/**/sync/**`, `**/ui/settings/**`, network security config,
  Kotlin contract tests that read `contract/*.json`.
- Out: server changes (002); if the API needs changing, stop and report.

## Acceptance criteria
- Settings: a server address (validated `https://` URL, or `http://` only if "Allow plain
  HTTP" is on and the host is a private IPv4/IPv6 address or `.local`), token (masked
  input), sync on/off, "Test connection" (`GET /api/health`), "Sync now", last success time,
  last error with its request ID.
- TLS pinning: on the first "Test connection" over https the app shows the certificate's
  SHA-256 fingerprint; after the user accepts it, only that cert is trusted. A mismatch
  fails with a clear error and an option to re-pin.
- The token is stored encrypted (Android Keystore + Tink-backed DataStore) and excluded
  from backups.
- WorkManager: expedited one-off sync after a tap (network constraint), periodic every
  15 min, on app start; unique work so syncs never overlap; exponential backoff.
- Each attempt sends `X-Request-ID`, `X-Client-Version`, `device_id` (a random id kept
  per install); events are sent in batches of at most 500; accepted ids are marked synced;
  pulled changes are merged with the same last-write-wins rule as the server.
- Errors are classified as network, auth, tls, server or bad_request. Auth and TLS errors
  stop retries until settings change.
- Tests: contract tests parse `contract/` fixtures; MockWebServer tests for success,
  duplicate resend, 401, 429, 500, timeout, malformed body, cert-pin mismatch; WorkManager
  `TestDriver` tests; URL/host validation unit tests; the token never appears in logs.

## Verify
```
cd android && ./gradlew lint ktlintCheck testDebugUnitTest
```

## Depends on
002, 006
