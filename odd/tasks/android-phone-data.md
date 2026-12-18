# Android phone data for the standalone app
Branch: main | Delivery: work units | Runner: focused vitest, typecheck, adb on phone 323950177621

## Specs

S1 (verbatim user request): "si , la intencion es que se le pueda pedir acciones al bot como cuantas veces me ha llamado tal contacto, o cuantos numeros desconocidos me han llamado los ultimos 3 dias, ultimo mensaje SMS, eventos de calendario de manana, etc"
S2 (assumption): the bot cannot call the WebView bridge directly. The WebView pushes a read-only snapshot of authorized phone data to the harness over loopback on load/resume and periodically; MCP tools read the latest snapshot in memory. No data is persisted to disk or logged.
S3 (acceptance): on Android 16 / NX733J, after granting READ_CALL_LOG, READ_SMS, READ_CONTACTS, READ_CALENDAR and enabling the notification listener, a bot turn can answer call counts, unknown-number counts in the last 3 days, last SMS and tomorrow's calendar events from real device data.
S4 (non-goal): Wireless Debug / shell-tier access stays out.
S5 (verbatim user request): "podemos tener acceso a apps instaladas? por ejemplo quiero pedirle al bot que abra la app de slack y revise un canal"
S6 (verbatim user request): "Que se vea lo que lleva descargado."
S7 (verbatim user request): "conecte el celular , deje abierto slack y el canal y opcion seleccionada que quiero revisar (Outlook calendar>Home>Tomorrow) haz los ajustes y pruebas para que el bot pueda hacer esa tarea cuando le pida 'revisa mi juntas de mañana '"

## Tasks

- T1 — S1,S3 — inline — native Kotlin bridge: runtime permissions, call log, SMS, contacts, calendar instances, notification listener and JSON methods; status: done; commit: none.
- T2 — S2 — inline — WebView snapshot pusher and harness endpoint/store; status: done — auto-push on load/resume/30 s, in-memory TTL 5 min; commit: none.
- T3 — S2,S3 — inline — MCP tools for the bot reading the snapshot; status: done — `agents_phone_data`; commit: none.
- T4 — S1-S4 — focused tests, typecheck, on-device verification; status: done — 93 tests green, real call/SMS/calendar answers; commit: none.
- T5 — S5,S6 — installed-app list, `agents_android_open_app` tool with a queued command channel, notification `channel` field, and MB download progress; status: done — 94 tests green, on-device bot turn and progress verified; commit: 7af380a6d7.
- T6 — S7 — `phone_screen` tool reading the live accessibility tree, explicit Android prompt rule, asset manifest so new server chunks actually reach the device; status: done — real turn used `agents_phone_screen`; commit: pending.

## Log

L1 (2026-12-18): "si , la intencion es que se le pueda pedir acciones al bot como cuantas veces me ha llamado tal contacto, o cuantos numeros desconocidos me han llamado los ultimos 3 dias, ultimo mensaje SMS, eventos de calendario de manana, etc"

L2: Device `323950177621` is NX733J, Android 16 / SDK 36, no root. None of the target permissions are declared or granted in the APK yet.

L3: Implemented `PhoneNotificationsService` (notification mirror into app-private SharedPreferences), Kotlin bridge methods `phoneDataJson`, `requestPhonePermissions`, `openNotificationSettings`, and read-only queries for CallLog, `content://sms/inbox`, ContactsContract and CalendarContract.Instances. `phoneDataJson` now catches exceptions and returns an error object instead of throwing into the WebView. Two Android gotchas fixed: `LIMIT` is not allowed in a ContentResolver sort clause (cap in the loop instead), and the UI bundle must be rebuilt with `pnpm build`, not only `pnpm build:server`, or the WebView never pushes.

L4: Harness side: `server/android-phone-data.ts` keeps one in-memory snapshot with a five-minute TTL; `POST /api/internal/android-phone-data` receives it from the WebView, `GET` serves it to the `agents_phone_data` tool added to the agents catalog and dispatch. Nothing is persisted or logged. Profile menu gained a "Phone access" row on Android that requests permissions and opens notification-listener settings.

L5: On-device proof after granting READ_CALL_LOG/READ_SMS/READ_CONTACTS/READ_CALENDAR and enabling the listener: snapshot had 200 calls, 30 SMS, 215 contacts, 5 events; a bot turn using `agents_phone_data` answered "1 incoming call in the last 3 days" from real CallLog data, and a second turn gave the last SMS and tomorrow's three calendar events.

L6 (2026-12-18, tablet `R52RC08JS2E`): Added `QUERY_ALL_PACKAGES`, Kotlin `installedAppsJson` (90 non-system apps on the tablet) and `openApp(package)` guarded by a package-name regex. The WebView includes `apps` in the snapshot and polls `GET /api/internal/android-commands` every 5 s; `POST` queues commands, and `GET` takes them as the acknowledgement. New `agents_android_open_app` tool validates the package against the latest snapshot before queueing, so it cannot launch an arbitrary name. Verified with a real bot turn: `agents_android_open_app` returned ok=true, the bot replied "Listo, abrí Telegram", and Telegram became the top resumed activity after being force-stopped. No direct reading of Slack private data: for a channel, the bot reads the notification mirror, now extended with `channel` from `EXTRA_CONVERSATION_TITLE`/`EXTRA_SUB_TEXT` and `bigText`; a notification posted through `cmd notification` was captured into the snapshot. Notification listener had to be re-enabled after the clean install using `cmd notification allow_listener`.

L7 (2026-12-18, S6): The 0% progress the user saw came from the earlier APK whose status bridge used the wrong DownloadManager column. Current bridge exposes `bytes`/`total` and the overlay renders `24% · 111 MB of 460 MB` with a matching 24% bar during a real download. A background WebView throttles its 1 s poll, so progress only ticks while SpokyBot is foregrounded; the download itself continues.

L8 (2026-12-18): Commit `7af380a6d7` pushed; CI run `50250020686` succeeded and published `v0.7697.0` as Latest. Tablet `/api/updates/check` reports `latest=0.7697.0 available=true`. RDD assess was medium / `under_budget` once generated assets were stashed and untracked files declared; the initial high was `unassessable` noise, not a risk signal. Generated assets remain in stash@{0}; CI regenerates them.

L9 (2026-12-18, phone `323950177621`): The bot first answered "revisa mi juntas de mañana" from `agents_phone_data` local calendar events, not from the Slack view the person left open. Added `phone_screen`: `server/android-screen.ts` connects to the app's loopback accessibility socket (token from `OMB_ANDROID_APPS_TOKEN`), sends `{action:"screen"}`, and returns accessible labels in order; `GET /api/internal/android-screen` exposes it and `agents_phone_screen` calls it. Two deployment problems surfaced: (1) tool descriptions alone did not change tool choice, so `ANDROID_FAST_PATH_PROMPT` now explicitly says to call `phone_screen` first when the person asks to review something left open; (2) the phone kept the old server bundle because Android `AssetManager.list()` truncated the 108-chunk directory at 63 files, so a newly emitted chunk never arrived. `prepare-android-assets.mjs` now writes `MANIFEST.txt` with every staged path and Kotlin `copyManifestAssets` copies exactly those paths. Android also resets `enabled_accessibility_services` on every APK reinstall, so it was re-enabled by adb for the test. Final real turn: `agents_phone_screen` ok=true and the bot answered from the visible Slack Outlook Calendar › Tomorrow text ("Your schedule for Saturday, December 19, 2026 is empty"), noting the local calendar differs. Typecheck clean, 71 focused tests green.
