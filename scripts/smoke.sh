#!/usr/bin/env bash
# End-to-end smoke test of the docker-compose stack with a throwaway env file, project name,
# volumes and image tag. It only ever removes what it created. Needs docker, curl, openssl.
#   SMOKE_HTTPS_PORT / SMOKE_HTTP_PORT override the published host ports (bound to 127.0.0.1).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
COMPOSE_FILE="$ROOT/deploy/docker-compose.yml"
PROJECT="trackky-smoke-$$"
IMAGE="trackky-smoke-$$:test"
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

dc() { docker compose -p "$PROJECT" --env-file "$ENV_FILE" -f "$COMPOSE_FILE" "$@"; }

cleanup() {
  local rc=$?
  if [ "$STARTED" -eq 1 ]; then
    dc down -v --remove-orphans >/dev/null 2>&1 || true
  fi
  docker image rm "$IMAGE" >/dev/null 2>&1 || true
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
(umask 077; cat > "$ENV_FILE" <<EOT
TRACKKY_HOST=127.0.0.1
API_TOKEN=$TOKEN
GRAFANA_ADMIN_PASSWORD=$(openssl rand -hex 16)
LOG_LEVEL=debug
VERSION=smoke
COMMIT=smoke
HTTPS_PORT=$HTTPS_PORT
HTTP_PORT=$HTTP_PORT
BIND_ADDR=127.0.0.1
TRACKKY_HTTPS_SUFFIX=:$HTTPS_PORT
TRACKKY_SERVER_IMAGE=$IMAGE
EOT
)
# Required variables: config must fail with a clear message when one is missing.
for var in GRAFANA_ADMIN_PASSWORD API_TOKEN TRACKKY_HOST; do
  grep -v "^$var=" "$ENV_FILE" > "$TMP/missing.env"
  out="$(docker compose -p "$PROJECT" --env-file "$TMP/missing.env" -f "$COMPOSE_FILE" config -q 2>&1 || true)"
  case "$out" in *"set $var in deploy/.env"*) pass "config fails without $var" ;; *) fail "config fails without $var (got: $out)" ;; esac
  sed "s/^$var=.*/$var=/" "$ENV_FILE" > "$TMP/empty.env"
  out="$(docker compose -p "$PROJECT" --env-file "$TMP/empty.env" -f "$COMPOSE_FILE" config -q 2>&1 || true)"
  case "$out" in *"set $var in deploy/.env"*) pass "config fails with empty $var" ;; *) fail "config fails with empty $var" ;; esac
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
  local i code
  for i in $(seq 1 90); do
    code="$(curl -sk -o /dev/null -w '%{http_code}' --max-time 3 "$@" "$url" 2>/dev/null || true)"
    [ "$code" = "$want" ] && return 0
    sleep 1
  done
  return 1
}

wait_healthy() {
  local i st
  for i in $(seq 1 90); do
    st="$(docker inspect -f '{{.State.Health.Status}}' "$(cid trackky-server)" 2>/dev/null || true)"
    [ "$st" = healthy ] && return 0
    sleep 1
  done
  return 1
}

if wait_healthy; then pass "server container healthy (-healthcheck)"; else fail "server container healthy (-healthcheck)"; dc logs trackky-server | tail -20; fi

if wait_status "$BASE/api/health" 200; then pass "GET /api/health over HTTPS through Caddy"; else fail "GET /api/health over HTTPS through Caddy"; dc logs caddy | tail -20; fi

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
