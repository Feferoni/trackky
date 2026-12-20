---
id: TASK-055
title: Space between currency and amount
status: Done
assignee: []
created_date: '2026-12-20T14:26:01Z'
updated_date: '2026-12-20T14:36:35Z'
field_updated_at:
  status: '2026-12-20T14:36:35.747Z'
  content: '2026-12-20T14:36:35.747Z'
labels:
  - android
dependencies: []
priority: low
ordinal: 89000
workflow_history:
  - at: '2026-12-20T14:26:01Z'
    status: To Do
  - at: '2026-12-20T14:26:30Z'
    from: To Do
    status: In Progress
  - at: '2026-12-20T14:36:29Z'
    checked: {ac: [1, 2, 3, 4], dod: [1, 2]}
  - at: '2026-12-20T14:36:35Z'
    from: In Progress
    status: Done
---

## Description

<!-- SECTION:DESCRIPTION:BEGIN -->
Goal: money in the app always has a space between the currency and the amount. Today an English phone with SEK shows "SEK6.90" on Home's daily cost and in History, because `NumberFormat.getCurrencyInstance(en-US)` puts the code right against the number.

### Scope
- In: `android/app/src/main/kotlin/se/trackky/cost/Money.kt` (`MoneyFormat.format`) and `android/app/src/test/kotlin/se/trackky/cost/MoneyTest.kt`.
- Out: Grafana (already "10.40 SEK"), the plain number format, the server.

### Approach
After building the currency `DecimalFormat`, if the positive/negative prefix is not empty and does not end in whitespace, append a no-break space (U+00A0, so the amount never wraps away from its currency); likewise if the suffix is not empty and does not start with whitespace, prepend one. Locales that already have a space keep exactly one.
<!-- SECTION:DESCRIPTION:END -->

## Acceptance Criteria
<!-- AC:BEGIN -->
- [x] #1 en-US with SEK formats 6.90 SEK as "SEK 6.90" (no-break space)
- [x] #2 en-US with USD gives "$ 6.90"; JPY keeps 0 decimals with the space
- [x] #3 sv-SE SEK stays "6,90 kr" and de-DE EUR stays "6,90 €": never two spaces
- [x] #4 Test: table in MoneyTest covering prefix and suffix locales, zero and large amounts
<!-- AC:END -->

## Definition of Done
<!-- DOD:BEGIN -->
- [x] #1 CAP_MEM=8G capped mise run android:test
- [x] #2 CAP_MEM=8G capped mise run android:lint
<!-- DOD:END -->

## Final Summary

<!-- SECTION:FINAL_SUMMARY:BEGIN -->
MoneyFormat.format appends a no-break space after a non-whitespace prefix / before a non-whitespace suffix of the currency DecimalFormat; table test in MoneyTest. android:test and android:lint BUILD SUCCESSFUL.
<!-- SECTION:FINAL_SUMMARY:END -->
