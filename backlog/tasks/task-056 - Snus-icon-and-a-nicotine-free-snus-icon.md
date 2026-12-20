---
id: TASK-056
title: Snus icon and a nicotine-free snus icon
status: To Do
assignee: []
created_date: '2026-12-20T14:32:07Z'
labels:
  - android
dependencies: []
priority: low
ordinal: 90000
workflow_history:
  - at: '2026-12-20T14:32:07Z'
    status: To Do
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
- [ ] #1 Keys "snus" (label "Snus") and "snus_nicotine_free" (label "Snus, nicotine free") are in TrackerIcons.all with picker keywords (snus, pouch, tin, nicotine / nicotine free, white, zero)
- [ ] #2 Both are Android vector drawables using one fill colour that follows the tint, like the other ic_sym icons, so they work in the app, widget, lock screen and tiles
- [ ] #3 The source is recorded: URL and license in android/NOTICE, or a note that the icons are original drawings
- [ ] #4 The two icons are clearly related, and the nicotine-free one is distinguishable at 24 dp
- [ ] #5 Test: existing icon tests pass (keys match the server pattern, every key has a drawable, no duplicates)
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [ ] #1 CAP_MEM=8G capped mise run android:test
- [ ] #2 CAP_MEM=8G capped mise run android:lint
<!-- DOD:END -->
