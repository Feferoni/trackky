---
id: TASK-037
title: 036 drop-old-layout-warning
status: Done
assignee: []
created_date: '2026-12-20T13:55:01Z'
updated_date: '2026-12-20T13:58:37Z'
field_updated_at:
  labels: '2026-12-20T13:58:14.726Z'
  content: '2026-12-20T13:58:37.779Z'
labels:
  - tools
  - docs
dependencies:
  - TASK-035
references:
  - docs/tasks/036-drop-old-layout-warning.md
ordinal: 37000
workflow_history:
  - at: '2026-12-20T13:55:01Z'
    status: Done
  - at: '2026-12-20T13:58:37Z'
    checked: {ac: [1, 2, 3], dod: [1, 2]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Remove the "old settings file ~/trackky/.env" warning that task 034 added to `pi:setup` and `pi:deploy`. It was a
one-off safety net for a single migration mistake on one Pi. The build tool shouldn't carry that history, and its hint
("copy it over") points at the wrong file.

### Scope
- In: `tools/trk/internal/pi` (the old-layout check and its tests), `tools/trk/internal/cli` if it wires the warning,
  and `docs/pi-setup.md` (remove the paragraph about the old layout).
- Out: everything else. Keep the `PI_DIR` error from 034: it guards against a setting, not a past folder.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 No code, test or doc mentions `~/trackky` any more, apart from task files under `docs/tasks/`.
- [x] #2 `pi:setup` and `pi:deploy` make no ssh call that looks for the old folder. A fake-runner test asserts that no command contains `~/trackky/`.
- [x] #3 All other 034 behaviour is unchanged, and its tests still pass.
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 `CAP_MEM=6G ~/.local/bin/capped ~/.local/bin/mise run tools:test && ~/.local/bin/mise run tools:lint`
- [x] #2 `grep -rn "~/trackky\b" --include=*.go --include=*.md --include=*.toml . | grep -v docs/tasks/` prints nothing.
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit ef0f54b
<!-- SECTION:FINAL_SUMMARY:END -->
