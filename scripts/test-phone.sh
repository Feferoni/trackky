#!/usr/bin/env bash
# Tests scripts/phone.sh with a fake adb and a fake gradlew on PATH. Never touches a real phone.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PHONE="$ROOT/scripts/phone.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
FAILURES=0
pass() { echo "PASS: $1"; }
fail() { echo "FAIL: $1"; FAILURES=$((FAILURES + 1)); }

BIN="$TMP/bin"; STATE="$TMP/state"; ANDROID="$TMP/android"
mkdir -p "$BIN" "$ANDROID"
cat > "$BIN/adb" <<'EOT'
#!/usr/bin/env bash
# Fake adb. State dir: server (server running), connected (a device is attached), calls (log).
echo "$*" >> "$FAKE_STATE/calls"
case "$1" in
  devices)
    [ -e "$FAKE_STATE/server" ] || exit 1
    echo "List of devices attached"
    [ -e "$FAKE_STATE/connected" ] && printf '192.168.1.46:34069\tdevice\n'
    exit 0 ;;
  nodaemon) touch "$FAKE_STATE/server"; exit 0 ;;
  mdns)
    [ "${FAKE_MDNS:-1}" = 1 ] && printf 'List of discovered mdns services\nadb-5A141JEBF00997-yGGC4j\t_adb-tls-connect._tcp\t192.168.1.46:34069\n'
    exit 0 ;;
  connect) [ "${FAKE_CONNECT_OK:-1}" = 1 ] && touch "$FAKE_STATE/connected"; echo "connected to $2"; exit 0 ;;
  shell)
    case "$2" in pidof) [ "${FAKE_PID:-4242}" = none ] && exit 1; echo "${FAKE_PID:-4242}" ;; esac
    exit 0 ;;
  logcat) exit 0 ;;
  start-server) echo "start-server must not be used" >&2; exit 99 ;;
esac
exit 0
EOT
cat > "$ANDROID/gradlew" <<'EOT'
#!/usr/bin/env bash
echo "gradlew $*" >> "$FAKE_STATE/calls"
exit "${FAKE_GRADLE_RC:-0}"
EOT
chmod +x "$BIN/adb" "$ANDROID/gradlew"

# run NAME [env...] -- args: fresh state, run phone.sh, set RC and OUT
run() {
  rm -rf "$STATE"; mkdir -p "$STATE"
  local envs=()
  while [ "$1" != -- ]; do envs+=("$1"); shift; done; shift
  set +e
  OUT="$(env -u ANDROID_HOME "${envs[@]}" FAKE_STATE="$STATE" PATH="$BIN:$PATH" PHONE_ANDROID_DIR="$ANDROID" \
    PHONE_ADB_TIMEOUT=5 PHONE_RETRY_SLEEP=0 "$PHONE" "$@" 2>&1)"
  RC=$?
  set -e
}
calls() { cat "$STATE/calls" 2>/dev/null || true; }
has_call() { grep -qE "$1" "$STATE/calls" 2>/dev/null; }
expect() { # description, condition rc
  if [ "$2" -eq 0 ]; then pass "$1"; else fail "$1"; printf '    %s\n' "${OUT//$'\n'/$'\n    '}"; fi
}

# 1. no adb server: starts `adb nodaemon server`, never `start-server`, then connects via mDNS.
run X=1 -- install
expect "no server: install succeeds (rc=$RC)" "$RC"
has_call '^nodaemon server' && r=0 || r=1; expect "no server: starts 'adb nodaemon server'" "$r"
has_call 'start-server' && r=1 || r=0; expect "no server: never calls start-server" "$r"
has_call '^connect 192.168.1.46:34069' && r=0 || r=1; expect "mdns: connects to the advertised address" "$r"
has_call '^gradlew installDebug' && r=0 || r=1; expect "install runs ./gradlew installDebug" "$r"
has_call 'monkey -p se.trackky' && r=0 || r=1; expect "install launches se.trackky" "$r"

# 2. device already attached: no mdns, no connect.
run X=1 -- connect
expect "connect succeeds without a device (rc=$RC)" "$RC"
rm -rf "$STATE"; mkdir -p "$STATE"; touch "$STATE/server" "$STATE/connected"
set +e; OUT="$(env -u ANDROID_HOME FAKE_STATE="$STATE" PATH="$BIN:$PATH" PHONE_ADB_TIMEOUT=5 "$PHONE" connect 2>&1)"; RC=$?; set -e
expect "attached device: connect succeeds" "$RC"
has_call 'mdns|^connect' && r=1 || r=0; expect "attached device: no mdns lookup or connect" "$r"
has_call 'nodaemon' && r=1 || r=0; expect "running server: not restarted" "$r"

