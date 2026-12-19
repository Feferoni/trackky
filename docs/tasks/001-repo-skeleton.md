# 001 repo-skeleton

## Goal
Create the monorepo layout and a single test entry point so later tasks have a place to land
and one command to prove they work.

## Scope
- In: `README.md`, `.gitignore`, `.gitattributes`, `scripts/test-all.sh`,
  `scripts/hooks/pre-push`, `scripts/install-hooks.sh`, `contract/README.md`,
  empty `server/`, `android/`, `deploy/` placeholders (`.gitkeep`).
- Out: any Go, Kotlin or Docker code (tasks 002+).

## Acceptance criteria
- `.gitignore` covers Go build output, Gradle/Android (`build/`, `.gradle/`, `local.properties`,
  `*.jks`, `*.keystore`), `deploy/.env`, `*.db`, `*.db-wal`, `*.db-shm`, backups, IDE files.
- `scripts/test-all.sh` (bash, `set -euo pipefail`) runs, in order and only if present:
  server suite (`go vet`, `go test -race ./...`, `staticcheck` and `govulncheck` if installed),
  Android suite (`./gradlew lint ktlintCheck testDebugUnitTest`) if `android/gradlew` exists AND
  an Android SDK is found, smoke test (`scripts/smoke.sh`) if docker is available and
  `--smoke` is passed. Prints a clear SKIPPED line for each suite it cannot run and exits
  non-zero if any suite that ran fails.
- `scripts/hooks/pre-push` runs `scripts/test-all.sh`; `scripts/install-hooks.sh` sets
  `core.hooksPath` to `scripts/hooks` (does not overwrite other git config).
- `README.md`: one paragraph on what trackky is, the layout, how to run tests, link to
  `docs/tasks/`.
- `contract/README.md` explains that fixtures here are checked by both Go and Kotlin tests.
- `shellcheck scripts/*.sh scripts/hooks/*` is clean if shellcheck is installed.

## Verify
```
bash -n scripts/test-all.sh scripts/install-hooks.sh scripts/hooks/pre-push
./scripts/test-all.sh   # all suites SKIPPED, exit 0
```

## Depends on
None.
