#!/usr/bin/env bash
# Check that this machine can build, test and deploy trackky. Run it as `mise run doctor`.
#   doctor.sh [--offline]
# Prints one line per check: ✓ ok, ✗ failed (required: the exit status is 1) or ! warning
# (network checks: phone and Pi; they never change the exit status). --offline skips those two.
# Overrides (tests): DOCTOR_PHONE_SCRIPT, DOCTOR_SSH_TIMEOUT (default 5 s).
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PHONE_SCRIPT="${DOCTOR_PHONE_SCRIPT:-$ROOT/scripts/phone.sh}"
OFFLINE=0
case "${1:-}" in
  "") ;;
  --offline) OFFLINE=1 ;;
  -h|--help) echo "usage: scripts/doctor.sh [--offline]"; exit 0 ;;
  *) echo "usage: scripts/doctor.sh [--offline]" >&2; exit 2 ;;
esac

FAILED=0
ok() { printf '✓ %s\n' "$1"; }
bad() { printf '✗ %s\n    fix: %s\n' "$1" "$2"; FAILED=$((FAILED + 1)); }
warn() { printf '! %s\n    hint: %s\n' "$1" "$2"; }
have() { command -v "$1" >/dev/null 2>&1; }

# --- mise tools at the pinned versions
if ! have mise; then
  bad "mise is not on PATH" "install it from https://mise.jdx.dev, then run: mise install"
else
  listing="$(cd "$ROOT" && mise ls --current 2>&1)" || listing=""
  # Pinned tools, from mise.toml's [tools] table.
  tools="$(awk '/^\[tools\]/ {t=1; next} /^\[/ {t=0} t && /=/ {sub(/[ \t]*=.*/, ""); gsub(/"/, ""); print}' "$ROOT/mise.toml")"
  for tool in $tools; do
    line="$(printf '%s\n' "$listing" | awk -v t="$tool" '$1 == t {print; exit}')"
    if [ -z "$line" ]; then
      bad "mise tool $tool is not active in this repo" "run: mise trust && mise install"
      continue
    fi
    case "$line" in
      *missing*) bad "mise tool $tool is pinned but not installed" "run: mise install"; continue ;;
    esac
    have_v="$(printf '%s\n' "$line" | awk '{print $2}')"
    want_v="$(printf '%s\n' "$line" | awk '{print $NF}')"
    if [ "$have_v" != "$want_v" ]; then
      bad "mise tool $tool is $have_v, pinned $want_v" "run: mise install"
    else
      ok "mise tool $tool $have_v"
    fi
  done
fi

# --- Android SDK
if [ -z "${ANDROID_HOME:-}" ]; then
  bad "ANDROID_HOME is not set" "run through mise (mise run doctor) or export ANDROID_HOME=~/Android/Sdk"
elif [ ! -d "$ANDROID_HOME" ]; then
  bad "ANDROID_HOME=$ANDROID_HOME is not a directory" "install the Android SDK there, or override ANDROID_HOME in mise.local.toml"
elif [ ! -x "$ANDROID_HOME/platform-tools/adb" ]; then
  bad "no adb in $ANDROID_HOME/platform-tools" "install platform-tools: sdkmanager 'platform-tools'"
else
  ok "ANDROID_HOME=$ANDROID_HOME with platform-tools/adb"
fi

# --- JDK 21 with javac
if ! have javac; then
  bad "javac not found (JDK 21 needed)" "run: mise install (and use mise run / mise exec, which put the JDK on PATH)"
else
  jv="$(javac -version 2>&1 | head -n 1)"
  case "$jv" in
    "javac 21"*) ok "$jv" ;;
    *) bad "$jv, JDK 21 needed" "run: mise install (and use mise run / mise exec)" ;;
  esac
fi

# --- docker without sudo, compose v2
if ! have docker; then
  bad "docker not found" "install Docker Engine with the compose plugin"
elif ! docker info >/dev/null 2>&1; then
  bad "docker needs sudo or the daemon is not running" "start the daemon and add yourself to the docker group: sudo usermod -aG docker \$USER, then log in again"
else
  ok "docker works without sudo"
  cv="$(docker compose version --short 2>/dev/null || true)"
  case "$cv" in
    v2.*|2.*) ok "docker compose $cv" ;;
    *) bad "docker compose v2 not found (got: ${cv:-nothing})" "install the docker-compose-plugin package" ;;
  esac
fi

# --- network checks (warnings)
if [ "$OFFLINE" -eq 1 ]; then
  echo "- phone and Pi checks skipped (--offline)"
else
  if out="$("$PHONE_SCRIPT" connect 2>&1)"; then
    ok "phone connected over adb"
  else
    warn "phone not connected: $(printf '%s' "$out" | tail -n 1)" "turn on Wireless debugging on the phone, or run: mise run phone:connect"
  fi
  if [ -z "${PI_SSH:-}" ]; then
    warn "PI_SSH is not set, Pi check skipped" "copy mise.local.toml.example to mise.local.toml and set PI_SSH"
  elif ! have ssh; then
    warn "ssh not found, Pi check skipped" "install an ssh client"
  elif ssh -o BatchMode=yes -o ConnectTimeout="${DOCTOR_SSH_TIMEOUT:-5}" "$PI_SSH" true >/dev/null 2>&1; then
    ok "ssh key login to $PI_SSH"
  else
    warn "ssh key login to $PI_SSH failed" "check the Pi is on, then: ssh-copy-id $PI_SSH"
  fi
fi

if [ "$FAILED" -gt 0 ]; then
  echo "doctor: $FAILED required check(s) failed"
  exit 1
fi
echo "doctor: all required checks passed"
