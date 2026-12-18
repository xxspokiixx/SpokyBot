# Android phone data for the standalone app
Branch: main | Delivery: work units | Runner: focused vitest, typecheck, adb on phone 323950177621

## Specs

S1 (verbatim user request): "si , la intencion es que se le pueda pedir acciones al bot como cuantas veces me ha llamado tal contacto, o cuantos numeros desconocidos me han llamado los ultimos 3 dias, ultimo mensaje SMS, eventos de calendario de manana, etc"
S2 (assumption): the bot cannot call the WebView bridge directly. The WebView pushes a read-only snapshot of authorized phone data to the harness over loopback on load/resume and periodically; MCP tools read the latest snapshot in memory. No data is persisted to disk or logged.
S3 (acceptance): on Android 16 / NX733J, after granting READ_CALL_LOG, READ_SMS, READ_CONTACTS, READ_CALENDAR and enabling the notification listener, a bot turn can answer call counts, unknown-number counts in the last 3 days, last SMS and tomorrow's calendar events from real device data.
S4 (non-goal): Wireless Debug / shell-tier access stays out.

## Tasks

- T1 — S1,S3 — inline — native Kotlin bridge: runtime permissions, call log, SMS, contacts, calendar instances, notification listener and JSON methods; status: done; commit: none.
- T2 — S2 — inline — WebView snapshot pusher and harness endpoint/store; status: done — auto-push on load/resume/30 s, in-memory TTL 5 min; commit: none.
- T3 — S2,S3 — inline — MCP tools for the bot reading the snapshot; status: done — `agents_phone_data`; commit: none.
- T4 — S1-S4 — focused tests, typecheck, on-device verification; status: done — 93 tests green, real call/SMS/calendar answers; commit: none.

## Log

L1 (2026-12-18): "si , la intencion es que se le pueda pedir acciones al bot como cuantas veces me ha llamado tal contacto, o cuantos numeros desconocidos me han llamado los ultimos 3 dias, ultimo mensaje SMS, eventos de calendario de manana, etc"

L2: Device `323950177621` is NX733J, Android 16 / SDK 36, no root. None of the target permissions are declared or granted in the APK yet.

L3: Implemented `PhoneNotificationsService` (notification mirror into app-private SharedPreferences), Kotlin bridge methods `phoneDataJson`, `requestPhonePermissions`, `openNotificationSettings`, and read-only queries for CallLog, `content://sms/inbox`, ContactsContract and CalendarContract.Instances. `phoneDataJson` now catches exceptions and returns an error object instead of throwing into the WebView. Two Android gotchas fixed: `LIMIT` is not allowed in a ContentResolver sort clause (cap in the loop instead), and the UI bundle must be rebuilt with `pnpm build`, not only `pnpm build:server`, or the WebView never pushes.

L4: Harness side: `server/android-phone-data.ts` keeps one in-memory snapshot with a five-minute TTL; `POST /api/internal/android-phone-data` receives it from the WebView, `GET` serves it to the `agents_phone_data` tool added to the agents catalog and dispatch. Nothing is persisted or logged. Profile menu gained a "Phone access" row on Android that requests permissions and opens notification-listener settings.

L5: On-device proof after granting READ_CALL_LOG/READ_SMS/READ_CONTACTS/READ_CALENDAR and enabling the listener: snapshot had 200 calls, 30 SMS, 215 contacts, 5 events; a bot turn using `agents_phone_data` answered "1 incoming call in the last 3 days" from real CallLog data, and a second turn gave the last SMS and tomorrow's three calendar events.
