---
id: TASK-035
title: 034 one-pi-setting
status: Done
assignee: []
created_date: '2026-12-20T13:55:00Z'
updated_date: '2026-12-20T13:58:37Z'
field_updated_at:
  labels: '2026-12-20T13:58:13.909Z'
  content: '2026-12-20T13:58:37.302Z'
labels:
  - tools
  - deploy
  - docs
dependencies:
  - TASK-027
  - TASK-031
  - TASK-034
references:
  - docs/tasks/034-one-pi-setting.md
ordinal: 35000
workflow_history:
  - at: '2026-12-20T13:55:00Z'
    status: Done
  - at: '2026-12-20T13:58:37Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17], dod: [1, 2, 3]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
One Pi location setting instead of two. `PI_REPO` (default `~/git/trackky`) is the git checkout on the Pi, and the stack
always runs from `$PI_REPO/deploy`, where `.env` has always lived. `PI_DIR` and the "move the old .env" migration
are removed. Background: `pi:setup` moved the user's `.env` out of `~/git/trackky/deploy` into `~/trackky` without
asking. Then a later run found no `.env` in either place and generated a new token. Settings must never move between
folders.

### Scope
- In:
  - `tools/trk/**`:
    - `internal/pi` (the `Config` fields, setup, deploy, rollback, status, logs, ca, qr, backup unit rendering);
    - `internal/cli` (flags, env, usage text);
    - tests.
  - `mise.toml`: drop `PI_DIR`, and document `PI_REPO` as the one Pi setting.
  - `mise.local.toml.example`.
  - `.gitignore`: the deploy-only files `pi:deploy` writes into `deploy/` (`deploy/release.env`, `deploy/trk`,
    `deploy/systemd/*.rendered` or whatever names you choose; tracked templates stay tracked).
  - Docs: `docs/pi-setup.md`, `docs/android-release.md` (if it names the Pi folder), `README.md` (the setup section) and
    `CLAUDE.md` (the Layout and Running things lines that mention `PI_DIR` or `~/trackky`).
- Out: the server, Android and e2e code. The compose project name stays `trackky`, so the Docker volumes are kept.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 `PI_DIR` is gone from code, mise and docs. If it's still set in the environment, `trk` exits with an error that says to set `PI_REPO` instead and remove `PI_DIR`. A silent fallback isn't allowed.
- [x] #2 The stack directory is always `$PI_REPO/deploy`. Every ssh command, compose call and the rendered backup unit use it.
- [x] #3 **`pi:setup` never moves, copies or generates over an existing `.env`.**
- [x] #4 **`pi — If `$PI_REPO/deploy/.env` exists, it's kept.
- [x] #5 **`pi — If it's missing, setup does not generate one silently. It stops with a message showing the path and two choices: `trk pi setup --generate-env` to create one with fresh secrets (with a warning that any phone already set up will need the new token), or create the file by hand.
- [x] #6 **`pi — If `$PI_REPO/deploy` doesn't exist, it stops: "clone the repo to $PI_REPO on the Pi first".
- [x] #7 **Old-layout guard.** If `~/trackky/.env` exists on the Pi (the layout from tasks 027a to 033), setup and deploy warn about it once. They name both files, say which one is used, and never touch the old one.
- [x] #8 **`pi:deploy`** ships the compose file, Caddyfile, systemd templates and `trk` into `$PI_REPO/deploy`. Afterwards, if `git -C $PI_REPO status --porcelain deploy/` shows tracked files the deploy changed, it prints one info line: "the Pi's checkout differs from the deployed files; `git pull` on the Pi to match". This is not an error.
- [x] #9 The deploy-only files are git-ignored, so a deploy leaves no untracked files in the Pi's checkout.
- [x] #10 Fake-runner tests cover — every command uses `$PI_REPO/deploy`;
- [x] #11 Fake-runner tests cover — `PI_DIR` set gives an error;
- [x] #12 Fake-runner tests cover — a missing `.env` gives an error, and `--generate-env` creates one with `set -C`/`umask 077`, never overwriting;
- [x] #13 Fake-runner tests cover — an existing `.env` is never moved or written;
- [x] #14 Fake-runner tests cover — the old-layout warning;
- [x] #15 Fake-runner tests cover — the checkout-differs info line;
- [x] #16 Fake-runner tests cover — the backup unit is rendered with the new path.
- [x] #17 The README's setup tables describe the one setting and the real path, `/home/<pi-user>/git/trackky/deploy/.env`.
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 `CAP_MEM=6G ~/.local/bin/capped ~/.local/bin/mise run tools:test && ~/.local/bin/mise run tools:lint`
- [x] #2 `~/.local/bin/mise run scripts:lint`
- [x] #3 `grep -rn "PI_DIR\|~/trackky" --include=*.go --include=*.md --include=*.toml . | grep -v docs/tasks/` lists only the `PI_DIR` error message, its test and the old-layout warning.
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 454331a
<!-- SECTION:FINAL_SUMMARY:END -->
