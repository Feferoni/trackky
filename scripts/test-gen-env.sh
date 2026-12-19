#!/usr/bin/env bash
# Tests deploy/scripts/gen-env.sh without ever printing secrets: the generated file is checked
# by key names (cut -d= -f1), mode, `docker compose config -q`, and the refusal to overwrite.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
GEN="$ROOT/deploy/scripts/gen-env.sh"
COMPOSE_FILE="$ROOT/deploy/docker-compose.yml"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
FAILURES=0
pass() { echo "PASS: $1"; }
fail() { echo "FAIL: $1"; FAILURES=$((FAILURES + 1)); }

OUT="$TMP/test.env"
if TRACKKY_HOST=192.168.1.50 "$GEN" "$OUT" >"$TMP/gen.log" 2>&1; then pass "gen-env writes the file"; else fail "gen-env writes the file"; cat "$TMP/gen.log"; fi

[ "$(stat -c %a "$OUT")" = 600 ] && pass "file mode is 600" || fail "file mode is 600"

# Every ${VAR:?...} in the compose file must be a key in the generated file.
required="$(grep -o '\${[A-Z_]*:?' "$COMPOSE_FILE" | sed 's/^\${//; s/:?$//' | sort -u)"
keys="$(grep -v '^#' "$OUT" | grep '=' | cut -d= -f1 | sort -u)"
[ -n "$required" ] || fail "found required variables in the compose file"
missing="$(comm -23 <(printf '%s\n' "$required") <(printf '%s\n' "$keys") | tr '\n' ' ')"
[ -z "$missing" ] && pass "all required compose variables are keys: $(echo $required)" || fail "missing required keys: $missing"

# Every key written must be one the compose file references (catches typos).
unknown=""
for k in $(grep -v '^#' "$OUT" | grep '=' | cut -d= -f1); do
  grep -q "\${${k}[:}-]" "$COMPOSE_FILE" || unknown="$unknown $k"
done
[ -z "$unknown" ] && pass "no unknown keys" || fail "keys not used by compose:$unknown"

if docker compose -f "$COMPOSE_FILE" --env-file "$OUT" config -q >"$TMP/cfg.log" 2>&1; then pass "docker compose config -q accepts the file"
else fail "docker compose config -q accepts the file"; sed 's/=.*/=<hidden>/' "$TMP/cfg.log" | head -5; fi

# Secrets: right length and different on every run (compare without printing).
tok="$(grep '^API_TOKEN=' "$OUT" | cut -d= -f2)"
[ "${#tok}" = 64 ] && pass "API_TOKEN is 64 hex chars (32 bytes)" || fail "API_TOKEN is 64 hex chars (32 bytes)"
case "$tok" in *[!0-9a-f]*) fail "API_TOKEN is hex" ;; *) pass "API_TOKEN is hex" ;; esac
TRACKKY_HOST=192.168.1.50 "$GEN" "$TMP/second.env" >/dev/null 2>&1
[ "$tok" != "$(grep '^API_TOKEN=' "$TMP/second.env" | cut -d= -f2)" ] && pass "token differs between runs" || fail "token differs between runs"
unset tok

# Refuses to overwrite (file and symlink), leaving the file untouched.
before="$(sha256sum "$OUT" | cut -d' ' -f1)"
if "$GEN" "$OUT" >/dev/null 2>"$TMP/err.log"; then fail "refuses to overwrite an existing file"
elif grep -q 'not overwriting' "$TMP/err.log" && [ "$before" = "$(sha256sum "$OUT" | cut -d' ' -f1)" ]; then pass "refuses to overwrite an existing file"
else fail "refuses to overwrite an existing file"; fi
ln -s "$OUT" "$TMP/link.env"
"$GEN" "$TMP/link.env" >/dev/null 2>&1 && fail "refuses to write through a symlink" || pass "refuses to write through a symlink"

# Bad host is rejected.
TRACKKY_HOST='a b;c' "$GEN" "$TMP/bad.env" >/dev/null 2>&1 && fail "rejects an invalid TRACKKY_HOST" || pass "rejects an invalid TRACKKY_HOST"
[ ! -e "$TMP/bad.env" ] && pass "no file left after a rejected host" || fail "no file left after a rejected host"

if [ "$FAILURES" -gt 0 ]; then echo "test-gen-env: $FAILURES check(s) FAILED"; exit 1; fi
echo "test-gen-env: all checks passed"
