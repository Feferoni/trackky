# 044 Grafana cost panels

## Goal
Grafana shows how much the tracked things cost: per day, per tracker, and in total for the chosen period, from the
`daily_cost` view that task 043 adds.

## Scope
- **In:** `deploy/grafana/**` (the baked dashboard JSON and provisioning), plus the e2e or dashboard tests that
  already check the dashboard.
- **Out:** the server and the app. If a panel needs data the views don't give, stop and say so.

## Acceptance criteria
- A "Cost" row on the trackky dashboard, with:
  - **Cost per day:** stacked bars, one colour per tracker, over the dashboard's time range, using local dates the
    same way the count panels do;
  - **Total in range:** a stat showing the sum for the selected period;
  - **Per tracker:** a table of tracker, taps, cost and average cost per tap for the period, sorted by cost;
  - **This month vs last month:** a stat with the change.
- Money is shown in whole currency units (`cost_micros / 1e6`), with 2 decimals and the currency code as the unit
  (e.g. "SEK").
- A dashboard variable `currency` lists the distinct currencies in the data, defaulting to the most recent one.
  Panels filter on it, so sums never mix currencies.
- Events without a cost are left out of the cost panels, but still count in the existing count panels.
- Panels are built from the views only (`daily_cost`, `events_local`). They don't use raw tables, and the
  datasource stays read-only.
- The existing panels are unchanged.

## Verify
- `CAP_MEM=8G capped mise run docker:test`: an e2e test seeds events with costs in two currencies over 3 local days.
  It queries each new panel's SQL through the Grafana API, or directly against the datasource the same way the
  existing dashboard test does, and checks the sums.
- `mise run lint`

## Depends on
043
