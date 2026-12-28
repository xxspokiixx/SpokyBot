# Android floating bubbles: manifest, lock screen, size and animated sprites

Objective: keep the staged Android web bundle's MANIFEST consistent, hide bubbles/chat on screen lock and AOD, shrink bubbles by 25%, and play animated bot sprites in bubbles. Branch: main. Delivery: work units, push + GitHub Release via `.github/workflows/android-apk.yml`. Test runner: `./gradlew.bat :app:assembleDebug`, `./gradlew.bat :app:testDebugUnitTest`, `adb -s R52RC08JS2E`, `adb -s "adb-323950177621-Z8TbXn (2)._adb-tls-connect._tcp"`.

## Specs

S1 (verbatim user request): "actualiza el MANIFEST.txt para solucionar los futuros problemas."

S2 (verbatim user request): "1. al bloquear la pantalla el chat bubble o la ventana del chat persisten y se muestran en el AOD. El comportamiento debe ser 'al bloquear la pantalla, la ventana del chat se cierra y el chat bubble no se muestra en AOD ni en la pantalla bloqueada.'"

S3 (verbatim user request): "2. haz un 25% mas pequenas las chat bubbles, se muestran muy granden ahorita."

S4 (verbatim user request): "3. las chat bubbles deben mostrar el sprite con movimiento (si es que tiene el sprite que usa el bot)"

## Tasks

- T1 — S1 — inline — regenerate stale `MANIFEST.txt` (2151 -> 2276 entries) and add a Gradle `syncOmbManifest` preBuild task so APK assets and manifest cannot drift; status: done, verified by deleting an entry and confirming `assembleDebug` restores it in the APK.
- T2 — S2 — inline — dynamic `ACTION_SCREEN_OFF`/`ACTION_SCREEN_ON`/`ACTION_USER_PRESENT` receiver plus `KeyguardManager` check in `FloatingBubbles`; status: done, verified on P610 + Z70 (no overlay windows on lock or Z70 AOD/lockscreen), bubbles restore on `onResume`.
- T3 — S3 — inline — head 86dp -> 64dp and proportional row/badge/Master Ball geometry; status: done, verified 96x96 px on P610 (was 129) and 208x208 px on Z70 (was 279).
- T4 — S4 — inline — `ImageDecoder.decodeDrawable` + `Animatable` circular outline clip, view-key cache so polls do not restart animation; status: done, verified animated `/pokemon/animated/25.gif` frames change on both devices.
- T5 — S1-S4 — inline — build, 8 JVM tests green, P610 + Z70 verification, work-unit commits on `feature/android-bubble-polish`; status: done, push/release pending user decision.

## Log

L1 (2026-12-28): "actualiza el MANIFEST.txt para solucionar los futuros problemas.

puntos a trabajar de spokybot:
1. al bloquear la pantalla el chat bubble o la ventana del chat persisten y se muestran en el AOD. El comportamiento debe ser 'al bloquear la pantalla, la ventana del chat se cierra y el chat bubble no se muestra en AOD ni en la pantalla bloqueada.'
2. haz un 25% mas pequenas las chat bubbles, se muestran muy granden ahorita.
3. las chat bubbles deben mostrar el sprite con movimiento (si es que tiene el sprite que usa el bot)"

L2 (2026-12-28): Root cause of recurring Z70 black screen was `MANIFEST.txt` lagging the staged `omb/` tree (2151 vs 2276 files); regenerated it and added a Gradle `syncOmbManifest` task wired to `preBuild` so no APK can ship stale manifest entries again. For S2, `TYPE_ACCESSIBILITY_OVERLAY` windows show over keyguard, so `FloatingBubbles` now listens for screen-off/on and `ACTION_USER_PRESENT`, checks `KeyguardManager.isKeyguardLocked`, closes chat and removes heads/trash on lock, blocks `renderHeads`/`openChat` while locked, and restores heads on unlock (also hooked to `setAppForeground(true)` because Z70's ROM does not always emit `ACTION_USER_PRESENT`). For S4, `setBotFaces` publishes a static 96x96 PNG snapshot and `loadAvatar` previously used `ImageDecoder.decodeBitmap` (first GIF frame only); now animated `avatarUrl` GIFs decode with `decodeDrawable` and render via circular `clipToOutline` + `Animatable.start()`, prioritized over the static snapshot, with a `Head.viewKey` cache so the 6 s notification poll never restarts the animation. Verification: `:app:testDebugUnitTest` 8/8 green; corrupt-manifest build test; P610 head 96x96, Z70 head 208x208; animated `/pokemon/animated/25.gif` frame deltas 403/9216 px (P610) and 13078/43264 px (Z70) over 400 ms; KEYCODE_POWER lock + KEYCODE_WAKEUP AOD on Z70 left zero `CREATE_ACCESSIBILITY_OVERLAY` windows. Local build used freshly regenerated `dist`/`dist-server`/`omb` assets to avoid the Z70 asset mismatch; CI release not yet requested.
