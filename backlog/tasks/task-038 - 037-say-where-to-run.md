---
id: TASK-038
title: 037 say-where-to-run
status: Done
assignee: []
created_date: '2026-12-20T13:55:01Z'
labels: []
dependencies: []
references:
  - docs/tasks/037-say-where-to-run.md
ordinal: 38000
workflow_history:
  - at: '2026-12-20T13:55:01Z'
    status: Done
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
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit bcead93
<!-- SECTION:FINAL_SUMMARY:END -->
