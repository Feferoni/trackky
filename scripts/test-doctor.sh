#!/usr/bin/env bash
# Tests scripts/doctor.sh with fake mise, javac, docker, ssh and phone.sh. Nothing real is contacted.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DOCTOR="$ROOT/scripts/doctor.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
FAILURES=0
pass() { echo "PASS: $1"; }
fail() { echo "FAIL: $1"; FAILURES=$((FAILURES + 1)); }

BIN="$TMP/bin"; SDK="$TMP/sdk"
mkdir -p "$BIN" "$SDK/platform-tools"
printf '#!/bin/sh\nexit 0\n' > "$SDK/platform-tools/adb"; chmod +x "$SDK/platform-tools/adb"

# Fake mise: `mise ls --current` prints the tools table; FAKE_MISE_MODE selects a variant.
cat > "$BIN/mise" <<'EOT'
#!/usr/bin/env bash
case "${FAKE_MISE_MODE:-ok}" in
  ok)      printf 'go  1.27.5  ~/x/mise.toml  1.27.5\njava  temurin-21.0.13+9.0.LTS  ~/x/mise.toml  temurin-21.0.13+9.0.LTS\nshellcheck  0.12.0  ~/x/mise.toml  0.12.0\ngo:honnef.co/go/tools/cmd/staticcheck  0.8.2  ~/x/mise.toml  0.8.2\ngo:golang.org/x/vuln/cmd/govulncheck  1.11.0  ~/x/mise.toml  1.11.0\n' ;;
  missing) printf 'go  1.27.5  ~/x/mise.toml  1.27.5\njava  temurin-21.0.13+9.0.LTS  ~/x/mise.toml  temurin-21.0.13+9.0.LTS\nshellcheck  0.12.0 (missing)  ~/x/mise.toml  0.12.0\ngo:honnef.co/go/tools/cmd/staticcheck  0.8.2  ~/x/mise.toml  0.8.2\ngo:golang.org/x/vuln/cmd/govulncheck  1.11.0  ~/x/mise.toml  1.11.0\n' ;;
  wrong)   printf 'go  1.26.1  ~/x/mise.toml  1.27.5\njava  temurin-21.0.13+9.0.LTS  ~/x/mise.toml  temurin-21.0.13+9.0.LTS\nshellcheck  0.12.0  ~/x/mise.toml  0.12.0\ngo:honnef.co/go/tools/cmd/staticcheck  0.8.2  ~/x/mise.toml  0.8.2\ngo:golang.org/x/vuln/cmd/govulncheck  1.11.0  ~/x/mise.toml  1.11.0\n' ;;
esac
EOT
cat > "$BIN/javac" <<'EOT'
#!/usr/bin/env bash
echo "javac ${FAKE_JAVAC:-21.0.13}"
EOT
cat > "$BIN/docker" <<'EOT'
#!/usr/bin/env bash
case "$1" in
  info) [ "${FAKE_DOCKER_SUDO:-0}" = 1 ] && { echo "permission denied" >&2; exit 1; }; exit 0 ;;
  compose) echo "${FAKE_COMPOSE:-2.40.3}" ;;
