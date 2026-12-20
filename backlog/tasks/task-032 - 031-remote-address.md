---
id: TASK-032
title: 031 remote-address
status: Done
assignee: []
created_date: '2026-12-20T13:55:00Z'
updated_date: '2026-12-20T13:58:36Z'
field_updated_at:
  labels: '2026-12-20T13:58:12.553Z'
  content: '2026-12-20T13:58:36.589Z'
labels:
  - android
  - grafana
  - tools
  - deploy
  - docs
dependencies:
  - TASK-016
  - TASK-022
  - TASK-030
  - TASK-031
  - TASK-015
references:
  - docs/tasks/031-remote-address.md
ordinal: 54000
workflow_history:
  - at: '2026-12-20T13:55:00Z'
    status: Done
  - at: '2026-12-20T13:58:36Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10], dod: [1, 2, 3, 4]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Like the Home Assistant app: the phone has a **home address** (the LAN IP, as today) and an optional **remote address**
(the Pi's Tailscale IP `100.x.y.z` or MagicDNS name `pi.tailnet-name.ts.net`). Sync uses the home address when it
answers and falls back to the remote one otherwise, so taps sync away from home over Tailscale with no port forwarding.

### Design (decided)
- **Choosing an address:** no Wi-Fi SSID matching, because that needs location permission. Each sync attempt tries
  the address that worked last on the current network, then the other one. A connect failure or a connect timeout
  (3 s for the first try) moves to the next address. HTTP errors (401, 4xx, 5xx) do not: those mean the server was
  reached. The address that worked last is kept per network (`ConnectivityManager` network handle) in memory, and is
  cleared when the network changes.
- **TLS:** Caddy serves one site for both hosts, so both leaf certs come from the same Caddy root CA. The existing root
  pin (task 016) covers both, and normal hostname checks still apply. No second pin, no new trust prompt.
- **Remote is https only.** Plain `http://` stays limited to private ranges on the home address. `100.64.0.0/10` is
  not added to the private ranges, because carriers use it too.
- **Same token** for both addresses.

### Scope
- In:
  - Android:
    - `android/app/src/main/kotlin/se/trackky/sync/**` (ServerAddress, Stores/SyncSettings, SyncApi/SyncRunner/
      IconSync choosing the address, SyncServices, SetupLink);
    - `ui/settings/**` (Sync tab: a "Remote address (optional)" field with host and port, the address that was used
      last shown in the status);
    - `ui/setup/**` (the confirm screen shows the remote host when the link has one);
    - `res/values/strings.xml`;
    - tests.
  - Deploy:
    - `deploy/Caddyfile`: the site lists both hosts, e.g. `https://{$TRACKKY_HOST}:8443, https://{$TRACKKY_REMOTE_HOST:localhost}:8443`
      (the default keeps the Caddyfile valid when the key is unset);
    - `deploy/docker-compose.yml`: pass `TRACKKY_REMOTE_HOST` to Caddy;
    - make sure Grafana works when opened through either host (`GF_SERVER_DOMAIN` / `root_url`; do not hard-redirect
      to the LAN host).
  - tools/trk:
    - `internal/envfile` and `env gen`: the new optional key `TRACKKY_REMOTE_HOST`, documented in `.env.example`
      (write that file, never read the real `.env` files);
    - `internal/setuplink` and `pi qr` / `android setup`: an optional `remote=<host[:port]>` parameter;
    - `pi status`: also curl health through the remote host if it is set, using `--resolve` like task 030.
  - `e2e/`: a stack with `TRACKKY_REMOTE_HOST=trackky-remote.test`. Health and sync work through both host names
    (`--resolve`, or a custom dialer in Go), and both leaf certs chain to the same root that `/trackky-ca.crt` serves.
  - `docs/api.md` (the setup link format) and `docs/pi-setup.md`: a new "Remote access with Tailscale" section.
    It covers installing Tailscale on the Pi and the phone, finding the Pi's tailnet IP or MagicDNS name, setting
    `TRACKKY_REMOTE_HOST`, then `pi:deploy` and re-scanning the QR. It also says to keep the tailnet ACL limited to
    your own devices.
  - `CLAUDE.md`, the Security section only: change "LAN only, no port forwarding" to "LAN or your own Tailscale
    tailnet only, no port forwarding".
- Out: running or configuring Tailscale itself (the user does that), Tailscale's own certificates (`tailscale serve`),
  public exposure of any kind.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 With only a home address set, behaviour is exactly as today: existing tests pass unchanged, and there's no extra delay.
- [x] #2 With both set, while home is unreachable (connect refused or timeout), a sync succeeds through remote. The log line (with request ID) names which address was used, by host only. The Sync tab shows "last synced via home" or "via remote".
- [x] #3 A 401 or 500 from home does not fall back to remote. The error is reported as today.
- [x] #4 The second sync on the same network tries the address that worked last first. A network change resets the choice.
- [x] #5 The remote address is rejected if it is `http://`, if it has a path, query or userinfo, or if its port is invalid. The address checks are table-driven tests.
- [x] #6 A TLS failure on remote (a cert not from the pinned root, or a wrong hostname) is reported, and sync does not fall back to anything weaker. MockWebServer tests use `HeldCertificate` with two hostnames under one root, plus a foreign root.
- [x] #7 Setup link: `remote=` is optional and validated like the home host. It is shown on the confirm screen and saved only on Confirm. Old links without it still work. These are parser table tests in Kotlin and in Go (`setuplink`), and the contract stays the same on both sides.
- [x] #8 `trk pi qr` includes `remote=` only when `TRACKKY_REMOTE_HOST` is set. `trk pi status` reports health for both hosts. Both have fake-runner tests.
- [x] #9 The Caddyfile is valid with and without `TRACKKY_REMOTE_HOST`. The e2e tests cover both.
- [x] #10 Room/DataStore: the new setting needs no DB migration. If prefs keys change, the old values carry over (tested).
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 `cd android && ./gradlew --stop; CAP_MEM=8G ~/.local/bin/capped ~/.local/bin/mise run android:test`
- [x] #2 `~/.local/bin/mise run android:lint`
- [x] #3 `CAP_MEM=6G ~/.local/bin/capped ~/.local/bin/mise run tools:test && ~/.local/bin/mise run tools:lint`
- [x] #4 `CAP_MEM=8G ~/.local/bin/capped ~/.local/bin/mise run docker:test`
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit ba3639c
<!-- SECTION:FINAL_SUMMARY:END -->
