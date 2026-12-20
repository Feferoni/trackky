-- Tracker fields and per-tap cost (task 043).
--   trackers.fields        JSON array of {id, name, kind, value}; '[]' when none.
--   trackers.cost_formula  JSON {"items": [...]} or NULL (no cost).
--   events.cost_micros     what the tap cost when logged, in 1/1,000,000 of the currency unit; NULL = no cost.
--   events.currency        ISO 4217 code of cost_micros; NULL when cost_micros is NULL.
-- Old rows keep NULL cost. The views that read events are dropped first and recreated as in 005,
-- with the two new columns on events_local.

DROP VIEW last_event_per_day;
DROP VIEW daily_counts;
DROP VIEW events_local;

ALTER TABLE trackers ADD COLUMN fields TEXT NOT NULL DEFAULT '[]' CHECK (json_valid(fields));
ALTER TABLE trackers ADD COLUMN cost_formula TEXT CHECK (cost_formula IS NULL OR json_valid(cost_formula));
ALTER TABLE events ADD COLUMN cost_micros INTEGER CHECK (cost_micros IS NULL OR cost_micros BETWEEN 0 AND 1000000000000);
ALTER TABLE events ADD COLUMN currency TEXT CHECK (currency IS NULL OR (length(currency) = 3 AND currency NOT GLOB '*[^A-Z]*'));

CREATE VIEW events_local AS
SELECT id, tracker_id, tracker, timestamp_utc, utc_offset_minutes, source, device_id,
       cost_micros, currency,
       epoch_s,
       local_datetime,
       substr(local_datetime, 1, 10)                    AS date,
       CAST(substr(local_datetime, 12, 2) AS INTEGER)   AS hour,
       CAST(strftime('%w', local_datetime) AS INTEGER)  AS weekday
FROM (
    SELECT e.id, e.tracker_id, t.name AS tracker, e.timestamp_utc, e.utc_offset_minutes,
           e.source, e.device_id, e.cost_micros, e.currency,
           CAST(strftime('%s', substr(e.timestamp_utc, 1, 19)) AS INTEGER) AS epoch_s,
           datetime(substr(e.timestamp_utc, 1, 19),
                    printf('%+d minutes', e.utc_offset_minutes)) AS local_datetime
    FROM events e
    JOIN trackers t ON t.id = e.tracker_id
    WHERE e.deleted = 0 AND t.deleted = 0
);

CREATE VIEW daily_counts AS
SELECT tracker_id, tracker, date, COUNT(*) AS count
FROM events_local
GROUP BY tracker_id, date;

CREATE VIEW last_event_per_day AS
SELECT tracker_id, tracker, date, MAX(substr(local_datetime, 12, 8)) AS local_time
FROM events_local
GROUP BY tracker_id, date;

-- Cost per local day and currency; only events that carry a cost (count = how many of them).
CREATE VIEW daily_cost AS
SELECT tracker_id, tracker, date, currency,
       SUM(cost_micros) AS cost_micros,
       COUNT(*)         AS count
FROM events_local
WHERE cost_micros IS NOT NULL
GROUP BY tracker_id, date, currency;

-- One row per field of each non-deleted tracker. value_text is the exact string; value_num is the
-- decimal as REAL (for display only), NULL for text and for an empty value.
CREATE VIEW tracker_fields AS
SELECT tracker_id, tracker, field_id, field, kind, value_text,
       CASE WHEN kind IN ('money', 'number') AND value_text <> '' THEN CAST(value_text AS REAL) END AS value_num,
       position
FROM (
    SELECT t.id AS tracker_id, t.name AS tracker,
           json_extract(f.value, '$.id')    AS field_id,
           json_extract(f.value, '$.name')  AS field,
           json_extract(f.value, '$.kind')  AS kind,
           json_extract(f.value, '$.value') AS value_text,
           CAST(f.key AS INTEGER)           AS position
    FROM trackers t, json_each(t.fields) f
    WHERE t.deleted = 0
);
