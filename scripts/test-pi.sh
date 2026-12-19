#!/usr/bin/env bash
# Tests deploy/scripts/update.sh and scripts/pi.sh with fake git, docker, curl and ssh on PATH.
# Nothing is pulled, built, pushed or contacted.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PI="$ROOT/scripts/pi.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
FAILURES=0
DEFAULTS=()   # extra env for every run (PI_SSH/PI_REPO are unset unless listed)
pass() { echo "PASS: $1"; }
fail() { echo "FAIL: $1"; FAILURES=$((FAILURES + 1)); }

BIN="$TMP/bin"; STATE="$TMP/state"; REPO="$TMP/repo"
mkdir -p "$BIN" "$REPO/deploy/scripts"
cp "$ROOT/deploy/scripts/update.sh" "$ROOT/deploy/scripts/_common.sh" "$REPO/deploy/scripts/"
: > "$REPO/deploy/docker-compose.yml"

cat > "$BIN/git" <<'EOT'
#!/usr/bin/env bash
echo "git $*" >> "$FAKE_STATE/calls"
case "$*" in
  *"status --porcelain"*) [ "${FAKE_DIRTY:-0}" = 1 ] && echo " M file.txt"; exit 0 ;;
  *"fetch origin master"*) exit "${FAKE_FETCH_RC:-0}" ;;
  *"rev-list --count"*) echo "${FAKE_AHEAD:-0}"; exit 0 ;;
  "pull --ff-only") exit "${FAKE_PULL_RC:-0}" ;;
  describe*) echo "v1-2-gabc1234"; exit 0 ;;
  rev-parse*) echo abc1234; exit 0 ;;
  push*) echo "PUSH ATTEMPTED" >> "$FAKE_STATE/calls"; exit 99 ;;
esac
exit 0
EOT
cat > "$BIN/docker" <<'EOT'
#!/usr/bin/env bash
echo "docker $*" >> "$FAKE_STATE/calls"
case "$*" in
  inspect*) echo "${FAKE_HEALTH:-healthy}"; exit 0 ;;
  *" ps -q "*) echo cid123; exit 0 ;;
  *" port "*) echo "0.0.0.0:443"; exit 0 ;;
  *" up "*) echo "VERSION=${VERSION:-} COMMIT=${COMMIT:-}" >> "$FAKE_STATE/calls"; exit "${FAKE_UP_RC:-0}" ;;
  *" logs "*) echo "fake log line for ${*: -1}"; exit 0 ;;
  *" ps"*) echo "NAME STATUS"; echo "trackky-server healthy"; exit 0 ;;
