# Android standalone: security backports and release
Branch: feature branch off main, merged to main for the push | Delivery: work units, push + release | Runner: `pnpm typecheck`, `pnpm exec vitest run <files>`, Android APK workflow

## Specs

S1 (verbatim user request): "si portealos"
S2 (verbatim user request): "No tenemos in app updates ? checar si hay release nuevo en la app y actualizar desde ahi?"
S3 (verbatim user request): "Agregalo si hace falta, commit, push y release con todos los updates nuevos que has implementado"
S4 (assumption): the four upstream fixes to port are `f76e9eeeae` (redact thrown HTTP errors), `540bfc2d35` (exact secret names), `40ce3988e6` (ya29 OAuth tokens), and `9aef169f60` (pairing attempt ids from `getRandomValues`). Upstream releases are desktop builds; the Android APK is still produced by this repo's workflow, so "update from there" means checking releases and rebuilding ours, not shipping the upstream APK.
S5 (acceptance): focused tests and typecheck pass; source commits exclude generated assets and tool config; push to origin main triggers the Android APK workflow and a release with the APK asset; report the release URL.

## Tasks

- T1 — S1,S4 — inline — redact thrown HTTP error messages with `redactSecretsInText`; status: done, typecheck + focused tests green; commit: none.
- T2 — S1,S4 — inline — add exact secret names `pwd/passphrase/credential/cookie` to `server/redact.ts` and port the `devs-report.ts` redaction order; status: done, tests green; commit: none.
- T3 — S1,S4 — inline — mask `ya29.` OAuth access tokens in `shared/redact.ts`; status: done, test green; commit: none.
- T4 — S1,S4 — inline — replace `Math.random` in `newAttemptId()` with a `randomUuid()` helper backed by `getRandomValues`; status: done, UUID-format test green; commit: none.
- T5 — S2 — inline — check upstream/latest releases and confirm the APK source of truth; status: done — latest upstream `v0.1.208` is a desktop release; our APK comes from `android-apk.yml`; commit: none.
- T6 — S3,S5 — inline — commit source work units, merge to main, push, verify the workflow release; status: pending; commit: none.

## Log

L1 (2026-12-16): "si portealos\nNo tenemos in app updates ? checar si hay release nuevo en la app y actualizar desde ahi?\nAgregalo si hace falta, commit, push y release con todos los updates nuevos que has implementado"

L2: Upstream `main` moved from `c02f615769` to `b121c5e30a` (72 commits, 13–15 Dec). Most are desktop/cloud/team features. Four small security fixes apply to our bundled harness/UI and are absent from our tree.

L3: Releases: latest `v0.1.208` (2026-12-16). That release is the desktop build; our Android APK is built by `.github/workflows/android-apk.yml` on pushes to `main`, with `scripts/stamp-android-version.mjs` deriving the version from commit count. No upstream APK can be substituted for our fork's standalone build.

L4: Worktree has 1793 entries, mostly generated Android assets, plus 42 non-generated source entries from earlier rounds. Only source, docs and feature documents are staged; generated assets and tool/config directories are left out because CI regenerates them.
