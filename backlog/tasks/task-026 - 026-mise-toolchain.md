---
id: TASK-026
title: 026 mise-toolchain
status: Done
assignee: []
created_date: '2026-12-20T13:54:59Z'
updated_date: '2026-12-20T13:58:09Z'
field_updated_at:
  labels: '2026-12-20T13:58:09.756Z'
  content: '2026-12-20T13:58:09.985Z'
labels:
  - docs
  - scripts
dependencies:
  - TASK-014
references:
  - docs/tasks/026-mise-toolchain.md
ordinal: 26000
workflow_history:
  - at: '2026-12-20T13:54:59Z'
    status: Done
  - at: '2026-12-20T13:58:09Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
One root config (`mise.toml`) that pins the dev tools, holds the non-secret settings, and is the
entry point for every build, test, phone and Pi command, plus `doctor` and `deps` checks.

### Scope
- In: `mise.toml` (new), `mise.local.toml.example` (new), `.gitignore` (add `mise.local.toml`),
  `scripts/pi.sh`, `scripts/phone.sh`, `scripts/test-*.sh` (settings from the environment),
  `scripts/doctor.sh`, `scripts/deps.sh` (new) and their tests, remove `scripts/local.conf.example`,
  `docs/pi-setup.md`, `README.md` (if present), `CLAUDE.md` (Layout / how to run commands only),
  `docs/tasks/STATUS.md` (environment facts).
- Out: `android/` sources and Gradle files, `server/` code, `deploy/` (the Pi's `deploy/.env` secrets
  stay where they are; never read or create `deploy/.env` or `deploy/.env.example`), new Gradle plugins.

### Verify
```sh
mise install && mise tasks
mise run doctor --offline || true      # prints the checks
./scripts/test-doctor.sh && ./scripts/test-deps.sh && ./scripts/test-pi.sh && ./scripts/test-phone.sh
shellcheck scripts/*.sh deploy/scripts/*.sh
```
(Do not run the Android Gradle suite: another agent uses it at the same time.)
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 `mise.toml` `[tools]`: go 1.27.5, java temurin-21, shellcheck, plus staticcheck and govulncheck (via mise's go backend), all pinned to exact versions. `mise install` on a clean machine gets them all.
- [x] #2 `[env]`: `ANDROID_HOME` (default `~/Android/Sdk`), `PI_SSH`, `PI_REPO`, and loads the git-ignored `mise.local.toml` for personal overrides. No secrets in either file; `mise.local.toml.example` shows `PI_SSH=feferoni@192.168.1.250`-style values with a placeholder user.
- [x] #3 Scripts read `PI_SSH` / `PI_REPO` / `ANDROID_HOME` from the environment (clear error if unset), so they work both under mise and when the variables are exported by hand. `scripts/local.conf` support is removed; if an old `scripts/local.conf` exists, `pi.sh` prints a one-line migration hint.
- [x] #4 Tasks (each with a `description`, listed by `mise tasks`): `test`, `test:smoke`, `lint` (go vet, staticcheck, Android lint+ktlint, shellcheck), `ci` (depends on lint and test), `server:up`, `server:down`, `phone` (install), `phone:logs`, `phone:connect`, `pi:update`, `pi:status`, `pi:logs`, `doctor`, `deps`. Use `depends` instead of duplicating commands.
- [x] #5 `doctor`: checks and prints ✓/✗ with a fix hint for: mise tools present at pinned versions, `ANDROID_HOME` + platform-tools/adb, JDK 21 `javac`, docker without sudo + compose v2, phone connected (via `phone.sh connect`, skippable with `--offline`), ssh key login to `PI_SSH` (BatchMode, short timeout, skippable). Exit non-zero if a required check fails; network checks are warnings.
- [x] #6 `deps`: report-only (never edits files): `govulncheck ./...`; Go module updates (`go list -m -u all`, direct deps only); Android: newer versions for entries in `android/gradle/libs.versions.toml` by querying Maven Central / Google Maven metadata with curl (no Gradle plugin); Docker: for each image pinned by digest in `deploy/` and Dockerfiles, whether the tag's current digest differs (via `docker buildx imagetools inspect`); `mise outdated`. Network failures are reported per item, not fatal.
- [x] #7 CLAUDE.md and docs say to run things with `mise run <task>`; STATUS.md environment facts updated.
- [x] #8 Tests: `doctor.sh` and `deps.sh` with fakes on PATH (missing tool, wrong version, docker needs sudo, ssh fails, Maven metadata parsing incl. pre-release versions ignored, digest differs / same, network failure); pi.sh/phone.sh tests updated for env vars. All scripts pass shellcheck.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit dd10012
<!-- SECTION:FINAL_SUMMARY:END -->