# 3. phone not found.
run FAKE_MDNS=0 -- install
[ "$RC" -eq 1 ] && r=0 || r=1; expect "phone not found: exit 1 (rc=$RC)" "$r"
case "$OUT" in *"Wireless debugging"*) r=0 ;; *) r=1 ;; esac; expect "phone not found: tells the user to enable Wireless debugging" "$r"
has_call 'gradlew' && r=1 || r=0; expect "phone not found: gradle not run" "$r"

# 4. connect fails.
run FAKE_CONNECT_OK=0 -- install
[ "$RC" -eq 1 ] && r=0 || r=1; expect "connect refused: exit 1" "$r"

# 5. gradle failure propagates, app not launched.
run FAKE_GRADLE_RC=3 -- install
[ "$RC" -eq 1 ] && r=0 || r=1; expect "gradle failure: exit 1 (rc=$RC)" "$r"
case "$OUT" in *"installDebug failed"*) r=0 ;; *) r=1 ;; esac; expect "gradle failure: clear message" "$r"
has_call 'monkey' && r=1 || r=0; expect "gradle failure: app not launched" "$r"

# 6. --release rejected before anything runs; bad usage.
run X=1 -- install --release
[ "$RC" -eq 1 ] && r=0 || r=1; expect "--release rejected (rc=$RC)" "$r"
case "$OUT" in *signing*) r=0 ;; *) r=1 ;; esac; expect "--release message mentions signing" "$r"
has_call 'gradlew|nodaemon' && r=1 || r=0; expect "--release does nothing else" "$r"
run X=1 -- bogus
[ "$RC" -eq 2 ] && r=0 || r=1; expect "unknown command exits 2" "$r"
run X=1 -- --help
[ "$RC" -eq 0 ] && r=0 || r=1; expect "--help exits 0" "$r"

# 8. ANDROID_HOME: adb is taken from $ANDROID_HOME/platform-tools; clear errors when it is missing.
mkdir -p "$TMP/sdk/platform-tools"; cp "$BIN/adb" "$TMP/sdk/platform-tools/adb"
rm -rf "$STATE"; mkdir -p "$STATE"; touch "$STATE/server" "$STATE/connected"
set +e; OUT="$(ANDROID_HOME="$TMP/sdk" FAKE_STATE="$STATE" PATH="/usr/bin:/bin" PHONE_ADB_TIMEOUT=5 "$PHONE" connect 2>&1)"; RC=$?; set -e
expect "ANDROID_HOME: adb found in platform-tools without PATH (rc=$RC)" "$RC"
set +e; OUT="$(env -u ANDROID_HOME FAKE_STATE="$STATE" PATH="/usr/bin:/bin" "$PHONE" connect 2>&1)"; RC=$?; set -e
[ "$RC" -eq 1 ] && r=0 || r=1; expect "no adb, no ANDROID_HOME: exit 1" "$r"
case "$OUT" in *ANDROID_HOME*) r=0 ;; *) r=1 ;; esac; expect "no adb, no ANDROID_HOME: message names ANDROID_HOME" "$r"
set +e; OUT="$(ANDROID_HOME="$TMP/nosdk" FAKE_STATE="$STATE" PATH="/usr/bin:/bin" "$PHONE" connect 2>&1)"; RC=$?; set -e
[ "$RC" -eq 1 ] && r=0 || r=1; expect "ANDROID_HOME without adb: exit 1" "$r"
case "$OUT" in *"$TMP/nosdk/platform-tools"*) r=0 ;; *) r=1 ;; esac; expect "ANDROID_HOME without adb: message names the directory" "$r"

# 7. logs: filtered to the app's pid; not running -> error.
run X=1 -- logs
has_call '^logcat --pid=4242' && r=0 || r=1; expect "logs: logcat --pid of the app" "$r"
run FAKE_PID=none -- logs
[ "$RC" -eq 1 ] && r=0 || r=1; expect "logs: app not running exits 1" "$r"

if [ "$FAILURES" -gt 0 ]; then echo "test-phone: $FAILURES check(s) FAILED"; exit 1; fi
echo "test-phone: all checks passed"
