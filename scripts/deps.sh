#!/usr/bin/env bash
# Report-only dependency check (never edits files). Run it as `mise run deps`.
#   1. govulncheck on the server
#   2. newer versions of the server's direct Go modules
#   3. newer stable versions for android/gradle/libs.versions.toml (Google Maven, Maven Central,
#      Gradle plugin portal; no Gradle plugin, just curl)
#   4. whether the tag of each docker image pinned by digest now points at another digest
#   5. mise outdated --bump
# A failed lookup is reported for that item and does not stop the others.
# Exit status: 1 if govulncheck found vulnerabilities, else 0.
# Overrides (tests): DEPS_ROOT (repo root), DEPS_GOOGLE_MAVEN, DEPS_MAVEN_CENTRAL, DEPS_PLUGIN_PORTAL.
set -uo pipefail

ROOT="${DEPS_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
GOOGLE="${DEPS_GOOGLE_MAVEN:-https://dl.google.com/dl/android/maven2}"
CENTRAL="${DEPS_MAVEN_CENTRAL:-https://repo.maven.apache.org/maven2}"
PORTAL="${DEPS_PLUGIN_PORTAL:-https://plugins.gradle.org/m2}"
TOML="$ROOT/android/gradle/libs.versions.toml"
EXIT=0

case "${1:-}" in
  "") ;;
  -h|--help) echo "usage: scripts/deps.sh   (report only)"; exit 0 ;;
  *) echo "usage: scripts/deps.sh" >&2; exit 2 ;;
esac

have() { command -v "$1" >/dev/null 2>&1; }
section() { printf '\n== %s\n' "$1"; }

# --- 1. govulncheck
section "Go vulnerabilities (govulncheck)"
if [ ! -f "$ROOT/server/go.mod" ]; then
  echo "  skipped: server/go.mod not found"
elif ! have govulncheck; then
  echo "  skipped: govulncheck not installed (mise install)"
else
  if out="$(cd "$ROOT/server" && govulncheck ./... 2>&1)"; then
    printf '%s\n' "$out" | sed 's/^/  /'
  else
    rc=$?
    printf '%s\n' "$out" | sed 's/^/  /'
    echo "  ✗ govulncheck exited $rc (vulnerabilities found, or the vulnerability database could not be reached)"
    EXIT=1
  fi
fi

# --- 2. Go modules
section "Go module updates (direct dependencies)"
if [ ! -f "$ROOT/server/go.mod" ] || ! have go; then
  echo "  skipped: go or server/go.mod missing"
elif out="$(cd "$ROOT/server" && go list -m -u -f '{{if and (not .Indirect) (not .Main)}}{{.Path}} {{.Version}}{{if .Update}} -> {{.Update.Version}}{{end}}{{end}}' all 2>&1)"; then
  newer="$(printf '%s\n' "$out" | grep -- '->' || true)"
  if [ -n "$newer" ]; then printf '%s\n' "$newer" | sed 's/^/  ↑ /'; else echo "  ✓ all direct modules are current"; fi
else
  echo "  ✗ go list failed (offline?): $(printf '%s' "$out" | tail -n 1)"
fi

# --- 3. Android versions
# stable_latest FILE: highest version in a maven-metadata.xml with only digits and dots.
stable_latest() {
  grep -oE '<version>[^<]+</version>' "$1" | sed -E 's#</?version>##g' \
    | grep -E '^[0-9]+(\.[0-9]+)*$' | sort -V | tail -n 1
}

# check_artifact LABEL BASE-URL PATH CURRENT
check_artifact() {
  local label="$1" base="$2" path="$3" cur="$4" tmp latest
  tmp="$(mktemp)"
  if ! curl -fsS --max-time 20 -o "$tmp" "$base/$path/maven-metadata.xml" 2>/dev/null; then
    rm -f "$tmp"; return 1
  fi
  latest="$(stable_latest "$tmp")"
  rm -f "$tmp"
  if [ -z "$latest" ]; then echo "  ? $label $cur: no stable version in the metadata"; return 0; fi
  if [ "$latest" != "$cur" ] && [ "$(printf '%s\n%s\n' "$cur" "$latest" | sort -V | tail -n 1)" = "$latest" ]; then
    echo "  ↑ $label $cur -> $latest"
  else
    echo "  ✓ $label $cur"
  fi
}

