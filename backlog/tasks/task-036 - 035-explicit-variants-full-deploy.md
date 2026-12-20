---
id: TASK-036
title: 035 explicit-variants-full-deploy
status: Done
assignee: []
created_date: '2026-12-20T13:55:00Z'
updated_date: '2026-12-20T13:58:37Z'
field_updated_at:
  labels: '2026-12-20T13:58:14.319Z'
  content: '2026-12-20T13:58:37.545Z'
labels:
  - tools
  - docs
dependencies:
  - TASK-015
  - TASK-030
  - TASK-035
references:
  - docs/tasks/035-explicit-variants-full-deploy.md
ordinal: 58000
workflow_history:
  - at: '2026-12-20T13:55:00Z'
    status: Done
  - at: '2026-12-20T13:58:37Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18], dod: [1, 2, 3]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Every Android task name says which variant it acts on (`:debug` or `:release`), and one command ships everything:
`mise run full:deploy:debug` or `full:deploy:release` deploys the Pi, then installs that app on the phone.

### Scope
- In:
  - `mise.toml`: the task names;
  - `tools/trk/internal/cli` and `tools/trk/internal/android`: a `--release`/variant flag where it's missing, and a
    `trk full deploy --variant debug|release` command if the sequencing needs code;
  - tests;
  - `README.md`, `docs/pi-setup.md`, `docs/android-release.md` and `CLAUDE.md` (the "Running things" task list).
- Out: app code, the server, deploy files.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 New task names (the old ones are removed, with no aliases,... — `android:build:debug` (assembleDebug) and `android:build:release` (assembleRelease), replacing `android:build` and `android:release`;
- [x] #2 New task names (the old ones are removed, with no aliases,... — `android:install:debug` and `android:install:release`, replacing `android:install` (`android:install:release` already exists, keep its behaviour);
- [x] #3 New task names (the old ones are removed, with no aliases,... — `android:setup:debug` and `android:setup:release`, replacing `android:setup`;
- [x] #4 New task names (the old ones are removed, with no aliases,... — `android:logs:debug` and `android:logs:release`, replacing `android:logs`.
- [x] #5 New task names (the old ones are removed, with no aliases,... — `android:test`, `android:lint`, `android:connect` and `android:keystore` stay as they are (no variant).
- [x] #6 `full:deploy:debug` and `full:deploy:release` — run `pi:deploy`, then `android:install:<variant>`, **strictly in order**. mise `depends` runs tasks in parallel, so don't use it for this. Use a sequential `run` list or a `trk` command.
- [x] #7 `full:deploy:debug` and `full:deploy:release` — Stop at the first failure with a non-zero exit, and say which step failed.
- [x] #8 `full:deploy:debug` and `full:deploy:release` — Before anything else, check that the phone is reachable over adb. A missing phone must fail before the Pi is touched.
- [x] #9 `full:deploy:debug` and `full:deploy:release` — `full:deploy:release` checks the release signing config before deploying, so a missing keystore fails before the Pi is touched.
- [x] #10 `full:deploy:debug` and `full:deploy:release` — Pass extra args through to `pi:deploy` (`--dirty`, `--skip-tests`).
- [x] #11 `full:deploy:debug` and `full:deploy:release` — At the end, print a summary: the deployed tag, the health result and the installed package with its versionName.
- [x] #12 The aggregate tasks (`build`, `ci`) and any `depends` that named the old tasks are updated. `mise tasks` shows no old names.
- [x] #13 If logic is added to `trk`, it has fake-runner tests — the order of the steps;
- [x] #14 If logic is added to `trk`, it has fake-runner tests — stopping on the first failure;
- [x] #15 If logic is added to `trk`, it has fake-runner tests — a missing phone fails before ssh;
- [x] #16 If logic is added to `trk`, it has fake-runner tests — a missing release signing config fails before ssh;
- [x] #17 If logic is added to `trk`, it has fake-runner tests — args are passed through.
- [x] #18 The docs and README use only the new names. `grep -rn "android:install[^:]\|android:build[^:]\|android:setup[^:]\|android:logs[^:]\|android:release" --include=*.md --include=*.toml .` outside `docs/tasks/` finds nothing.
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 `CAP_MEM=6G ~/.local/bin/capped ~/.local/bin/mise run tools:test && ~/.local/bin/mise run tools:lint`
- [x] #2 `~/.local/bin/mise tasks` (check the names by eye)
- [x] #3 `cd android && ./gradlew --stop; CAP_MEM=8G ~/.local/bin/capped ~/.local/bin/mise run android:build:debug`
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 88e3497
<!-- SECTION:FINAL_SUMMARY:END -->
