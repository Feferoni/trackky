---
id: TASK-038
title: 037 say-where-to-run
status: Done
assignee: []
created_date: '2026-12-20T13:55:01Z'
updated_date: '2026-12-20T13:58:15Z'
field_updated_at:
  labels: '2026-12-20T13:58:15.142Z'
  content: '2026-12-20T13:58:15.386Z'
labels:
  - tools
dependencies:
  - TASK-035
  - TASK-036
  - TASK-037
references:
  - docs/tasks/037-say-where-to-run.md
ordinal: 49000
workflow_history:
  - at: '2026-12-20T13:55:01Z'
    status: Done
  - at: '2026-12-20T13:58:15Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12], dod: [1]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Every hint `trk` prints says **where** to run it and gives the exact command. The user should never have to guess
whether a command is meant for the PC or the Pi, or how a `trk` flag maps to a mise task.

Rules:
- Everything is run from the PC, in the checkout, as `mise run <task>`. Pass flags after `--`, e.g.
  `mise run pi:setup -- --generate-env`.
- Something is run on the Pi only when it has to be: editing `.env`, `sudo` commands, `git pull` in the Pi's checkout.
- Paths are absolute, with no `~`. Expand `~` on the Pi through the existing ssh connection (`echo $HOME`, once per run,
  cached) and on the PC with `os.UserHomeDir`.

### Scope
- In: `tools/trk/**` (every user-facing hint, warning and error string, plus a small shared helper for formatting) and
  tests.
- Out: behaviour changes, the docs (unless a doc quotes a message that changes).
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 A small helper formats hints in one fixed shape, e.g. ``` On the PC (in /home/u/git/trackky):  mise run pi:setup -- --generate-env On the Pi (ssh 192.168.1.250):       $EDITOR /home/u/git/trackky/deploy/.env ``` Every hint goes through it. A test greps the package for hand-written hint strings, e.g. the old "on the Pi run:" and "Either run: trk", and fails if any are left.
- [x] #2 Hints name mise tasks, not `trk` subcommands: `mise run pi:setup -- --generate-env`, not `trk pi setup --generate-env`. The help text of `trk` itself (`trk --help`) may keep naming subcommands.
- [x] #3 At least these messages are rewritten, each with a... — the `.env` missing in `pi setup`. Show the absolute path, the PC command with `--generate-env` (and say a phone already set up then needs the new token, via `mise run pi:qr`), and the Pi `$EDITOR` path for writing it by hand;
- [x] #4 At least these messages are rewritten, each with a... — the missing deploy folder ("clone the repo to … on the Pi first", with the Pi command `git clone <origin url> /abs/path`; take the URL from the PC's `git remote get-url origin`);
- [x] #5 At least these messages are rewritten, each with a... — the linger and XDG hints in the backup timer step (Pi commands, sudo);
- [x] #6 At least these messages are rewritten, each with a... — the checkout-differs info line after deploy (the Pi command `git -C /abs/path pull`);
- [x] #7 At least these messages are rewritten, each with a... — `pi qr` and `android setup` errors about missing keys or a stack that isn't running;
- [x] #8 At least these messages are rewritten, each with a... — `PI_SSH` not set (the PC file `/abs/path/mise.local.toml`);
- [x] #9 At least these messages are rewritten, each with a... — the release signing config missing (`mise run android:keystore`, on the PC);
- [x] #10 At least these messages are rewritten, each with a... — the phone not found (`mise run android:connect`, on the PC);
- [x] #11 At least these messages are rewritten, each with a... — `full deploy` step failures (which step, then that step's hint).
- [x] #12 No message prints a value from `.env` or the token (the existing secret-masking tests still pass).
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 `CAP_MEM=6G ~/.local/bin/capped ~/.local/bin/mise run tools:test && ~/.local/bin/mise run tools:lint`
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit bcead93
<!-- SECTION:FINAL_SUMMARY:END -->
