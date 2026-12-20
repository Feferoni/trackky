#!/usr/bin/env bash
# End-to-end test of `trk backup` and `trk restore` against a throwaway compose
# project (unique project name, volumes, image tags, high ports on 127.0.0.1, env file in
# mktemp). seed -> backup -> delete DB -> restore -> row counts equal. Only ever removes what
# it created. Needs docker, curl, openssl.
#   BACKUP_HTTPS_PORT / BACKUP_HTTP_PORT override the published host ports.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
COMPOSE_FILE="$ROOT/deploy/docker-compose.yml"
BUILD_FILE="$ROOT/deploy/docker-compose.build.yml"
BACKUP_SH=""   # wrappers around `trk backup` / `trk restore`, created below
RESTORE_SH=""
PROJECT="trackky-bk-$$"
TAG="bk-$$"
IMAGE="trackky-server:$TAG"
GRAFANA_IMAGE="trackky-grafana:$TAG"
TMP="$(mktemp -d)"
ENV_FILE="$TMP/test.env"
FAILURES=0
STARTED=0

pass() { echo "PASS: $1"; }
fail() { echo "FAIL: $1"; FAILURES=$((FAILURES + 1)); }

dc() { docker compose -p "$PROJECT" --env-file "$ENV_FILE" -f "$COMPOSE_FILE" -f "$BUILD_FILE" "$@"; }

cleanup() {
  local rc=$?
  if [ "$STARTED" -eq 1 ]; then dc --profile tools down -v --remove-orphans >/dev/null 2>&1 || true; fi
  docker image rm "$IMAGE" "$GRAFANA_IMAGE" >/dev/null 2>&1 || true
  rm -rf "$TMP"
  if [ "$rc" -ne 0 ] && [ "$FAILURES" -eq 0 ]; then echo "FAIL: test-backup aborted (exit $rc)"; fi
}
trap cleanup EXIT

for tool in docker curl openssl; do
  command -v "$tool" >/dev/null 2>&1 || { echo "FAIL: $tool is required"; exit 1; }
done

free_port() { local p="$1"; while (exec 3<>"/dev/tcp/127.0.0.1/$p") 2>/dev/null; do p=$((p + 1)); done; echo "$p"; }
HTTPS_PORT="$(free_port "${BACKUP_HTTPS_PORT:-19443}")"
HTTP_PORT="$(free_port "${BACKUP_HTTP_PORT:-19080}")"
TOKEN="$(openssl rand -hex 32)"
(umask 077; cat > "$ENV_FILE" <<EOT
TRACKKY_HOST=127.0.0.1
API_TOKEN=$TOKEN
GRAFANA_ADMIN_PASSWORD=$(openssl rand -hex 16)
VERSION=test-backup
COMMIT=test-backup
HTTPS_PORT=$HTTPS_PORT
HTTP_PORT=$HTTP_PORT
BIND_ADDR=127.0.0.1
TRACKKY_HTTPS_SUFFIX=:$HTTPS_PORT
TRACKKY_TAG=$TAG
EOT
)
BASE="https://127.0.0.1:$HTTPS_PORT"
# backup and restore are `trk` subcommands (tools/trk); build it once and point it at this throwaway project.
(cd "$ROOT/tools/trk" && go build -o "$TMP/trk" .) || { echo "FAIL: cannot build tools/trk"; exit 1; }
BACKUP_SH="$TMP/backup.sh"
RESTORE_SH="$TMP/restore.sh"
printf '#!/bin/sh\nexec "%s" backup --dir "%s" --env-file "%s" --project "%s" "$@"\n' "$TMP/trk" "$ROOT" "$ENV_FILE" "$PROJECT" > "$BACKUP_SH"
printf '#!/bin/sh\nexec "%s" restore --dir "%s" --env-file "%s" --project "%s" "$@"\n' "$TMP/trk" "$ROOT" "$ENV_FILE" "$PROJECT" > "$RESTORE_SH"
chmod +x "$BACKUP_SH" "$RESTORE_SH"
echo "test-backup: project=$PROJECT https=$HTTPS_PORT"

if dc up -d --build >"$TMP/up.log" 2>&1; then STARTED=1; pass "stack starts"
else STARTED=1; cat "$TMP/up.log"; fail "stack starts"; exit 1; fi

