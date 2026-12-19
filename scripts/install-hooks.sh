#!/usr/bin/env bash
# Point git at the tracked hooks in scripts/hooks. Touches only core.hooksPath.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
chmod +x "$ROOT/scripts/hooks/"*
git -C "$ROOT" config core.hooksPath scripts/hooks
echo "core.hooksPath set to scripts/hooks"
