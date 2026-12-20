---
id: TASK-045
title: 043 tracker fields and cost per tap
status: Done
assignee: []
created_date: '2026-12-20T13:55:02Z'
updated_date: '2026-12-20T13:58:39Z'
field_updated_at:
  labels: '2026-12-20T13:58:18.139Z'
  content: '2026-12-20T13:58:39.656Z'
labels:
  - android
  - server
  - docs
dependencies:
  - TASK-043
  - TASK-044
  - TASK-047
references:
  - docs/tasks/043-tracker-fields-and-cost.md
ordinal: 45000
workflow_history:
  - at: '2026-12-20T13:55:02Z'
    status: Done
  - at: '2026-12-20T13:58:39Z'
    checked: {ac: [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 41, 42, 43, 44, 45, 46, 47, 48, 49, 50, 51, 52, 53, 54, 55, 56, 57, 58, 59, 60, 61, 62], dod: [1, 2, 3, 4, 5]}
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Each tracker can carry the user's own fields (e.g. Snus: "Pouches per box" 20, "Price per box" 46 SEK; Coffee:
"Cost per coffee" 5 SEK). A tracker can say how its cost per tap is worked out from those fields. Every new event
stores what it cost at the moment it was logged, so Grafana (task 044) can sum the cost per day. The currency is a
setting in Settings → Display, next to the time format from 042.

### Design (decided; don't swap it)
- **Fields.** A tracker has 0–10 fields. Each has:
  - `id`: a UUID, so a rename keeps any references to it;
  - `name`: 1–40 characters, unique per tracker by the 040 `nameKey` rule;
  - `kind`: `money`, `number` or `text`. **A tracker has at most one `money` field.** It is in the app's currency
    (below), and it's what the cost is built around. Number fields used with `+` or `−` next to money are read as
    amounts in that currency (e.g. a deposit);
  - `value`: a decimal for `money` and `number`, and up to 200 characters for `text`.
- **Cost formula (optional), built in the app from chips, with brackets.** It is an expression over the tracker's
  fields and fixed numbers with `+ − × ÷` and brackets. The result is the cost per tap in the app's currency.
  - Snus: `Price per box ÷ Pouches per box` gives 46 ÷ 20 = 2.30.
  - Deposit: `(Price per can + Deposit) ÷ Cans per pack`.
  - Waste: `Price per box ÷ (Pouches per box − Spoiled per box)`.
  - Coffee: `Cost per coffee`.
  - Usual precedence applies: brackets, then × ÷, then + −, and left to right within the same level.
  - The result must be ≥ 0 and ≤ the cap. Division by 0 is an error, even through a bracket.
  - There is no free text and no string parser. The formula is stored as structured JSON (below), so it can't be
    malformed by typing. The money field is the only `money` field and sets the currency; number fields are plain
    numbers.
- **Formula shape** (used by the wire format and storage; validated on both sides):
  ```
  group   = {"items": [operand, op, operand, op, operand, ...]}   // odd length, at least 1 operand
  operand = {"field": "<uuid>"} | {"const": "<decimal>"} | {"group": group}
  op      = {"op": "add" | "sub" | "mul" | "div"}
  ```
  At most 20 operands in total and a bracket depth of at most 4.
- **Cost is stamped on each event.** When an event is created, from the app, a widget, a tile or the 041 lock-screen
  buttons, all through the one logging path, it gets:
  - `cost_micros`: an integer, 1/1,000,000 of the currency unit, so 2.30 SEK = 2 300 000. No floats anywhere in
    money maths (see the evaluator under the tracker editor).
  - `currency`: an ISO 4217 code.
  - Both are null when the tracker has no cost formula, or the formula cannot be computed at tap time (e.g. a value was cleared on another device). Then the tap is still logged, and Timber logs why. A tap is never lost because of cost.
  - **A price change affects new taps only**, so past days keep what they really cost. The cost is never
    recomputed on sync, and editing an event's time keeps it.
- **Currency setting**, in Settings → Display → General (045), next to the time format:
  - a searchable list of ISO 4217 codes from `java.util.Currency`, shown with names; the default is the phone
    locale's currency (SEK in Sweden);
  - changing it affects new taps only, and the setting says so in one line;
  - Diagnostics lists the code.
- **Display.** Money is shown with the locale's formatting and the currency's own digits. The editor accepts both
  `,` and `.` as the decimal separator.

