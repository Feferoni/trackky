---
id: TASK-032
title: 031 remote-address
status: Done
assignee: []
created_date: '2026-12-20T13:55:00Z'
labels: []
dependencies: []
references:
  - docs/tasks/031-remote-address.md
ordinal: 32000
workflow_history:
  - at: '2026-12-20T13:55:00Z'
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Like the Home Assistant app: the phone has a **home address** (the LAN IP, as today) and an optional **remote address**
(the Pi's Tailscale IP `100.x.y.z` or MagicDNS name `pi.tailnet-name.ts.net`). Sync uses the home address when it
answers and falls back to the remote one otherwise, so taps sync away from home over Tailscale with no port forwarding.
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit ba3639c
<!-- SECTION:FINAL_SUMMARY:END -->
