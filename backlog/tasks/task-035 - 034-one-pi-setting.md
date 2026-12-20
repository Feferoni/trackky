---
id: TASK-035
title: 034 one-pi-setting
status: Done
assignee: []
created_date: '2026-12-20T13:55:00Z'
labels: []
dependencies: []
references:
  - docs/tasks/034-one-pi-setting.md
ordinal: 35000
workflow_history:
  - at: '2026-12-20T13:55:00Z'
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
One Pi location setting instead of two. `PI_REPO` (default `~/git/trackky`) is the git checkout on the Pi, and the stack
always runs from `$PI_REPO/deploy`, where `.env` has always lived. `PI_DIR` and the "move the old .env" migration
are removed. Background: `pi:setup` moved the user's `.env` out of `~/git/trackky/deploy` into `~/trackky` without
asking. Then a later run found no `.env` in either place and generated a new token. Settings must never move between
folders.
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 454331a
<!-- SECTION:FINAL_SUMMARY:END -->
