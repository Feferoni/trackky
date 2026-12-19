#!/usr/bin/env bash
# Restore the trackky database from a backup.
#   restore.sh [--yes] <backup>
# <backup> is a path to a .db file on this machine, or the name of a file in the backups
# volume (see `docker compose run --rm tools 'ls -l /backups'`). This REPLACES the live
# database: the server is stopped, the copy is put into the data volume, stale -wal/-shm
# files are removed, then the server is started and waited on until healthy.
set -euo pipefail

# shellcheck source=deploy/scripts/_common.sh
. "$(dirname "${BASH_SOURCE[0]}")/_common.sh"

YES=0
SRC=""
for arg in "$@"; do
  case "$arg" in
    --yes|-y) YES=1 ;;
    -*) echo "usage: $0 [--yes] <backup file>" >&2; exit 2 ;;
    *) [ -z "$SRC" ] || { echo "usage: $0 [--yes] <backup file>" >&2; exit 2; }; SRC="$arg" ;;
  esac
done
[ -n "$SRC" ] || { echo "usage: $0 [--yes] <backup file>" >&2; exit 2; }

fail() { log "restore FAILED: $*" >&2; exit 1; }

if [ -f "$SRC" ]; then
  HOST_FILE="$(cd "$(dirname "$SRC")" && pwd)/$(basename "$SRC")"
  TOOLS_ARGS="-v $HOST_FILE:/restore/backup.db:ro"
  FROM=/restore/backup.db
  DESC="$HOST_FILE"
else
  case "$SRC" in */*|*..*) fail "'$SRC' is neither a file nor a plain name in the backups volume" ;; esac
  TOOLS_ARGS=""
  FROM="/backups/$SRC"
  DESC="backups volume: $SRC"
fi
export TOOLS_ARGS

# Validate before touching anything.
tools "
[ -s '$FROM' ] || { echo 'backup not found or empty' >&2; exit 1; }
[ \"\$(head -c 15 '$FROM')\" = 'SQLite format 3' ] || { echo 'not a SQLite database' >&2; exit 1; }
" || fail "cannot use backup ($DESC)"

if [ "$YES" -ne 1 ]; then
  printf 'This replaces the live trackky database with %s.\nThe server is stopped meanwhile. Type "yes" to continue: ' "$DESC"
  read -r answer || answer=""
  [ "$answer" = yes ] || { echo "aborted"; exit 1; }
fi

log "restore: stopping trackky-server"
dc stop trackky-server >/dev/null
log "restore: copying $DESC into the data volume"
tools "
set -eu
cp '$FROM' /data/trackky.db.restoring
rm -f /data/trackky.db-wal /data/trackky.db-shm
mv /data/trackky.db.restoring /data/trackky.db
" || fail "copy failed (server left stopped; fix and run: docker compose start trackky-server)"

log "restore: starting trackky-server"
dc start trackky-server >/dev/null
for _ in $(seq 1 60); do
  if dc exec -T trackky-server /trackky-server -healthcheck >/dev/null 2>&1; then
    log "restore ok: server healthy with $DESC"
    exit 0
  fi
  sleep 1
done
fail "server did not become healthy within 60 s (see: docker compose logs trackky-server)"
