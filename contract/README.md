# contract

Shared JSON fixtures for the sync API (see `docs/api.md`). The same files are checked by
both the Go server tests and the Kotlin app tests, so the two sides cannot drift apart.
Any change to the sync API must update `docs/api.md` and these fixtures together.
