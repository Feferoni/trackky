---
id: doc-002
title: Sync API
created_date: '2026-12-20T14:30:00Z'
---
# trackky sync API

Version 1. Implemented by `server/`; the same JSON fixtures in `contract/` are checked by
the Go tests and the Android tests. Any change here must update `contract/` in the same
change.

All bodies are JSON (`Content-Type: application/json`), UTF-8. Responses carry
`Cache-Control: no-store`.

## Conventions

| Thing | Format |
|---|---|
| UUID | canonical lowercase `8-4-4-4-12` hex, e.g. `3f2b8c1e-5d4a-4b7e-9c1a-0e2f4a6b8c10` |
| Timestamp | RFC 3339, **UTC, always `Z`, exactly 3 fractional digits**: `2026-12-18T07:15:30.123Z`. Anything else (no millis, `+01:00`, 6 digits) is rejected. |
| Valid timestamp range | `2020-01-01T00:00:00.000Z` .. server time + 24 h |
| Booleans | JSON `true`/`false` |
| Unknown request fields | ignored (forward compatible) |
| Response arrays | never `null`; empty is `[]` |

## Headers

| Header | Direction | Meaning |
|---|---|---|
| `Authorization: Bearer <API_TOKEN>` | request | Required on `POST /api/sync`. Not needed for `/api/health`. |
| `X-Request-ID: <uuid>` | request | Optional. If it is a valid lowercase UUID the server uses it, otherwise it generates one. The app should send a new UUID per sync attempt and log it. |
| `X-Client-Version: <string>` | request | App version, `[A-Za-z0-9._+-]{1,64}`. Stored in `sync_log` (`unknown` if missing, `invalid` if malformed). |
| `X-Request-ID` | response | Always present; the ID used. Also in the body (`request_id`) of sync responses and every error. |
| `Retry-After: <seconds>` | response | On 429. |
| `WWW-Authenticate: Bearer realm="trackky"` | response | On 401. |
| `Allow` | response | On 405. |

## `GET /api/health`

No authentication. `HEAD` also works.

```json
{
  "status": "ok",
  "version": "1.0.0",
  "commit": "abc1234",
  "schema_version": 3,
  "db_ok": true,
  "counts": { "trackers": 2, "events": 3, "sync_log": 1 }
}
```

- `status`: `"ok"` or `"degraded"`. `counts.trackers` excludes deleted trackers and `counts.events` excludes soft-deleted events.
- HTTP 200 when the database answers, **503** (`status: "degraded"`, `db_ok: false`) otherwise.

Fixture: `contract/health_response.json`.

## `POST /api/sync`

Pushes the device's changes and pulls everything other devices changed. Idempotent: sending
the same request again changes nothing.

### Request

Fixture: `contract/sync_request.json`.

```json
{
  "device_id": "5c1d9f0e-7a43-4b0e-9d36-2f8b6a1c4e70",
  "trackers": [ Tracker, ... ],
  "events":   [ Event, ... ],
  "since": "djE6MQ"
}
```

| Field | Type | Rules |
|---|---|---|
| `device_id` | string | UUID, stable per app install. Required. |
| `trackers` | array of Tracker | May be empty or omitted. Max 500. |
| `events` | array of Event | May be empty or omitted. Max 5000. |
| `since` | string or `null` | The `cursor` from the previous response. `null`, `""` or omitted means "from the beginning". Opaque: do not parse it. |

**Tracker** (request)

