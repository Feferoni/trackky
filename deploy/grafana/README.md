# Grafana

Provisioned from this folder (baked into the image by `Dockerfile`, not bind-mounted, so the dashboard always matches the deployed server): `provisioning/datasources/trackky.yml` (SQLite datasource
`trackky-sqlite`), `provisioning/dashboards/trackky.yml` and `dashboards/trackky.json`
(the "trackky" dashboard, also the home dashboard). Every panel query is run against a
seeded database by `server/internal/dashboardtest`.

## Reading the live WAL database from a read-only mount

The server keeps `trackky.db` in WAL mode on the `data` volume; Grafana mounts it `:ro`.
The datasource opens it with `file:/data/trackky.db?mode=ro` (`pathPrefix: "file:"`,
`pathOptions: "mode=ro"`). SQLite supports read-only readers of a WAL database as long as
the `-wal` and `-shm` files already exist, which they do while the server runs: the reader
maps the server's `-shm` and sees new commits immediately (verified: 10 000 events synced in
batches of 400, Grafana count equal to the server's after every batch, across checkpoints).
`immutable=1` is not used (wrong results on a live database).

Limits:
- Writes through Grafana fail with "attempt to write a readonly database" (and the mount
  is read-only anyway).
- While the server is **stopped** its clean shutdown checkpoints and deletes `-wal`/`-shm`;
  Grafana queries then fail with "unable to open database file" until the server is up again
  (no Grafana restart needed).

## Plugin

`frser-sqlite-datasource` 4.1.3 is baked into the image by `Dockerfile` (downloaded at build
time, SHA-256 checked, installed to `/opt/trackky/plugins` via `GF_PATHS_PLUGINS`), so there
is no internet access at runtime and the rootfs stays read-only. Bump the version and
checksum (from grafana.com's plugin catalog) together.

## Time zones

`events_local` holds each event's own local time (UTC timestamp plus its recorded offset),
and the by-hour, heatmap and last-event panels use it. The dashboard time axis is UTC so a
daily bar sits on its calendar date. "Today" is the local day of the newest event's offset.

## Cost row

The "Cost" row (below the sync panels) reads `daily_cost` and nothing else; taps without a cost are left out there and
still count in the count panels. The `currency` variable (single select, most recently used first, so it is the
default) filters every cost panel, so currencies are never summed together. Sums are taken in integer micros and
divided by 1,000,000 only for display. Grafana does not interpolate variables in units, so the stats print the code
in the value (`10.40 SEK`) and the table puts it in the column names. "This month vs last month" compares the month
of the range's end, up to that day, with the same days of the previous month.
