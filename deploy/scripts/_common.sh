#!/usr/bin/env bash
# Shared by backup.sh and restore.sh (sourced, not run).
# Overrides, mostly for tests:
#   TRACKKY_ENV_FILE  env file passed to compose (default: compose reads deploy/.env itself)
#   TRACKKY_PROJECT   compose project name (default: "trackky", from the compose file)

DEPLOY_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
COMPOSE_FILE="$DEPLOY_DIR/docker-compose.yml"

dc() {
  local args=()
  [ -n "${TRACKKY_PROJECT:-}" ] && args+=(-p "$TRACKKY_PROJECT")
  [ -n "${TRACKKY_ENV_FILE:-}" ] && args+=(--env-file "$TRACKKY_ENV_FILE")
  docker compose "${args[@]}" -f "$COMPOSE_FILE" "$@"
}

# tools SCRIPT [docker run args before SCRIPT via TOOLS_ARGS]: run a shell snippet in the
# one-shot "tools" service (data at /data, backups at /backups).
tools() {
  # shellcheck disable=SC2086 # TOOLS_ARGS is intentionally word-split
  dc run --rm --no-deps -T ${TOOLS_ARGS:-} tools "$1"
}

log() { printf '%s %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*"; }
