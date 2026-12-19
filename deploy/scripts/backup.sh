#!/usr/bin/env bash
# Consistent online backup of the trackky database, run from the repo checkout on the Pi
# (by the systemd timer or by hand). The server binary does the copy (SQLite VACUUM INTO,
# safe while the server runs in WAL mode) into the `backups` volume; copies older than the
# newest BACKUP_KEEP (default 14) are pruned. Exit status is non-zero on any failure.
set -euo pipefail

# shellcheck source=deploy/scripts/_common.sh
. "$(dirname "${BASH_SOURCE[0]}")/_common.sh"

KEEP="${BACKUP_KEEP:-14}"
case "$KEEP" in ''|*[!0-9]*|0) echo "backup: BACKUP_KEEP must be a positive integer" >&2; exit 2 ;; esac
NAME="trackky-$(date -u +%Y%m%dT%H%M%SZ).db"

fail() { log "backup FAILED: $*" >&2; exit 1; }

log "backup starting: $NAME"
dc exec -T trackky-server /trackky-server -backup "/backups/$NAME" || fail "server -backup returned an error (is trackky-server running?)"

# Check the copy: non-empty and a SQLite file. Then prune (keep the newest $KEEP).
tools "
set -eu
f=/backups/$NAME
[ -s \"\$f\" ] || { echo 'backup file missing or empty' >&2; exit 1; }
[ \"\$(head -c 15 \"\$f\")\" = 'SQLite format 3' ] || { echo 'backup is not a SQLite file' >&2; exit 1; }
ls -1 /backups/trackky-*.db | sort | awk -v k=$KEEP '{a[NR]=\$0} END {for (i = 1; i <= NR - k; i++) print a[i]}' | while read -r old; do
  echo \"pruned \$old\"; rm -f -- \"\$old\"
done
echo \"kept \$(ls -1 /backups/trackky-*.db | wc -l) backup(s), newest \$f (\$(wc -c < \"\$f\") bytes)\"
" || fail "verification or pruning failed"
log "backup ok: $NAME"
