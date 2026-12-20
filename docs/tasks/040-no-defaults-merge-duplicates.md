# 040 no-defaults-merge-duplicates

## Goal
1. A fresh install starts with **no trackers**. The app no longer ships the default "Snus" and "Nicotine-free snus". A
   new install that is set up for sync gets the user's trackers from the server, so seeding isn't needed.
2. Two live trackers with the same name can never stay side by side. When sync brings in a tracker whose name clashes
   with a live one, the app merges them deterministically, so every device ends up with the same result.
3. Updating the app never adds, removes or renames trackers. The user's own trackers, order, icons, colours, hidden
   flags and events are kept as they are.

Background: on 2026-12-20 a second install (new device id) seeded the defaults and synced them, so the phone showed two
"Snus" and two "Nicotine-free snus". The duplicates on the server are `84ce6732…` and `994611f9…`, both with 0 events,
created by device `e7a5d596…`.

## Scope
- In: `android/app/src/main/kotlin/se/trackky/**` (the data layer: where the defaults are seeded, the repository and
  DAO, the sync apply step, the Home empty state, and widgets and tiles that point at a merged tracker),
  `res/values/strings.xml`, and tests (DAO, migration, sync and UI).
- Out: the server. The API stays the same. Name uniqueness stays an app rule, and the server allows duplicates as it does
  today.

## Acceptance criteria
- **No defaults:**
  - the seeding code is removed;
  - a fresh database has 0 trackers;
  - Home shows an empty state with an "Add tracker" button that opens the editor, and a hint that sync restores
    trackers once it's set up.
  - The bundled icons stay, so the editor can still offer `package_2` and `eco`.
- **Updates keep data:** a migration test opens a database at every exported schema version that has rows, migrates it
  to the current version, and checks that every tracker and event is unchanged. No migration and no app start inserts
  trackers.
- **Name rule:** names are compared trimmed and case-insensitively (`Locale.ROOT`). Archived trackers count as live;
  deleted ones (tombstones) don't.
- **Merge after sync:** after applying pulled changes, and also once on app start, find groups of live trackers that
  share a name. In each group:
  - keep the one with the earliest `created_at`, then the lowest `id`. The rule is deterministic, so every device keeps
    the same one;
  - move every event of the others to the kept tracker: set `tracker_id` and bump `updated_at`, so the move syncs;
  - delete the others as normal tracker tombstones, so the deletion syncs;
  - re-point widgets, Quick Settings tile slots and the Home order from a removed tracker to the kept one;
  - log the merge with Timber: tracker ids, event counts and the request id of the sync that triggered it.
  - It all happens in one DB transaction. Running it twice is a no-op.
- **Convergence:** two devices that each merge the same group, in either order, end with the same server state. A
  `SyncHarness` test runs two devices against a fake server and checks this.
- **Real case:** a test with the five trackers above (the ids and `created_at` values from the Background, the event
  counts) ends with 3 trackers: Snus `77ab87a6…` with 36 events, Nicotine-free snus `42f131f2…` with 37, and Test, still
  archived. The two duplicates end up as tombstones.
- The local "name already exists" check in the editor still works, and is case-insensitive too.

## Verify
- `cd android && ./gradlew --stop; CAP_MEM=8G ~/.local/bin/capped ~/.local/bin/mise run android:test`
- `~/.local/bin/mise run android:lint`

## Depends on
007, 018, 025, 020
