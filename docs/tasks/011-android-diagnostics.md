# 011 android-diagnostics

## Goal
Local logging and a Diagnostics screen so problems on the phone can be traced and shared.

## Scope
- In: `android/app/src/main/**/diagnostics/**`, `**/ui/diagnostics/**`, Timber setup,
  a `FileProvider` for sharing.
- Out: sync logic itself (010), which only calls the logging API.

## Acceptance criteria
- A Timber file tree: a rolling log in app-private storage, about 1 MB in total across 2
  files, one line per entry with timestamp, level, tag and message; it never blocks the UI
  thread.
- An uncaught-exception handler writes the stack trace to the log, then defers to the
  default handler.
- A redaction filter removes anything that looks like the token or an `Authorization` header
  before writing.
- Diagnostics screen: app/build/Android version, device id, DB counts (trackers, events,
  unsynced), list of unsynced events, last sync result in full, recent log (tail), "Share
  logs" -> zip through `FileProvider` with an `ACTION_SEND` chooser.
- Tests: rotation at the size limit; redaction; the crash handler writes and then chains;
  the zip contents.

## Verify
```
cd android && ./gradlew lint ktlintCheck testDebugUnitTest
```

## Depends on
005 (010 adds its sync log entries)
