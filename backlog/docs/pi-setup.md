---
id: doc-003
title: Raspberry Pi setup
created_date: '2026-12-20T14:30:00Z'
---
# Raspberry Pi setup

Runbook for running trackky (Caddy + server + Grafana) on a Raspberry Pi 4/5 with Raspberry
Pi OS Lite 64-bit or Debian arm64. LAN only: nothing is forwarded from the router.

How it works: **you build on the PC and ship to the Pi.** `mise run pi:deploy` builds arm64
images on the PC (no emulation needed), sends them over ssh, and starts them on the Pi. The Pi
never builds and never pulls our images, so there is nothing to compile there and no git
checkout. The Pi needs only Docker with the compose plugin, ssh key login, `zstd` and `rsync`
(and `curl`).

## 1. OS and basics (on the Pi)

```sh
sudo apt update && sudo apt full-upgrade -y
sudo apt install -y openssl ufw unattended-upgrades zstd rsync curl
sudo dpkg-reconfigure -plow unattended-upgrades   # automatic security updates
sudo reboot
```

Use SSH keys and disable password logins (`PasswordAuthentication no` in
`/etc/ssh/sshd_config.d/`) once your key works. From the PC: `ssh-copy-id user@<pi-ip>`.

## 2. Docker (on the Pi)

```sh
curl -fsSL https://get.docker.com | sudo sh        # or the apt repo steps from docs.docker.com
sudo usermod -aG docker "$USER"                     # log out and in again
docker compose version                              # compose v2 plugin must be present
```

## 3. Fixed address (DHCP reservation)

The app connects to the Pi's IP, and the certificate is issued for it, so it must not change.
In the router's DHCP settings reserve the Pi's current address for its MAC (`ip -br link`,
`ip -4 addr`). Reboot the Pi and check the address is unchanged. If it ever changes, set the
new `TRACKKY_HOST` in `~/git/trackky/deploy/.env` on the Pi, run `mise run pi:deploy`, and re-pin the certificate in the app.

## 4. Firewall (ufw)

Replace `192.168.1.0/24` with your LAN subnet. Docker publishes ports by editing iptables
directly and bypasses ufw's rules for *published* ports, so the real protection is that only
Caddy publishes ports (443/80) and the router does not forward them; ufw still guards SSH and
everything else on the host.

```sh
sudo ufw default deny incoming
sudo ufw default allow outgoing
sudo ufw allow from 192.168.1.0/24 to any port 22 proto tcp
sudo ufw allow from 192.168.1.0/24 to any port 443 proto tcp
sudo ufw allow from 192.168.1.0/24 to any port 80 proto tcp
sudo ufw enable
sudo ufw status verbose
```

To also restrict the published ports, set `BIND_ADDR` in `~/git/trackky/deploy/.env` to the Pi's LAN IP.

## 5. First-time setup and deploy (from the PC)

On the PC (needs `zstd`, `rsync`, `docker buildx`; `mise run dev:doctor` checks):

```sh
cp mise.local.toml.example mise.local.toml     # set PI_SSH=user@<pi-ip>
mise run pi:setup
mise run pi:deploy
```

`pi:setup` is safe to run again. Step by step it:

1. checks over ssh that the Pi has docker, docker compose, zstd, rsync and curl. If something is
   missing it prints the `sudo apt install -y ...` command and stops; it never runs sudo itself;
2. checks that `$PI_REPO/deploy` exists (`PI_REPO`, default `~/git/trackky`, is the one Pi setting: a git clone
   of this repo on the Pi; the stack always runs from its `deploy/` folder). If not it stops: clone the repo there first;
3. settings file `$PI_REPO/deploy/.env`: **an existing one is kept and never moved, copied or rewritten.** If it is
   missing, setup stops and shows the path and two choices: `mise run pi:setup -- --generate-env` (fresh random
   32-byte `API_TOKEN` and Grafana password, written without overwriting; a phone that is already set up needs the
   new token) or create the file by hand. It prints only key names, never values, and flags
   keys trackky does not use any more (ignored). Read the token for the app with
   `ssh user@<pi-ip> grep ^API_TOKEN= ~/git/trackky/deploy/.env`; the Grafana login is `admin` plus
   `GRAFANA_ADMIN_PASSWORD`;
