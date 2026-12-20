---
id: TASK-060
title: >-
  Install the trackky CA on devices: admin page section, Windows and Android
  commands
status: Done
assignee: []
created_date: '2026-12-20T18:56:22Z'
updated_date: '2026-12-20T19:03:48Z'
field_updated_at:
  status: '2026-12-20T19:03:48.571Z'
  content: '2026-12-20T19:03:48.571Z'
labels:
  - tools
  - deploy
  - security
dependencies: []
priority: medium
type: feature
ordinal: 94000
workflow_history:
  - at: '2026-12-20T18:56:22Z'
    status: To Do
  - at: '2026-12-20T18:56:35Z'
    from: To Do
    status: In Progress
  - at: '2026-12-20T19:03:46Z'
    checked: {ac: [1]}
  - at: '2026-12-20T19:03:46Z'
    checked: {ac: [2]}
  - at: '2026-12-20T19:03:46Z'
    checked: {ac: [3]}
  - at: '2026-12-20T19:03:46Z'
    checked: {ac: [4]}
  - at: '2026-12-20T19:03:47Z'
    checked: {ac: [5]}
  - at: '2026-12-20T19:03:47Z'
    checked: {ac: [6]}
  - at: '2026-12-20T19:03:47Z'
    checked: {ac: [7]}
  - at: '2026-12-20T19:03:47Z'
    checked: {dod: [1]}
  - at: '2026-12-20T19:03:48Z'
    checked: {dod: [2]}
  - at: '2026-12-20T19:03:48Z'
    checked: {dod: [3]}
  - at: '2026-12-20T19:03:48Z'
    from: In Progress
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Goal: make it easy to trust trackky's internal CA (Caddy tls internal, served publicly at /trackky-ca.crt) in browsers on any device, so the admin page and Grafana open without certificate warnings and browsers can save passwords. The trackky app is not affected (it pins the CA after the setup QR).

1. Admin page (tools/trk/internal/adminweb): a Certificate section reachable WITHOUT login (the CA certificate is public), linked from the login page and the dashboard: download link to /trackky-ca.crt (same origin), the CA SHA-256 fingerprint (from the helper's setup-link file, field ca_sha256; if missing, say so), a QR code whose content is the absolute download URL (host and port from the setup-link file, fallback the request Host), and short install steps for Android (Settings, Security, Encryption and credentials, Install a certificate, CA certificate), Windows (store: Trusted Root Certification Authorities, Current User; or the mise command below), iPhone (profile, then Certificate Trust Settings), Firefox (own store; tick trust for websites). Show the steps for the visitor's platform first (User-Agent based, plain server-side, no JS needed). No secrets on this page: never the API token.

2. trk command and mise task ca:install:windows: on WSL, get the CA certificate over the existing trusted ssh path to the Pi (as pi qr already does for the fingerprint), check its fingerprint, write it to a temp file on the Windows side, and run certutil.exe -user -addstore Root on it (Windows shows one confirmation dialog). Clear error if not on WSL. Idempotent: says so if already installed. Injected runner; table-driven tests.

3. trk command and mise task android:ca: same certificate source, adb push to /sdcard/Download/trackky-ca.crt, then open the phone's security settings (am start), and print the remaining taps. Uses the existing adb helpers (android:connect conventions). Tests with the injected runner.

Docs: backlog/docs/pi-setup.md (section on the admin page) and README list the new tasks. Update the task list line in CLAUDE.md is NOT in scope (the user's main session does that).

In scope: tools/trk, mise.toml (two tasks), e2e/ (the certificate page loads without login through Caddy and its QR encodes the download URL), backlog/docs/pi-setup.md, README.md. Out of scope: server/, android/, deploy/Caddyfile unless the download route needs a fix.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 The admin page has a Certificate page reachable without login, with the download link, fingerprint, a QR code of the absolute download URL and install steps, the visitor's platform first
- [x] #2 The login page and dashboard link to the Certificate page; it shows no secret
- [x] #3 mise run ca:install:windows installs the CA into the current user's Trusted Root store from WSL after checking its fingerprint, and is idempotent
- [x] #4 mise run android:ca pushes the CA to the phone's Downloads and opens the security settings, printing the remaining steps
- [x] #5 Failure paths tested: not WSL, certutil fails, adb missing or no device, fingerprint mismatch, Pi unreachable
- [x] #6 e2e checks the Certificate page without login and the QR content
- [x] #7 pi-setup.md and README document the page and both commands
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 CAP_MEM=6G capped mise run tools:test passes
- [x] #2 CAP_MEM=6G capped mise run tools:lint passes
- [x] #3 CAP_MEM=8G capped mise run docker:test passes
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Certificate page GET /trackky-admin/certificate (public, no secret), trk ca windows (mise ca:install:windows), trk android ca (mise android:ca), --sha256 check, docs and e2e. tools:test, tools:lint, e2e:lint, docker:test pass.
<!-- SECTION:FINAL_SUMMARY:END -->
