#!/usr/bin/env bash
# Install the debug app on the phone over wireless adb, or tail its log.
#   phone.sh connect          make sure adb has a device (start the adb server, find the phone via mDNS)
#   phone.sh [install]        connect, ./gradlew installDebug, launch se.trackky
#   phone.sh logs             adb logcat filtered to the app's pid
# adb comes from $ANDROID_HOME/platform-tools (set by mise.toml) or, failing that, PATH.
# Every adb call has a timeout. On WSL2 with mirrored networking `adb start-server` hangs
# (connecting to a closed localhost port never fails), so the server is started in the
# foreground-mode `adb nodaemon server` instead, in the background.
# Overrides (tests): PHONE_ANDROID_DIR (default android/), PHONE_ADB_TIMEOUT (default 10 s),
# PHONE_RETRY_SLEEP (mDNS retry pause, default 2 s).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_DIR="${PHONE_ANDROID_DIR:-$ROOT/android}"
APP_ID="se.trackky"
T="${PHONE_ADB_TIMEOUT:-10}"
TMP=""
cleanup() { [ -z "$TMP" ] || rm -rf "$TMP"; }
trap cleanup EXIT

usage() {
  cat <<'EOT'
usage: scripts/phone.sh [connect | install [--release] | logs]
  connect   start the adb server if needed and connect to the phone (Wireless debugging on)
  install   connect, build and install the debug app, launch it (default)
  logs      logcat for the running app
Exit codes: 0 ok, 1 failure (no phone, build or install failed), 2 usage.
EOT
}

die() { echo "phone: $*" >&2; exit 1; }
adb_t() { timeout "$T" adb "$@"; }

adb_answers() { adb_t devices >/dev/null 2>&1; }

start_server() {
  adb_answers && return 0
  echo "phone: no adb server answering, starting 'adb nodaemon server'"
  TMP="$(mktemp -d)"
  nohup adb nodaemon server >"$TMP/adb-server.log" 2>&1 </dev/null &
  disown 2>/dev/null || true
  for _ in 1 2 3 4 5 6 7 8 9 10; do
    adb_answers && return 0
    sleep 1
  done
  die "adb server did not come up (log: $(tail -n 3 "$TMP/adb-server.log" 2>/dev/null | tr '\n' ' '))"
}

has_device() { adb_t devices 2>/dev/null | awk 'NR>1 && $2=="device" {found=1} END {exit !found}'; }

connect() {
  if [ -n "${ANDROID_HOME:-}" ] && [ -x "$ANDROID_HOME/platform-tools/adb" ]; then
    PATH="$ANDROID_HOME/platform-tools:$PATH"
  fi
  if ! command -v adb >/dev/null 2>&1; then
    if [ -z "${ANDROID_HOME:-}" ]; then
      die "ANDROID_HOME is not set and adb is not on PATH (run via mise, or export ANDROID_HOME=~/Android/Sdk)"
    fi
    die "adb not found in $ANDROID_HOME/platform-tools (install Android platform-tools)"
  fi
  start_server
  if has_device; then echo "phone: device already connected"; return 0; fi
  local svc addr
  for _ in 1 2 3; do
    svc="$(adb_t mdns services 2>/dev/null | awk '/_adb-tls-connect\._tcp/ {print $NF; exit}' || true)"
    case "$svc" in
      *[0-9]*.*[0-9]*:[0-9]*) addr="$svc"; break ;;
    esac
    addr=""
    sleep "${PHONE_RETRY_SLEEP:-2}"
  done
  [ -n "${addr:-}" ] || die "phone not found: turn on Wireless debugging (Developer options) on the phone, on the same Wi-Fi, and try again"
  echo "phone: connecting to $addr"
  adb_t connect "$addr" >/dev/null 2>&1 || true
  has_device || die "found the phone at $addr but could not connect; re-pair it (Wireless debugging > Pair device with pairing code: adb pair)"
  echo "phone: connected"
}

cmd="${1:-install}"
[ $# -eq 0 ] || shift
case "$cmd" in
  -h|--help|help) usage ;;
  connect) connect ;;
  install)
    for a in "$@"; do
      case "$a" in
        --release) die "--release is not supported yet: there is no signing setup" ;;
        *) usage >&2; exit 2 ;;
      esac
    done
    connect
    echo "phone: ./gradlew installDebug"
    (cd "$ANDROID_DIR" && ./gradlew installDebug) || die "gradle installDebug failed"
    adb_t shell monkey -p "$APP_ID" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 || die "installed, but could not launch $APP_ID"
    echo "phone: launched $APP_ID"
    ;;
  logs)
    connect
    pid="$(adb_t shell pidof "$APP_ID" 2>/dev/null | tr -d '\r' | awk '{print $1}' || true)"
    [ -n "$pid" ] || die "$APP_ID is not running; start it on the phone first"
    exec adb logcat --pid="$pid"
    ;;
  *) usage >&2; exit 2 ;;
esac