4. creates an empty `release.env` (the deployed image tag lives there);
5. installs the nightly backup timer as a systemd *user* unit that runs `$PI_REPO/deploy/trk backup`.
   If `systemctl --user` or `loginctl enable-linger` is refused it warns and prints the command.
   An old system-wide `trackky-backup.timer` is reported (disable it, or backups run twice).

`pi:deploy` (flags: `--dirty` to deploy uncommitted changes, `--skip-tests`) step by step:

1. refuses a dirty working tree unless `--dirty` (the image tag then ends in `-dirty`);
   the tag is the short commit;
2. runs `mise run server:test` and `mise run tools:test` (unless `--skip-tests`);
3. checks `$PI_REPO/deploy/.env` exists on the Pi (else: run `pi:setup`);
4. builds `trackky-server:<tag>` and `trackky-grafana:<tag>` for `linux/arm64` with
   `docker buildx` (the Grafana image carries the dashboards, so the dashboard always matches
   the server it was deployed with);
5. for each image: skips it if the Pi already has that image ID, else
   `docker save | zstd | ssh ... 'zstd -d | docker load'`;
6. cross-compiles `trk` for arm64 and rsyncs the bundle (compose file, Caddyfile, systemd units,
   `trk`) into `$PI_REPO/deploy`; `.env` and `release.env` are never overwritten. The compose file, Caddyfile and
   units are the tracked files of the checkout; if that leaves them different from the Pi's git state, deploy prints
   one info line ("the Pi's checkout differs from the deployed files; `git pull` on the Pi to match"), not an error.
   `deploy/release.env` and `deploy/trk` are git-ignored;
7. writes `TRACKKY_TAG=<tag>` to `$PI_REPO/deploy/release.env`, the previous value kept as `PREVIOUS_TAG`;
8. runs `docker compose up -d --remove-orphans` on the Pi (nothing is built or pulled);
9. waits up to 120 s (`TRK_WAIT_SECONDS`) for the server container to be healthy and for Caddy
   to serve `/api/health`, then prints `compose ps`, the health JSON and the deployed tag.
   On failure it prints the last 50 log lines of the services and the rollback command, and
   exits 1.

```sh
mise run pi:status         # deployed tag, previous tag, compose ps
mise run pi:logs caddy     # last 100 lines, one service or all
mise run pi:rollback       # back to PREVIOUS_TAG (its images stay on the Pi), then health check
```

Grafana is at `https://<pi-ip>/` (user `admin`). It reads the database read-only. The containers
restart automatically after a reboot (`restart: unless-stopped`). Database migrations run at
server start and are logged: take a backup first (below) when an update includes a migration.
Base images are pinned by digest; updating a digest is a reviewed change in
`deploy/docker-compose.yml` and the Dockerfiles. Caddy's image is pulled once, by digest.

## 6. Set up the phone (QR code or adb link)

Caddy uses its own internal CA (`tls internal`), so no browser or phone trusts it by default;
the app pins the CA's root certificate instead. The easiest way to give the phone the server
address, the API token and that pin in one step is a **setup link**, from the PC. The Pi is the source of
truth: `trk` reads `TRACKKY_HOST`, `HTTPS_PORT` and `API_TOKEN` from `$PI_REPO/deploy/.env` over ssh (only those three
keys plus the optional `TRACKKY_REMOTE_HOST`, nothing is written to disk) and takes the root fingerprint from the Pi too. The PC needs no `.env` for this.
With `--env-file <path>` (after `--`, e.g. `mise run pi:qr -- --env-file x.env`) a local file is used instead; its
token is not checked against the Pi's, so a stale file gives a link the server rejects. If the Pi's `.env` lacks
a key, run `mise run pi:setup`.

- **QR code:** `mise run pi:qr` prints a QR code in the terminal. On the phone open
  Settings > Sync > **Scan QR code** and scan it. (`mise run pi:qr -- --show-link` also prints the link.)
