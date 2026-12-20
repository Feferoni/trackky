#!/usr/bin/env bash
# End-to-end smoke test of the docker-compose stack with a throwaway env file, project name,
# volumes and image tag. It only ever removes what it created. Needs docker, curl, openssl.
#   SMOKE_HTTPS_PORT / SMOKE_HTTP_PORT override the published host ports (bound to 127.0.0.1).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
COMPOSE_FILE="$ROOT/deploy/docker-compose.yml"
BUILD_FILE="$ROOT/deploy/docker-compose.build.yml"
PROJECT="trackky-smoke-$$"
TAG="smoke-$$"
IMAGE="trackky-server:$TAG"
GRAFANA_IMAGE="trackky-grafana:$TAG"
TMP="$(mktemp -d)"
ENV_FILE="$TMP/smoke.env"
FAILURES=0
STARTED=0

pass() { echo "PASS: $1"; }
fail() { echo "FAIL: $1"; FAILURES=$((FAILURES + 1)); }
check() { # check "description" command...
  local desc="$1"; shift
  if "$@" >/dev/null 2>&1; then pass "$desc"; else fail "$desc"; fi
}

free_port() { # first port >= $1 with nothing listening on 127.0.0.1
  local p="$1"
  while (exec 3<>"/dev/tcp/127.0.0.1/$p") 2>/dev/null; do p=$((p + 1)); done
  echo "$p"
}

dc() { docker compose -p "$PROJECT" --env-file "$ENV_FILE" -f "$COMPOSE_FILE" -f "$BUILD_FILE" "$@"; }

cleanup() {
  local rc=$?
  if [ "$STARTED" -eq 1 ]; then
    dc down -v --remove-orphans >/dev/null 2>&1 || true
  fi
  docker image rm "$IMAGE" "$GRAFANA_IMAGE" >/dev/null 2>&1 || true
  rm -rf "$TMP"
  if [ "$rc" -ne 0 ] && [ "$FAILURES" -eq 0 ]; then echo "FAIL: smoke script aborted (exit $rc)"; fi
}
trap cleanup EXIT

for tool in docker curl openssl; do
  command -v "$tool" >/dev/null 2>&1 || { echo "FAIL: $tool is required"; exit 1; }
done

HTTPS_PORT="$(free_port "${SMOKE_HTTPS_PORT:-18443}")"
HTTP_PORT="$(free_port "${SMOKE_HTTP_PORT:-18080}")"
TOKEN="$(openssl rand -hex 32)"
GPASS="$(openssl rand -hex 16)"
(umask 077; cat > "$ENV_FILE" <<EOT
TRACKKY_HOST=127.0.0.1
API_TOKEN=$TOKEN
GRAFANA_ADMIN_PASSWORD=$GPASS
LOG_LEVEL=debug
VERSION=smoke
COMMIT=smoke
HTTPS_PORT=$HTTPS_PORT
HTTP_PORT=$HTTP_PORT
BIND_ADDR=127.0.0.1
TRACKKY_HTTPS_SUFFIX=:$HTTPS_PORT
TRACKKY_TAG=$TAG
EOT
)
# Required variables: config must fail with a clear message when one is missing.
for var in GRAFANA_ADMIN_PASSWORD API_TOKEN TRACKKY_HOST; do
  grep -v "^$var=" "$ENV_FILE" > "$TMP/missing.env"
  out="$(docker compose -p "$PROJECT" --env-file "$TMP/missing.env" -f "$COMPOSE_FILE" -f "$BUILD_FILE" config -q 2>&1 || true)"
  case "$out" in *"set $var in .env"*) pass "config fails without $var" ;; *) fail "config fails without $var (got: $out)" ;; esac
  sed "s/^$var=.*/$var=/" "$ENV_FILE" > "$TMP/empty.env"
  out="$(docker compose -p "$PROJECT" --env-file "$TMP/empty.env" -f "$COMPOSE_FILE" -f "$BUILD_FILE" config -q 2>&1 || true)"
  case "$out" in *"set $var in .env"*) pass "config fails with empty $var" ;; *) fail "config fails with empty $var" ;; esac
