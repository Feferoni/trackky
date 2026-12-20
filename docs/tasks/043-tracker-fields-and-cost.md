# 043 tracker fields and cost per tap

## Goal
Each tracker can carry the user's own fields (e.g. Snus: "Pouches per box" 20, "Price per box" 46 SEK; Coffee:
"Cost per coffee" 5 SEK). A tracker can say how its cost per tap is worked out from those fields. Every new event
stores what it cost at the moment it was logged, so Grafana (task 044) can sum the cost per day. The currency is a
setting in Settings → Display, next to the time format from 042.

## Design (decided; don't swap it)
- **Fields.** A tracker has 0–10 fields. Each has:
  - `id`: a UUID, so a rename keeps any references to it;
  - `name`: 1–40 characters, unique per tracker by the 040 `nameKey` rule;
  - `kind`: `number`, `money` or `text`;
  - `value`: a decimal for `number` and `money`, and up to 200 characters for `text`.
  - A money value uses the app's currency (below).
- **Cost rule (optional).** It names one `money` field, optionally divided by one `number` field:
  - Snus: "Price per box" ÷ "Pouches per box" gives 2.30 per pouch;
  - Coffee: "Cost per coffee" with no division.
  - The editor shows the result live ("Each tap costs 2.30 SEK"). Dividing by 0 or an empty field is refused with a
    clear message.
- **Cost is stamped on each event.** When an event is created, from the app, a widget, a tile or the 041 lock-screen
  buttons, all through the one logging path, it gets:
  - `cost_micros`: an integer, 1/1,000,000 of the currency unit, so 2.30 SEK = 2 300 000. No floats anywhere in
    money maths. Use `BigDecimal` with `HALF_EVEN` when dividing.
  - `currency`: an ISO 4217 code.
  - Both are null when the tracker has no cost rule.
  - **A price change affects new taps only**, so past days keep what they really cost. The cost is never
    recomputed on sync, and editing an event's time keeps it.
- **Currency setting**, in Settings → Display (042's section):
  - a searchable list of ISO 4217 codes from `java.util.Currency`, shown with names; the default is the phone
    locale's currency (SEK in Sweden);
  - changing it affects new taps only, and the setting says so in one line;
  - Diagnostics lists the code.
- **Display.** Money is shown with the locale's formatting and the currency's own digits. The editor accepts both
  `,` and `.` as the decimal separator.

## Scope
- **In:**
  - `android/**`;
  - `server/**`: a new migration (the next number after 041's `005`); store, API, validation and tests;
  - `docs/api.md` and `contract/**`;
  - `e2e/**`, if the e2e fixtures need the new fields.
- **Out:** the Grafana dashboard, which is task 044 (but the views it needs are in this task's migration).
  `tools/`, `deploy/` and the Pi.

## Acceptance criteria
- **Sync API** (`docs/api.md`, with contract fixtures checked by both Go and Kotlin tests):
  - a tracker gains `fields: [{id, name, kind, value}]` and `cost_rule: {money_field_id, divide_by_field_id|null}`
    or null; an event gains `cost_micros` (integer or null) and `currency` (or null);
  - **compatibility with old clients:** a tracker push *without* the `fields` and `cost_rule` keys leaves the stored
    ones unchanged (only explicit keys replace them), and an event without cost keys stores nulls;
  - server validation:
    - kinds are on an allow-list, and there are at most 10 fields;
    - name lengths and uniqueness are checked;
    - a number value is a decimal string of at most 18 significant digits;
    - text is at most 200 characters;
    - the cost rule must point at fields of the right kind on the same tracker;
    - `cost_micros` is 0 to 10^12;
    - the currency is 3 upper-case letters;
  - errors use the existing `{error, code, request_id}` shape with stable codes. Body caps are unchanged.
- **Server migration** (SQLite, the 003/005 way when rebuilding):
  - `trackers.fields` (JSON text) and `trackers.cost_rule` (JSON text or null);
  - `events.cost_micros INTEGER NULL` and `events.currency TEXT NULL`;
  - `events_local` gains `cost_micros` and `currency`;
  - a new view `daily_cost(tracker_id, tracker, date, currency, cost_micros, count)` that sums non-deleted events by
    local date;
  - a migration test on a database with data: old rows survive with null cost, and the views work.
- **Android Room:**
  - a migration with an exported schema, adding `fields` and `costRule` to trackers and `costMicros` and `currency`
    to events;
  - the 040 every-version migration test is extended: all data is kept, and the new columns are null.
- **The tracker editor:**
  - a "Fields" section to add, rename, re-order and delete fields, pick a kind and enter a value;
  - a "Cost per tap" section to pick the money field, and optionally "divided by" a number field, with the live
    result;
  - deleting a field used by the cost rule asks first, then clears the rule;
  - all validated the same way as on the server (shared limits in one Kotlin place, mirrored in Go, and the contract
    fixtures prove they agree).
- **Home and History:** a tracker with a cost rule shows today's cost under its count ("3 · 6.90 kr"). History rows
  show each event's stamped cost. Events without a cost show nothing.
- **The merge from 040:** when duplicates merge, the kept tracker's fields win. Moved events keep their own stamped
  cost.
- **Logging:** Timber logs field and cost-rule edits (tracker id, field count, rule present; no values). A sync log
  line counts events with a cost.

## Tests
- **Kotlin:**
  - cost maths table: 46/20, 5/null, 10/3 (rounding), a huge value, divide by 0 refused, a missing field;
  - currency digits for SEK, JPY and KWD;
  - parsing `2,30` and `2.30`;
  - a tap from each source stamps cost; changing the price later leaves old events alone; changing the currency
    stamps the new code on new events only;
  - editor ViewModel validation;
  - Room migration;
  - serialization against the contract fixtures.
- **Go:**
  - table-driven validation for every rule above, accepted and rejected;
  - store round trip of fields and cost rule;
  - "absent keys keep the stored fields";
  - `daily_cost` sums across two currencies and two local dates, with deleted events excluded;
  - migration test.

## Verify
- `CAP_MEM=6G capped mise run server:test`
- `mise run server:lint`
- `CAP_MEM=8G capped mise run android:test`
- `CAP_MEM=8G capped mise run android:lint`
- `CAP_MEM=8G capped mise run docker:test`

## Depends on
041 (migration numbering, the event source list), 042 (Settings → Display)