| Field | Type | Rules |
|---|---|---|
| `id` | string | UUID, required |
| `name` | string | 1-64 characters, no control characters, not blank |
| `icon` | string | `[a-z0-9_]{1,64}` (a key into the app's icon set) |
| `color` | string | `#RRGGBB` (hex digits of either case) |
| `sort_order` | integer | 0..1000000 (omitted = 0) |
| `archived` | boolean | omitted = false |
| `deleted` | boolean | `true` = tombstone: the tracker is deleted for good (see "Deleting a tracker"). Omitted = false |
| `fields` | array of Field | 0-10 user fields (task 043, see "Fields and cost"). **Sent together with `cost_formula` or not at all**; when both keys are missing the stored values are left unchanged (old clients). Responses always carry both. |
| `cost_formula` | Group or `null` | How the cost per tap is worked out from `fields`; `null` = no cost. |
| `created_at` | timestamp | required |
| `updated_at` | timestamp | required; drives conflict resolution |

**Event** (request)

| Field | Type | Rules |
|---|---|---|
| `id` | string | UUID, required |
| `tracker_id` | string | UUID of a tracker present in this request or already on the server |
| `timestamp_utc` | timestamp | When it happened |
| `utc_offset_minutes` | integer | The device's UTC offset **at that moment**, -840..840 (e.g. 60 for CET, 120 for CEST, 330 for India). **Required**: a missing or `null` value is a 422 (`events[i].utc_offset_minutes`: `is required`); an explicit `0` is valid. |
| `source` | string | `app`, `widget`, `tile` or `notification` (the lock-screen buttons, added in task 041) |
| `deleted` | boolean | `true` = soft delete (tombstone). Omitted = false |
| `cost_micros` | integer or `null` | What the tap cost when it was logged, in 1/1,000,000 of the currency unit (2.30 SEK = `2300000`), 0..10^12. `null` or omitted = no cost. Set together with `currency`. |
| `currency` | string or `null` | ISO 4217 code of `cost_micros`: exactly 3 upper-case ASCII letters. `null` exactly when `cost_micros` is `null`. |
| `created_at` | timestamp | required |
| `updated_at` | timestamp | required; drives conflict resolution |

`device_id` inside tracker/event objects is ignored in requests.

**Changelog.** Source `notification` (task 041) is new: a server older than migration 005 answers 422 or 500 for
it, so deploy the server before an app that sends it (`full:deploy:*` already deploys the Pi first).

**Changelog (task 043).** Trackers gain `fields` and `cost_formula`, events gain `cost_micros` and `currency`
(migration 006; deploy the server before an app that sends them). Compatibility with old clients: a tracker
without both keys keeps its stored fields and formula, an event update without the cost keys keeps its stored
cost, and a new event without them stores null.

### Fields and cost

**Field** `{id, name, kind, value}`:

| Member | Rules |
|---|---|
| `id` | UUID, unique within the tracker (a rename keeps references to it) |
| `name` | 1-40 characters, no control characters, not blank; unique within the tracker when trimmed and lower-cased |
| `kind` | `money`, `number` or `text`. At most one `money` field per tracker; it is in the app's currency |
| `value` | `money`/`number`: a non-negative decimal string (digits, optionally `.` and more digits; at most 40 characters and at most 18 significant digits, i.e. the digits left after removing the point and leading zeros), or `""` for "not set". `text`: at most 200 characters, no control characters |

**Cost formula** (`cost_formula`) is structured JSON, never a string to parse:

```
group   = {"items": [operand, op, operand, op, operand, ...]}   // odd length, at least 1 operand
operand = {"field": "<uuid>"} | {"const": "<decimal>"} | {"group": group}
op      = {"op": "add" | "sub" | "mul" | "div"}
```

- A `field` is the `id` of a `money` or `number` field of the same tracker; a `const` is a non-negative decimal
  (same rule as a value, not empty). Each item has exactly one member. Groups are never empty and items
  alternate operand, op, operand. At most 20 operands in total (brackets not counted) and bracket depth at
  most 4 (the outer group is depth 0).
- Evaluation (the app does it when it logs a tap; the server only validates the shape and has the same
  evaluator, `model.ComputeCost`, for its tests): exact fractions, usual precedence (brackets, then `mul`/`div`,
  then `add`/`sub`, left to right within a level), one `HALF_EVEN` rounding to micros at the end. The result
  must be >= 0 and <= 10^12 micros; division by zero (also through a bracket), an empty value or a missing field
  make the cost not computable, and then the event gets `cost_micros: null`. The server does **not** reject a
  stored formula that is not computable right now (a value may have been cleared on another device).
- `contract/cost_cases.json` pins the results and error codes (`division_by_zero`, `negative`, `over_cap`,
  `missing_field`, `empty_value`, `invalid`) and the decimal rule for both Go and Kotlin.
- A price change affects new taps only: the cost is stamped on each event when it is created and never
  recomputed on sync; editing an event's time keeps it. Changing the currency setting stamps the new code on
  new events only.
- Validation errors are the normal 422 with `details` paths such as `trackers[0].fields[1].kind`,
  `trackers[0].cost_formula.items[2].field`, `events[0].cost_micros` and `events[0].currency`.

The whole request is **atomic and validated up front**: if anything is invalid nothing is
stored (422), and a request that is accepted is stored completely.

### Response 200

Fixture: `contract/sync_response.json`.

```json
{
  "accepted_event_ids": ["..."],
  "accepted_tracker_ids": ["..."],
  "changes": { "trackers": [ Tracker+ ], "events": [ Event+ ] },
  "cursor": "djE6Ng",
  "has_more": false,
  "server_time": "2026-12-19T12:00:00.000Z",
  "request_id": "7d6c5b4a-3f2e-4d1c-8b0a-998877665544"
}
```

| Field | Meaning |
|---|---|
| `accepted_event_ids`, `accepted_tracker_ids` | Every id from the request that the server processed (inserted, updated, or recognised as already stored / older). The app marks exactly these as synced. Duplicates in the request appear once. |
| `changes.trackers`, `changes.events` | Rows changed on the server since `since` (see below). Same fields as the request objects plus `device_id` (the device that last wrote the row). The app applies them with the same last-write-wins rule. Soft-deleted events are included with `deleted: true`. |
| `cursor` | Store it and send it as `since` next time. |
| `has_more` | `true` when the server capped `changes` (5000 rows per kind). Sync again immediately with the new `cursor` until it is `false`. |
| `server_time` | Server clock, useful to diagnose clock skew. |
| `request_id` | Same as the `X-Request-ID` response header. |

### Conflict rules

- Every row is upserted by `id`.
- **Last write wins on `updated_at`**: the incoming row replaces the stored one only if its
  `updated_at` is **strictly newer**. On a tie the stored row is kept.
- `created_at` and `id` never change after the first insert. For an existing row all other
  fields (including an event's `tracker_id`, `timestamp_utc`, `utc_offset_minutes`) are
  replaced as a unit.
- Deleting is an update with `deleted: true` and a new `updated_at`. An event tombstone can be
  undone by a newer update; a tracker tombstone cannot (see "Deleting a tracker"). Tombstones
  are only physically removed by the retention cleanup below.
- If the incoming row is **older** than the stored one it is ignored, and the stored (winning)
  row is returned in `changes` so the client converges.
- A pushed row that wins gets `device_id` = the pushing device.

### Deleting a tracker

A tracker is deleted by sending it with `deleted: true` and a newer `updated_at` (the other
fields are stored as sent). The server, in the same transaction:

- stores the tombstone (last-write-wins like any update; an older or equal tombstone does not
  override a newer stored row);
- tombstones **all of the tracker's events** (`deleted: true`, `updated_at` = the tracker's
  `updated_at` unless the event is already newer, `device_id` = the pushing device, a new
  `server_seq` each), so other devices learn about them through a normal pull. These cascaded
  events are not echoed to the pushing device (it deletes them locally);
- hides the tracker and its events from `/api/health` counts and every Grafana view.

**A tracker tombstone is final.** A later write for the same tracker id with `deleted` false
(or omitted) is **ignored**, whatever its `updated_at`: the request still succeeds, the id is
in `accepted_tracker_ids`, nothing is stored, and the stored tombstone is returned in
`changes.trackers` so the client converges (and drops its copy). Repeating a tombstone
(equal or newer `updated_at`) changes nothing. Events pushed for a deleted tracker are stored
as tombstones (`deleted: true`) regardless of what they say. To "bring a tracker back", create a
new one with a new id.

### Retention cleanup

Once at startup and then every 24 h the server physically removes rows tombstoned more than
`TOMBSTONE_RETENTION_DAYS` ago (default 30, whole days 1..3650; invalid values stop the server
at startup), judged by the row's `updated_at`: trackers with `deleted: true`, **all events of
those trackers**, and event tombstones of live trackers. A tombstone exactly the retention old is
kept. The count removed is logged (`tombstone cleanup`, `trackers_removed`, `events_removed`).
The job runs beside request handling and never blocks sync on anything but SQLite's short
write lock.

Consequence: a device that stays offline longer than the retention and then pushes a purged id
will have it accepted as a **new** row (nothing remembers the deletion), and an event for a
purged tracker that is not in the same request is a 422 (`unknown tracker`). The app should
drop local tombstones once the server has acknowledged them.

### Cursor semantics

The server assigns every inserted/updated row a monotonically increasing `server_seq`; the
cursor encodes the highest sequence the client has seen.

- `changes` contains rows with `server_seq` greater than `since` that existed **before this
  request**; rows written by this very request are not echoed back (except the "older row
  lost" case above). Rows written by the same device in an earlier sync *are* returned if
  `since` is older than them, so a reinstall with the same `device_id` and `since: null`
  restores everything.
- A `since` that is ahead of the server (for example the server database was restored from
  an older backup) is treated as "from the beginning"; the server logs a warning.
- A syntactically invalid `since` is a 422.

### Evaluation order and which attempts are logged

1. Auth-failure rate limit check, then token check (401/429). The body is **not read** and
   nothing in it is trusted. To keep these attempts traceable, a `sync_log` row is written
   (`result` `error`, `error_code` `unauthorized` or `rate_limited`, `request_id`,
   `client_version` from the header, `device_id` NULL, counts 0). To stop unauthenticated
   traffic from growing the DB, at most one such row is written per client IP per error code
   per 10 seconds; further attempts in that interval are only in the server log. The token
   (or any part of it) and the IP are never stored in `sync_log`.
2. Body size (413), JSON decode (400), validation (422), storage.
3. Every attempt that passed authentication writes exactly one `sync_log` row (`result`
   `ok` or `error`, `error_code`, counts, duration, `request_id`), including 400/413/422/500.

## `PUT|GET|HEAD /api/icons/{key}`

Uploaded tracker icons (task 028), so every device shows the same image. Fixtures: `contract/icon_192.png`
and `contract/icon_put_response.json`. All three methods need the bearer token and count towards the auth
failure limiter like `/api/sync`; request ID and logging rules are the same (the access log has path, status,
duration and `icon_bytes`; never the body or the token; no `sync_log` row except for rejected auth).

- `key` is `custom_` plus the first 32 lowercase hex characters of the SHA-256 of the **uploaded** bytes
  (content-addressed). It is also what a tracker's `icon` field holds. Any other key is `422` on PUT and `404`
  on GET/HEAD.
- `PUT`: body is the raw PNG (`Content-Type: image/png`), at most 65536 bytes, exactly 192x192 pixels.
  The server checks the key against the body's hash, the PNG magic and the dimensions (from the header,
  before decoding), decodes the image and **re-encodes** it, so the stored file has no ancillary chunks and
  no trailing data. The re-encoded file must still fit in 64 KB. Result: `201` and
  `{"key", "created": true, "request_id"}` for a new icon, `200` with `"created": false` when the key exists
  already (idempotent; the body is still validated). Errors: `401`/`429`, `413` (over 64 KB, also for chunked
  bodies), `422` with `details` field `key` (bad format or hash mismatch) or `body` (not a PNG, wrong size,
  corrupt), `500`.
- `GET`: `200`, `Content-Type: image/png`, `Content-Length`, `Cache-Control: private, max-age=31536000,
  immutable` (the bytes behind a key never change). The bytes are the server's re-encoded PNG, so their hash
  is not the key. `404 not_found` when no icon has that key. `HEAD` is the same without a body (the app uses
  it to ask whether the server has an icon).
- Storage: table `icons` (migration 004), the PNG as a blob in the SQLite file, so backups include it.
- Cleanup: the nightly cleanup deletes icons that no tracker with `deleted = 0` references and that are older
  than 24 hours (the app uploads right after the sync that carried the tracker). An icon removed too early is
  uploaded again by the next sync that finds it missing.

## `GET /trackky-ca.crt` (served by Caddy, not by the Go server)

Caddy's local root CA certificate, for the app to pin. It is not part of the sync API and the Go
server never sees it: `deploy/Caddyfile` serves exactly this one path from a read-only view of Caddy's
data volume (`/data/caddy/pki/authorities/local/root.crt`). Nothing else of that volume is reachable;
`/trackky-ca.crt/...` is a 404.

- No authentication, no token. The certificate is public; the app trusts it only after its SHA-256
  fingerprint was confirmed against `mise run pi:ca` (or, for QR setup, against the fingerprint in
  the QR code).
- `200`, `Content-Type: application/x-pem-file`, one PEM `CERTIFICATE` (about 0.6 KB). Clients must
  refuse more than 16 KB.
- The app requests it over the same HTTPS connection it is about to pin, with the certificate check
  skipped for that one request, and then checks that the root signs the chain the server presented in
  that handshake. A `404` (or any non-200, or a body that is not a certificate) means a server from before
  this endpoint existed: the app falls back to pinning the last certificate of the chain, which rotates.

## Setup link (`trackky://setup`, made by `trk`, read by the app)

Not an HTTP endpoint: the QR code and `android setup` carry this link to the phone.

```
trackky://setup?v=1&url=<urlencoded https://host[:port]>&token=<64 hex>&ca=<64 hex>[&remote=<urlencoded host[:port]>]
```

- `v` is `1`. `url`, `token` and `ca` are required; no field repeats and no other field is allowed.
- `remote` is optional: the second (Tailscale) address of the same server, as a bare `host[:port]` with the same
  validation as the host in `url`: no scheme, path, query or userinfo, port 1-65535 (an IPv6 literal in brackets).
  It means `https://<remote>`; there is no plain-http remote, and a link whose `url` is http cannot carry one.
  The same `token` and the same root (`ca`) apply to both addresses.
- Sync tries the address that worked last on the current network first, then the other. Only a failure to
  connect (refused, unreachable, connect timeout) moves on; any HTTP response and any TLS failure is final.
- Links without `remote` are valid, and applying one clears a saved remote address.

## Errors

Every error response has this shape (fixtures `contract/error_*.json`):

```json
{
  "error": "request failed validation",
  "code": "validation_failed",
  "request_id": "7d6c5b4a-3f2e-4d1c-8b0a-998877665544",
  "details": [
    { "field": "events[0].source", "message": "must be one of app, widget, tile, notification" }
  ]
}
```

- `code` is stable and is what the app should branch on. `error` is a human-readable
  message for logs and may change. `details` is present only for 422 (max 50 entries;
  `field` is a path like `events[3].timestamp_utc`).
- Error messages never echo request content or secrets.

| HTTP | `code` | When | App should |
|---|---|---|---|
| 400 | `bad_request` | Body is not valid JSON for this endpoint, wrong field types, trailing data | Treat as a bug; do not retry unchanged |
| 401 | `unauthorized` | Missing/invalid `Authorization: Bearer` token | Ask the user to check the token |
| 404 | `not_found` | Unknown path, or an icon that does not exist | - |
| 405 | `method_not_allowed` | Wrong HTTP method (see `Allow`) | - |
| 413 | `payload_too_large` | Body over 1 MiB (1048576 bytes); for an icon upload over 64 KB | Send fewer events per request |
| 422 | `validation_failed` | Field-level problems (see `details`); also an event whose `tracker_id` is unknown | Treat as a bug; fix the data |
| 429 | `rate_limited` | The client IP caused 5 auth failures within a minute; blocked for the rest of that minute (even with the right token). `Retry-After` gives the seconds. | Back off |
| 500 | `internal` | Unexpected server error (also panics, database failure) | Retry later with backoff; include `request_id` when reporting |
| 503 | - | Only `GET /api/health` when the database is down (body is the health document) | - |

Network-level failures (offline, connection refused, TLS errors) never reach the server and
are handled by the app.

## Server-side views (for Grafana)

Created by migration 002 (recreated by 003 to exclude deleted trackers and their events, by 005 when `events` was rebuilt for the `notification` source, and by 006 for the cost columns) in the SQLite file; a local "day" is 00:00-24:00 in the **event's
own** `utc_offset_minutes`, so DST changes and travel are handled per event.

| View | Columns |
|---|---|
| `events_local` | `id, tracker_id, tracker (name), timestamp_utc, utc_offset_minutes, source, device_id, cost_micros, currency, epoch_s, local_datetime ('YYYY-MM-DD HH:MM:SS'), date ('YYYY-MM-DD'), hour (0-23), weekday (0=Sunday..6)`; non-deleted events of non-deleted trackers only |
| `daily_counts` | `tracker_id, tracker, date, count` |
| `last_event_per_day` | `tracker_id, tracker, date, local_time ('HH:MM:SS')` |
| `daily_cost` | `tracker_id, tracker, date, currency, cost_micros (sum), count`; one row per tracker, local date and currency, only events that have a cost (`count` = how many). Divide `cost_micros` by 1,000,000 for the currency unit. |
| `tracker_fields` | `tracker_id, tracker, field_id, field, kind, value_text, value_num, position`; one row per field of each non-deleted tracker. `value_text` is the exact string, `value_num` the decimal as REAL (display only; NULL for text and for an empty value), `position` the 0-based order |

## Limits and operational limits

- Body 1 MiB; 5000 events and 500 trackers per request; `changes` page size 5000 per kind.
- Server timeouts: read header 5 s, read 15 s, write 30 s, idle 60 s.
- Auth-failure limiter: 5 failures per IP per minute (fixed window). Behind a reverse proxy
  set `TRUST_PROXY=true` so the last `X-Forwarded-For` entry is used as the client IP.
