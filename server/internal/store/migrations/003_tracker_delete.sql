-- Tracker tombstones. A deleted tracker is final (see backlog/docs/api.md); its events are tombstoned
-- with it. Rows older than TOMBSTONE_RETENTION_DAYS are purged by the nightly cleanup, which
-- finds them through (deleted, updated_at).

ALTER TABLE trackers ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0 CHECK (deleted IN (0, 1));
CREATE INDEX idx_trackers_deleted_updated ON trackers (deleted, updated_at);
CREATE INDEX idx_events_deleted_updated ON events (deleted, updated_at);

-- Views: deleted trackers and their events never show up.
DROP VIEW last_event_per_day;
DROP VIEW daily_counts;
DROP VIEW events_local;

CREATE VIEW events_local AS
SELECT id, tracker_id, tracker, timestamp_utc, utc_offset_minutes, source, device_id,
       epoch_s,
       local_datetime,
       substr(local_datetime, 1, 10)                    AS date,
       CAST(substr(local_datetime, 12, 2) AS INTEGER)   AS hour,
       CAST(strftime('%w', local_datetime) AS INTEGER)  AS weekday
FROM (
    SELECT e.id, e.tracker_id, t.name AS tracker, e.timestamp_utc, e.utc_offset_minutes,
           e.source, e.device_id,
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
