#!/usr/bin/env bash
# Drive the Raspberry Pi stack from the PC over ssh. Settings (PI_SSH, PI_REPO) come from the
# git-ignored scripts/local.conf (see scripts/local.conf.example). Never pushes.
#   pi.sh update          refuse if local master is ahead of origin/master, then run
#                         deploy/scripts/update.sh on the Pi
#   pi.sh status          docker compose ps on the Pi
#   pi.sh logs [service]  last 100 log lines (default: all services)
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CONF="${TRACKKY_LOCAL_CONF:-$ROOT/scripts/local.conf}"

usage() {
  cat <<'EOT'
usage: scripts/pi.sh update | status | logs [service]
Needs scripts/local.conf with PI_SSH and PI_REPO (copy scripts/local.conf.example).
Exit codes: 0 ok, 1 failure (or unpushed commits), 2 usage or missing config.
EOT
}

cmd="${1:-}"
case "$cmd" in
  -h|--help|help) usage; exit 0 ;;
  update|status|logs) shift ;;
  *) usage >&2; exit 2 ;;
esac

if [ ! -f "$CONF" ]; then
  echo "pi: $CONF not found; copy scripts/local.conf.example to scripts/local.conf and edit it" >&2
  exit 2
fi
# Parsed, not sourced: a `~` in PI_REPO must reach the Pi's shell unexpanded.
PI_SSH="$(sed -n 's/^PI_SSH=//p' "$CONF" | tail -n 1)"
PI_REPO="$(sed -n 's/^PI_REPO=//p' "$CONF" | tail -n 1)"
[ -n "$PI_SSH" ] || { echo "pi: PI_SSH is not set in $CONF" >&2; exit 2; }
[ -n "$PI_REPO" ] || { echo "pi: PI_REPO is not set in $CONF" >&2; exit 2; }
case "$PI_SSH$PI_REPO" in *[!A-Za-z0-9@._:/~-]*) echo "pi: PI_SSH/PI_REPO contain unexpected characters" >&2; exit 2 ;; esac

# PI_REPO may start with ~: leave it unexpanded locally so the Pi's shell expands it.
remote() { ssh -o BatchMode=yes -o ConnectTimeout=10 "$PI_SSH" "$@"; }

case "$cmd" in
  update)
    git -C "$ROOT" fetch origin master >/dev/null 2>&1 || echo "pi: warning: git fetch failed, comparing with the last known origin/master" >&2
    ahead="$(git -C "$ROOT" rev-list --count origin/master..master 2>/dev/null || echo 0)"
    if [ "$ahead" != 0 ]; then
      echo "pi: local master is $ahead commit(s) ahead of origin/master: push first (the Pi pulls from GitHub)" >&2
      exit 1
    fi
    remote "cd $PI_REPO && deploy/scripts/update.sh"
    ;;
  status)
    remote "cd $PI_REPO/deploy && docker compose ps"
    ;;
  logs)
    svc="${1:-}"
    case "$svc" in *[!a-z0-9-]*) echo "pi: bad service name" >&2; exit 2 ;; esac
    remote "cd $PI_REPO/deploy && docker compose logs --no-color --tail 100 $svc"
    ;;
esac
