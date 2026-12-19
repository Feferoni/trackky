#!/usr/bin/env bash
# Tests scripts/deps.sh with fake curl, docker, go, govulncheck and mise on PATH. No network.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEPS="$ROOT/scripts/deps.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
FAILURES=0
pass() { echo "PASS: $1"; }
fail() { echo "FAIL: $1"; FAILURES=$((FAILURES + 1)); }

BIN="$TMP/bin"; FX="$TMP/repo"
mkdir -p "$BIN" "$FX/server" "$FX/android/gradle" "$FX/deploy/grafana"
printf 'module x\n\ngo 1.27\n' > "$FX/server/go.mod"
cat > "$FX/android/gradle/libs.versions.toml" <<'EOT'
[versions]
agp = "9.5.3"
coreKtx = "1.19.0"
junit = "4.13.2"
timber = "5.0.1"
okhttp = "5.5.1"

[libraries]
androidx-core-ktx = { module = "androidx.core:core-ktx", version.ref = "coreKtx" }
androidx-compose-ui = { module = "androidx.compose.ui:ui" }
junit = { module = "junit:junit", version.ref = "junit" }
timber = { module = "com.jakewharton.timber:timber", version.ref = "timber" }
okhttp = { module = "com.squareup.okhttp3:okhttp", version.ref = "okhttp" }

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
EOT
OLD=sha256:1111111111111111111111111111111111111111111111111111111111111111
SAME=sha256:2222222222222222222222222222222222222222222222222222222222222222
cat > "$FX/server/Dockerfile" <<EOT
FROM --platform=\$BUILDPLATFORM golang:1.27-alpine@$OLD AS build
FROM gcr.io/distroless/static-debian12:nonroot@$SAME
EOT
cat > "$FX/deploy/docker-compose.yml" <<EOT
services:
  caddy:
    image: caddy:2-alpine@$SAME
  server:
    image: \${TRACKKY_SERVER_IMAGE:-trackky-server:local}
EOT

cat > "$BIN/curl" <<'EOT'
#!/usr/bin/env bash
out=""; url=""
while [ $# -gt 0 ]; do
  case "$1" in -o) out="$2"; shift ;; -*) ;; *) url="$1" ;; esac
  shift
