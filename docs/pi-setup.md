# Raspberry Pi setup

Runbook for running trackky (Caddy + server + Grafana) on a Raspberry Pi 4/5 with Raspberry
Pi OS Lite 64-bit or Debian arm64. LAN only: nothing is forwarded from the router.

## 1. OS and basics

```sh
sudo apt update && sudo apt full-upgrade -y
sudo apt install -y git openssl ufw unattended-upgrades
sudo dpkg-reconfigure -plow unattended-upgrades   # automatic security updates
sudo reboot
```

Use SSH keys and disable password logins (`PasswordAuthentication no` in
`/etc/ssh/sshd_config.d/`) once your key works.

## 2. Docker

```sh
curl -fsSL https://get.docker.com | sudo sh        # or the apt repo steps from docs.docker.com
sudo usermod -aG docker "$USER"                     # log out and in again
docker compose version                              # compose v2 plugin must be present
```

## 3. Fixed address (DHCP reservation)

The app connects to the Pi's IP, and the certificate is issued for it, so it must not change.
In the router's DHCP settings reserve the Pi's current address for its MAC (`ip -br link`,
`ip -4 addr`). Reboot the Pi and check the address is unchanged. If it ever changes, set the
new `TRACKKY_HOST` in `deploy/.env`, restart the stack, and re-pin the certificate in the app.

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

To also restrict the published ports, set `BIND_ADDR` in `deploy/.env` to the Pi's LAN IP.

## 5. Get the code and build the images

```sh
git clone <your repo URL> ~/trackky && cd ~/trackky
```

The server and Grafana images are built from this repo (`docker compose build`).

**Option A, build on the Pi** (simplest, a few minutes; the Go build is cross-free on arm64):

```sh
cd ~/trackky/deploy
docker compose build
```

**Option B, build on the PC and ship** (faster; the PC has no QEMU, the Dockerfile
cross-compiles). From the repo root on the PC:

```sh
docker buildx build --platform linux/arm64 -f server/Dockerfile \
  --build-arg VERSION=1.0.0 --build-arg COMMIT="$(git rev-parse --short HEAD)" \
  -t trackky-server:local --load .
docker buildx build --platform linux/arm64 -t trackky-grafana:local --load deploy/grafana
docker save trackky-server:local trackky-grafana:local | ssh pi@<pi-ip> docker load
```

Then on the Pi use `docker compose up -d --no-build` (the default image names
`trackky-server:local` and `trackky-grafana:local` match what was loaded). Caddy's image is
pulled from the registry by digest in both options.

## 6. Configure and start

```sh
cd ~/trackky
TRACKKY_HOST=192.168.1.50 deploy/scripts/gen-env.sh   # the Pi's reserved IP
```

`gen-env.sh` writes `deploy/.env` (mode 600) with a random 32-byte `API_TOKEN` and a random
Grafana admin password, and refuses to overwrite an existing file. Read them with
`grep -E '^(API_TOKEN|GRAFANA_ADMIN_PASSWORD)=' deploy/.env` when you need them (token goes
into the app, password is Grafana's `admin` login). Optional settings are listed commented-out
in the file; see also `deploy/.env.example`.

```sh
cd ~/trackky/deploy
docker compose up -d            # add --no-build if you shipped images (option B)
docker compose ps               # all services "healthy"/"running"; caddy-init exits 0
curl -sk https://192.168.1.50/api/health
```

Grafana is at `https://<pi-ip>/` (user `admin`). It reads the database read-only.
The containers restart automatically after a reboot (`restart: unless-stopped`).

## 7. Trust the certificate on the phone (pinning)

Caddy uses its own internal CA (`tls internal`), so no browser or phone trusts it by default;
the app pins the certificate instead. When you first connect, the app shows the server
certificate's SHA-256 fingerprint and asks you to confirm. Compare it with the Pi's own view
**before** confirming:

```sh
cd ~/trackky/deploy
# Root CA fingerprint:
docker compose exec -T caddy cat /data/caddy/pki/authorities/local/root.crt \
  | openssl x509 -noout -fingerprint -sha256
# Fingerprint of the certificate actually served (what the app sees):
openssl s_client -connect 192.168.1.50:443 -servername 192.168.1.50 </dev/null 2>/dev/null \
  | openssl x509 -noout -fingerprint -sha256
```

Check the app's fingerprint against whichever one it reports (leaf for a pinned server
certificate, root if it pins the CA). Caddy renews its short-lived leaf certificate on its own;
the root CA lives in the `caddy-data` volume, so **do not delete that volume** (back it up if
you want to keep the same CA across rebuilds).

## 8. Logs and troubleshooting