### Scope
- **In:**
  - `android/**`;
  - `server/**`: a new migration (the next number after 041's `005`); store, API, validation and tests;
  - `docs/api.md` and `contract/**`;
  - `e2e/**`, if the e2e fixtures need the new fields.
- **Out:** the Grafana dashboard, which is task 044 (but the views it needs are in this task's migration).
  `tools/`, `deploy/` and the Pi.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 **Sync API** (`docs/api.md`, with contract fixtures checked... — a tracker gains `fields: [{id, name, kind, value}]` and `cost_formula` (null or a group, see "Formula shape" below); an event gains `cost_micros` (integer or null) and `currency` (or null);
- [x] #2 **Sync API** (`docs/api.md`, with contract fixtures checked... — **compatibility with old clients:** a tracker push *without* the `fields` and `cost_formula` keys leaves the stored ones unchanged (only explicit keys replace them), and an event without cost keys stores nulls;
- [x] #3 **Sync API** (`docs/api.md`, with contract fixtures checked... — server validation — kinds are on an allow-list, there is at most one `money` field, and there are at most 10 fields;
- [x] #4 **Sync API** (`docs/api.md`, with contract fixtures checked... — server validation — name lengths and uniqueness are checked;
- [x] #5 **Sync API** (`docs/api.md`, with contract fixtures checked... — server validation — a money or number value is a decimal string of at most 18 significant digits;
- [x] #6 **Sync API** (`docs/api.md`, with contract fixtures checked... — server validation — text is at most 200 characters;
- [x] #7 **Sync API** (`docs/api.md`, with contract fixtures checked... — server validation — the formula has the shape below, with at most 20 operands and bracket depth 4;
- [x] #8 **Sync API** (`docs/api.md`, with contract fixtures checked... — server validation — `op` is on an allow-list (`add`, `sub`, `mul`, `div`);
- [x] #9 **Sync API** (`docs/api.md`, with contract fixtures checked... — server validation — a `field` must point at a `money` or `number` field of the same tracker;
- [x] #10 **Sync API** (`docs/api.md`, with contract fixtures checked... — server validation — a constant is a non-negative decimal string;
- [x] #11 **Sync API** (`docs/api.md`, with contract fixtures checked... — server validation — groups are never empty, and items alternate operand, op, operand;
- [x] #12 **Sync API** (`docs/api.md`, with contract fixtures checked... — server validation — `cost_micros` is 0 to 10^12;
- [x] #13 **Sync API** (`docs/api.md`, with contract fixtures checked... — server validation — the currency is 3 upper-case letters;
- [x] #14 **Sync API** (`docs/api.md`, with contract fixtures checked... — errors use the existing `{error, code, request_id}` shape with stable codes. Body caps are unchanged.
- [x] #15 **Server migration** (SQLite, the 003/005 way when rebuilding) — `trackers.fields` (JSON text) and `trackers.cost_formula` (JSON text or null);
- [x] #16 **Server migration** (SQLite, the 003/005 way when rebuilding) — `events.cost_micros INTEGER NULL` and `events.currency TEXT NULL`;
- [x] #17 **Server migration** (SQLite, the 003/005 way when rebuilding) — `events_local` gains `cost_micros` and `currency`;
- [x] #18 **Server migration** (SQLite, the 003/005 way when rebuilding) — a new view `daily_cost(tracker_id, tracker, date, currency, cost_micros, count)` that sums non-deleted events by local date;
- [x] #19 **Server migration** (SQLite, the 003/005 way when rebuilding) — a new view `tracker_fields(tracker_id, tracker, field_id, field, kind, value_text, value_num, position)`, one row per field of each non-deleted tracker, from `json_each` over `trackers.fields`. `value_num` is the decimal cast to REAL for display only and is null for text; `value_text` is always the exact string. This lets Grafana show and use the fields without parsing JSON;
- [x] #20 **Server migration** (SQLite, the 003/005 way when rebuilding) — a migration test on a database with data: old rows survive with null cost, and the views work.
- [x] #21 **Android Room:** — a migration with an exported schema, adding `fields` and `costFormula` to trackers and `costMicros` and `currency` to events;
- [x] #22 **Android Room:** — the 040 every-version migration test is extended: all data is kept, and the new columns are null.
- [x] #23 **The tracker editor:** — a "Fields" section to add, rename, re-order and delete fields, pick a kind and enter a value;
- [x] #24 **The tracker editor:** — a "Cost per tap" builder — operand chips: the money field, number fields, or "a fixed number";
- [x] #25 **The tracker editor:** — a "Cost per tap" builder — operator chips: `+ − × ÷`;
- [x] #26 **The tracker editor:** — a "Cost per tap" builder — "( )" inserts a bracket group, shown as a tinted, outlined box you can tap into and fill like the outer row, nested up to 4 deep;
- [x] #27 **The tracker editor:** — a "Cost per tap" builder — any chip can be tapped to change it or long-pressed to remove it. The builder only ever lets you add what fits next (an operand after an operator, and so on), so an incomplete formula is visible and can't be saved;
- [x] #28 **The tracker editor:** — a "Cost per tap" builder — under it is a live line with the values filled in and the brackets shown, e.g. "(46 + 2) ÷ 20 = 2.40 SEK per tap";
- [x] #29 **The tracker editor:** — the formula can't be saved while it can't be computed with the current values. The message names the chip at fault: a division by something that is 0 (even through a bracket), a negative result, an empty field, or a result over the cap;
- [x] #30 **The tracker editor:** — deleting a field used by the formula asks first, then leaves a red "missing field" chip that must be replaced;
- [x] #31 **The tracker editor:** — the formula is evaluated with the usual precedence (brackets, then × ÷, then + −, left to right within the same level). It uses exact fractions (Kotlin: a small numerator/denominator class over `BigInteger`; Go: `big.Rat`) and rounds `HALF_EVEN` only once, at the end, to micros, so the two sides can never differ by a rounding step. Go implements the same evaluator for validation and its tests, and the contract fixtures pin identical results for both;
- [x] #32 **The tracker editor:** — all validated the same way as on the server (shared limits in one Kotlin place, mirrored in Go, and the contract fixtures prove they agree).
- [x] #33 **Home and History:** a tracker with a cost formula shows today's cost under its count ("3 · 6.90 kr"). History rows show each event's stamped cost. Events without a cost show nothing.
- [x] #34 **The merge from 040:** when duplicates merge, the kept tracker's fields win. Moved events keep their own stamped cost.
- [x] #35 **Logging:** Timber logs field and formula edits (tracker id, field count, operand count; no values). A sync log line counts events with a cost.
- [x] #36 Test: **Kotlin:** — formula table, each with values filled in — `Price ÷ Pouches` (46 ÷ 20 = 2.30);
- [x] #37 Test: **Kotlin:** — formula table, each with values filled in — the money field alone;
- [x] #38 Test: **Kotlin:** — formula table, each with values filled in — `10 ÷ 3`, rounded once at the end;
- [x] #39 Test: **Kotlin:** — formula table, each with values filled in — precedence: `2 + 3 × 4` = 14;
- [x] #40 Test: **Kotlin:** — formula table, each with values filled in — brackets: `(2 + 3) × 4` = 20, `(Price + Deposit) ÷ Cans`, `Price ÷ (Pouches − Spoiled)`;
- [x] #41 Test: **Kotlin:** — formula table, each with values filled in — nested brackets three deep;
- [x] #42 Test: **Kotlin:** — formula table, each with values filled in — a constant;
- [x] #43 Test: **Kotlin:** — formula table, each with values filled in — left-to-right for equal precedence: `8 − 3 − 2` = 3, `8 ÷ 4 ÷ 2` = 1;
- [x] #44 Test: **Kotlin:** — formula table, each with values filled in — a result at the cap;
- [x] #45 Test: **Kotlin:** — refused: ÷0, including a bracket that evaluates to 0; a negative result; a missing field; an empty bracket; two operators in a row; depth 5; 21 operands;
- [x] #46 Test: **Kotlin:** — a value cleared at tap time logs the event with a null cost;
- [x] #47 Test: **Kotlin:** — the editor — only one money field;
- [x] #48 Test: **Kotlin:** — the editor — adding and removing a bracket keeps the rest;
- [x] #49 Test: **Kotlin:** — the editor — deleting a referenced field turns its chips into "missing", and the formula can't be saved until they're fixed;
- [x] #50 Test: **Kotlin:** — the editor — the live line renders the brackets exactly as evaluated;
- [x] #51 Test: **Kotlin:** — currency digits for SEK, JPY and KWD;
- [x] #52 Test: **Kotlin:** — parsing `2,30` and `2.30`;
- [x] #53 Test: **Kotlin:** — a tap from each source stamps cost; changing the price later leaves old events alone; changing the currency stamps the new code on new events only;
- [x] #54 Test: **Kotlin:** — editor ViewModel validation;
- [x] #55 Test: **Kotlin:** — Room migration;
- [x] #56 Test: **Kotlin:** — serialization against the contract fixtures.
- [x] #57 Test: **Go:** — table-driven validation for every rule above, accepted and rejected;
- [x] #58 Test: **Go:** — store round trip of fields and cost formula; every formula validation rule, accepted and rejected;
- [x] #59 Test: **Go:** — "absent keys keep the stored fields and formula";
- [x] #60 Test: **Go:** — `daily_cost` sums across two currencies and two local dates, with deleted events excluded;
- [x] #61 Test: **Go:** — `tracker_fields` returns one row per field in order, skips deleted trackers, and gives null `value_num` for text;
- [x] #62 Test: **Go:** — migration test.
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 `CAP_MEM=6G capped mise run server:test`
- [x] #2 `mise run server:lint`
- [x] #3 `CAP_MEM=8G capped mise run android:test`
- [x] #4 `CAP_MEM=8G capped mise run android:lint`
- [x] #5 `CAP_MEM=8G capped mise run docker:test`
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit ffc1782
<!-- SECTION:FINAL_SUMMARY:END -->
