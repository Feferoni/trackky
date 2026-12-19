-- Views for Grafana and ad-hoc queries. A local "day" runs from 00:00 to 24:00 in the
-- event's own UTC offset (utc_offset_minutes), so DST changes and travel are handled per
-- event. Deleted events are excluded.
--
--   local_datetime  'YYYY-MM-DD HH:MM:SS' (UTC timestamp shifted by the event's offset)
--   date            'YYYY-MM-DD' local date
--   hour            0..23 local hour
--   weekday         0..6 local weekday, 0 = Sunday (SQLite %w)
--   epoch_s         true UTC instant as Unix seconds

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
    WHERE e.deleted = 0
);

CREATE VIEW daily_counts AS
SELECT tracker_id, tracker, date, COUNT(*) AS count
FROM events_local
GROUP BY tracker_id, date;

CREATE VIEW last_event_per_day AS
SELECT tracker_id, tracker, date, MAX(substr(local_datetime, 12, 8)) AS local_time
FROM events_local
GROUP BY tracker_id, date;