# android_entries: lines "kind<TAB>name<TAB>version" from the catalog ([libraries] and [plugins] with version.ref).
android_entries() {
  awk '
    /^\[/ { sect = $0; next }
    /^[ \t]*#/ || NF == 0 { next }
    sect == "[versions]" {
      if (match($0, /^[A-Za-z0-9_.-]+/)) { k = substr($0, RSTART, RLENGTH) }
      if (match($0, /"[^"]*"/)) { ver[k] = substr($0, RSTART + 1, RLENGTH - 2) }
    }
    sect == "[libraries]" || sect == "[plugins]" {
      name = ""; ref = ""
      if (sect == "[libraries]" && match($0, /module *= *"[^"]*"/)) { s = substr($0, RSTART, RLENGTH); sub(/^module *= *"/, "", s); sub(/"$/, "", s); name = s }
      if (sect == "[plugins]" && match($0, /id *= *"[^"]*"/)) { s = substr($0, RSTART, RLENGTH); sub(/^id *= *"/, "", s); sub(/"$/, "", s); name = s }
      if (match($0, /version\.ref *= *"[^"]*"/)) { s = substr($0, RSTART, RLENGTH); sub(/^version\.ref *= *"/, "", s); sub(/"$/, "", s); ref = s }
      if (name != "" && ref != "") { n++; kind[n] = (sect == "[libraries]" ? "lib" : "plugin"); nm[n] = name; rf[n] = ref }
    }
    END { for (i = 1; i <= n; i++) if (rf[i] in ver) printf "%s\t%s\t%s\n", kind[i], nm[i], ver[rf[i]] }
  ' "$TOML"
}

section "Android dependencies (libs.versions.toml, stable versions only)"
if [ ! -f "$TOML" ]; then
  echo "  skipped: $TOML not found"
elif ! have curl; then
  echo "  skipped: curl not installed"
else
  seen=""
  while IFS=$'\t' read -r kind name cur; do
    key="$kind:$name:$cur"
    case "$seen" in *"|$key|"*) continue ;; esac
    seen="$seen|$key|"
    if [ "$kind" = lib ]; then
      group="${name%%:*}"; artifact="${name##*:}"
      path="$(printf '%s' "$group" | tr . /)/$artifact"
      case "$group" in
        androidx.*|com.android.*|com.google.android.*) bases=("$GOOGLE" "$CENTRAL") ;;
        *) bases=("$CENTRAL" "$GOOGLE") ;;
      esac
    else
      path="$(printf '%s' "$name" | tr . /)/$name.gradle.plugin"
      case "$name" in
        com.android.*) bases=("$GOOGLE" "$PORTAL") ;;
        *) bases=("$PORTAL" "$CENTRAL") ;;
      esac
    fi
    found=0
    for b in "${bases[@]}"; do
      if check_artifact "$name" "$b" "$path" "$cur"; then found=1; break; fi
    done
    [ "$found" -eq 1 ] || echo "  ✗ $name $cur: could not fetch version metadata (offline, or not published where expected)"
  done < <(android_entries)
fi

# --- 4. Docker images pinned by digest
section "Docker images pinned by digest"
if ! have docker; then
  echo "  skipped: docker not installed"
else
  refs="$(cd "$ROOT" && { find deploy server -type f \( -name 'Dockerfile*' -o -name 'docker-compose*.yml' \) 2>/dev/null | sort | xargs grep -hoE '[A-Za-z0-9._/-]+(:[A-Za-z0-9._-]+)?@sha256:[0-9a-f]{64}' 2>/dev/null; } | sort -u)"
  if [ -z "$refs" ]; then
    echo "  no digest-pinned images found"
  else
    while IFS= read -r ref; do
      tagref="${ref%@*}"; pinned="${ref##*@}"
      if out="$(docker buildx imagetools inspect "$tagref" 2>&1)"; then
        current="$(printf '%s\n' "$out" | awk '/^Digest:/ {print $2; exit}')"
        if [ -z "$current" ]; then
          echo "  ✗ $tagref: no digest in the inspect output"
        elif [ "$current" = "$pinned" ]; then
          echo "  ✓ $tagref unchanged"
        else
          echo "  ↑ $tagref: tag now points at $current (pinned $pinned)"
        fi
      else
        echo "  ✗ $tagref: inspect failed (offline?): $(printf '%s' "$out" | tail -n 1)"
      fi
    done <<<"$refs"
  fi
fi

# --- 5. mise tools
section "mise tools (mise outdated --bump)"
if ! have mise; then
  echo "  skipped: mise not installed"
else
  (cd "$ROOT" && mise outdated --bump 2>&1) | sed 's/^/  /' || true
fi

exit "$EXIT"
