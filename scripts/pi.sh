#!/usr/bin/env bash
# Drive the Raspberry Pi stack from the PC over ssh. Settings (PI_SSH, PI_REPO) come from the
# environment: `mise run pi:update` sets them from mise.toml / mise.local.toml. Never pushes.
#   pi.sh update          refuse if local master is ahead of origin/master, then run
#                         deploy/scripts/update.sh on the Pi
#   pi.sh status          docker compose ps on the Pi
#   pi.sh logs [service]  last 100 log lines (default: all services)
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

usage() {
  cat <<'EOT'
usage: scripts/pi.sh update | status | logs [service]
Needs PI_SSH and PI_REPO in the environment (mise sets them; see mise.local.toml.example).
Exit codes: 0 ok, 1 failure (or unpushed commits), 2 usage or missing config.
EOT
}

cmd="${1:-}"
case "$cmd" in
  -h|--help|help) usage; exit 0 ;;
  update|status|logs) shift ;;
  *) usage >&2; exit 2 ;;
esac

if [ -f "$ROOT/scripts/local.conf" ]; then
  echo "pi: scripts/local.conf is no longer read; move PI_SSH and PI_REPO to mise.local.toml (see mise.local.toml.example)" >&2
fi
# A `~` in PI_REPO is left unexpanded locally so the Pi's shell expands it.
[ -n "${PI_SSH:-}" ] || { echo "pi: PI_SSH is not set (set it in mise.local.toml, see mise.local.toml.example, and run via mise)" >&2; exit 2; }
[ -n "${PI_REPO:-}" ] || { echo "pi: PI_REPO is not set (see mise.toml)" >&2; exit 2; }
case "$PI_SSH$PI_REPO" in *[!A-Za-z0-9@._:/~-]*) echo "pi: PI_SSH/PI_REPO contain unexpected characters" >&2; exit 2 ;; esac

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
