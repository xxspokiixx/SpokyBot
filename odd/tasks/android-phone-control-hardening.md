# Android phone control: authenticate the loopback service and add on-device screenshots
Branch: current working tree (uncommitted round) | Delivery: work units, no push | Runner: `node --check android-test/linux/android-device-phone.mjs`, `gradlew :app:assembleDebug`, on-device loopback probe on `R52RC08JS2E`

## Specs

S1 (verbatim user request): "realiza los 2 hallazgos y lo de skipped, no queremos romper nada y queremos tener todo cubierto para una app estable y limpia"

S2 (assumption, scoped to Android): finding 1 = implement the missing on-device `screenshot` capability; finding 2 = authenticate `DeviceAppsService`'s loopback TCP socket with a per-install shared token; "lo de skipped" = empirically verify that the socket is reachable outside the app process and that the new auth does not break any MCP phone tool.

S3 (acceptance): the connected device is `R52RC08JS2E` (SM_P610 / gta4xlwifi, Android 16). The APK builds and installs; unauthenticated commands are refused; authenticated `status`, `read_screen` and `screenshot` work; no existing phone tool regresses. No other uncommitted work in the tree is touched.

## Tasks

- T1 — S2,S3 — inline — authenticate the loopback service (token file written by `NodeHostService`, checked by `DeviceAppsService`, sent by `android-device-phone.mjs`); status: done — unauthenticated probe refused on device, authenticated probe accepted; commit: none.
- T2 — S2,S3 — inline — on-device screenshot via `AccessibilityService.takeScreenshot()` (`canTakeScreenshot` in the service config, JPEG over the same JSON socket, MCP image content result); status: done — 1280x768 JPEG, FF D8 magic, verified visually; commit: none.
- T3 — S2,S3 — inline — empirical verification on `R52RC08JS2E`: unauthenticated rejection, authenticated tool calls, screenshot bytes, APK rebuild/install; status: done — MCP end-to-end over `adb forward` for `status`, `read_screen`, `list_apps`, `batch`, `screenshot`; commit: none.
- T4 — S3 — inline — update `android-test/README.md` and close this document; status: done; commit: none.

## Log

L1 (2026-12-14): "realiza los 2 hallazgos y lo de skipped, no queremos romper nada y queremos tener todo cubierto para una app estable y limpia"

L2: Prior comparison established the two findings: `android-device-phone.mjs:181-183` returns a text error for `screenshot`, and `DeviceAppsService.kt:46,82-88` accepts unauthenticated JSON from any app that can reach `127.0.0.1:8798`. The skipped item was the empirical check of that reachability.

L3: Route evidence: four dependent units with a shared edit surface in `android-test/`, so all work stays inline; the parent owns git and verification. RDD is enabled (global), so any work-unit commit would trigger native review; no commit until the implementation and device checks are observed.

L4: Android API checked against the primary reference: `AccessibilityService.takeScreenshot(int displayId, Executor executor, TakeScreenshotCallback callback)` requires `android:canTakeScreenshot="true"` in the service meta-data and returns a `ScreenshotResult` whose hardware buffer is wrapped with `Bitmap.wrapHardwareBuffer`. Device: `adb devices -l` → `R52RC08JS2E device product:lineage_gta4xlwifi model:SM_P610 device:gta4xlwifi transport_id:1`. Build config: compileSdk 35, minSdk 26, targetSdk 28.

L5: Mapping found the phone MCP is NOT spawned with the server's full env: `phoneIntegration()` in `server/index.ts:2556-2564` builds an explicit env object. Fix: `NodeHostService.processEnv()` exports `OMB_ANDROID_APPS_TOKEN`, `phoneIntegration()` forwards it to the MCP child, and the MCP adds `token` to every JSON command. Desktop env lacks the variable, so desktop behaviour is unchanged.

L6: Test-first: extended `server/testing/android-device-phone.test.ts` with token and image assertions. RED observed (2 failed / 3 passed). Pre-existing harness defect fixed in the same file: the staged `.mjs` is CRLF, so `indexOf("\n}\n")` never matched `parseSteps` and the suite aborted before running any test; the source is now normalised to LF at load.

L7: GREEN after implementation: 5/5 tests pass; `node --check` clean; `pnpm typecheck` clean; `pnpm build:server` rebuilt `dist-server`; `prepare-android-assets.mjs` staged 56.4 MB with VERSION `omb-test-0.7683.0-server3a3498fa-ui1db8115716a029bb-linuxa71e55fb`; Gradle `:app:assembleDebug` BUILD SUCCESSFUL; `adb install -r` Success.

L8: On-device evidence on `R52RC08JS2E`: unauthenticated `{"action":"status"}` → `{"ok":false,"error":"app control token rejected"}` (the previously skipped reachability check is now closed); token file 36 chars in app-private `files/device-apps-token`; authenticated `status` → `ok:true`. Direct socket `screenshot` → 1280x768 JPEG, magic FF D8, 73,414 bytes, visually confirmed as the live app screen. MCP end-to-end over `adb forward tcp:18798 tcp:8798`: `status`, `read_screen`, `list_apps`, `batch` and `screenshot` all returned valid results with the token, and the staged bundle contains the env forwarding.

