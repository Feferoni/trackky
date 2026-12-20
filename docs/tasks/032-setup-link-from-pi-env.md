# 032 setup-link-from-pi-env

## Goal
`trk pi qr` and `trk android setup` build the setup link from the **Pi's** `$PI_DIR/.env`, read over ssh, not the PC's
root `.env`. The Pi is the source of truth for `TRACKKY_HOST`, `API_TOKEN` and `HTTPS_PORT`. Today a PC with no or an
old `.env` fails with "has no [TRACKKY_HOST API_TOKEN]". Worse, the error tells the user to run `env:gen`, which would
make a token that doesn't match the Pi's.

## Scope
- In: `tools/trk/internal/pi/qr.go` and its tests, the part of `tools/trk/internal/cli` that wires `pi qr` and `android setup`
  (only the env-source flags and messages), and `docs/pi-setup.md` section 6.
- Out: everything else, including `env gen`'s behaviour.

## Acceptance criteria
- By default the values come from the Pi. One ssh command prints only those three keys:
  `grep -E '^(TRACKKY_HOST|API_TOKEN|HTTPS_PORT)=' "$PI_DIR/.env"`.
  - Parsing follows the same quoting rules as `internal/envfile`.
  - The token is registered as a runner `Secret`, so it never appears in verbose output, errors or logs.
  - Nothing is written to disk.
- `--env-file <path>` still reads a local file instead (used by tests and offline use).
- Missing keys on the Pi give a clear error naming the Pi path and the missing keys, and pointing to `mise run pi:setup`.
  An error must never suggest `env:gen` when the source is the Pi.
- If the PC's `.env` is used (`--env-file`) and its token differs from the Pi's, nothing checks it (no extra ssh call);
  that's documented.
- Fake-runner tests:
  - values from the Pi;
  - a missing key;
  - an ssh failure;
  - the token is absent from stdout, stderr and verbose output;
  - `--env-file` overrides the Pi;
  - `android setup` still checks the phone before contacting the Pi.

## Verify
- `CAP_MEM=6G ~/.local/bin/capped ~/.local/bin/mise run tools:test && ~/.local/bin/mise run tools:lint`

## Depends on
029, 030. It runs after 015, which is editing `tools/trk/internal/cli`.
