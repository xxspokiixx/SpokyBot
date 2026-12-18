# Android standalone: update stability, browser boot, fast replies
Branch: feature branch off main | Delivery: work units, push + release if authorized | Runner: `pnpm typecheck`, focused vitest, on-device adb probes

## Specs

S1 (verbatim user request): "Instale en otro dispositivo (celular) la version 0.7690.0. Algunas cosas que encontre ahi: Me obligo a desinstalar la version que ya tenia en vez de actualizar por conflictos de paquetes."
S2 (verbatim user request): "El browser no funciona, se tiene que usar 'This computer' , se ocupa correr un script? que se corra una verificacion al iniciar la app y si no esta disponible se corra el script para que este disponible, por lo tanto no pude probar lo del screenshot como en la tablet que esta por adb."
S3 (verbatim user request): "Buscamos optimizar la velocidad de respuesta , desde que hacemos la peticion hasta que el bot la termina, busqueda, tarea, saludo, etc. Muchas veces divaga mucho y usa rutas largas para tareas simples. Ocupamos mejor la logica aqui para mejorar la velocidad."
S4 (verbatim user request): "Revisa el repositorio https://github.com/milind-soni/OpenMausBot para verificar las mejoras que nos sirvan a nuestro bot enfocados solo en la aplicacion ANDROID standalone que tenemos."
S5 (verbatim user request): "Ahora esta conectado el celular SIN ROOT para que hagas pruebas directamente."
S6 (assumption): device `323950177621` (NX733J / PQ84A01) is the phone; SHIELD at `192.168.100.26:5555` is a different device and must not be targeted.
S7 (acceptance): stable signing key so an installed APK can be updated; boot-time browser verification already proven on-device; a short-route instruction for simple Android turns; selected safe upstream patches; on-device probes for browser, screenshot and reply latency.

## Tasks

- T1 — S1 — inline — add a committed debug keystore and wire Gradle debug signing so CI and local builds share one signature; status: done — `install -r` succeeded without uninstall; commit: none.
- T2 — S2 — inline — verify the existing boot-time Chromium check/install on the phone, add explicit boot status and screenshot probe; status: done — boot logs show auto-install and `engine=ready`, screenshot JPEG returned; no new script needed; commit: none.
- T3 — S3 — inline — add an Android-only short-route instruction to the system prompt for greetings, simple answers and bounded tool use; status: done — 3 prompt tests added, warm greeting ~3.1 s; commit: none.
- T4 — S4 — inline — port selected safe upstream fixes (temp cleanup retries, idle search worker, shell repeat-key fix); status: done — 110 focused tests green; commit: none.
- T5 — S5,S7 — inline — on-device verification with adb `-s 323950177621`; status: done — release APK installed, update path, fresh config defaults to `opencodeGo`, browser auto-provisioning, screenshot and reply latency measured; commit: none.

## Log

L1 (2026-12-17): "Instale en otro dispositivo (celular) la version 0.7690.0. Algunas cosas que encontre ahi: Me obligo a desinstalar la version que ya tenia en vez de actualizar por conflictos de paquetes. El browser no funciona, se tiene que usar 'This computer' , se ocupa correr un script? que se corra una verificacion al iniciar la app y si no esta disponible se corra el script para que este disponible, por lo tanto no pude probar lo del screenshot como en la tablet que esta por adb. Buscamos optimizar la velocidad de respuesta , desde que hacemos la peticion hasta que el bot la termina, busqueda, tarea, saludo, etc. Muchas veces divaga mucho y usa rutas largas para tareas simples. Ocupamos mejor la logica aqui para mejorar la velocidad. Revisa el repositorio https://github.com/milind-soni/OpenMausBot para verificar las mejoras que nos sirvan a nuestro bot enfocados solo en la aplicacion ANDROID standalone que tenemos. Ahora esta conectado el celular SIN ROOT para que hagas pruebas directamente."

L2: Release APK cert SHA-256 `8cccc80c…` vs local debug build `f6361516…` — same DN, different key, so Android refuses an in-place update. Fix with a repo-committed stable debug keystore; one more uninstall is unavoidable when switching to it.

L3: Phone probe: `v0.7690.0`, browser config `features.browser=true`, `browserEngine.engine=chrome`, server log `browser: preparing (chromium=true engine=ready)`. A real turn opened `https://example.com` with `browser_agent_browser_open` and answered "Example Domain" in 22,371 ms — browser works server-side; speed is the issue. No root needed: `run-as` and `adb forward` both work on the phone.

L4: Upstream `b121c5e30a..bb2e2eed40` has 192 commits. Explorer found no upstream fix for browser-at-boot or short-route replies; those are local work. Safe candidates: temp cleanup retries (`2553998eaf`, `bb39594fa5`), idle search worker close (`7e688f4ac4`), bounded control-client reads (`aef8d4f9d3`), shell repeat-key fix (`d37fde7fb2`).

L5: Browser was never actually broken server-side: `server/index.ts:15784-15795` already verifies `guestChromiumReady()` at boot and runs `ensureGuestChromium()` (the proot apt script) when missing. Phone logs show `browser: preparing (chromium=false …)` followed by `Chromium installed`, engine download and `engine=ready`. A real turn opened `example.com` in 22.4 s before the speed work.

L6: Fresh installs seeded a `claude` fixture engine, and the starter bot picked it — replies were literally "hello from fake claude". Removed that seed from `ensureServerConfig`; after `pm clear` the starter bot is `opencodeGo/opencode/big-pickle`. Warm greetings then took ~3.1 s; first cold turn 12.3 s.

L7: Ported `d37fde7fb2`, `7e688f4ac4` and the browser-sites/caddy part of `2553998eaf` into our tree. Typecheck green, 110 focused tests green. `.gitignore` now allows the checked-in `android-test/app/debug.keystore`; local APK cert SHA-256 `2b545884…` will be identical in CI. Bounded control-client reads were left out because their helper is absent locally.