esac
exit 0
EOT
cat > "$BIN/curl" <<'EOT'
#!/usr/bin/env bash
echo "curl $*" >> "$FAKE_STATE/calls"
[ "${FAKE_CURL_OK:-1}" = 1 ] && { echo '{"status":"ok","events":3}'; exit 0; }
exit 22
EOT
cat > "$BIN/ssh" <<'EOT'
#!/usr/bin/env bash
echo "ssh $*" >> "$FAKE_STATE/calls"
exit "${FAKE_SSH_RC:-0}"
EOT
cat > "$BIN/sleep" <<'EOT'
#!/usr/bin/env bash
exec /bin/sleep 0.05
EOT
chmod +x "$BIN"/*

# run CMD [env...] -- args...   (CMD is the script path)
run() {
  local script="$1"; shift
  rm -rf "$STATE"; mkdir -p "$STATE"
  local envs=()
  while [ "$1" != -- ]; do envs+=("$1"); shift; done; shift
  set +e
  OUT="$(env -u PI_SSH -u PI_REPO "${DEFAULTS[@]}" "${envs[@]}" FAKE_STATE="$STATE" PATH="$BIN:$PATH" UPDATE_WAIT_SECONDS=2 \
    "$script" "$@" 2>&1)"
  RC=$?
  set -e
}
has_call() { grep -qE "$1" "$STATE/calls" 2>/dev/null; }
yes_if() { if [ "$2" -eq 0 ]; then pass "$1"; else fail "$1"; printf '    %s\n' "${OUT//$'\n'/$'\n    '}"; fi; }
UPDATE="$REPO/deploy/scripts/update.sh"

# --- update.sh
run "$UPDATE" X=1 -- 
yes_if "update: success exits 0 (rc=$RC)" "$RC"
has_call '^git pull --ff-only' && r=0 || r=1; yes_if "update: git pull --ff-only" "$r"
has_call 'up -d --build --remove-orphans' && r=0 || r=1; yes_if "update: compose up -d --build --remove-orphans" "$r"
has_call '^VERSION=v1-2-gabc1234 COMMIT=abc1234' && r=0 || r=1; yes_if "update: VERSION/COMMIT from git reach the build" "$r"
case "$OUT" in *'"events":3'*) r=0 ;; *) r=1 ;; esac; yes_if "update: prints the health JSON" "$r"
case "$OUT" in *"trackky-server healthy"*) r=0 ;; *) r=1 ;; esac; yes_if "update: prints compose ps" "$r"

run "$UPDATE" FAKE_DIRTY=1 -- 
[ "$RC" -eq 1 ] && r=0 || r=1; yes_if "update: dirty tree exits 1" "$r"
case "$OUT" in *dirty*) r=0 ;; *) r=1 ;; esac; yes_if "update: dirty tree message" "$r"
has_call 'pull|up ' && r=1 || r=0; yes_if "update: dirty tree pulls and builds nothing" "$r"

run "$UPDATE" FAKE_PULL_RC=1 -- 
[ "$RC" -eq 1 ] && r=0 || r=1; yes_if "update: pull failure exits 1" "$r"
has_call ' up ' && r=1 || r=0; yes_if "update: pull failure does not build" "$r"

run "$UPDATE" FAKE_HEALTH=unhealthy -- 
[ "$RC" -eq 1 ] && r=0 || r=1; yes_if "update: unhealthy server exits 1" "$r"
case "$OUT" in *"fake log line for trackky-server"*) r=0 ;; *) r=1 ;; esac; yes_if "update: unhealthy prints service logs" "$r"
has_call 'logs --no-color --tail 50 trackky-server' && r=0 || r=1; yes_if "update: logs limited to 50 lines" "$r"

run "$UPDATE" FAKE_CURL_OK=0 -- 
[ "$RC" -eq 1 ] && r=0 || r=1; yes_if "update: Caddy not serving exits 1" "$r"
case "$OUT" in *"fake log line for caddy"*) r=0 ;; *) r=1 ;; esac; yes_if "update: Caddy failure prints caddy logs" "$r"

run "$UPDATE" FAKE_UP_RC=1 -- 
[ "$RC" -eq 1 ] && r=0 || r=1; yes_if "update: compose up failure exits 1" "$r"

# --- pi.sh
run "$PI" X=1 -- update
[ "$RC" -eq 2 ] && r=0 || r=1; yes_if "pi: unset PI_SSH exits 2 (rc=$RC)" "$r"
case "$OUT" in *PI_SSH*mise.local.toml*) r=0 ;; *) r=1 ;; esac; yes_if "pi: unset PI_SSH tells where to set it" "$r"
run "$PI" PI_SSH=user@192.168.1.250 -- update
[ "$RC" -eq 2 ] && r=0 || r=1; yes_if "pi: unset PI_REPO exits 2 (rc=$RC)" "$r"
run "$PI" 'PI_SSH=user@host;rm' 'PI_REPO=~/x' -- status
[ "$RC" -eq 2 ] && r=0 || r=1; yes_if "pi: rejects odd characters in PI_SSH (rc=$RC)" "$r"

# An old scripts/local.conf gets a one-line migration hint (use a copy of the script in a temp tree).
mkdir -p "$TMP/tree/scripts"; cp "$PI" "$TMP/tree/scripts/pi.sh"; : > "$TMP/tree/scripts/local.conf"
run "$TMP/tree/scripts/pi.sh" PI_SSH=user@192.168.1.250 'PI_REPO=~/git/trackky' -- status
case "$OUT" in *"local.conf is no longer read"*mise.local.toml*) r=0 ;; *) r=1 ;; esac; yes_if "pi: old local.conf prints a migration hint" "$r"
yes_if "pi: old local.conf does not stop the command (rc=$RC)" "$RC"

DEFAULTS=(PI_SSH=user@192.168.1.250 'PI_REPO=~/git/trackky')
run "$PI" FAKE_AHEAD=2 -- update
[ "$RC" -eq 1 ] && r=0 || r=1; yes_if "pi: unpushed commits refuse (rc=$RC)" "$r"
case "$OUT" in *"push first"*) r=0 ;; *) r=1 ;; esac; yes_if "pi: refusal says 'push first'" "$r"
has_call '^ssh' && r=1 || r=0; yes_if "pi: refusal does not ssh" "$r"

run "$PI" X=1 -- update
yes_if "pi: update succeeds when pushed (rc=$RC)" "$RC"
has_call '^ssh -o BatchMode=yes .*user@192\.168\.1\.250 cd ~/git/trackky && deploy/scripts/update.sh' && r=0 || r=1; yes_if "pi: update runs update.sh over ssh with BatchMode" "$r"
has_call 'PUSH ATTEMPTED|^git push' && r=1 || r=0; yes_if "pi: never pushes" "$r"

run "$PI" FAKE_SSH_RC=7 -- update
[ "$RC" -eq 7 ] && r=0 || r=1; yes_if "pi: remote failure propagates (rc=$RC)" "$r"

run "$PI" X=1 -- status
has_call 'docker compose ps' && r=0 || r=1; yes_if "pi: status runs docker compose ps over ssh" "$r"
run "$PI" X=1 -- logs caddy
has_call 'logs --no-color --tail 100 caddy' && r=0 || r=1; yes_if "pi: logs [service]" "$r"
run "$PI" X=1 -- logs 'caddy;rm'
[ "$RC" -eq 2 ] && r=0 || r=1; yes_if "pi: rejects a bad service name" "$r"
run "$PI" X=1 -- bogus
[ "$RC" -eq 2 ] && r=0 || r=1; yes_if "pi: unknown command exits 2" "$r"

run "$PI" PI_SSH= -- status
[ "$RC" -eq 2 ] && r=0 || r=1; yes_if "pi: empty PI_SSH exits 2" "$r"

if [ "$FAILURES" -gt 0 ]; then echo "test-pi: $FAILURES check(s) FAILED"; exit 1; fi
echo "test-pi: all checks passed"
