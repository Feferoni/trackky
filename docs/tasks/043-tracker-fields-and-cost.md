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
  - `kind`: `money`, `number` or `text`. **A tracker has at most one `money` field.** It is in the app's currency
    (below), and it's the field the cost is built from;
  - `value`: a decimal for `money` and `number`, and up to 200 characters for `text`.
- **Cost formula (optional), built in the app step by step.** It starts from the tracker's money field, then applies
  0–5 steps in order. Each step is `×` or `÷` by either a `number` field or a fixed decimal constant.
  - Snus: `Price per box` ÷ `Pouches per box` gives 46 ÷ 20 = 2.30 per pouch.
  - Coffee: `Cost per coffee`, with no steps.
  - Several steps: `Price per carton` ÷ `Boxes per carton` ÷ `Pouches per box`.
  - Multiplying: `Price per litre` × `Litres per tap`.
  - Only × and ÷ are allowed, so the step order never changes the result and no brackets are needed. There is no
    `+` and `−`; they could come later as a new step kind without changing what's stored on events.
  - There is no free-text formula and no parser: the formula is stored as structured steps.
- **Cost is stamped on each event.** When an event is created, from the app, a widget, a tile or the 041 lock-screen
  buttons, all through the one logging path, it gets:
  - `cost_micros`: an integer, 1/1,000,000 of the currency unit, so 2.30 SEK = 2 300 000. No floats anywhere in
    money maths. Use `BigDecimal` with `HALF_EVEN` when dividing.
  - `currency`: an ISO 4217 code.
  - Both are null when the tracker has no cost formula, or the formula cannot be computed at tap time (e.g. a value was cleared on another device). Then the tap is still logged, and Timber logs why. A tap is never lost because of cost.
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
  - a tracker gains `fields: [{id, name, kind, value}]` and
    `cost_formula: {steps: [{op: "mul"|"div", field_id?: uuid, constant?: "decimal"}]}` or null (each step has
    exactly one of `field_id` and `constant`; the base is always the tracker's money field); an event gains
    `cost_micros` (integer or null) and `currency` (or null);
  - **compatibility with old clients:** a tracker push *without* the `fields` and `cost_formula` keys leaves the
    stored ones unchanged (only explicit keys replace them), and an event without cost keys stores nulls;
  - server validation:
    - kinds are on an allow-list, there is at most one `money` field, and there are at most 10 fields;
    - name lengths and uniqueness are checked;
    - a money or number value is a decimal string of at most 18 significant digits;
    - text is at most 200 characters;
    - a formula requires a money field and has at most 5 steps;
    - `op` is on an allow-list;
    - a `field_id` must point at a `number` field of the same tracker;
    - a constant is a decimal, and a `div` constant is not 0;
    - `cost_micros` is 0 to 10^12;
    - the currency is 3 upper-case letters;
  - errors use the existing `{error, code, request_id}` shape with stable codes. Body caps are unchanged.
- **Server migration** (SQLite, the 003/005 way when rebuilding):
  - `trackers.fields` (JSON text) and `trackers.cost_formula` (JSON text or null);
  - `events.cost_micros INTEGER NULL` and `events.currency TEXT NULL`;
  - `events_local` gains `cost_micros` and `currency`;
  - a new view `daily_cost(tracker_id, tracker, date, currency, cost_micros, count)` that sums non-deleted events by
    local date;
  - a migration test on a database with data: old rows survive with null cost, and the views work.
- **Android Room:**
  - a migration with an exported schema, adding `fields` and `costFormula` to trackers and `costMicros` and `currency`
    to events;
  - the 040 every-version migration test is extended: all data is kept, and the new columns are null.
- **The tracker editor:**
  - a "Fields" section to add, rename, re-order and delete fields, pick a kind and enter a value;
  - "Add field" offers `money` only while the tracker has none;
  - a "Cost per tap" builder:
    - it starts with the money field as a chip;
    - "+ Add step" picks × or ÷, then a number field or "a fixed number";
    - steps can be removed and dragged to reorder;
    - under it is a live line with the values filled in, e.g. "46 ÷ 20 = 2.30 SEK per tap";
  - the formula can't be saved while it can't be computed: a divisor that is 0 or empty, an empty money field, or a
    result over the cap. The message names the step;
  - deleting a field used by a step asks first, then removes those steps; deleting the money field removes the
    formula after the same question;
  - the formula is evaluated with `BigDecimal` (`MathContext.DECIMAL128`) step by step, rounded `HALF_EVEN` only
    once, at the end, to micros. Go uses the same rule (`math/big`) in its validation tests, so the contract
    fixtures pin identical results;
  - all validated the same way as on the server (shared limits in one Kotlin place, mirrored in Go, and the contract
    fixtures prove they agree).
- **Home and History:** a tracker with a cost formula shows today's cost under its count ("3 · 6.90 kr"). History rows
  show each event's stamped cost. Events without a cost show nothing.
- **The merge from 040:** when duplicates merge, the kept tracker's fields win. Moved events keep their own stamped
  cost.
- **Logging:** Timber logs field and formula edits (tracker id, field count, step count; no values). A sync log
  line counts events with a cost.

## Tests
- **Kotlin:**
  - formula table: 46÷20, 5 with no steps, 10÷3 (rounding once at the end), ÷carton÷box chains, ×litres, a constant step, a huge value at the cap, ÷0 refused, a missing field, and a cleared value at tap time (event logged with null cost);
  - the editor: only one money field; reordering steps gives the same result; deleting a referenced field removes its steps;
  - currency digits for SEK, JPY and KWD;
  - parsing `2,30` and `2.30`;
  - a tap from each source stamps cost; changing the price later leaves old events alone; changing the currency
    stamps the new code on new events only;
  - editor ViewModel validation;
  - Room migration;
  - serialization against the contract fixtures.
- **Go:**
  - table-driven validation for every rule above, accepted and rejected;
  - store round trip of fields and cost formula; every formula validation rule, accepted and rejected;
  - "absent keys keep the stored fields and formula";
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
