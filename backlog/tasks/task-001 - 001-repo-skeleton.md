---
id: TASK-001
title: 001 repo-skeleton
status: Done
assignee: []
created_date: '2026-12-20T13:54:54Z'
updated_date: '2026-12-20T13:57:58Z'
field_updated_at:
  labels: '2026-12-20T13:57:58.758Z'
  content: '2026-12-20T13:57:58.990Z'
labels:
  - android
  - server
  - deploy
  - scripts
dependencies: []
references:
  - docs/tasks/001-repo-skeleton.md
ordinal: 86000
workflow_history:
  - at: '2026-12-20T13:54:54Z'
    status: Done
  - at: '2026-12-20T13:57:58Z'
    checked: {ac: [1, 2, 3, 4, 5, 6]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Create the monorepo layout and a single test entry point so later tasks have a place to land
and one command to prove they work.

### Scope
- In: `README.md`, `.gitignore`, `.gitattributes`, `scripts/test-all.sh`,
  `scripts/hooks/pre-push`, `scripts/install-hooks.sh`, `contract/README.md`,
  empty `server/`, `android/`, `deploy/` placeholders (`.gitkeep`).
- Out: any Go, Kotlin or Docker code (tasks 002+).

### Verify
```
bash -n scripts/test-all.sh scripts/install-hooks.sh scripts/hooks/pre-push
./scripts/test-all.sh   # all suites SKIPPED, exit 0
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 `.gitignore` covers Go build output, Gradle/Android (`build/`, `.gradle/`, `local.properties`, `*.jks`, `*.keystore`), `deploy/.env`, `*.db`, `*.db-wal`, `*.db-shm`, backups, IDE files.
- [x] #2 `scripts/test-all.sh` (bash, `set -euo pipefail`) runs, in order and only if present: server suite (`go vet`, `go test -race ./...`, `staticcheck` and `govulncheck` if installed), Android suite (`./gradlew lint ktlintCheck testDebugUnitTest`) if `android/gradlew` exists AND an Android SDK is found, smoke test (`scripts/smoke.sh`) if docker is available and `--smoke` is passed. Prints a clear SKIPPED line for each suite it cannot run and exits non-zero if any suite that ran fails.
- [x] #3 `scripts/hooks/pre-push` runs `scripts/test-all.sh`; `scripts/install-hooks.sh` sets `core.hooksPath` to `scripts/hooks` (does not overwrite other git config).
- [x] #4 `README.md`: one paragraph on what trackky is, the layout, how to run tests, link to `docs/tasks/`.
- [x] #5 `contract/README.md` explains that fixtures here are checked by both Go and Kotlin tests.
- [x] #6 `shellcheck scripts/*.sh scripts/hooks/*` is clean if shellcheck is installed.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 297469a
<!-- SECTION:FINAL_SUMMARY:END -->
