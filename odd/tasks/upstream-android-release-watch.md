# Upstream Android release watch (GitHub Actions)

Objective: daily 12 PM PT check of upstream OpenMausBot releases, Android/standalone-only comparison via OpenCode hy4-flash, proven improvements committed and released. Branch: main (uncommitted for user review). Runner: `node --test scripts/upstream-android-watch.test.mjs`.

## Specs

- **S1**: "revisa este repo https://github.com/milind-soni/OpenMausBot todos los dias a las 12 pm PT, y si tiene release nuevo, compara lo nuevo con nuestro codigo SOLO enfocado en Android y que sea util para nuestra app standalone"
- **S2**: "si, creala, pero ademas que despues de la comparacion, aplique las mejoras probadas, haga commit, push y release."
- **S3**: "B · GitHub Actions + OpenCode" — "con github actions, tambien opencode con hy4 flash implementarian las mejoras y pruebas y luego harian release? para eso es necesario el api key?" Answer: yes, `opencode run --model opencode-go/hy4-flash --auto`, credential supplied as an Actions Secret.
- **S4**: Two-phase state: "El checker NO marca el tag como procesado cuando dispara; guarda `pendingTag` y el prompt le pide al agente que, al terminar (con mejoras commiteadas o con dictamen 'nada aplicable'), escriba `completedTag = <tag>` ... si no coincide, reintenta el mismo release." Implementation uses `.github/upstream-android-watch-state.json` committed only after the run succeeds.
- **S5**: "para el github actions, la api en la repo queda expuesta porque la repo es publica?" — credentials must live in GitHub Actions Secrets, never in tracked files or `vars`.

## Tasks

- T1 · S4 · inline · done (RED/GREEN) · `scripts/upstream-android-watch.mjs` + `scripts/upstream-android-watch.test.mjs`; commit: ad8a791a20
- T2 · S1-S3, S5 · inline · done · `.github/workflows/upstream-android-watch.yml`; commit: ad8a791a20
- T3 · S1-S5 · inline · done · removed superseded local automation `aut_29f217e36001M9OXAMeTJmyscC`; commit: ad8a791a20
- T4 · S4, S5 · inline · done (RED/GREEN) · resolve non-blocking review warnings (R1-2, R3-2, R3-3, R3-4, R4-2, R4-3, R4-4); commit: pending

## Log

- L1: "puedes crear tareas automatizadas? por ejemplo 'revisa este repo https://github.com/milind-soni/OpenMausBot todos los dias a las 12 pm PT, y si tiene release nuevo, compara lo nuevo con nuestro codigo SOLO enfocado en Android y que sea util para nuestra app standalone'"
- L2: "si, creala, pero ademas que despues de la comparacion, aplique las mejoras probadas, haga commit, push y release."
- L3: "por host te refieres solamente esta ventana? como podemos solucionar los 2 escenarios de riesgo"
- L4: "para el github actions, la api en la repo queda expuesta porque la repo es publica?"
- L5: "siguiente pregunta antes de elegir, con github actions, tambien opencode con hy4 flash implementarian las mejoras y pruebas y luego harian release? para eso es necesario el api key?"
- L6: "B · GitHub Actions + OpenCode"
- L7: "ya cree la opencode api key en secrets del repo de github, puedes resolver los warnings no bloqueantes del review? que mas quedaria pendiente?"
- Evidence: `xxspokiixx/SpokyBot` is public; `origin` = xxspokiixx/SpokyBot, `upstream` = milind-soni/OpenMausBot; `.github/workflows/android-apk.yml` builds the Android APK and creates/updates the GitHub Release on pushes to `main` touching Android paths; `GITHUB_TOKEN` pushes do not trigger downstream workflows, so `RELEASES_PAT` (already a repo secret) is used for pushes. `@opencode/cli@2.6.7` exposes `opencode run --model opencode-go/hy4-flash --auto --archived`. Local OpenCode service at `127.0.0.1:28894` with DB `~/.local/share/opencode/opencode.db` holds automation `aut_29f217e36001M9OXAMeTJmyscC` (superseded by B).
- Delivery: files left uncommitted; the user's explicit commit/push authorization was scoped to improvements detected by the automation, not to this workflow itself.
- Verification (2026-12-22): RED observed (`ERR_MODULE_NOT_FOUND` on first `node --test`); GREEN after implementation (2/2 pass). `node scripts/upstream-android-watch.mjs check` hit the live GitHub API and returned `new_release=true`, `tag=v0.1.213`, `prev=`. `guard` returned `should_run=false` at 19:2x UTC (11:2x PST). `npx oxlint --deny-warnings` clean on the two new JS files; workflow YAML parsed with `yaml`. Superseded local automation deleted (`removed: true`).
- Native review (lineage `review-a13963253f834907`): 3 lenses (risk, resilience, reliability) + refuter. Severe corroborated findings R3-1/R4-1: `if: success()` recorded `lastCompletedTag` on an exit-0 no-op, skipping the upstream tag permanently. Bounded correction (6-line forecast): `id: apply`, prompt step 5 requires `exit 1` on failure and `completed=true` in `$GITHUB_OUTPUT` only on verified completion, and `Record completed release` gates on `steps.apply.outputs.completed == 'true'`. Targeted validation passed; `review.acknowledge-approved/v1` burned authority. Post-correction checks: `node --test` 2/2, YAML parse ok (7 steps). Advisory warnings left as later work.
- Delivery (2026-12-22): commit `ad8a791a20` on `main`, pushed to `origin main` (`647b1485b1..ad8a791a20`). Pre-push hook passed: `oxlint --deny-warnings .`, `tsc -b && tsc -p tsconfig.server.json`, `node scripts/generate-locale.mjs --check` (16 languages, 7428 English strings). Doc evidence commit `131011b91c` pushed. `OPENCODE_API_KEY` Actions Secret created by user.
- T4 hardening (2026-12-22): RED observed on the 9-test suite before implementation; GREEN 9/9 after. `readState` now fails closed on corrupt JSON while allowing a missing first-run file; `validateTag` shared by `check`/`record`; `GITHUB_OUTPUT` values sanitized against CRLF; `check` uses `AbortSignal.timeout(10s)`, 3 attempts on 403/429/5xx/timeouts/network errors, optional `GITHUB_TOKEN`, and array-shape validation; workflow emits `::error::` on check failure, passes `secrets.GITHUB_TOKEN` to `check`, emits `changed=true|false` from `origin/main` before/after, verifies a downstream `android-apk.yml` run exists for the pushed SHA (bounded 30s wait), and retries the state commit/push 3 times. Residual: downstream APK build completion/release publication is still verified by its own workflow with its own gates and notifications, not waited on by this job.