- **adb:** with the phone connected (`mise run android:connect`), `mise run android:setup:release` (or `:debug`) sends the
  same link to the app.

**Trusting the certificate in browsers (optional).** The app pins the CA by itself. For browsers (the admin page,
Grafana, saving passwords) install the same root CA once per device. The admin page's Certificate page (above) shows the steps. Two
commands do it for you; both read the certificate from the Pi over ssh (not the network), print its SHA-256 and accept
`-- --sha256 <fingerprint>` (as shown on the Certificate page) to refuse a certificate that does not match:

- `mise run ca:install:windows` (only from WSL): adds it to your Windows user's *Trusted Root Certification Authorities* with
  `certutil.exe -user -addstore Root` after writing it to the Windows temp folder (removed afterwards). Windows asks once;
  answer Yes. Running it again says "Already installed". Restart the browser. Firefox has its own store (tick *Trust this CA to
  identify websites* when it asks).
- `mise run android:ca`: with the phone connected (`android:connect` conventions), copies it to `/sdcard/Download/trackky-ca.crt`
  and opens the security settings (`am start -a android.settings.SECURITY_SETTINGS`). Android does not let a program install a CA, so
  finish on the phone: Encryption and credentials > Install a certificate > CA certificate > Install anyway > `trackky-ca.crt`.

Either way the app shows the server, port and CA fingerprint and **nothing is saved until you tap
Confirm**. After Confirm it downloads `/trackky-ca.crt`, refuses (and saves nothing) if its SHA-256 is
not the one in the link, then saves the address, the token (encrypted) and the pin, asks for local
network access if needed, switches sync on and runs a test sync. Do not share the QR code or the
link: they contain the API token.

Link format (version 1), none repeated, no others; `remote` is optional, the rest required:

```
trackky://setup?v=1&url=<urlencoded https://host[:port]>&token=<64 hex>&ca=<64 hex SHA-256 of the root CA>[&remote=<urlencoded host[:port]>]
```

`remote` is the optional second address (section 10), written as `host[:port]` (the port is `HTTPS_PORT`, left out
when 443; an IPv6 literal in brackets). It is https only and needs an https `url` with `ca`. A link without it
still works, and applying it removes a remote address saved earlier.

`http://` urls are accepted only for a private address and only without `ca` (nothing to pin);
they also need "Allow plain HTTP" switched on in the Sync tab.

### Manual alternative (typing, and checking the fingerprint by eye)

Type the host, port and token in the Sync tab. On first connect the app shows the root CA's SHA-256
fingerprint; compare it with the Pi's, **before** confirming:

```sh
mise run pi:ca    # fingerprint and expiry of Caddy's root CA, read over ssh
```

Caddy renews its short-lived leaf certificate on its own; the root CA lives in the `caddy-data`
volume, so **do not delete that volume**.

## 7. Logs and troubleshooting

```sh
mise run pi:logs trackky-server        # JSON lines: request id, device, status, counts
mise run pi:status
mise run pi:deploy -- --verbose        # print every external command (never secrets)
```

Every sync carries an `X-Request-ID`; the app's Diagnostics screen shows it, the server logs
it, echoes it in the response and error bodies, and stores it in the `sync_log` table. Find one
request with `ssh user@<pi-ip> 'cd ~/git/trackky/deploy && docker compose --env-file .env --env-file release.env -f docker-compose.yml logs trackky-server' | grep <id>`.
Log level: `LOG_LEVEL` in `~/git/trackky/deploy/.env`, then `mise run pi:deploy`.

Common problems:

- *Charts are empty*: the dashboard and the server are out of step. Run `mise run pi:status` and
  redeploy; the Grafana image is versioned with the server image, so a deploy fixes both.
- *`pi:deploy` says cannot reach the Pi*: check `ssh -o BatchMode=yes user@<pi-ip> true`
  works without a password prompt, and `PI_SSH` in `mise.local.toml`.
