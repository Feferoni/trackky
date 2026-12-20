---
id: TASK-042
title: 040 no-defaults-merge-duplicates
status: Done
assignee: []
created_date: '2026-12-20T13:55:01Z'
updated_date: '2026-12-20T13:58:38Z'
field_updated_at:
  labels: '2026-12-20T13:58:16.905Z'
  content: '2026-12-20T13:58:38.948Z'
labels:
  - android
dependencies:
  - TASK-007
  - TASK-018
  - TASK-025
  - TASK-020
references:
  - docs/tasks/040-no-defaults-merge-duplicates.md
ordinal: 42000
workflow_history:
  - at: '2026-12-20T13:55:02Z'
    status: Done
  - at: '2026-12-20T13:58:38Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15], dod: [1, 2]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
1. A fresh install starts with **no trackers**. The app no longer ships the default "Snus" and "Nicotine-free snus". A
   new install that is set up for sync gets the user's trackers from the server, so seeding isn't needed.
2. Two live trackers with the same name can never stay side by side. When sync brings in a tracker whose name clashes
   with a live one, the app merges them deterministically, so every device ends up with the same result.
3. Updating the app never adds, removes or renames trackers. The user's own trackers, order, icons, colours, hidden
   flags and events are kept as they are.

Background: on 2026-12-20 a second install (new device id) seeded the defaults and synced them, so the phone showed two
"Snus" and two "Nicotine-free snus". The duplicates on the server are `84ce6732…` and `994611f9…`, both with 0 events,
created by device `e7a5d596…`.

### Scope
- In: `android/app/src/main/kotlin/se/trackky/**` (the data layer: where the defaults are seeded, the repository and
  DAO, the sync apply step, the Home empty state, and widgets and tiles that point at a merged tracker),
  `res/values/strings.xml`, and tests (DAO, migration, sync and UI).
- Out: the server. The API stays the same. Name uniqueness stays an app rule, and the server allows duplicates as it does
  today.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 **No defaults:** — the seeding code is removed;
- [x] #2 **No defaults:** — a fresh database has 0 trackers;
- [x] #3 **No defaults:** — Home shows an empty state with an "Add tracker" button that opens the editor, and a hint that sync restores trackers once it's set up.
- [x] #4 **No defaults:** — The bundled icons stay, so the editor can still offer `package_2` and `eco`.
- [x] #5 **Updates keep data:** a migration test opens a database at every exported schema version that has rows, migrates it to the current version, and checks that every tracker and event is unchanged. No migration and no app start inserts trackers.
- [x] #6 **Name rule:** names are compared trimmed and case-insensitively (`Locale.ROOT`). Archived trackers count as live; deleted ones (tombstones) don't.
- [x] #7 **Merge after sync — keep the one with the earliest `created_at`, then the lowest `id`. The rule is deterministic, so every device keeps the same one;
- [x] #8 **Merge after sync — move every event of the others to the kept tracker: set `tracker_id` and bump `updated_at`, so the move syncs;
- [x] #9 **Merge after sync — delete the others as normal tracker tombstones, so the deletion syncs;
- [x] #10 **Merge after sync — re-point widgets, Quick Settings tile slots and the Home order from a removed tracker to the kept one;
- [x] #11 **Merge after sync — log the merge with Timber: tracker ids, event counts and the request id of the sync that triggered it.
- [x] #12 **Merge after sync — It all happens in one DB transaction. Running it twice is a no-op.
- [x] #13 **Convergence:** two devices that each merge the same group, in either order, end with the same server state. A `SyncHarness` test runs two devices against a fake server and checks this.
- [x] #14 **Real case:** a test with the five trackers above (the ids and `created_at` values from the Background, the event counts) ends with 3 trackers: Snus `77ab87a6…` with 36 events, Nicotine-free snus `42f131f2…` with 37, and Test, still archived. The two duplicates end up as tombstones.
- [x] #15 The local "name already exists" check in the editor still works, and is case-insensitive too.
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 `cd android && ./gradlew --stop; CAP_MEM=8G ~/.local/bin/capped ~/.local/bin/mise run android:test`
- [x] #2 `~/.local/bin/mise run android:lint`
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit a6f5a46
<!-- SECTION:FINAL_SUMMARY:END -->