wait_health() { # wait for /api/health 200 through Caddy (max 90 s)
  local i
  for i in $(seq 1 90); do
    [ "$(curl -sk -o /dev/null -w '%{http_code}' --max-time 3 "$BASE/api/health" 2>/dev/null || true)" = 200 ] && return 0
    sleep 1
  done
  return 1
}
# counts -> "trackers events sync_log"; empty when the server does not answer.
counts() {
  curl -sk --max-time 5 "$BASE/api/health" 2>/dev/null |
    sed -n 's/.*"counts":{"trackers":\([0-9]*\),"events":\([0-9]*\),"sync_log":\([0-9]*\)}.*/\1 \2 \3/p'
}
sync_post() { # sync_post file
  curl -sk -o "$TMP/sync.out" -w '%{http_code}' -X POST -H 'Content-Type: application/json' \
    -H "Authorization: Bearer $TOKEN" -H "X-Request-ID: $(cat /proc/sys/kernel/random/uuid)" \
    -H 'X-Client-Version: test-backup' --data-binary "@$1" "$BASE/api/sync"
}
tools() { dc run --rm --no-deps -T tools "$1"; }

wait_health && pass "server reachable through Caddy" || { fail "server reachable through Caddy"; dc logs trackky-server | tail -20; exit 1; }

# The command docs/pi-setup.md gives for Caddy's root CA fingerprint must work.
fp="$(dc exec -T caddy cat /data/caddy/pki/authorities/local/root.crt 2>/dev/null | openssl x509 -noout -fingerprint -sha256 2>/dev/null || true)"
case "$fp" in sha256\ Fingerprint=??:??:*|SHA256\ Fingerprint=??:??:*) pass "Caddy root CA fingerprint readable" ;; *) fail "Caddy root CA fingerprint readable (got '$fp')" ;; esac

# --- Seed: the contract fixture, plus a second tracker with 60 events from a second device.
[ "$(sync_post "$ROOT/contract/sync_request.json")" = 200 ] && pass "seed: contract fixture synced" || fail "seed: contract fixture synced"
{
  printf '{"device_id":"7d1c4a2e-9b3f-4c5d-8e6a-1f2b3c4d5e6f","trackers":[{"id":"b2e4d6f8-1a3c-4e5b-9d7f-0a1b2c3d4e5f","name":"Coffee","icon":"coffee","color":"#6D4C41","sort_order":1,"archived":false,"created_at":"2026-12-01T08:00:00.000Z","updated_at":"2026-12-01T08:00:00.000Z"}],"events":['
  for i in $(seq 1 60); do
    [ "$i" -gt 1 ] && printf ','
    printf '{"id":"e0000002-0000-4000-8000-%012d","tracker_id":"b2e4d6f8-1a3c-4e5b-9d7f-0a1b2c3d4e5f","timestamp_utc":"2026-12-10T%02d:%02d:00.000Z","utc_offset_minutes":60,"source":"app","deleted":false,"created_at":"2026-12-10T12:00:00.000Z","updated_at":"2026-12-10T12:00:00.000Z"}' \
      "$i" "$((i / 60 + 6))" "$((i % 60))"
  done
  printf '],"since":""}'
} > "$TMP/seed2.json"
[ "$(sync_post "$TMP/seed2.json")" = 200 ] && pass "seed: 60 more events synced" || { fail "seed: 60 more events synced"; cat "$TMP/sync.out"; }
BEFORE="$(counts)"
[ "$BEFORE" = "2 62 2" ] && pass "seeded counts (trackers events sync_log): $BEFORE" || fail "seeded counts: got '$BEFORE', want '2 62 2'"

# --- backup.sh: creates a copy, prunes to BACKUP_KEEP, logs a timestamp.
tools "touch /backups/trackky-20200101T000000Z.db /backups/trackky-20200102T000000Z.db /backups/trackky-20200103T000000Z.db"
if BACKUP_KEEP=2 "$BACKUP_SH" >"$TMP/backup.log" 2>&1; then pass "backup.sh succeeds"; else fail "backup.sh succeeds"; cat "$TMP/backup.log"; fi
grep -Eq '^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:]+Z backup ok: trackky-[0-9TZ]+\.db$' "$TMP/backup.log" && pass "backup.sh logs a timestamped result" || { fail "backup.sh logs a timestamped result"; cat "$TMP/backup.log"; }
LIST="$(tools 'ls -1 /backups' | tr -d '\r')"
[ "$(echo "$LIST" | wc -l)" = 2 ] && pass "pruned to the newest 2 copies" || fail "pruned to the newest 2 copies (got: $LIST)"
grep -q '20200101\|20200102' <<<"$LIST" && fail "oldest copies were removed" || pass "oldest copies were removed"
NAME="$(echo "$LIST" | grep -v 20200103)"
case "$NAME" in trackky-2*Z.db) pass "new backup present: $NAME" ;; *) fail "new backup present (got '$NAME')" ;; esac
[ "$(counts)" = "$BEFORE" ] && pass "server unaffected by the backup" || fail "server unaffected by the backup"

