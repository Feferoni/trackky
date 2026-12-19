# 025 android-tracker-tombstones

## Goal
Make the app understand the tracker `deleted` flag added to the sync API in task 018, so the
contract tests pass again and a tracker deleted elsewhere is wiped from the phone.

## Scope
- In: `android/app/src/main/**/sync/**` (wire DTOs, merge), `data/**` (DAO, entity if needed, Room
  migration 1→2 with exported schema), `android/app/schemas/**`, tests under `android/app/src/test/**`
  (`ContractTest`, sync and DAO tests).
- Out: any UI (the Delete menu is task 020), server, `contract/` fixtures (they are the source of truth).

## Acceptance criteria
- The tracker DTO has `deleted` (default false), omitted from JSON when false, so it round-trips the
  updated `contract/` fixtures with exact field names. `ContractTest` is updated for two trackers in
  the fixtures (no `single()`), the new cursor value and `schema_version` 3, and passes.
- A pulled tracker with `deleted: true` removes the tracker and all its events locally in one
  transaction, and refreshes widget and tiles once. The app never sends a non-deleted write for a
  tracker the server has returned as deleted.
- Local delete support for task 020: a repository/DAO call that marks a tracker deleted (tombstone
  with a newer `updated_at`) and hides it and its events everywhere at once; the sync engine pushes
  the tombstone and, once the id is in `accepted_tracker_ids`, removes the tracker and its events
  locally. Room migration 1→2 adds what this needs; migration test against the exported schema.
- Logging: tombstones received / pushed (tracker id and event count only).
- Tests: contract round trip; pulled tombstone wipes tracker + events; local tombstone is pushed,
  hidden immediately, purged after acceptance; resurrect never sent; migration 1→2.

## Verify
```sh
cd android && ./gradlew lint ktlintCheck testDebugUnitTest assembleDebug
cd .. && ./scripts/test-all.sh
```

## Depends on
018, 023
