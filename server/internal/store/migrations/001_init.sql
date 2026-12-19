-- Tables. All timestamps are TEXT in the fixed format YYYY-MM-DDTHH:MM:SS.mmmZ (UTC).

CREATE TABLE server_state (
    id  INTEGER PRIMARY KEY CHECK (id = 1),
    seq INTEGER NOT NULL
);
INSERT INTO server_state (id, seq) VALUES (1, 0);

CREATE TABLE trackers (
    id         TEXT PRIMARY KEY CHECK (length(id) = 36),
    name       TEXT NOT NULL CHECK (length(name) > 0),
    icon       TEXT NOT NULL,
    color      TEXT NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 0,
    archived   INTEGER NOT NULL DEFAULT 0 CHECK (archived IN (0, 1)),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    device_id  TEXT NOT NULL,
    server_seq INTEGER NOT NULL
);
CREATE INDEX idx_trackers_server_seq ON trackers (server_seq);

CREATE TABLE events (
    id                 TEXT PRIMARY KEY CHECK (length(id) = 36),
    tracker_id         TEXT NOT NULL REFERENCES trackers (id),
    timestamp_utc      TEXT NOT NULL,
    utc_offset_minutes INTEGER NOT NULL CHECK (utc_offset_minutes BETWEEN -840 AND 840),
    source             TEXT NOT NULL CHECK (source IN ('app', 'widget', 'tile')),
    deleted            INTEGER NOT NULL DEFAULT 0 CHECK (deleted IN (0, 1)),
    created_at         TEXT NOT NULL,
    updated_at         TEXT NOT NULL,
    device_id          TEXT NOT NULL,
    server_seq         INTEGER NOT NULL
);
CREATE INDEX idx_events_server_seq ON events (server_seq);
CREATE INDEX idx_events_tracker_time ON events (tracker_id, timestamp_utc);

CREATE TABLE sync_log (
    id             INTEGER PRIMARY KEY AUTOINCREMENT,
    received_at    TEXT NOT NULL,
    request_id     TEXT NOT NULL,
    device_id      TEXT,
    client_version TEXT NOT NULL,
    trackers_in    INTEGER NOT NULL DEFAULT 0,
    events_in      INTEGER NOT NULL DEFAULT 0,
    inserted       INTEGER NOT NULL DEFAULT 0,
    updated        INTEGER NOT NULL DEFAULT 0,
    result         TEXT NOT NULL CHECK (result IN ('ok', 'error')),
    error_code     TEXT,
    duration_ms    INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX idx_sync_log_received_at ON sync_log (received_at);
CREATE INDEX idx_sync_log_request_id ON sync_log (request_id);
