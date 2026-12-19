#!/usr/bin/env bash
# Run every test suite this machine has tools for.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SMOKE=0
for arg in "$@"; do
  case "$arg" in
    --smoke) SMOKE=1 ;;
    *) echo "usage: $0 [--smoke]" >&2; exit 2 ;;
  esac
done

FAILED=()

skip() { echo "SKIPPED: $1 ($2)"; }

run() {
  local name="$1"; shift
  echo "==> $name: $*"
  if ! "$@"; then
    echo "FAILED: $name"
    FAILED+=("$name")
  fi
}

have() { command -v "$1" >/dev/null 2>&1; }

# Android SDK is present if ANDROID_HOME/ANDROID_SDK_ROOT is a directory or local.properties has sdk.dir.
have_android_sdk() {
  local d
  for d in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}"; do
    [ -n "$d" ] && [ -d "$d" ] && return 0
  done
  grep -qs '^sdk\.dir=' "$ROOT/android/local.properties"
}

server_suite() {
  cd "$ROOT/server"
  go vet ./... || return 1
  go test -race ./... || return 1
  if have staticcheck; then staticcheck ./... || return 1
  else echo "note: staticcheck not installed, skipping it"; fi
  if have govulncheck; then govulncheck ./... || return 1
  else echo "note: govulncheck not installed, skipping it"; fi
}

android_suite() {
  cd "$ROOT/android"
  ./gradlew lint ktlintCheck testDebugUnitTest
}

# Server
if [ ! -f "$ROOT/server/go.mod" ]; then
  skip "server" "server/go.mod not found"
elif ! have go; then
  skip "server" "go not installed"
else
  run server server_suite
fi

# Android
if [ ! -f "$ROOT/android/gradlew" ]; then
  skip "android" "android/gradlew not found"
elif ! have_android_sdk; then
  skip "android" "no Android SDK found"
else
  run android android_suite
fi

# Script tests (fakes only, no network, no docker)
run phone-script "$ROOT/scripts/test-phone.sh"
run pi-script "$ROOT/scripts/test-pi.sh"
run doctor-script "$ROOT/scripts/test-doctor.sh"
run deps-script "$ROOT/scripts/test-deps.sh"

# Smoke
if [ "$SMOKE" -eq 0 ]; then
  skip "smoke" "pass --smoke to run"
elif ! have docker; then
  skip "smoke" "docker not installed"
elif [ ! -x "$ROOT/scripts/smoke.sh" ]; then
  skip "smoke" "scripts/smoke.sh not found"
else
  run smoke "$ROOT/scripts/smoke.sh"
  run gen-env "$ROOT/scripts/test-gen-env.sh"
  run backup "$ROOT/scripts/test-backup.sh"
fi

if [ "${#FAILED[@]}" -gt 0 ]; then
  echo "FAILED suites: ${FAILED[*]}"
  exit 1
fi
echo "OK"