L9: No commits: the worktree already carries unrelated uncommitted source and 1,600+ generated asset edits from earlier rounds; this round deliberately left all of them untouched. RDD is enabled, so a work-unit commit would trigger native review; the user asked for a stable, clean app, not a publish step.

L10: Final checks: focused proxy suite 5/5 GREEN; `pnpm typecheck` and `oxlint --deny-warnings` clean. `server/drivers/phone-proxy.test.ts` has 5 pre-existing failures in its lazy-claim stub (it returns a plain object without `json()`, while `createPhoneClaim` at `phone-proxy.ts:395` calls `response.json()`); both that file and the driver are unmodified, so no change was made there. Verification scratch (device `/data/local/tmp/omb-*`, host temp probe/requests/shot files and `adb forward tcp:18798`) was removed.

L11 (bot-turn verification): an isolated harness with the fixture `claudeAgent` engine and scripted `FAKE_CLAUDE_TOOL_CALLS` ran a real bot turn against the forwarded phone socket. Initial run exposed a false error: the bundled server always spawned `drivers/phone-proxy.js` (ADB), so the turn reported a USB device and a PNG instead of our on-device MCP. `server/index.ts` now honours `OMB_PHONE_PROXY_PATH` and `NodeHostService.processEnv` exports it pointing at `files/linux/android-device-phone.mjs`. Second run: `status` → `{"available":true,"service":"granted","device":"this device"}`, `screenshot` → `mimeType:"image/jpeg"`, both `ok:true`, reply terminal, digest `durationMs` 582 ms. ACK: send accepted in 45 ms, tool calls at +438 ms and +571 ms, reply at +866 ms.

L12: Correction to L11: `opencode-go.ts:415` is only the model-catalog probe. Real ACP turns build `mcpServers` at `acp/core.ts:1063` via `acpMcpServers(turn)`, so `opencodeGo` does support MCP.

L13 (option A implemented): `acp/core.ts` capabilities now include `phoneMcp: true`; `turn-mcp.ts` adds `add("phone", turn.integrations?.phone)`; RED observed in `server/drivers/turn-mcp.test.ts` (1 failed / 9 passed) before the mount, GREEN after (15/15 combined with the on-device proxy test). Typecheck and oxlint clean.

L14: Guest-spawn blocker: OpenCode runs inside the proot guest and cannot spawn the host's `libnodeexec.so` + staged `.mjs`; its log showed `server unavailable key=phone type=local status=failed`. Added an HTTP bridge: `HarnessMcpKind` includes `phone`, `harnessMcpTokenEnv("phone")`, `HARNESS_KINDS` includes `phone`, `phoneIntegration()` returns a harness MCP proxy for `phone` when `onDeviceAvailable()`, and `server/phones/on-device.ts` spawns the staged MCP and returns JSON-RPC. Internal route `/api/internal/phone/mcp` validates the turn capability and unwraps the MCP result (first version nested the whole JSON-RPC envelope, which yields zero tools; fixed).

L15: On-device verification on `R52RC08JS2E`: APK rebuilt and installed several times; `/api/instances` shows `opencodeGo phoneMcp=true deviceMcp=true state=available`; instrumented run confirmed `acp mcp opencodeGo true phone,agents,browser` and `phone mcp route tools/list`, i.e. the mount and bridge are reached; direct `onDeviceRequest({method:"tools/list"})` against the forwarded device socket returns all 11 tools. A real fresh-thread bot turn still replies that no phone tools are mounted and shows no phone activity, so the in-app bot path is NOT verified working. Instrumentation was removed; no user config was edited.

L16 (final): the engine path could not be made to work and every experiment was reverted for stability: ACP `mcpServers` mount, HTTP bridge, V2/V1 `opencode.json` MCP with per-turn engine churn, and `phone_*` tools prefixed onto the working `agents` MCP. Evidence: the bot's own tool inventory listed only `agents_*`/`browser_*` plus built-ins; OpenCode logged `server unavailable key=phone`, config compatibility diagnostics, and `ripgrep execution failed` for the installed skill. Root via Magisk `su` was used read-only; `adb root` is disabled by developer option. Device: SM-P610 / gta4xlwifi / LineageOS, Android 16 (BP4A.251205.006), tablet, serial R52RC08JS2E. `server/phones/on-device.ts` was deleted, all related edits reverted, stale device `opencode.json` removed, and `rg` left in the guest rootfs (harmless). Final APK reinstalled: `/api/health` 200, unauthenticated socket command rejected, authenticated `screenshot` returns JPEG. Typecheck and 31 focused tests green. The direct socket path is verified; the engine path stays unresolved.

L17 (last-place instrumentation, tag check): logged the exact `session/new` `mcpServers` array. With `agents`, `browser`, and the phone server present, OpenCode received all three as HTTP servers but `init count=2` and no call to the phone endpoint. Tried the canonical tag `device` (`shared/phone-apps.ts:12 PHONE_MCP_SERVER = "device"`), aliases `phone` and `tablet`, all three together, both orders, and a two-server payload (`phone` + `agents` after dropping `browser`). In every case OpenCode connected only to `agents`/`browser`; no `device_*`, `phone_*`, or `tablet_*` tool appeared and the harness's device route was never hit. Conclusion: the tag is not the cause; this OpenCode build ignores that MCP endpoint. All instrumentation and the bridge were removed again; app reverted to the verified stable state.