done
check "config passes with all variables set" dc config -q
BASE="https://127.0.0.1:$HTTPS_PORT"
echo "smoke: project=$PROJECT https=$HTTPS_PORT http=$HTTP_PORT"

if dc up -d --build >"$TMP/up.log" 2>&1; then STARTED=1; pass "stack starts"
else STARTED=1; cat "$TMP/up.log"; fail "stack starts"; exit 1; fi

cid() { dc ps -q "$1"; }

# Wait until a URL answers with the wanted status (max ~90 s).
wait_status() { # url want [curl args...]
  local url="$1" want="$2"; shift 2
  local code
  for _ in $(seq 1 90); do
    code="$(curl -sk -o /dev/null -w '%{http_code}' --max-time 3 "$@" "$url" 2>/dev/null || true)"
    [ "$code" = "$want" ] && return 0
    sleep 1
  done
  return 1
}

wait_healthy() {
  local st
  for _ in $(seq 1 90); do
    st="$(docker inspect -f '{{.State.Health.Status}}' "$(cid trackky-server)" 2>/dev/null || true)"
    [ "$st" = healthy ] && return 0
    sleep 1
  done
  return 1
}

if wait_healthy; then pass "server container healthy (-healthcheck)"; else fail "server container healthy (-healthcheck)"; dc logs trackky-server | tail -20; fi

if wait_status "$BASE/api/health" 200; then pass "GET /api/health over HTTPS through Caddy"; else fail "GET /api/health over HTTPS through Caddy"; dc logs caddy | tail -20; fi

# Second `up` on the same volumes (an existing install): caddy-init must succeed again on the
# Caddy data dirs the first run created (0700, uid 10001) and Caddy must keep serving.
if dc up -d >"$TMP/up2.log" 2>&1; then pass "second up on existing volumes succeeds"
else fail "second up on existing volumes succeeds"; tail -15 "$TMP/up2.log"; fi
if wait_status "$BASE/api/health" 200; then pass "Caddy serves /api/health after the second up"; else fail "Caddy serves /api/health after the second up"; dc logs caddy caddy-init | tail -20; fi

code="$(curl -sk -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' \
  -H 'Authorization: Bearer wrong-token-wrong-token-wrong-token-0000' \
  --data-binary "@$ROOT/contract/sync_request.json" "$BASE/api/sync" || true)"
[ "$code" = 401 ] && pass "wrong token gets 401" || fail "wrong token gets 401 (got $code)"

code="$(curl -sk -o "$TMP/sync.json" -w '%{http_code}' -X POST -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $TOKEN" -H 'X-Request-ID: 9b2e5c1a-3f4d-4a6b-8c7d-1e2f3a4b5c6d' \
  -H 'X-Client-Version: smoke' --data-binary "@$ROOT/contract/sync_request.json" "$BASE/api/sync" || true)"
[ "$code" = 200 ] && pass "sync of contract/sync_request.json returns 200" || { fail "sync of contract/sync_request.json returns 200 (got $code)"; cat "$TMP/sync.json" 2>/dev/null || true; }

health="$(curl -sk "$BASE/api/health" || true)"
case "$health" in *'"events":'*) pass "synced data visible in /api/health counts" ;; *) fail "synced data visible in /api/health counts" ;; esac

code="$(curl -s -o /dev/null -w '%{http_code} %header{location}' "http://127.0.0.1:$HTTP_PORT/" || true)"
case "$code" in 30[18]\ https://127.0.0.1:*) pass "port 80 only redirects to HTTPS" ;; *) fail "port 80 only redirects to HTTPS (got '$code')" ;; esac

if wait_status "$BASE/login" 200; then pass "Grafana reachable through Caddy"; else fail "Grafana reachable through Caddy"; dc logs grafana | tail -20; fi