- *`pi:deploy` says `.env` does not exist*: run `mise run pi:setup`.
- *Unhealthy after deploy*: read the printed logs; `mise run pi:rollback`.

## 8. Backups and restore

Backups use SQLite's online copy (`VACUUM INTO`) through the server binary
(`trackky-server -backup <path>`), so they are consistent while the server runs. They go to
the `backups` volume, named `trackky-<UTC timestamp>.db`; the newest `BACKUP_KEEP` (default 14,
set in `.env`) are kept. The nightly timer (03:15, randomized by up to 15 min, runs a missed
backup at next boot) is installed by `pi:setup`:

```sh
ssh user@<pi-ip>
systemctl --user list-timers trackky-backup.timer
~/git/trackky/deploy/trk backup --dir ~/git/trackky/deploy           # run one now; exit != 0 on failure
journalctl --user -u trackky-backup.service -n 20
```

The backups live on the same SD card/SSD as the data, so copy them elsewhere too:

```sh
cd ~/git/trackky/deploy && docker compose --env-file .env --env-file release.env -f docker-compose.yml \
  cp trackky-server:/backups ./backups-copy
```

**Restore** (replaces the live database; stops the server briefly), on the Pi:

```sh
~/git/trackky/deploy/trk restore --dir ~/git/trackky/deploy trackky-20261219T031500Z.db     # a name in the volume, or
~/git/trackky/deploy/trk restore --dir ~/git/trackky/deploy /path/to/a-backup.db            # a file on the Pi
```

It asks for confirmation (`--yes` skips it), stops `trackky-server`, copies the backup into the
data volume with a one-shot container, removes stale `-wal`/`-shm` files, starts the server and
waits for it to report healthy. Apps keep their local data and simply sync again.

Tests: the Go tests of `tools/trk` (`mise run tools:test`) and the docker test
`e2e/backup_e2e_test.go` (seed, backup, delete DB, restore, compare row counts; `mise run docker:test`).

## 9. Local stack on the PC

`mise run env:gen` writes `.env` in the repo root (fresh secrets, never printed), then
`mise run docker:up` builds and starts the stack here (it always rebuilds); `docker:logs`,
`docker:down`. The Pi uses the same compose file but runs the shipped images.

## 10. Remote access with Tailscale (optional)

Like the Home Assistant app, the phone can have two addresses: the **home address** (`TRACKKY_HOST`, the LAN
IP) and an optional **remote address** (the Pi's Tailscale IP `100.x.y.z` or its MagicDNS name
`pi.<tailnet>.ts.net`). A sync tries the address that worked last on the current network, then the other one;
only "could not connect" (refused, unreachable, connect timeout; the first try waits 3 s) moves on. An HTTP
answer (401, 500, ...) or a TLS failure is reported as it is and never falls back. The remote address is https
only and uses the same token. No ports are forwarded and no Wi-Fi name or location permission is used.

1. Install Tailscale on the Pi and sign in:

   ```sh
   curl -fsSL https://tailscale.com/install.sh | sh
   sudo tailscale up
   tailscale ip -4                   # the Pi's 100.x address; the MagicDNS name is in `tailscale status`
   ```

2. Install Tailscale on the phone and sign in to the same tailnet.
3. On the Pi, add the address to `$PI_REPO/deploy/.env` (default `~/git/trackky/deploy/.env`):

   ```sh
   TRACKKY_REMOTE_HOST=100.64.1.2    # or pi.tailnet-name.ts.net; empty or absent = no remote address
   ```

   `trk env gen` writes the key empty. Caddy then serves both host names from one site, so both leaf
   certificates come from the same root CA the app already pins: no second pin and no new trust prompt.
4. `mise run pi:deploy` (it restarts Caddy with the new variable). `mise run pi:status` now also reports
   health through the remote host.
5. `mise run pi:qr` and scan again: the link now carries `remote=`, the app shows it on the confirm screen
   and saves it with the rest. Or type it in Settings > Sync > **Remote address (optional)**.
   The Sync tab's status then reads "Last synced via home" or "via remote".

