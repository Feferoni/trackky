-- Event source `notification` (the lock-screen buttons, task 041). SQLite cannot change a CHECK in
-- place, so events is rebuilt with the wider source list. Same column order, same rows, and every
-- index comes back; the views that read events are dropped first and recreated as in 003.

DROP VIEW last_event_per_day;
DROP VIEW daily_counts;
DROP VIEW events_local;

CREATE TABLE events_new (
    id                 TEXT PRIMARY KEY CHECK (length(id) = 36),
    tracker_id         TEXT NOT NULL REFERENCES trackers (id),
    timestamp_utc      TEXT NOT NULL,
    utc_offset_minutes INTEGER NOT NULL CHECK (utc_offset_minutes BETWEEN -840 AND 840),
    source             TEXT NOT NULL CHECK (source IN ('app', 'widget', 'tile', 'notification')),
    deleted            INTEGER NOT NULL DEFAULT 0 CHECK (deleted IN (0, 1)),
    created_at         TEXT NOT NULL,
    updated_at         TEXT NOT NULL,
    device_id          TEXT NOT NULL,
    server_seq         INTEGER NOT NULL
);

INSERT INTO events_new (id, tracker_id, timestamp_utc, utc_offset_minutes, source, deleted,
                        created_at, updated_at, device_id, server_seq)
SELECT id, tracker_id, timestamp_utc, utc_offset_minutes, source, deleted,
       created_at, updated_at, device_id, server_seq
FROM events;

DROP TABLE events;
ALTER TABLE events_new RENAME TO events;

CREATE INDEX idx_events_server_seq ON events (server_seq);
CREATE INDEX idx_events_tracker_time ON events (tracker_id, timestamp_utc);
CREATE INDEX idx_events_deleted_updated ON events (deleted, updated_at);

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