# backup.sh fails (non-zero) when the server is not running.
dc stop trackky-server >/dev/null 2>&1
if "$BACKUP_SH" >"$TMP/backup-fail.log" 2>&1; then fail "backup.sh fails when the server is down"; else grep -q 'backup FAILED' "$TMP/backup-fail.log" && pass "backup.sh fails when the server is down" || fail "backup.sh fails when the server is down (no FAILED log)"; fi
dc start trackky-server >/dev/null 2>&1; wait_health || fail "server restarted"

# A bad BACKUP_KEEP is rejected before anything runs.
BACKUP_KEEP=0 "$BACKUP_SH" >/dev/null 2>&1 && fail "backup.sh rejects BACKUP_KEEP=0" || pass "backup.sh rejects BACKUP_KEEP=0"

# --- Restore failure paths leave the live DB alone.
"$RESTORE_SH" --yes trackky-does-not-exist.db >"$TMP/r1.log" 2>&1 && fail "restore.sh rejects a missing backup" || pass "restore.sh rejects a missing backup"
echo "not a database" > "$TMP/junk.db"
"$RESTORE_SH" --yes "$TMP/junk.db" >"$TMP/r2.log" 2>&1 && fail "restore.sh rejects a non-SQLite file" || pass "restore.sh rejects a non-SQLite file"
"$RESTORE_SH" >/dev/null 2>&1 && fail "restore.sh requires a backup argument" || pass "restore.sh requires a backup argument"
echo no | "$RESTORE_SH" "$NAME" >"$TMP/r3.log" 2>&1 && fail "restore.sh aborts unless confirmed" || pass "restore.sh aborts unless confirmed"
[ "$(counts)" = "$BEFORE" ] && pass "failed restores left the live data untouched" || fail "failed restores left the live data untouched"

# --- Delete the DB, then restore from the backups volume.
delete_db() {
  dc stop trackky-server >/dev/null 2>&1
  tools "rm -f /data/trackky.db /data/trackky.db-wal /data/trackky.db-shm"
  dc start trackky-server >/dev/null 2>&1
  wait_health
}
delete_db || fail "server restarted after deleting the DB"
[ "$(counts)" = "0 0 0" ] && pass "DB deleted: server came up empty" || fail "DB deleted: server came up empty (got '$(counts)')"
if "$RESTORE_SH" --yes "$NAME" >"$TMP/restore.log" 2>&1; then pass "restore.sh (backup from the volume) succeeds"; else fail "restore.sh (backup from the volume) succeeds"; cat "$TMP/restore.log"; fi
grep -q 'restore ok' "$TMP/restore.log" && pass "restore.sh logs a result" || fail "restore.sh logs a result"
AFTER="$(counts)"
[ "$AFTER" = "$BEFORE" ] && pass "row counts equal after restore: $AFTER" || fail "row counts equal after restore (before '$BEFORE', after '$AFTER')"
grep -q '"db_ok":true' <<<"$(curl -sk "$BASE/api/health")" && pass "restored database is healthy" || fail "restored database is healthy"

# --- Same again, restoring from a file on the host (e.g. copied off the Pi).
dc cp "trackky-server:/backups/$NAME" "$TMP/host-copy.db" >/dev/null 2>&1 && pass "backup copied out of the volume" || fail "backup copied out of the volume"
delete_db || fail "server restarted after deleting the DB (2)"
[ "$(counts)" = "0 0 0" ] && pass "DB deleted again" || fail "DB deleted again"
if "$RESTORE_SH" --yes "$TMP/host-copy.db" >"$TMP/restore2.log" 2>&1; then pass "restore.sh (host file) succeeds"; else fail "restore.sh (host file) succeeds"; cat "$TMP/restore2.log"; fi
AFTER="$(counts)"
[ "$AFTER" = "$BEFORE" ] && pass "row counts equal after host-file restore: $AFTER" || fail "row counts equal after host-file restore (before '$BEFORE', after '$AFTER')"

# Sync still works on the restored DB (writable, not read-only).
[ "$(sync_post "$ROOT/contract/sync_request.json")" = 200 ] && pass "sync works after restore" || fail "sync works after restore"

if [ "$FAILURES" -gt 0 ]; then echo "test-backup: $FAILURES check(s) FAILED"; exit 1; fi
echo "test-backup: all checks passed"
