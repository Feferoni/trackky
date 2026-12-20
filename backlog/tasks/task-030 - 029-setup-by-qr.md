---
id: TASK-030
title: 029 setup-by-qr
status: Done
assignee: []
created_date: '2026-12-20T13:54:59Z'
labels: []
dependencies: []
references:
  - docs/tasks/029-setup-by-qr.md
ordinal: 30000
workflow_history:
  - at: '2026-12-20T13:54:59Z'
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Set up sync on the phone in one step instead of typing the host, port and a 64-character token and
checking a fingerprint by eye. The PC prints a QR code (or pushes the same link over adb) holding the
server URL, the token and the root CA fingerprint. The app reads it, asks the user to confirm, and
connects.
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit 91a2f9c
<!-- SECTION:FINAL_SUMMARY:END -->
