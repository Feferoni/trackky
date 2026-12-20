---
id: TASK-046
title: 044 Grafana cost panels
status: Done
assignee: []
created_date: '2026-12-20T13:55:02Z'
updated_date: '2026-12-20T14:14:07Z'
field_updated_at:
  status: '2026-12-20T14:14:07.486Z'
  labels: '2026-12-20T13:58:18.587Z'
  content: '2026-12-20T14:14:07.486Z'
labels:
  - grafana
dependencies:
  - TASK-045
references:
  - docs/tasks/044-grafana-cost.md
ordinal: 46000
workflow_history:
  - at: '2026-12-20T13:55:02Z'
    status: To Do
  - at: '2026-12-20T14:01:34Z'
    from: To Do
    status: In Progress
  - at: '2026-12-20T14:14:04Z'
    checked: {ac: [1]}
  - at: '2026-12-20T14:14:05Z'
    checked: {ac: [2]}
  - at: '2026-12-20T14:14:05Z'
    checked: {ac: [3]}
  - at: '2026-12-20T14:14:05Z'
    checked: {ac: [4]}
  - at: '2026-12-20T14:14:05Z'
    checked: {ac: [5]}
  - at: '2026-12-20T14:14:06Z'
    checked: {ac: [6]}
  - at: '2026-12-20T14:14:06Z'
    checked: {ac: [7]}
  - at: '2026-12-20T14:14:06Z'
    checked: {ac: [8]}
  - at: '2026-12-20T14:14:06Z'
    checked: {ac: [9]}
  - at: '2026-12-20T14:14:07Z'
    checked: {dod: [1]}
  - at: '2026-12-20T14:14:07Z'
    checked: {dod: [2]}
  - at: '2026-12-20T14:14:07Z'
    from: In Progress
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Grafana shows how much the tracked things cost: per day, per tracker, and in total for the chosen period, from the
`daily_cost` view that task 043 adds.

### Scope
- **In:** `deploy/grafana/**` (the baked dashboard JSON and provisioning), plus the e2e or dashboard tests that
  already check the dashboard.
- **Out:** the server and the app. If a panel needs data the views don't give, stop and say so.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 A "Cost" row on the trackky dashboard, with — **Cost per day:** stacked bars, one colour per tracker, over the dashboard's time range, using local dates the same way the count panels do;
- [x] #2 A "Cost" row on the trackky dashboard, with — **Total in range:** a stat showing the sum for the selected period;
- [x] #3 A "Cost" row on the trackky dashboard, with — **Per tracker:** a table of tracker, taps, cost and average cost per tap for the period, sorted by cost;
- [x] #4 A "Cost" row on the trackky dashboard, with — **This month vs last month:** a stat with the change.
- [x] #5 Money is shown in whole currency units (`cost_micros / 1e6`), with 2 decimals and the currency code as the unit (e.g. "SEK").
- [x] #6 A dashboard variable `currency` lists the distinct currencies in the data, defaulting to the most recent one. Panels filter on it, so sums never mix currencies.
- [x] #7 Events without a cost are left out of the cost panels, but still count in the existing count panels.
- [x] #8 Panels are built from the views only (`daily_cost`, `events_local`). They don't use raw tables, and the datasource stays read-only.
- [x] #9 The existing panels are unchanged.
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 `CAP_MEM=8G capped mise run docker:test`: an e2e test seeds events with costs in two currencies over 3 local days. It queries each new panel's SQL through the Grafana API, or directly against the datasource the same way the existing dashboard test does, and checks the sums.
- [x] #2 `mise run lint`
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
Cost row on the trackky dashboard (row, Cost per day, Total in range, Per tracker, This month vs last month) and a single-select currency variable (most recent first). Panels read daily_cost only; sums are integer micros divided for display. Unit shown in the value/column names because Grafana does not interpolate variables in units. e2e TestGrafanaCost (two currencies, 3 local days) and dashboardtest TestCostPanels check the sums; docker:test and lint pass. Commit hash: see the git log entry 'Add Grafana cost panels (TASK-046)'.
<!-- SECTION:FINAL_SUMMARY:END -->
