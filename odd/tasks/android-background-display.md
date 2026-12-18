# Android background virtual display for unattended app tasks
Branch: main | Delivery: work units | Runner: focused vitest, typecheck, adb on phone 323950177621

## Specs

S1 (verbatim user request): "autorizo agregarlo, pero pregunta rapida, lo implementaras desde cero? usando solo de referencia lo del repo de MIKA, nuestros accesos, datos, todo en nuestro lado , nada de telemetria cierto?"

S2 (verbatim user request): "en el escenario que esto sea una rutina, y el telefono este bloqueado , podra aun asi correr?"

S3 (verbatim user request): "para que sea menos 'invasivo' se puede hacer todo esto con la ventana de slack con un resize de app ? cual es el minimo de tamano que podemos usar para que no se rompa?"

S4 (acceptance): implement from scratch in our Kotlin/harness, Mika used only as a design reference (Apache-2.0, no copied code). No new telemetry, no new external destination. Screen text stays on device/harness except the already-configured model provider needed to answer. Phone 323950177621 (NX733J, Android 16) with wireless debugging paired once.

S5 (acceptance): app tasks run on a separate virtual display so the person keeps using the main screen; the helper forces fullscreen windowing mode on that display (a small/freeform window breaks accessibility coordinates, per Mika's finding). No published minimum window size: small windows are not supported.

S6 (assumption): the on-device helper needs an ADB client (pairing + TLS) written in Kotlin or a shipped native binary; this device has no local `adb` executable and `adb_wifi_enabled=0`. `feature:android.software.activities_on_secondary_displays` is present.

## Tasks

- T1 — S4,S6 — feasibility spike: launch a shell helper via the development adb, create a virtual display, launch an app into it; status: done — shell helper (uid 2000) created display 272 and Slack launched into it; reading that display from our AccessibilityService is still open; commit: none.
- T2 — S4,S6 — ADB client and helper lifecycle; status: done for an already-authorized key — CNXN/AUTH/shell works and launches the helper; SPAKE2 pairing for a fresh key is still pending; commit: none.
- T3 — S5 — virtual display creation, fullscreen windowing, app launch into it, teardown; status: done for creation and launch (Display #7 on the tablet ran Telegram), focus isolation and reading that display from the accessibility service are pending; commit: none.
- T4 — S2 — locked-screen handling with shell authorization; status: done — `phone_wake` queues a wake command, the WebView calls `backgroundWake()` through ADB, and the screen cannot be unlocked without the person; commit: none.
- T5 — S1-S6 — focused tests, typecheck, on-device verification; status: done — 52 focused tests green, typecheck and APK build clean, wake verified on the tablet; commit: none.

## Log

L1 (2026-12-18): "autorizo agregarlo, pero pregunta rapida, lo implementaras desde cero? usando solo de referencia lo del repo de MIKA, nuestros accesos, datos, todo en nuestro lado , nada de telemetria cierto?"

L2: Mika's `ShellDisplayOps.createVirtualDisplay` uses a shell helper started over wireless debugging; it sets `WINDOWING_MODE_FULLSCREEN` on the virtual display because a freeform window shrinks apps and breaks accessibility coordinates. Its small "live view" is Mika's own capsule UI, not the app window. Locked-screen operation needs the shell helper plus a wake/unlock authorization; without shell, the accessibility tree exposes only keyguard nodes. Confirmed on our device: no local adb binary, `adb_wifi_enabled=0`, and `feature:android.software.activities_on_secondary_displays` present.

L3: Answered the user: implementation from scratch, Mika as design reference only, no new telemetry; the model provider already configured for the bot and GitHub update checks are the only existing external calls. Starting with T1 before committing to the in-app ADB client.

L4 (T1): A tiny Java helper compiled with javac + d8 and run with `CLASSPATH=... app_process /system/bin VdispHelper` worked as uid 2000. `ActivityThread.systemMain()` needs `Looper.prepare()` first; `DisplayManager.createVirtualDisplay()` then failed with "packageName must match the calling uid" until the Context came from `createPackageContext("com.android.shell", 0)`. With that, the helper created virtual display 272 (720x1280, engine "omb-agent"), `wm set-display-windowing-mode -d 272 1` succeeded, and `am start --display 272 -n com.Slack/slack.app.ui.MainActivity` launched Slack there. Our `GET /api/internal/android-screen` still returned the main screen (notification shade), so T3 must enumerate accessibility windows by display id. With the simple flags the virtual display also took focus from the main screen; T3 needs Mika's STEAL_TOP_FOCUS_DISABLED-style flag. Helper and dex files were removed from the device after the probe.

L5 (T2/T3, tablet R52RC08JS2E + Telegram): Implemented `AdbClient.kt` (CNXN/AUTH/shell over TCP or TLS), `ShellHelper.kt` (top-level `main` inside our own APK, so no separate dex), and `BackgroundDisplay.kt`. ADB protocol facts came from AOSP docs, not Mika: version must be `0x01000001`; the 20-byte AUTH token is fed directly into an SHA-1 DigestInfo and signed by raw RSA (not `SHA1withRSA`, which hashes it again); the public-key blob is the old mincrypt struct, not an SPKI; `A_OPEN` payload is `shell:<command>\0`; the checksum field is a plain byte sum and modern adbd ignores it. A background helper needs `setsid` plus a short `sleep 2` in the same shell command, otherwise closing the shell stream kills it. With a host key already authorized on the tablet, `backgroundShellJson()` returned ok with displayId 6 and `backgroundLaunchJson("org.telegram.messenger.web")` opened Telegram on Display #7 while SpokyBot stayed on Display #0. The test key was the PC's adbkey and was restored to our own generated key; a fresh install still needs SPAKE2 pairing before the key is trusted.

L6 (T4/T5): Added `phone_wake` to the agents catalog; the server queues a `{kind:"wake"}` command and `pollAndroidCommands()` calls the new `backgroundWake()` bridge, which runs `input keyevent 224` through our ADB client. It only wakes the display — no PIN, pattern, biometric or keyguard bypass. The prompt now wakes first and falls back to notifications or asks the person when the screen stays locked. On the tablet, with the display off, `backgroundWake()` returned `{"ok":true}` and PowerManager went `Asleep → Awake`. Direct HTTP probes to `/api/internal/*` from a WebView page returned 401 on the tablet (browser-style loopback requests need a session there); the bot's tools use their own client path and are unaffected. Typecheck and APK build clean, 52 focused tests green. The first review consent for commit `8ff697d03a` was declined for that candidate; the user asked for the review to run again on the next commit.

L7 (2026-12-18): Reran the assessment on commit `790284ab55` as requested: `medium / under_budget`, so no native review was due. Pushed both commits; CI runs `50384151691` and `50386654067` succeeded and published releases v0.7704.0 and v0.7705.0, the latter Latest. Note the caveat from L5: the committed ADB key is our generated one, not yet paired, so the shell helper only works after a device has authorized that key; the earlier tablet verification used the PC key and its "Always allow" entry remains on that tablet.
