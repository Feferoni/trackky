---
id: TASK-017
title: 017 android-local-network-permission
status: Done
assignee: []
created_date: '2026-12-20T13:54:57Z'
labels: []
dependencies: []
references:
  - docs/tasks/017-android-local-network-permission.md
ordinal: 17000
workflow_history:
  - at: '2026-12-20T13:54:57Z'
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
On Android 17 (API 37) an app that targets API 37 needs the runtime permission
`android.permission.ACCESS_LOCAL_NETWORK` to reach hosts on the home network; without it the
system silently drops the connection and sync fails with `SocketTimeoutException`. Declare,
request and handle that permission so sync to the Pi works, and so a missing permission is
reported as such instead of as "offline".
Found on a Pixel 9a, Android 17 / SDK 37: `adb shell` reaches 192.168.1.250:1337, but the app
times out connecting to it; the app holds only `INTERNET`.
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit fbd6e48
<!-- SECTION:FINAL_SUMMARY:END -->
