# 035 explicit-variants-full-deploy

## Goal
Every Android task name says which variant it acts on (`:debug` or `:release`), and one command ships everything:
`mise run full:deploy:debug` or `full:deploy:release` deploys the Pi, then installs that app on the phone.

## Scope
- In:
  - `mise.toml`: the task names;
  - `tools/trk/internal/cli` and `tools/trk/internal/android`: a `--release`/variant flag where it's missing, and a
    `trk full deploy --variant debug|release` command if the sequencing needs code;
  - tests;
  - `README.md`, `docs/pi-setup.md`, `docs/android-release.md` and `CLAUDE.md` (the "Running things" task list).
- Out: app code, the server, deploy files.

## Acceptance criteria
- New task names (the old ones are removed, with no aliases, so nothing is ambiguous):
  - `android:build:debug` (assembleDebug) and `android:build:release` (assembleRelease), replacing `android:build` and
    `android:release`;
  - `android:install:debug` and `android:install:release`, replacing `android:install` (`android:install:release`
    already exists, keep its behaviour);
  - `android:setup:debug` and `android:setup:release`, replacing `android:setup`;
  - `android:logs:debug` and `android:logs:release`, replacing `android:logs`.
  - `android:test`, `android:lint`, `android:connect` and `android:keystore` stay as they are (no variant).
- `full:deploy:debug` and `full:deploy:release`:
  - run `pi:deploy`, then `android:install:<variant>`, **strictly in order**. mise `depends` runs tasks in parallel,
    so don't use it for this. Use a sequential `run` list or a `trk` command.
  - Stop at the first failure with a non-zero exit, and say which step failed.
  - Before anything else, check that the phone is reachable over adb. A missing phone must fail before the Pi is touched.
  - `full:deploy:release` checks the release signing config before deploying, so a missing keystore fails before the Pi
    is touched.
  - Pass extra args through to `pi:deploy` (`--dirty`, `--skip-tests`).
  - At the end, print a summary: the deployed tag, the health result and the installed package with its versionName.
- The aggregate tasks (`build`, `ci`) and any `depends` that named the old tasks are updated. `mise tasks` shows no
  old names.
- If logic is added to `trk`, it has fake-runner tests:
  - the order of the steps;
  - stopping on the first failure;
  - a missing phone fails before ssh;
  - a missing release signing config fails before ssh;
  - args are passed through.
- The docs and README use only the new names. `grep -rn "android:install[^:]\|android:build[^:]\|android:setup[^:]\|android:logs[^:]\|android:release" --include=*.md --include=*.toml .`
  outside `docs/tasks/` finds nothing.

## Verify
- `CAP_MEM=6G ~/.local/bin/capped ~/.local/bin/mise run tools:test && ~/.local/bin/mise run tools:lint`
- `~/.local/bin/mise tasks` (check the names by eye)
- `cd android && ./gradlew --stop; CAP_MEM=8G ~/.local/bin/capped ~/.local/bin/mise run android:build:debug`

## Depends on
015, 029, 034
