# 023 android-widget-fix-per-tracker

## Goal
Fix the widget not updating after a tap, and replace the multi-tracker widget with a 1x1 widget per
tracker that updates immediately from any source (app, widget, tile, sync).

## Bug (found on a Pixel 9a, Android 17)
Tapping a widget button logs the event (the app shows it) but the widget keeps the old count.
Cause: `TrackkyWidget.provideGlance` loads items once before `provideContent { WidgetContent(items) }`;
`updateAll()` recomposes a live Glance session with that stale snapshot and never re-reads the DB.

## Scope
- In: `android/app/src/main/**/widget/**`, `res/xml/*widget*`, `res/layout` (if needed), the widget
  receiver / config activity entries in `AndroidManifest.xml`, widget strings, `data/WidgetUpdater` wiring
  in `TrackkyApp`, tests under `android/app/src/test/**/widget/**`.
- Out: Quick Settings tiles (except keeping `CompositeUpdater` working), main UI, sync, server.

## Acceptance criteria
- Start with a failing test that reproduces the stale count (tap → next composition still shows the old
  count), then fix it: widget content reads the data as a Flow collected inside `provideContent`
  (or an equivalent that re-reads on every update), so a tap, a tile tap, an app tap, an undo, a delete,
  a sync merge and midnight all show up without opening the app.
- The old multi-tracker widget is removed (receiver, provider info, config). Its manifest entry is
  replaced by the new one; document in the commit what happens to already placed old widgets.
- New widget: 1x1 by default (`targetCellWidth/Height = 1`, sensible `minWidth/minHeight`), resizable;
  shows the tracker's icon (via `TrackerIcon` keys), colour and today's count; at 2x1 or wider also the
  name and last time. Tap = log one event with `source = widget`, without opening the app.
- Placing it opens a config activity listing active trackers; the choice is stored per widget id and is
  reconfigurable. If the tracker is archived or missing, the widget shows a greyed "tracker removed"
  state and a tap logs nothing (logged via Timber).
- Taps are debounced against double logging (keep or adapt the existing `WidgetTapHandler` logic), and
  logged with the widget id and tracker id (no other data).
- Only the widget receiver is exported; `ManifestExportsTest` updated.
- Tests (Robolectric / Glance test utilities, JVM): stale-count regression; tap logs one event and the
  rendered count increases; removed-tracker state; config stores the selection; size variants render.

## Verify
```sh
cd android && ./gradlew lint ktlintCheck testDebugUnitTest assembleDebug
cd .. && ./scripts/test-all.sh
```
Manual (main session, on the phone): place a widget, tap it, count updates without opening the app.

## Depends on
008, 010
