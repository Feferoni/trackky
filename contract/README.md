# contract

Shared JSON fixtures for the sync API (see `docs/api.md`). The same files are checked by
both the Go server tests and the Kotlin app tests, so the two sides cannot drift apart.
Any change to the sync API must update `docs/api.md` and these fixtures together.

`icon_192.png` is a valid icon upload (192x192 PNG). Its key is `custom_` plus the first 32 hex
characters of the SHA-256 of the file, which is the key in `icon_put_response.json`; both test suites
check that, so the key rule cannot drift.