done
echo "curl $url" >> "$FAKE_STATE/calls"
[ "${FAKE_NET:-1}" = 1 ] || exit 6
meta() { printf '<metadata><versioning><versions>\n'; for v in "$@"; do printf '<version>%s</version>\n' "$v"; done; printf '</versions></versioning></metadata>\n'; }
case "$url" in
  */androidx/core/core-ktx/*) meta 1.18.0 1.19.0 1.20.0 1.20.1 1.21.0-alpha01 1.21.0-rc01 > "$out" ;;
  */junit/junit/*) meta 4.12 4.13.2 5.0.0-M1 > "$out" ;;
  */jakewharton/timber/*) exit 22 ;;
  */com/squareup/okhttp3/okhttp/*) meta 5.5.0 5.5.1 5.6.0-beta01 > "$out" ;;
  */com/android/application/*) meta 9.5.3 9.6.0-alpha02 > "$out" ;;
  *) exit 22 ;;
esac
EOT
cat > "$BIN/docker" <<'EOT'
#!/usr/bin/env bash
echo "docker $*" >> "$FAKE_STATE/calls"
[ "$1 $2 $3" = "buildx imagetools inspect" ] || exit 0
[ "${FAKE_NET:-1}" = 1 ] || { echo "ERROR: failed to resolve: dial tcp: lookup registry-1.docker.io: no such host" >&2; exit 1; }
case "$4" in
  golang:*) echo "Name:      docker.io/library/$4"; echo "MediaType: application/vnd.oci.image.index.v1+json"; echo "Digest:    sha256:3333333333333333333333333333333333333333333333333333333333333333" ;;
  *) echo "Name: $4"; echo "MediaType: application/vnd.oci.image.index.v1+json"; echo "Digest:    sha256:2222222222222222222222222222222222222222222222222222222222222222" ;;
esac
EOT
cat > "$BIN/go" <<'EOT'
#!/usr/bin/env bash
echo "go $*" >> "$FAKE_STATE/calls"
[ "${FAKE_NET:-1}" = 1 ] || { echo "go: modernc.org/sqlite: Get proxy: dial tcp: lookup proxy.golang.org: no such host" >&2; exit 1; }
echo "modernc.org/sqlite v1.40.0 -> v1.41.2"
echo "github.com/google/uuid v1.6.0"
EOT
cat > "$BIN/govulncheck" <<'EOT'
#!/usr/bin/env bash
echo "govulncheck $*" >> "$FAKE_STATE/calls"
if [ "${FAKE_VULN:-0}" = 1 ]; then echo "Vulnerability #1: GO-2026-0001"; exit 3; fi
echo "No vulnerabilities found."
EOT
cat > "$BIN/mise" <<'EOT'
#!/usr/bin/env bash
echo "mise $*" >> "$FAKE_STATE/calls"
echo "go  1.27.5  1.27.6"
EOT
chmod +x "$BIN"/*

run() {
  local envs=()
  while [ "$1" != -- ]; do envs+=("$1"); shift; done; shift
  mkdir -p "$TMP/state"; : > "$TMP/state/calls"
  set +e
  OUT="$(env "${envs[@]}" FAKE_STATE="$TMP/state" PATH="$BIN:/usr/bin:/bin" DEPS_ROOT="$FX" \
    DEPS_GOOGLE_MAVEN=https://g.test DEPS_MAVEN_CENTRAL=https://c.test DEPS_PLUGIN_PORTAL=https://p.test "$DEPS" "$@" 2>&1)"
  RC=$?
  set -e
}
yes_if() { if [ "$2" -eq 0 ]; then pass "$1"; else fail "$1"; printf '    %s\n' "${OUT//$'\n'/$'\n    '}"; fi; }
out_has() { case "$OUT" in *"$1"*) return 0 ;; *) return 1 ;; esac; }
called() { grep -q "$1" "$TMP/state/calls"; }
cp -R "$FX" "$TMP/repo.orig"

run X=1 --
yes_if "online: exits 0 (rc=$RC)" "$RC"
out_has "↑ androidx.core:core-ktx 1.19.0 -> 1.20.1" && r=0 || r=1; yes_if "maven: newest stable wins over alpha/rc" "$r"
out_has "1.21.0" && r=1 || r=0; yes_if "maven: pre-release versions ignored" "$r"
out_has "✓ junit:junit 4.13.2" && r=0 || r=1; yes_if "maven: current stable is reported as up to date (milestone ignored)" "$r"
out_has "✓ com.squareup.okhttp3:okhttp 5.5.1" && r=0 || r=1; yes_if "maven: beta ignored" "$r"
out_has "✓ com.android.application 9.5.3" && r=0 || r=1; yes_if "plugin: resolved through the plugin marker artifact" "$r"
out_has "✗ com.jakewharton.timber:timber 5.0.1: could not fetch" && r=0 || r=1; yes_if "maven: a failed lookup is reported per item" "$r"
out_has "compose.ui" && r=1 || r=0; yes_if "libraries without version.ref (BOM managed) are skipped" "$r"
called 'curl https://g.test/androidx/core/core-ktx/maven-metadata.xml' && r=0 || r=1; yes_if "androidx goes to Google Maven" "$r"
called 'curl https://c.test/junit/junit/maven-metadata.xml' && r=0 || r=1; yes_if "other groups go to Maven Central" "$r"
out_has "↑ modernc.org/sqlite v1.40.0 -> v1.41.2" && r=0 || r=1; yes_if "go: update is listed" "$r"
out_has "uuid" && r=1 || r=0; yes_if "go: up-to-date modules are not listed" "$r"
called 'go list -m -u' && r=0 || r=1; yes_if "go: uses go list -m -u" "$r"
out_has "↑ golang:1.27-alpine: tag now points at sha256:3333" && r=0 || r=1; yes_if "docker: changed digest is reported" "$r"
out_has "✓ caddy:2-alpine unchanged" && out_has "✓ gcr.io/distroless/static-debian12:nonroot unchanged" && r=0 || r=1; yes_if "docker: same digest is reported unchanged" "$r"
called 'imagetools inspect golang:1.27-alpine$' && r=0 || r=1; yes_if "docker: inspects the tag, not the digest" "$r"
out_has "trackky-server:local" && r=1 || r=0; yes_if "docker: unpinned images are ignored" "$r"
called 'mise outdated --bump' && r=0 || r=1; yes_if "mise outdated is run" "$r"
called 'govulncheck ./...' && out_has "No vulnerabilities found." && r=0 || r=1; yes_if "govulncheck is run" "$r"
diff -r "$FX" "$TMP/repo.orig" >/dev/null && r=0 || r=1; yes_if "report only: no file was changed" "$r"
grep -qE '^(rm|git (add|commit|push))' "$TMP/state/calls" && r=1 || r=0; yes_if "report only: nothing written or pushed" "$r"

run FAKE_NET=0 --
yes_if "offline: still exits 0 (rc=$RC)" "$RC"
out_has "✗ androidx.core:core-ktx 1.19.0: could not fetch" && r=0 || r=1; yes_if "offline: each maven item is reported" "$r"
out_has "✗ golang:1.27-alpine: inspect failed" && r=0 || r=1; yes_if "offline: each docker image is reported" "$r"
out_has "✗ go list failed" && r=0 || r=1; yes_if "offline: go list failure is reported" "$r"
out_has "== mise tools" && r=0 || r=1; yes_if "offline: later sections still run" "$r"

run FAKE_VULN=1 --
[ "$RC" -eq 1 ] && r=0 || r=1; yes_if "vulnerabilities: exit 1 (rc=$RC)" "$r"
out_has "GO-2026-0001" && r=0 || r=1; yes_if "vulnerabilities: output shown" "$r"
out_has "== Docker images" && r=0 || r=1; yes_if "vulnerabilities: other sections still run" "$r"

run X=1 -- --bogus
[ "$RC" -eq 2 ] && r=0 || r=1; yes_if "bad flag exits 2" "$r"

if [ "$FAILURES" -gt 0 ]; then echo "test-deps: $FAILURES check(s) FAILED"; exit 1; fi
echo "test-deps: all checks passed"
