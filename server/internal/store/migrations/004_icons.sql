-- Uploaded tracker icons (task 028). Content-addressed: the key is `custom_` plus the first 32 hex
-- characters of the SHA-256 of the uploaded PNG, so an upload is idempotent. The stored blob is the
-- server's re-encoded 192x192 PNG, never the uploaded bytes. Rows no live tracker references are
-- removed by the nightly cleanup once they are older than a day.

CREATE TABLE icons (
    key        TEXT PRIMARY KEY CHECK (length(key) = 39 AND key GLOB 'custom_*' AND substr(key, 8) NOT GLOB '*[^0-9a-f]*'),
    png        BLOB NOT NULL CHECK (length(png) BETWEEN 1 AND 65536),
    created_at TEXT NOT NULL
) WITHOUT ROWID;

CREATE INDEX idx_trackers_icon ON trackers (icon) WHERE deleted = 0;
