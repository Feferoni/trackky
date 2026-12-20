---
id: TASK-056
title: Snus icon and a nicotine-free snus icon
status: Done
assignee: []
created_date: '2026-12-20T14:32:07Z'
updated_date: '2026-12-20T15:20:30Z'
field_updated_at:
  status: '2026-12-20T15:20:30.012Z'
  content: '2026-12-20T15:20:30.012Z'
labels:
  - android
dependencies: []
priority: low
ordinal: 90000
workflow_history:
  - at: '2026-12-20T14:32:07Z'
    status: To Do
  - at: '2026-12-20T14:32:42Z'
    from: To Do
    status: In Progress
  - at: '2026-12-20T15:20:30Z'
    from: In Progress
    status: Done
    checked: {ac: [1, 2, 3, 4, 5], dod: [1, 2]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Goal: two new built-in tracker icons: a recognisable snus icon (a round snus tin, or tin with a pouch) and a matching variant that clearly means "nicotine free". Material Symbols has no snus icon; today the closest are package_2 "Pouch" and inventory_2 "Box".

### Source
- Prefer an existing, openly licensed icon: CC0, MIT, Apache-2.0, or CC-BY (then the credit goes in android/NOTICE). No unclear or "free for personal use" licenses, no brand logos or trademarks (no General, Göteborgs Rapé, ZYN etc.).
- If nothing suitable and compatible is found, draw it as an original vector in Material Symbols style (24x24 viewport, outlined, ~2px strokes as fills, rounded corners), so it sits well next to the other icons.
- The variant is the same base icon with one clear mark: for example a leaf, a "0", or a diagonal slash. Pick what reads best at 24 dp and in a Quick Settings tile (single colour).

### Scope
- In: android/app/src/main/res/drawable/ic_sym_snus*.xml, android/app/src/main/kotlin/se/trackky/icons/TrackerIcons.kt, android/NOTICE, related tests under android/app/src/test.
- Out: the server (its icon rule is only the key pattern `[a-z0-9_]{1,64}`), Grafana.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 Five keys in TrackerIcons.all: snus "Snus"; snus_free_backslash "Nicotine-free snus (slash)"; snus_free_slash "Nicotine-free snus (slash, other way)"; snus_free_x "Nicotine-free snus (cross)"; snus_free_0mg "Nicotine-free snus (0 mg)"; keywords snus pouch tin dosa nicotine, and for the four: nicotine free white zero 0mg
- [x] #2 Each is an Android vector drawable in one colour that follows the tint (fills and strokes #FF000000), so it works in the app, widget, lock screen and tiles
- [x] #3 They match the user-approved drawing in /tmp/claude-1000/s/004565212135/scratchpad/draw/free3.png (generator free3.py): 0.6 tin lines, hairline 0.22 pouch with square corners and one crimp line across each end, thick lid drawn in front of the tin; hidden lines are really removed (clip paths), not painted over
- [x] #4 Source recorded in android/NOTICE: original drawings made for this project
- [x] #5 Test: existing icon tests pass (keys match the server pattern, every key has a drawable, no duplicates)
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 CAP_MEM=8G capped mise run android:test
- [x] #2 CAP_MEM=8G capped mise run android:lint
<!-- DOD:END -->

## Implementation Notes

<!-- SECTION:NOTES:BEGIN -->
User rejected the first drawings and approved a line-art tin with a leaning lid and one pouch (drawn in the main session), plus four nicotine-free variants: slash each way, cross, and 0 mg written on the pouch.
<!-- SECTION:NOTES:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Added five original line-art tin icons (snus, slash, other-way slash, cross, 0 mg) as 24x24 stroked VectorDrawables with clip paths for hidden lines; keys and labels in TrackerIcons.kt; NOTICE records them as original drawings. Checked against free3.png in headless Chrome. android:test and android:lint pass.
<!-- SECTION:FINAL_SUMMARY:END -->