```sh
cd ~/trackky/deploy
docker compose logs -f trackky-server          # JSON lines: request id, device, status, counts
docker compose logs --since 1h caddy
docker compose logs trackky-server | grep 9b2e5c1a-3f4d-4a6b-8c7d-1e2f3a4b5c6d   # one request id
docker compose ps
```

Every sync carries an `X-Request-ID`; the app's Diagnostics screen shows it, the server logs
it, echoes it in the response and error bodies, and stores it in the `sync_log` table. Take
the id from the app (or an error body) and `grep` for it as above. Log level: `LOG_LEVEL` in
`deploy/.env` (`debug` for more), then `docker compose up -d`.

## 9. Updating

On the Pi (from the repo; refuses on a dirty tree, then pulls, rebuilds, waits for healthy,
prints status and the health JSON, and shows the failing services' logs on error):

```sh
~/git/trackky/deploy/scripts/update.sh
```

From the PC after pushing to GitHub (needs an ssh key login; copy `mise.local.toml.example` to
`mise.local.toml` and set `PI_SSH`, `PI_REPO` defaults to `~/git/trackky`; `mise run doctor` checks it):

```sh
mise run pi:update        # refuses with "push first" if local master is ahead of origin/master
mise run pi:status        # docker compose ps on the Pi
mise run pi:logs caddy    # last 100 lines, one service or all
```

To install the app on the phone: `mise run phone` (Wireless debugging on; `mise run phone:connect`
only connects adb). `scripts/pi.sh` and `scripts/phone.sh` also work without mise if `PI_SSH`,
`PI_REPO` and `ANDROID_HOME` are exported.

Database migrations run at server start and are logged. Take a backup first (below) when the
update includes a migration. Container base images are pinned by digest; updating a digest is a
reviewed change in `deploy/docker-compose.yml` and `server/Dockerfile`.

## 10. Backups and restore

Backups use SQLite's online copy (`VACUUM INTO`) through the server binary
(`trackky-server -backup <path>`), so they are consistent while the server runs. They go to
the `backups` volume, named `trackky-<UTC timestamp>.db`; the newest 14 are kept
(`BACKUP_KEEP` changes that).

```sh
~/trackky/deploy/scripts/backup.sh      # run one now; log lines carry a UTC timestamp, exit != 0 on failure
```

**Nightly via systemd** (03:15, randomized by up to 15 min, runs a missed backup at next boot):

```sh
cd ~/trackky/deploy/systemd
# Edit User= and the paths in the .service if the repo is not /home/pi/trackky:
sudoedit trackky-backup.service
sudo cp trackky-backup.service trackky-backup.timer /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now trackky-backup.timer
systemctl list-timers trackky-backup.timer
sudo systemctl start trackky-backup.service     # test run
journalctl -u trackky-backup.service -n 20      # result log
```

The backups live on the same SD card/SSD as the data, so copy them elsewhere too:

```sh
cd ~/trackky/deploy
docker compose run --rm --no-deps -T tools 'ls -l /backups'
docker compose cp trackky-server:/backups ./backups-copy     # from the Pi, or via scp from the PC
```

**Restore** (replaces the live database; stops the server briefly):

```sh
~/trackky/deploy/scripts/restore.sh trackky-20261219T031500Z.db      # a name in the volume, or
~/trackky/deploy/scripts/restore.sh /path/to/a-backup.db             # a file on this machine
```

It asks for confirmation (`--yes` skips it), stops `trackky-server`, copies the backup into the
data volume with a one-shot container, removes stale `-wal`/`-shm` files, starts the server and
waits for it to report healthy. Apps keep their local data and simply sync again; events the
app already has but the restored database lacks are pushed back on the next sync.

Tests: `scripts/test-backup.sh` (seed, backup, delete DB, restore, compare row counts) and
`scripts/test-gen-env.sh`; both run under `scripts/test-all.sh --smoke`.

## 11. Optional: Tailscale (reach it away from home)

Don't forward ports. Tailscale gives the phone a private path to the Pi:

```sh
curl -fsSL https://tailscale.com/install.sh | sh
sudo tailscale up
tailscale ip -4                       # the Pi's 100.x address
```

Install Tailscale on the phone, sign in to the same tailnet, then use the Pi's tailnet name or
100.x address in the app. The certificate is issued for `TRACKKY_HOST`, so either set
`TRACKKY_HOST` to the tailnet name/IP the app will use (clients on the LAN then use that
name too), or pin a second certificate; re-pin in the app after changing it. Keep ufw as is;
add `sudo ufw allow in on tailscale0 to any port 443 proto tcp` for the tailnet interface.
Don't enable Tailscale Funnel (it publishes to the internet).
