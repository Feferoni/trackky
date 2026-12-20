---
id: TASK-016
title: 016 root-ca-pinning
status: Done
assignee: []
created_date: '2026-12-20T13:54:57Z'
updated_date: '2026-12-20T13:58:05Z'
field_updated_at:
  labels: '2026-12-20T13:58:05.183Z'
  content: '2026-12-20T13:58:05.421Z'
labels:
  - android
  - tools
  - deploy
  - docs
dependencies:
  - TASK-027
  - TASK-028
  - TASK-022
references:
  - docs/tasks/016-root-ca-pinning.md
ordinal: 71000
workflow_history:
  - at: '2026-12-20T13:54:57Z'
    status: Done
  - at: '2026-12-20T13:58:05Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Pin Caddy's long-lived local root CA in the app instead of whatever certificate the server happens to
send last. Today Caddy sends only the leaf and the intermediate, so the app pins the intermediate,
which Caddy replaces every few days. When that happens sync breaks until the user re-pins.

### Background
- `tls internal`: the root is valid for about 10 years, the intermediate for about 7 days, and the
  leaf for about 12 hours. The root lives in Caddy's data volume at
  `/data/caddy/pki/authorities/local/root.crt`.
- Checked with `openssl s_client -connect 192.168.1.250:1337 -showcerts`: only the leaf and the
  intermediate are sent.
- `android/.../sync/Tls.kt` `PinnedTrustManager` accepts a chain when it *contains* the pinned
  certificate. A root that is never sent can never match, so validation has to change.

### Scope
- In:
  - `deploy/Caddyfile` and `deploy/docker-compose.yml` (serve the root);
  - `android/app/src/main/**/sync/**` (trust manager, pin store, connection test);
  - the Sync tab in `android/app/src/main/**/ui/settings/**` (confirm and re-pin flow);
  - strings and tests under `android/app/src/test/**`;
  - `docs/api.md` (document the CA endpoint);
  - the e2e tests from 027b (`e2e/**`);
  - `tools/trk/**`, only for `trk pi ca`.
- Out: the server's Go code and the sync API itself.

### Verify
```sh
mise run android:test
mise run android:lint
mise run tools:test
mise run docker:test
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 Deploy — **Root endpoint:** Caddy serves the root certificate over HTTPS, unauthenticated, at `GET /trackky-ca.crt` (PEM, `Content-Type: application/x-pem-file`). For example, use a `file_server` restricted to that one file, from a read-only view of Caddy's own data. No other file from the data directory may be reachable; a test must cover this.
- [x] #2 Deploy — **Hardening unchanged:** the existing container hardening stays (read-only rootfs, cap_drop ALL, non-root).
- [x] #3 Deploy — **`trk pi ca`:** prints the root's SHA-256 fingerprint (colon-separated hex) and its expiry. It reads the root over ssh from the Pi's Caddy container, not over the network. This is the value to compare against the phone.
- [x] #4 Deploy — **e2e:** fetch `/trackky-ca.crt` and check that it verifies the served leaf → intermediate chain. Check that `/trackky-ca.crt/../`-style paths and other data files return 404.
- [x] #5 App — **Trust:** the pin is now a trust anchor. `PinnedTrustManager` builds a `PKIXParameters` / `CertPathValidator` (or equivalent) with the pinned root as the only anchor and revocation off. It validates the chain the server sends up to that root, including signatures, validity dates (injected `Clock`) and the hostname / IP SAN. Leaf and intermediate renewals then need no action.
- [x] #6 App — **Pinning a new server:** — Fetch the root from `/trackky-ca.crt`. The certificate check is skipped *only* for this one request, the response is capped at 16 KB, and nothing else uses that client.
- [x] #7 App — **Pinning a new server:** — Verify that the fetched root actually signs the chain the server presented in the same handshake.
- [x] #8 App — **Pinning a new server:** — Show its fingerprint and expiry for the user to confirm, as today.
- [x] #9 App — **Pinning a new server:** — If the endpoint is missing (an old server), fall back to today's behaviour: pin the last certificate in the chain, with a note that it may rotate.
- [x] #10 App — **Migration:** a stored pin that is not self-signed (the old intermediate) is treated as "needs re-pin". The Sync tab says why and offers re-pin; no crash, no silent trust.
- [x] #11 App — **Re-pin:** offered on a TLS failure, as today.
- [x] #12 App — **Logging:** log the fingerprint of the pinned root and the reason for any trust failure (expired, wrong anchor, hostname). Never log tokens.
- [x] #13 App — **Tests** (generate test CAs in the test with BouncyCastle... — a chain signed by the pinned root passes;
- [x] #14 App — **Tests** (generate test CAs in the test with BouncyCastle... — a renewed leaf and intermediate pass;
- [x] #15 App — **Tests** (generate test CAs in the test with BouncyCastle... — a chain from another root fails;
- [x] #16 App — **Tests** (generate test CAs in the test with BouncyCastle... — an expired root, intermediate or leaf fails;
- [x] #17 App — **Tests** (generate test CAs in the test with BouncyCastle... — a hostname mismatch fails;
- [x] #18 App — **Tests** (generate test CAs in the test with BouncyCastle... — a fetched root that doesn't sign the presented chain is refused;
- [x] #19 App — **Tests** (generate test CAs in the test with BouncyCastle... — an endpoint 404 falls back;
- [x] #20 App — **Tests** (generate test CAs in the test with BouncyCastle... — an oversized response is refused;
- [x] #21 App — **Tests** (generate test CAs in the test with BouncyCastle... — an old intermediate pin migrates to "needs re-pin".
- [x] #22 App — **Tests** (generate test CAs in the test with BouncyCastle... — MockWebServer with `HeldCertificate` covers the network path.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 054d986
<!-- SECTION:FINAL_SUMMARY:END -->