# --- Grafana: datasource and dashboard provisioned, and data synced to the server is
# visible through the datasource while the server holds the WAL database open (Grafana
# mounts the volume read-only and opens it with mode=ro; no restart in between).
GAUTH=(-u "admin:$GPASS")
gapi() { curl -sk "${GAUTH[@]}" --max-time 10 "$@"; }
# gq SQL: run SQL through Grafana's /api/ds/query with the provisioned datasource.
gq() {
  local sql="$1"
  gapi -X POST -H 'Content-Type: application/json' "$BASE/api/ds/query" --data-binary \
    "{\"queries\":[{\"refId\":\"A\",\"datasource\":{\"uid\":\"trackky-sqlite\",\"type\":\"frser-sqlite-datasource\"},\"queryText\":\"$sql\",\"rawQueryText\":\"$sql\"}],\"from\":\"now-1h\",\"to\":\"now\"}"
}
gq_value() { gq "$1" | sed -n 's/.*"values":\[\[\([-0-9.]*\)\]\].*/\1/p'; }

ds_ok() { gapi "$BASE/api/datasources" | grep '"uid":"trackky-sqlite"' >/dev/null; }
dash_ok() { gapi "$BASE/api/dashboards/uid/trackky" | grep '"title":"trackky"' >/dev/null; }
waitfn() { local _; for _ in $(seq 1 60); do "$@" && return 0; sleep 1; done; return 1; }
if waitfn ds_ok; then pass "Grafana lists the provisioned SQLite datasource"; else fail "Grafana lists the provisioned SQLite datasource"; dc logs grafana | tail -20; fi
gapi "$BASE/api/datasources" | grep '"type":"frser-sqlite-datasource"' >/dev/null && pass "datasource type is frser-sqlite-datasource" || fail "datasource type is frser-sqlite-datasource"
if waitfn dash_ok; then pass "Grafana lists the provisioned trackky dashboard"; else fail "Grafana lists the provisioned trackky dashboard"; fi
gapi "$BASE/api/frontend/settings" | grep '"frser-sqlite-datasource"' >/dev/null && pass "SQLite plugin is installed in Grafana" || fail "SQLite plugin is installed in Grafana"
code="$(curl -sk -o /dev/null -w '%{http_code}' --max-time 10 "$BASE/api/datasources")"
[ "$code" = 401 ] && pass "Grafana API requires login (anonymous access off)" || fail "Grafana API requires login (got $code)"

# The fixture synced above holds 2 non-deleted events; the datasource must see exactly those.
n="$(gq_value 'select count(*) from events_local' || true)"
[ "$n" = 2 ] && pass "datasource query sees the synced events (events_local = 2)" || { fail "datasource query sees the synced events (got '$n')"; gq 'select count(*) from events_local' | head -c 400; echo; }
n="$(gq_value 'select count(*) from daily_counts' || true)"
[ -n "$n" ] && [ "$n" -ge 1 ] 2>/dev/null && pass "datasource can read the daily_counts view" || fail "datasource can read the daily_counts view (got '$n')"

# A NEW event written by the server afterwards must show up without restarting anything.
NEW_TS="$(date -u +%Y-%m-%dT%H:%M:%S.000Z)"
cat > "$TMP/sync2.json" <<EOT
{"device_id":"5c1d9f0e-7a43-4b0e-9d36-2f8b6a1c4e70","trackers":[],"events":[{"id":"e0000002-0000-4000-8000-000000000001","tracker_id":"a1f3c2d4-6b57-4e89-9c01-3d5e7f9a1b23","timestamp_utc":"$NEW_TS","utc_offset_minutes":120,"source":"app","deleted":false,"created_at":"$NEW_TS","updated_at":"$NEW_TS"}]}
EOT
code="$(curl -sk -o "$TMP/sync2.out" -w '%{http_code}' -X POST -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $TOKEN" --data-binary "@$TMP/sync2.json" "$BASE/api/sync" || true)"
[ "$code" = 200 ] && pass "second sync (one new event) returns 200" || { fail "second sync returns 200 (got $code)"; cat "$TMP/sync2.out"; }
n="$(gq_value 'select count(*) from events_local' || true)"
[ "$n" = 3 ] && pass "new event visible in Grafana right away (WAL read-only mount, no restart)" || fail "new event visible in Grafana right away (got '$n', want 3)"
n="$(gq_value "select hour from events_local where id = 'e0000002-0000-4000-8000-000000000001'" || true)"
want_hour="$(date -u -d "$NEW_TS +2 hours" +%-H)"
[ "$n" = "$want_hour" ] && pass "events_local hour uses the event's local offset (UTC+2)" || fail "events_local hour uses the event's local offset (got '$n', want $want_hour)"

