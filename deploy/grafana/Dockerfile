# syntax=docker/dockerfile:1
# Grafana with the SQLite datasource plugin baked in at build time, so nothing is downloaded
# at runtime and the container keeps a read-only rootfs. The plugin zip is fetched with a
# pinned version and verified against its SHA-256 (from grafana.com's plugin catalog).
# The plugin stage runs on the build machine (--platform=$BUILDPLATFORM) and the final stage has
# no RUN steps, so `--platform linux/arm64` builds on an x86 machine without QEMU; the plugin zip
# is platform independent (it ships linux_amd64, linux_arm64, ... binaries).
# Dashboards and provisioning are baked in too: an image always carries the dashboard that
# matches the server image deployed with it. Build context: deploy/grafana.

FROM --platform=$BUILDPLATFORM golang:1.27-alpine@sha256:8a75a689dd0c842764e6df05ff6d8a06fd2c2824f3668352f747bef28e6b39fa AS plugin
ARG SQLITE_PLUGIN_VERSION=4.1.3
ARG SQLITE_PLUGIN_SHA256=bab71b796ecbb230bfe0fa66c32cde8693f4e014db24724c9c14702ff653d7ee
ADD --checksum=sha256:${SQLITE_PLUGIN_SHA256} \
    https://grafana.com/api/plugins/frser-sqlite-datasource/versions/${SQLITE_PLUGIN_VERSION}/download \
    /tmp/plugin.zip
RUN mkdir -p /out/plugins && unzip -q /tmp/plugin.zip -d /out/plugins \
 && chmod 0755 /out/plugins/frser-sqlite-datasource/gpx_sqlite-datasource_linux_* \
 && chmod -R go-w /out/plugins

FROM grafana/grafana:13.4.0@sha256:0dcf4655bb133fe9f477dadc16c89b28d3da234b4598221ea693c391ac0d68b2
COPY --from=plugin --chown=0:0 /out/plugins /opt/trackky/plugins
ENV GF_PATHS_PLUGINS=/opt/trackky/plugins
COPY --chown=0:0 provisioning /etc/grafana/provisioning
COPY --chown=0:0 dashboards /var/lib/trackky-dashboards
