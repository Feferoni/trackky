---
id: TASK-027
title: 027a build-and-deploy
status: Done
assignee: []
created_date: '2026-12-20T13:54:59Z'
labels: []
dependencies: []
references:
  - docs/tasks/027a-build-and-deploy.md
ordinal: 27000
workflow_history:
  - at: '2026-12-20T13:54:59Z'
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
One build and deploy process, run from the PC: build arm64 images here, ship images and config to
the Pi over ssh, start them there, check health. All tooling logic lives in a tested Go program
(`tools/trk`); every entry point is a `mise run <target>:<action>` task named after where it acts.
<!-- SECTION:DESCRIPTION:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Commit bfc25e7
<!-- SECTION:FINAL_SUMMARY:END -->