# Grafana must not be able to modify the data (read-only mount + mode=ro).
out="$(gq 'delete from events' || true)"
case "$out" in *readonly*|*"read-only"*) pass "Grafana cannot write to the trackky database" ;; *) fail "Grafana cannot write to the trackky database (got: ${out:0:200})" ;; esac
n="$(curl -sk "$BASE/api/health" | sed -n 's/.*"events":\([0-9]*\).*/\1/p')"
[ "$n" = 3 ] && pass "server still has all events after the attempted delete" || fail "server still has all events after the attempted delete (got '$n')"

# Hardening, checked on the running containers.
for svc in caddy trackky-server grafana; do
  id="$(cid "$svc")"
  [ -n "$id" ] || { fail "$svc container exists"; continue; }
  check "$svc: read-only rootfs" test "$(docker inspect -f '{{.HostConfig.ReadonlyRootfs}}' "$id")" = true
  case "$(docker inspect -f '{{.HostConfig.SecurityOpt}}' "$id")" in *no-new-privileges*) pass "$svc: no-new-privileges" ;; *) fail "$svc: no-new-privileges" ;; esac
  case "$(docker inspect -f '{{.HostConfig.CapDrop}}' "$id")" in *ALL*) pass "$svc: cap_drop ALL" ;; *) fail "$svc: cap_drop ALL" ;; esac
  if [ "$svc" = caddy ]; then
    [ "$(docker inspect -f '{{len .HostConfig.CapAdd}}' "$id")" = 0 ] && pass "caddy: no cap_add" || fail "caddy: no cap_add"
    [ -n "$(docker inspect -f '{{json .HostConfig.PortBindings}}' "$id" | grep -v '^{}$')" ] && pass "caddy publishes ports" || fail "caddy publishes ports"
  else
    [ "$(docker inspect -f '{{json .HostConfig.PortBindings}}' "$id")" = '{}' ] && pass "$svc publishes no ports" || fail "$svc publishes no ports"
  fi
done

# Non-root: every process in every long-running container runs with a non-zero uid.
for svc in caddy trackky-server grafana; do
  uids="$(docker top "$(cid "$svc")" -eo pid,uid 2>/dev/null | tail -n +2 | awk "{print \$2}" | sort -u | tr '\n' ' ' || true)"
  case "$uids" in
    ''|*' 0 '*|'0 '*) fail "$svc runs as non-root (uids: ${uids:-none})" ;;
    *) pass "$svc runs as non-root (uids: $uids)" ;;
  esac
done

# Data volume: read-write for the server, read-only for Grafana.
rw() { docker inspect -f '{{range .Mounts}}{{if eq .Destination "/data"}}{{.RW}}{{end}}{{end}}' "$(cid "$1")"; }
[ "$(rw trackky-server)" = true ] && pass "data volume is read-write for the server" || fail "data volume is read-write for the server"
[ "$(rw grafana)" = false ] && pass "data volume is read-only for Grafana" || fail "data volume is read-only for Grafana"

if [ "$FAILURES" -gt 0 ]; then echo "smoke: $FAILURES check(s) FAILED"; exit 1; fi
echo "smoke: all checks passed"
