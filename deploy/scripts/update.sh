#!/usr/bin/env bash
# Update the stack on the Pi, run from the repo checkout (by hand or via scripts/pi.sh update):
# refuse on a dirty tree, git pull --ff-only, rebuild and start, wait until the server is
# healthy and Caddy serves /api/health, print status. On failure: last 50 log lines of the
# failing services and exit 1. Never prints .env contents.
#   UPDATE_WAIT_SECONDS  how long to wait for healthy (default 120)
set -euo pipefail

# shellcheck source=deploy/scripts/_common.sh
. "$(dirname "${BASH_SOURCE[0]}")/_common.sh"

usage() { echo "usage: $0 [--help]   (run on the Pi, from the repo checkout)"; }
case "${1:-}" in
  -h|--help) usage; exit 0 ;;
  '') ;;
  *) usage >&2; exit 2 ;;
esac

WAIT="${UPDATE_WAIT_SECONDS:-120}"
case "$WAIT" in ''|*[!0-9]*) echo "update: UPDATE_WAIT_SECONDS must be an integer" >&2; exit 2 ;; esac

REPO="$(cd "$DEPLOY_DIR/.." && pwd)"
cd "$REPO"

if [ -n "$(git status --porcelain)" ]; then
  echo "update: the working tree is dirty; commit or stash first:" >&2
  git status --short >&2
  exit 1
fi

log "git pull --ff-only"
git pull --ff-only || { echo "update: git pull --ff-only failed (diverged or offline?)" >&2; exit 1; }

VERSION="$(git describe --tags --always --dirty 2>/dev/null || echo dev)"
COMMIT="$(git rev-parse --short HEAD)"
export VERSION COMMIT
log "building version=$VERSION commit=$COMMIT"
dc up -d --build --remove-orphans || { echo "update: docker compose up failed" >&2; dc ps -a || true; exit 1; }

diagnose() {
  echo "update: FAILED: $1" >&2
  dc ps -a >&2 || true
  local svc
  for svc in caddy-init trackky-server caddy grafana; do
    echo "--- last 50 log lines: $svc ---" >&2
    dc logs --no-color --tail 50 "$svc" >&2 || true
  done
  exit 1
}

health_json=""
deadline=$((SECONDS + WAIT))
healthy=0
while [ "$SECONDS" -lt "$deadline" ]; do
  cid="$(dc ps -q trackky-server 2>/dev/null || true)"
  st=""
  [ -n "$cid" ] && st="$(docker inspect -f '{{.State.Health.Status}}' "$cid" 2>/dev/null || true)"
  if [ "$st" = healthy ]; then healthy=1; break; fi
  sleep 2
done
[ "$healthy" -eq 1 ] || diagnose "trackky-server did not become healthy within ${WAIT}s"

# Caddy serves it locally on its published HTTPS port (self-signed internal CA, so -k).
port="${HTTPS_PORT:-}"
if [ -z "$port" ]; then
  port="$(dc port caddy 8443 2>/dev/null | sed 's/.*://' || true)"
fi
port="${port:-443}"
served=0
deadline=$((SECONDS + 30)) # Caddy needs a moment after the server is healthy
while [ "$SECONDS" -lt "$deadline" ]; do
  if health_json="$(curl -skf --max-time 3 "https://127.0.0.1:$port/api/health" 2>/dev/null)"; then served=1; break; fi
  sleep 2
done
[ "$served" -eq 1 ] || diagnose "Caddy is not serving https://127.0.0.1:$port/api/health"

dc ps
echo "$health_json"
log "update ok: $COMMIT"
