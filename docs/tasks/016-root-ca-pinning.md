# 016 root-ca-pinning

## Goal
Pin Caddy's long-lived local root CA in the app instead of whatever certificate the server happens to
send last. Today Caddy sends only the leaf and the intermediate, so the app pins the intermediate,
which Caddy replaces every few days. When that happens sync breaks until the user re-pins.

## Background
- `tls internal`: the root is valid for about 10 years, the intermediate for about 7 days, and the
  leaf for about 12 hours. The root lives in Caddy's data volume at
  `/data/caddy/pki/authorities/local/root.crt`.
- Checked with `openssl s_client -connect 192.168.1.250:1337 -showcerts`: only the leaf and the
  intermediate are sent.
- `android/.../sync/Tls.kt` `PinnedTrustManager` accepts a chain when it *contains* the pinned
  certificate. A root that is never sent can never match, so validation has to change.

## Scope
- In:
  - `deploy/Caddyfile` and `deploy/docker-compose.yml` (serve the root);
  - `android/app/src/main/**/sync/**` (trust manager, pin store, connection test);
  - the Sync tab in `android/app/src/main/**/ui/settings/**` (confirm and re-pin flow);
  - strings and tests under `android/app/src/test/**`;
  - `docs/api.md` (document the CA endpoint);
  - the e2e tests from 027b (`e2e/**`);
  - `tools/trk/**`, only for `trk pi ca`.
- Out: the server's Go code and the sync API itself.

## Acceptance criteria
### Deploy
- **Root endpoint:** Caddy serves the root certificate over HTTPS, unauthenticated, at
  `GET /trackky-ca.crt` (PEM, `Content-Type: application/x-pem-file`). For example, use a
  `file_server` restricted to that one file, from a read-only view of Caddy's own data. No other file
  from the data directory may be reachable; a test must cover this.
- **Hardening unchanged:** the existing container hardening stays (read-only rootfs, cap_drop ALL,
  non-root).
- **`trk pi ca`:** prints the root's SHA-256 fingerprint (colon-separated hex) and its expiry. It reads
  the root over ssh from the Pi's Caddy container, not over the network. This is the value to compare
  against the phone.
- **e2e:** fetch `/trackky-ca.crt` and check that it verifies the served leaf → intermediate chain.
  Check that `/trackky-ca.crt/../`-style paths and other data files return 404.

### App
- **Trust:** the pin is now a trust anchor. `PinnedTrustManager` builds a `PKIXParameters` /
  `CertPathValidator` (or equivalent) with the pinned root as the only anchor and revocation off. It
  validates the chain the server sends up to that root, including signatures, validity dates
  (injected `Clock`) and the hostname / IP SAN. Leaf and intermediate renewals then need no action.
- **Pinning a new server:**
  1. Fetch the root from `/trackky-ca.crt`. The certificate check is skipped *only* for this one
     request, the response is capped at 16 KB, and nothing else uses that client.
  2. Verify that the fetched root actually signs the chain the server presented in the same
     handshake.
  3. Show its fingerprint and expiry for the user to confirm, as today.
  - If the endpoint is missing (an old server), fall back to today's behaviour: pin the last
    certificate in the chain, with a note that it may rotate.
- **Migration:** a stored pin that is not self-signed (the old intermediate) is treated as
  "needs re-pin". The Sync tab says why and offers re-pin; no crash, no silent trust.
- **Re-pin:** offered on a TLS failure, as today.
- **Logging:** log the fingerprint of the pinned root and the reason for any trust failure (expired,
  wrong anchor, hostname). Never log tokens.
- **Tests** (generate test CAs in the test with BouncyCastle or `keytool`-style JDK APIs; no fixtures
  that expire):
  - a chain signed by the pinned root passes;
  - a renewed leaf and intermediate pass;
  - a chain from another root fails;
  - an expired root, intermediate or leaf fails;
  - a hostname mismatch fails;
  - a fetched root that doesn't sign the presented chain is refused;
  - an endpoint 404 falls back;
  - an oversized response is refused;
  - an old intermediate pin migrates to "needs re-pin".
  - MockWebServer with `HeldCertificate` covers the network path.

## Verify
```sh
mise run android:test
mise run android:lint
mise run tools:test
mise run docker:test
```

## Depends on
027a, 027b (the e2e harness), 022 (the Sync tab layout)