Keep ufw as is and add `sudo ufw allow in on tailscale0 to any port 443 proto tcp` (use your `HTTPS_PORT`) for the
tailnet interface. Keep the tailnet ACL limited to your own devices: anything on the tailnet that is allowed to
reach the Pi can reach the login page and the API (the token still protects the API). Do not enable Tailscale
Funnel (it publishes to the internet). Grafana is reachable through either host name and does not redirect to the other.

## 11. Security check

`mise run security:check` (on the PC) reads the whole setup and prints one PASS, WARN or FAIL line per check, with a
hint saying where to fix it. It changes nothing and never prints a secret (only lengths, modes and yes/no answers).
`-- --only pc|pi|phone` runs one section, `-- --json` prints JSON. The exit code is 1 if any check FAILs; WARNs don't
fail it. `mise run ci` runs the PC section; `full:deploy:*` prints the whole report at the end without changing its
exit code. The Pi section needs ssh to the Pi, the phone section a phone attached over adb (otherwise one WARN).

- **PC:** `pc.git.secrets` (no tracked `.env`, keystore, key or `release.properties`), `pc.git.tokens` (no token-like
  string in tracked files), `pc.gitignore`, `pc.gradle.verification` (dependency hashes are checked), `pc.keystore`
  (WARN while there is none; then modes 600/700, EC P-256 or RSA of at least 3072 bits, valid for over 5 years).
