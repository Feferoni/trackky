---
id: TASK-025
title: 025 android-tracker-tombstones
status: Done
assignee: []
created_date: '2026-12-20T13:54:58Z'
updated_date: '2026-12-20T13:58:09Z'
field_updated_at:
  labels: '2026-12-20T13:58:09.280Z'
  content: '2026-12-20T13:58:09.505Z'
labels:
  - android
dependencies:
  - TASK-018
  - TASK-023
references:
  - docs/tasks/025-android-tracker-tombstones.md
ordinal: 25000
workflow_history:
  - at: '2026-12-20T13:54:58Z'
    status: Done
  - at: '2026-12-20T13:58:09Z'
    checked: {ac: [1, 2, 3, 4, 5]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Make the app understand the tracker `deleted` flag added to the sync API in task 018, so the
contract tests pass again and a tracker deleted elsewhere is wiped from the phone.

### Scope
- In: `android/app/src/main/**/sync/**` (wire DTOs, merge), `data/**` (DAO, entity if needed, Room
  migration 1→2 with exported schema), `android/app/schemas/**`, tests under `android/app/src/test/**`
  (`ContractTest`, sync and DAO tests).
- Out: any UI (the Delete menu is task 020), server, `contract/` fixtures (they are the source of truth).

### Verify
```sh
cd android && ./gradlew lint ktlintCheck testDebugUnitTest assembleDebug
cd .. && ./scripts/test-all.sh
```
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 The tracker DTO has `deleted` (default false), omitted from JSON when false, so it round-trips the updated `contract/` fixtures with exact field names. `ContractTest` is updated for two trackers in the fixtures (no `single()`), the new cursor value and `schema_version` 3, and passes.
- [x] #2 A pulled tracker with `deleted: true` removes the tracker and all its events locally in one transaction, and refreshes widget and tiles once. The app never sends a non-deleted write for a tracker the server has returned as deleted.
- [x] #3 Local delete support for task 020: a repository/DAO call that marks a tracker deleted (tombstone with a newer `updated_at`) and hides it and its events everywhere at once; the sync engine pushes the tombstone and, once the id is in `accepted_tracker_ids`, removes the tracker and its events locally. Room migration 1→2 adds what this needs; migration test against the exported schema.
- [x] #4 Logging: tombstones received / pushed (tracker id and event count only).
- [x] #5 Tests: contract round trip; pulled tombstone wipes tracker + events; local tombstone is pushed, hidden immediately, purged after acceptance; resurrect never sent; migration 1→2.
<!-- AC:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit b918317
<!-- SECTION:FINAL_SUMMARY:END -->