esac
EOT
cat > "$BIN/ssh" <<'EOT'
#!/usr/bin/env bash
echo "ssh $*" >> "$FAKE_STATE"
exit "${FAKE_SSH_RC:-0}"
EOT
cat > "$TMP/phone.sh" <<'EOT'
#!/usr/bin/env bash
echo "phone $*" >> "$FAKE_STATE"
[ "${FAKE_PHONE_RC:-0}" = 0 ] || { echo "phone: phone not found: turn on Wireless debugging" >&2; exit 1; }
EOT
chmod +x "$BIN"/* "$TMP/phone.sh"

# run [env...] -- args
run() {
  local envs=()
  while [ "$1" != -- ]; do envs+=("$1"); shift; done; shift
  : > "$TMP/state"
  set +e
  OUT="$(env -u PI_SSH -u ANDROID_HOME "${envs[@]}" FAKE_STATE="$TMP/state" PATH="$BIN:/usr/bin:/bin" \
    DOCTOR_PHONE_SCRIPT="$TMP/phone.sh" "$DOCTOR" "$@" 2>&1)"
  RC=$?
  set -e
}
yes_if() { if [ "$2" -eq 0 ]; then pass "$1"; else fail "$1"; printf '    %s\n' "${OUT//$'\n'/$'\n    '}"; fi; }
out_has() { case "$OUT" in *"$1"*) return 0 ;; *) return 1 ;; esac; }
called() { grep -q "$1" "$TMP/state"; }
GOOD=(ANDROID_HOME="$SDK" PI_SSH=user@pi)

run "${GOOD[@]}" -- --offline
yes_if "all good: exits 0 (rc=$RC)" "$RC"
out_has "✓ mise tool go 1.27.5" && r=0 || r=1; yes_if "all good: prints a ✓ per tool" "$r"
out_has "✗" && r=1 || r=0; yes_if "all good: no ✗" "$r"
out_has "skipped (--offline)" && r=0 || r=1; yes_if "offline: says the network checks are skipped" "$r"
{ called phone || called ssh; } && r=1 || r=0; yes_if "offline: no phone or ssh call" "$r"

run "${GOOD[@]}" FAKE_MISE_MODE=missing -- --offline
[ "$RC" -eq 1 ] && r=0 || r=1; yes_if "missing tool: exits 1 (rc=$RC)" "$r"
out_has "shellcheck is pinned but not installed" && out_has "mise install" && r=0 || r=1; yes_if "missing tool: names the tool and the fix" "$r"

run "${GOOD[@]}" FAKE_MISE_MODE=wrong -- --offline
[ "$RC" -eq 1 ] && r=0 || r=1; yes_if "wrong tool version: exits 1" "$r"
out_has "go is 1.26.1, pinned 1.27.5" && r=0 || r=1; yes_if "wrong tool version: shows both versions" "$r"

run PI_SSH=user@pi -- --offline
[ "$RC" -eq 1 ] && r=0 || r=1; yes_if "ANDROID_HOME unset: exits 1" "$r"
out_has "ANDROID_HOME is not set" && r=0 || r=1; yes_if "ANDROID_HOME unset: message" "$r"

run ANDROID_HOME="$TMP/nosdk" -- --offline
[ "$RC" -eq 1 ] && r=0 || r=1; yes_if "ANDROID_HOME missing dir: exits 1" "$r"

mkdir -p "$TMP/sdk2"
run ANDROID_HOME="$TMP/sdk2" -- --offline
out_has "no adb in $TMP/sdk2/platform-tools" && r=0 || r=1; yes_if "no adb: message names the directory" "$r"

run "${GOOD[@]}" FAKE_JAVAC=25.0.1 -- --offline
[ "$RC" -eq 1 ] && r=0 || r=1; yes_if "wrong JDK: exits 1" "$r"
out_has "JDK 21 needed" && r=0 || r=1; yes_if "wrong JDK: message" "$r"

run "${GOOD[@]}" FAKE_DOCKER_SUDO=1 -- --offline
[ "$RC" -eq 1 ] && r=0 || r=1; yes_if "docker needs sudo: exits 1" "$r"
out_has "docker needs sudo" && out_has "usermod -aG docker" && r=0 || r=1; yes_if "docker needs sudo: fix hint" "$r"

run "${GOOD[@]}" FAKE_COMPOSE=1.29.2 -- --offline
[ "$RC" -eq 1 ] && r=0 || r=1; yes_if "compose v1: exits 1" "$r"

run "${GOOD[@]}" -- 
yes_if "online, all good: exits 0 (rc=$RC)" "$RC"
out_has "✓ phone connected" && out_has "✓ ssh key login to user@pi" && r=0 || r=1; yes_if "online: phone and ssh ✓" "$r"
called 'phone connect' && r=0 || r=1; yes_if "online: runs phone.sh connect" "$r"
called 'BatchMode=yes' && r=0 || r=1; yes_if "online: ssh uses BatchMode" "$r"
called 'ConnectTimeout=' && r=0 || r=1; yes_if "online: ssh has a connect timeout" "$r"

run "${GOOD[@]}" FAKE_SSH_RC=255 FAKE_PHONE_RC=1 -- 
yes_if "ssh and phone fail: still exits 0, they are warnings (rc=$RC)" "$RC"
out_has "! ssh key login to user@pi failed" && r=0 || r=1; yes_if "ssh fails: warning with hint" "$r"
out_has "! phone not connected" && out_has "Wireless debugging" && r=0 || r=1; yes_if "phone fails: warning with hint" "$r"

run ANDROID_HOME="$SDK" -- 
yes_if "PI_SSH unset: warning only (rc=$RC)" "$RC"
out_has "PI_SSH is not set" && r=0 || r=1; yes_if "PI_SSH unset: says so" "$r"

run "${GOOD[@]}" -- --bogus
[ "$RC" -eq 2 ] && r=0 || r=1; yes_if "bad flag exits 2" "$r"

if [ "$FAILURES" -gt 0 ]; then echo "test-doctor: $FAILURES check(s) FAILED"; exit 1; fi
echo "test-doctor: all checks passed"