- **Pi:** `pc.ssh.key` (key login works), `pi.env.exists`, `pi.env.mode` (600, owned by the ssh user), `pi.env.keys`
  (required keys, `API_TOKEN` is 64 hex, Grafana password at least 16 characters and not `admin`), `pi.ssh.password`
  (asks sshd which methods it offers with a probe that sends no password: `BatchMode=yes`, `PreferredAuthentications=none`),
  `pi.ca.root` (valid over 1 year), `pi.ca.served` (`/trackky-ca.crt` is the root), `pi.tls.chain` (leaf verifies for
  `TRACKKY_HOST` and `TRACKKY_REMOTE_HOST`; Caddy's leaf certificates last 12 hours and renew themselves, so FAIL only below 1 hour left), `pi.tls.version` (TLS 1.0/1.1 refused),
  `pi.http.redirect`, `pi.api.auth` (no token gives 401; one unauthenticated request only), `pi.containers`
  (non-root, read-only, `no-new-privileges`, caps dropped, only Caddy publishes ports, Grafana's database mount
  read-only, images pinned by digest), `pi.backup` (timer enabled, linger on, last run succeeded and is under 48 hours old; a failure shows the last `trk:`
  line, and FAIL if the systemd user manager lacks the `docker` group, see below),
  `pi.tailscale.funnel` (off).
- **Backup troubleshooting:** if timer runs fail with `permission denied while trying to connect to the docker API`,
  the systemd user manager started before you joined the `docker` group. On the Pi:
  `sudo systemctl restart user@$(id -u).service   # or reboot`.
- **Phone:** `phone.release.signer` (the installed release app is signed with the PC's release certificate),
  `phone.release.debuggable`, `phone.debug.installed` (WARN if the debug app is installed too).

## 12. Admin helper (applies the admin page's requests)

The admin web page (section 13) runs in a hardened container with no Docker socket and no `.env`. It can only
drop a small request file into a spool directory. The **admin helper** is the one part that has Docker and `.env`
power. It runs on the Pi as a **systemd user unit** (`trackky-admin-agent.service`, outside Docker, same user as the
backup timer) and does only a fixed list of actions. `mise run pi:setup` installs and enables the unit and creates the
directories; `mise run pi:deploy` ships the arm64 `trk` binary it runs and restarts the unit. The helper polls the
spool every 2 seconds (not a systemd path unit: the same process also owns the 2-minute revert timer).

```
trk pi agent --dir ~/git/trackky/deploy        # what the unit runs (JSON logs on stderr: journalctl --user -u trackky-admin-agent)
trk pi agent admin-password --dir <deploy dir>  # reads a new admin page password from stdin; first password and recovery over ssh
```

First admin password, or recovery when it is lost (on the Pi; the password is not shown or logged):

```
cd ~/git/trackky/deploy && read -rs P && printf '%s\n' "$P" | ./trk pi agent admin-password --dir . ; unset P
```

**Spool layout** (under `$PI_REPO/deploy`, all owned by the helper's user; directories 0700, files 0600):

| Path | Who writes | Content |
| --- | --- | --- |
| `admin-spool/requests/<uuid>.json` | the admin page | one request; write `<uuid>.json.tmp`, then rename. Deleted by the helper as soon as it is read |
| `admin-spool/results/<uuid>.json` | the helper | one result per request, never a secret |
| `admin-spool/link/setup-link.json` | the helper | setup data for the QR code (**contains the API token**) |
| `admin-state/pending.json`, `admin-state/seen.log` | the helper | an unconfirmed change; ids already handled (replay protection). Not mounted into the page |
| `env-backups/.env.<UTC time>.bak` | the helper | a dated copy of `.env` before every change (mode 0600, newest 30 kept) |

The page container must run as the helper's uid (compose `user: "<uid>:<gid>"`, e.g. from `id -u`) so it can write
`requests/` and read `results/` and `link/`; mount `results/` and `link/` read-only. Nothing else is mounted.

**Request** (at most 16 KiB, strict JSON, unknown fields rejected): `{"id": "<lowercase uuid = file name>", "action": "...", "args": {...}}`.
**Result**: `{"id", "action", "status", "code", "message", "data"?, "finished_at"}`. `status` is `ok`, `error`, `rejected`,
`pending_confirm`, `confirmed`, `reverted` or `revert_failed`; `code` is stable (`ok`, `bad_request`, `unknown_action`,
`too_large`, `unreadable`, `replayed`, `bad_args`, `change_pending`, `nothing_pending`, `expired`, `env_missing`,
`env_unreadable`, `backup_failed`, `env_write_failed`, `docker_failed`, `grafana_failed`, `publish_failed`, `state_failed`).
Malformed, unknown, oversized and replayed requests get a result (a replay keeps the first result) and a log line, and
run nothing.

| `action` | `args` | Does |
| --- | --- | --- |
| `status` | none | container states and health, release tag, any pending change |
| `restart` | `{"service": "caddy" \| "trackky-server" \| "grafana" \| "trackky-admin"}` or none for all | `docker compose restart` |
| `regen_token` | none | new `API_TOKEN` (32 random bytes), recreates the stack, refreshes the setup link. The phone must scan again; the page reads the new token from `setup-link.json` |
| `set_grafana_password` | `{"password"}` | `.env` and Grafana's own database (`grafana cli admin reset-admin-password --password-from-stdin`; Grafana ignores the env var after its first start) |
| `set_admin_password` | `{"password"}` | stores `ADMIN_PASSWORD_HASH` (`pbkdf2-sha256:<iterations>:<salt>:<hash>`, no `$`, so compose does not interpolate it) and recreates the stack |
| `set_ports` | any of `https_port`, `http_port`, `bind_addr`, `host`, `remote_host` | validated (ports 1-65535 and different, `bind_addr` an IP, hosts host names or IPs), applied, then **reverted after 2 minutes unless confirmed** |
| `confirm` | none | keeps the pending change |
| `publish_setup_link` | none | rewrites `setup-link.json` from `.env` and Caddy's root CA |

Passwords are 16 to 128 visible ASCII characters without spaces and without `$ " ' \ # ` `. Every change to `.env`
first writes a dated backup; if the backup cannot be written, nothing changes. While a ports/hosts change waits for
confirmation, other changes are refused (a revert would undo them). The pending change is on disk, so a helper restart
(or reboot) does not lose the timer; a revert whose restart fails is retried every 30 seconds. To undo by hand, copy the
newest `env-backups/.env.*.bak` over `.env` (keep mode 600) and run `docker compose up -d` in the deploy directory.

## 13. Admin page (QR code, keys, ports, restarts)

A small web page for the things you would otherwise do over ssh: the phone setup QR code, a new API token, the Grafana
and admin passwords, ports and host names, restarts and a status overview. Open `https://<host>:<port>/admin` (it
redirects to `/trackky-admin/`; the page lives there because Grafana owns `/admin/...` for its own server admin pages).

The page runs in its own container `trackky-admin` (read-only rootfs, non-root, `cap_drop: [ALL]`,
`no-new-privileges`, image pinned by digest, no published port) behind Caddy. It has **no Docker socket and no `.env`**.
It never acts itself: every button writes a small request file into `deploy/admin-spool/requests/` and shows the answer
the admin helper (section 12) writes into `results/`. It also reads `link/setup-link.json` to draw the QR code. Only
those three folders are mounted (`requests` read-write, `results` and `link` read-only). `admin-state/`,
`env-backups/` and `.env` are not.

**First admin password.** Until one is set the page refuses every login and says so. On the Pi (the password is read from
stdin; it is not shown or logged):

```
cd ~/git/trackky/deploy && read -rs P && printf '%s\n' "$P" | ./trk pi agent admin-password --dir . ; unset P
```

The helper stores only a hash (`ADMIN_PASSWORD_HASH` in the Pi's `.env`) and recreates the stack so the page picks it up.
**Lost the password?** Run the same command again over ssh; that is the recovery. The page can also change it itself
(it asks for the current password first).

**uid.** The spool is private to the helper's user (0700), so the container must run as that user: compose uses
`TRACKKY_ADMIN_UID` / `TRACKKY_ADMIN_GID` from the Pi's `.env` (default 1000:1000). If `id -u` on the Pi is not 1000, set
both. A page that cannot read the spool shows "No answer from the helper" or "has not published the setup link yet".

**What it does**

| Page | Does |
| --- | --- |
| Phone setup (`/trackky-admin/qr`) | QR code and link from `setup-link.json`, host, port and the CA fingerprint. After a token change the phone must scan it again. "Refresh setup link" asks the helper to rewrite the file |
| Certificate (`/trackky-admin/certificate`) | **No login needed**: the CA certificate is public. A download link to `/trackky-ca.crt`, its SHA-256 fingerprint and a QR code of the absolute download URL (host and port from `setup-link.json`, else the address you opened), then install steps for Android, Windows, iPhone and Firefox, the visitor's platform first (from the User-Agent, no JavaScript). Linked from the login page and the dashboard. It shows no secret: never the token or the setup link. Without a fingerprint in `setup-link.json` it says so |
| Regenerate API token | asks to confirm, then shows the new token **once** (the QR page still has the link) |
| Grafana / admin password | 16 to 128 visible characters (no spaces, none of `$ " ' \ # ` backtick); typed twice; the admin password also asks for the current one. Passwords are never shown back or logged |
| Ports and hosts | the helper applies the change, then reverts it after 2 minutes. The result page shows a countdown, the new address and a **Keep** button; if the new address is not reachable, do nothing and the old values come back. The dashboard also has a Keep button, for use at the new address |
| Restart | the whole stack or one service |
| Status | container states, health, release tag, a pending change |

**Login and sessions.** The admin password is checked against the hash (PBKDF2-SHA256, constant-time compare). Five failed
logins per client IP per minute block that IP for the rest of the minute (the IP is Caddy's `X-Forwarded-For`; Caddy is the
only client). The session cookie is `Secure`, `HttpOnly`, `SameSite=Strict`, valid 15 minutes idle and 2 hours at most; it
is kept in memory, so restarting the page signs everyone out. Every form carries a CSRF token. Pages send a strict CSP
(no external sources, no framing). Logs are JSON with a request id and never hold passwords, tokens, cookies or form
bodies.

**New `.env` keys** (all optional): `ADMIN_PASSWORD_HASH` (set by the helper), `TRACKKY_ADMIN_UID`, `TRACKKY_ADMIN_GID`,
and `ADMIN_SPOOL_DIR` (tests only). `mise run pi:deploy` builds and ships the `trackky-admin` image like the others;
`pi:rollback` checks it too.
