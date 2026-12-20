---
id: TASK-040
title: 039 security-check
status: Done
assignee: []
created_date: '2026-12-20T13:55:01Z'
updated_date: '2026-12-20T13:58:38Z'
field_updated_at:
  labels: '2026-12-20T13:58:16.082Z'
  content: '2026-12-20T13:58:38.474Z'
labels:
  - tools
  - docs
dependencies:
  - TASK-016
  - TASK-032
  - TASK-035
  - TASK-036
  - TASK-038
references:
  - docs/tasks/039-security-check.md
ordinal: 51000
workflow_history:
  - at: '2026-12-20T13:55:01Z'
    status: Done
  - at: '2026-12-20T13:58:38Z'
    checked: {ac: [1, 2, 3, 4, 5], dod: [1, 2]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
One read-only command checks the security setup of the whole system: the PC, the Pi and the phone. It reports every
check as PASS, WARN or FAIL, with a hint saying where to fix it (task 037's hint format). It changes nothing and never
prints a secret.

`mise run security:check` runs all sections. `-- --only pc|pi|phone` limits it to one. The exit code is 1 if any check
FAILs, otherwise 0; WARNs don't fail it.

### Scope
- In: `tools/trk/**` (a new `internal/security` package and the CLI wiring), `mise.toml` (the task `security:check`;
  `ci` runs the PC section with `--only pc`; `full:deploy:*` runs the whole check at the end, report only, without
  changing its exit code), tests, `README.md` (one row in the everyday-commands table) and `docs/pi-setup.md` (a short
  "Security check" section listing the checks).
- Out: fixing anything the check finds. The server and Android code stay as they are.

### Checks
Each check has a stable id (e.g. `pi.env.mode`), a level when it fails (FAIL or WARN), and a hint.

**PC** (no network):
- `pc.git.secrets` FAIL: no tracked file is a secret by name (`.env`, `.env.*` except `.env.example`, `*.jks`,
  `*.keystore`, `release.properties`, `local.properties`, `*.pem`, `*.key`). Use `git ls-files`.
- `pc.git.tokens` FAIL: no tracked file has something that looks like a token: a bare 64-hex string after `TOKEN=`,
  `token:` or `Bearer `. The `contract/` fixtures and test files that use obvious fake values are allowed, from a
  short list in code. Print the file and line only, never the match.
- `pc.gitignore` FAIL: `.gitignore` covers `.env`, `*.jks`, `release.properties`, `deploy/release.env` and `deploy/trk`.
  Use `git check-ignore` on sample paths.
- `pc.gradle.verification` FAIL: `android/gradle/verification-metadata.xml` exists and has `verify-metadata` set to true.
- `pc.keystore` WARN while there is no keystore; once there is one, FAIL for these problems:
  - `release.properties` must be mode 600 and its folder mode 700, and the keystore file it names must exist and be
    mode 600;
  - the certificate must be EC P-256 or RSA of at least 3072 bits, and valid for more than 5 more years (`keytool
    -list -v`, with the password passed through the environment or stdin and never on the command line).
- `pc.ssh.key` WARN: ssh to the Pi works with `BatchMode=yes`, so key authentication works.

**Pi** (over ssh, read-only):
- `pi.env.exists` and `pi.env.mode` FAIL: `$PI_REPO/deploy/.env` exists, is owned by the ssh user and has mode 600.
- `pi.env.keys` FAIL: the required keys are set. `API_TOKEN` is exactly 64 hex characters.
  `GRAFANA_ADMIN_PASSWORD` is at least 16 characters and isn't `admin`. Check these on the Pi with a small awk or
  grep that prints only lengths, yes/no answers and key names.
- `pi.ssh.password` WARN: sshd allows password login. Read `/etc/ssh/sshd_config` and `sshd_config.d/*` without sudo;
  if they can't be read, WARN with "unknown".
- `pi.ca.root` FAIL: Caddy's root CA exists, and it's valid for more than 1 more year (WARN when under 2).
- `pi.ca.served` FAIL: `/trackky-ca.crt` serves exactly that root, compared by SHA-256.
- `pi.tls.chain` FAIL: the leaf certificate on the HTTPS port verifies against that root, for `TRACKKY_HOST`. If
  `TRACKKY_REMOTE_HOST` is set, it must verify for that name too (use `--resolve` or a dialer). The leaf must not
  expire within 7 days.
- `pi.tls.version` FAIL: TLS 1.0 and 1.1 handshakes are refused, and TLS 1.2+ works.
- `pi.http.redirect` WARN: the HTTP port redirects to HTTPS, and to the right port (`TRACKKY_HTTPS_SUFFIX`).
- `pi.api.auth` FAIL: `POST /api/sync` without a token returns 401, and `GET /api/health` returns 200. Send exactly one
  unauthenticated request, so the rate limit isn't tripped.
- `pi.containers` FAIL: for the trackky containers only (`docker inspect`):
  - each runs as a non-root user, with a read-only rootfs, `no-new-privileges` and `CapDrop` ALL (allowing the
    documented exceptions in the compose file);
  - only Caddy publishes ports;
  - Grafana's database mount is read-only;
  - the base images are pinned by digest.
- `pi.backup` WARN: the backup timer is enabled (with the user-systemd `XDG_RUNTIME_DIR` prefix), linger is on, and
  the newest backup is less than 48 hours old.
- `pi.tailscale.funnel` FAIL: Tailscale funnel is off for trackky's ports, so nothing is public. Skip, as a PASS with a
  note, if `tailscale` isn't installed.

**Phone** (over adb; the section is skipped with a WARN when no phone is connected):
- `phone.release.signer` FAIL: the installed `se.trackky` is signed with the PC's release certificate. Compare
  SHA-256 digests from `apksigner verify --print-certs` on the pulled APK, or from `dumpsys package`.
- `phone.release.debuggable` FAIL: the installed release app isn't debuggable.
- `phone.debug.installed` WARN: `se.trackky.debug` is installed next to the release app.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 Every check above exists, with fake-runner tests for PASS, FAIL and, where it applies, WARN. A test runs the whole check with a fake that returns every secret it knows (a token, a password, keystore passwords) in command output, then asserts none of them appears in stdout, stderr or `--verbose` output.
- [x] #2 Output: one line per check, in the form `PASS  pi.env.mode  …`, grouped by section. FAILs and WARNs carry their hint (037 format). It ends with a summary line, e.g. `14 passed, 2 warnings, 0 failed`.
- [x] #3 `--json` prints the same results as JSON, for scripts.
- [x] #4 Read-only: the tests assert that no remote command writes, moves, deletes or restarts anything. Keep an allow-list of command prefixes.
- [x] #5 Every network check has a timeout, and the whole run finishes in under 60 s on a healthy setup. A down Pi gives FAILs, not a hang.
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 `CAP_MEM=6G ~/.local/bin/capped ~/.local/bin/mise run tools:test && ~/.local/bin/mise run tools:lint`
- [x] #2 `~/.local/bin/mise run security:check -- --only pc` (runs on the PC for real; no network needed)
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 7147b05
<!-- SECTION:FINAL_SUMMARY:END -->
