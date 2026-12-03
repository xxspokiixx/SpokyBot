# Android code-splitting: panel chunks on top of manualChunks
Branch: current working tree (uncommitted round) | Delivery: work units, no push | Runner: `pnpm exec vitest run <files>`, `pnpm typecheck`, `pnpm exec oxlint --deny-warnings`, `pnpm exec vite build`

## Specs

S1 (verbatim user request): "Usa swarm_init de Ruflo para un swarm de 4 agentes y luego task_assign, para este pendiente : 3. Lote de code-splitting (#8216/#8244/#8255) — el de mayor ganancia sostenida, pero es el más caro de portar porque nuestro src/ divergió; ahí conviene adoptar la idea (chunks por panel + manualChunks) más que el parche literal. recuerda que todo es enfocado a la aplicacion de Android."
S2 (verbatim user request): "Una vez que todo este listo y probado instala la aplicacion en el dispositivo conectado por adb"
S3 (assumption, scoped to Android): adopt the upstream *idea* only: `manualChunks` (already landed in this round) plus lazy per-panel/per-view/per-overlay modules using the existing `lazyScreen` helper. Do not cherry-pick or transplant upstream diffs. The APK bundles `dist/` and `dist-server/`; no new runtime dependency or network fetch on the device.
S4 (acceptance): the connected device is `R52RC08JS2E` (SM_P610 / gta4xlwifi). Focused tests, typecheck, lint and Vite build pass; Android assets are regenerated; APK is installed with `adb install` only after those checks pass.

## Tasks

- T1 — S3 — inline (Ruflo agent `screens` assigned but unexecutable: no provider) — extend `src/components/lazy-screens.tsx` + `src/components/lazy-screens.test.ts`; status: done, `InboxPanel` deferred (CommandPalette and NotificationsPanel stay eager because `Sidebar.tsx` and `NotificationRail` still import those modules); commit: none.
- T2 — S3 — inline (Ruflo agent `views` assigned but unexecutable) — create `src/components/lazy-views.tsx` with 6 mode/first-run views; status: done; commit: none.
- T3 — S3 — inline (Ruflo agent `overlays` assigned but unexecutable) — create `src/components/lazy-overlays.tsx` with 4 onboarding/notice overlays (WelcomeGate stays eager: `localDesktopPage` is imported by 6 eager modules); status: done; commit: none.
- T4 — S1,S3,S4 — inline (Ruflo agent `wiring` assigned but unexecutable) — wire lazy modules into `src/App.tsx`, keep `vite.config.ts` manualChunks; status: done; commit: none.
- T5 — S2,S4 — inline — focused 30 tests green; typecheck/lint/build green (App 1,835 KB → 1,720 KB); full `src` suite has 7 pre-existing failures in 4 files, at least two in clean unrelated files (`WorkspaceBackupSettings.test.ts`, `BotIdentityAvatars.test.ts`); APK built and installed on `R52RC08JS2E`, launched and screenshotted without lazy-load errors; commit: none.
- T6 — follow-up (user request) — inline — `swarm_shutdown` terminated all 4 agents; WebView cache enabled; 11 lazy chunks imported successfully on device over CDP; status: done; commit: none.

## Log

L1 (2026-12-02): "Usa swarm_init de Ruflo para un swarm de 4 agentes y luego task_assign, para este pendiente : 3. Lote de code-splitting (#8216/#8244/#8255) — el de mayor ganancia sostenida, pero es el más caro de portar porque nuestro src/ divergió; ahí conviene adoptar la idea (chunks por panel + manualChunks) más que el parche literal. recuerda que todo es enfocado a la aplicacion de Android. Una vez que todo este listo y probado instala la aplicacion en el dispositivo conectado por adb"

L2: `swarm_init` created `swarm-1796257179729-t1rvxb` (hierarchical, 4 agents, specialized). Device verified with `adb devices -l`: `R52RC08JS2E device product:lineage_gta4xlwifi model:SM_P610 device:gta4xlwifi`.

L3: Prior round already landed `manualChunks` in `vite.config.ts` and the Android back-button hook. Upstream PRs inspected: #8216 server ESM code-splitting, #8244 lazy screens/views + polling, #8255 lazy overlays + App trim. Our `src/` already contains `lazy-screens.tsx` + 269-line test and App wiring for `preloadScreens`, but has no `lazy-views.tsx` or `lazy-overlays.tsx`.

L4: Route evidence for delegation: four independent units with disjoint edit surfaces, explicitly requested by the user. Parent owns `App.tsx`/`ChatView.tsx` seam only if a delegated unit cannot; T4 owns it. Parent owns git and all verification.

L5: `agent_execute` failed for all four agents with `No LLM provider configured. Set ANTHROPIC_API_KEY or ANTHROPIC_AUTH_TOKEN (Tier-3), OPENROUTER_API_KEY (#2042), or OLLAMA_API_KEY (Tier-2 — #1725).` The swarm and four assigned tasks persist, but no provider exists in this environment; parent executed T1-T4 inline under the already-authorized outcome.

L6: First test run exposed three false deferrals. `CommandPalette.tsx` is reached from `Sidebar.tsx` (`openCommandPalette`), `NotificationsPanel.tsx` from `NotificationRail` in App, and `WelcomeGate.tsx` from six eager modules (`localDesktopPage`) plus App's `useWelcomeViewer`. Those three were kept eager and removed from the deferred assertion; the count of lazy screens moved 19 → 20 for `InboxPanel`, and it joined the never-preloaded list.

L7: Verification observed: 30 focused tests green, `pnpm typecheck` green, `oxlint --deny-warnings` green, `vite build` green. App chunk 1,835 KB → 1,720 KB. 12 new lazy chunks staged into the APK (`GroupView` 44 KB, `CloudWelcome` 16 KB, `AppNotices` 29 KB, `MausBotWelcome` 11 KB, …).

L8: Full `src` suite: 7 failed / 7,929 passed / 3 todo in 4 files. Two identified failures are in unmodified files: `WorkspaceBackupSettings.test.ts` (backup categories 16 vs 8, export body) and `BotIdentityAvatars.test.ts` (`TeamMapPage.tsx:385` reads `capabilities.host.platform` from undefined). The other two files were lost because the background command piped through `Select-Object -Last 40`; a rerun of all 43 test files importing the touched components had exactly that one `BotIdentityAvatars` failure. No failing test touches the changed files.

L9: First APK install showed the `lazyScreen` failure toast on device. Root cause: `prepare-android-assets.mjs` rebranded every `MausBot` string, including a dynamic import specifier, so the page asked for `SpokyBotWelcome-D6heTRq4.js` while the file stayed `MausBotWelcome-D6heTRq4.js` (server answered with `text/html`). Fix: mask quoted asset references before rebranding; add the staging script's own hash to the `ui` segment of `VERSION` so the phone re-extracts the bundle when the staging rules change. A static check of all dynamic import specifiers now reports 0 missing files.

L10: Final device state: `adb install -r` Success; `am start -n com.openmausbot.test/.MainActivity`; PID 4733; no `lazy-screens` or module-load errors in logcat; screenshot shows the app normally with no red toast. `task_complete` recorded all four Ruflo tasks as `completed_by_parent` with the no-provider reason.

L11 (2026-12-03, follow-up 1-3): `swarm_shutdown` on `swarm-1796257179729-t1rvxb` terminated 4 agents. `server/static-files.ts:34` already sends `index.html` with `no-cache` and hashed `/assets/*` with `immutable`; the blocker was only `MainActivity`'s `clearCache(true)` and `LOAD_NO_CACHE`. Both were removed / changed to `LOAD_DEFAULT`. Rebuilt, reinstalled, relaunched (PID 8530); via WebView CDP on forwarded abstract socket `webview_devtools_remote_8530`, all 11 lazy component chunks imported successfully on the device (GroupView, WebPanelPage, CloudWelcome, CloudIntent, CloudEngineSignIn, NoEngines, AppNotices, MausBotWelcome, GuidedTour, FirstConversationTour, InboxPanel). Two reloads with `transferSize` measured: 19 asset entries with 0 bytes transferred (cache hit), document 1,496 bytes transferred (revalidated). Screenshot clean; no `lazy-screens` or module-load errors in logcat.

L12: Deferred to the next round by the user: fixing the 7 pre-existing `src` suite failures and porting upstream #8216 server ESM code-splitting.

L13: Commit `4822dc717f` captured 21 files (449 insertions, 80 deletions): prompt priority, manualChunks, Android back hook, lazy screen/view/overlay modules, WebView cache, rebrand fix, version stamp and feature doc. The 1,647 dirty generated asset files and unrelated pre-existing source edits were deliberately left out.

L14: Point 7 in progress. `BotIdentityAvatars.test.ts` mocked `useDesktopCapabilities()` without `host`, while `TeamMapPage.tsx:385` reads `capabilities.host.platform`; the mock now supplies `host: { platform: "linux" }`. `WorkspaceBackupSettings.test.ts` was stale against the expanded component: export body now carries `categories`, there are eight export plus eight restore checkboxes, and the re-enabled checkbox must be the first restore one. Both files now pass: 24 tests green.

L15: Point 8 done. `scripts/bundle-server.mjs` now splits the co-located entry points (`splitting: true`, `chunkNames: "[name]-[hash]"`) while keeping `cloud-home-start.ts` and `bot-box/box-bridge.ts`/`box-probe.ts` as standalone self-contained bundles; minify options were factored into `MINIFY_OPTIONS`. `pnpm build:server` produced 91 shared chunks, index.js 4,756 KB; a direct smoke of `dist-server/index.js` with a temp data dir answered `/api/health` 200; all 4,121 relative chunk references resolve.

L16: Point 4 identified the last two failing files: `src/locales/server-lines.test.ts` (four `server.checkBack.*` keys missing in German) and `src/lib/analytics-allowlist.test.ts` (three stale expectations around the NVIDIA NIM driver). Fixes: German translations added in `de.json`; `nvidia-nim` added to `TOOL_SCOPE_SUPPORT` as `native-and-mcp` (it also repairs `server/drivers/tool-scope-coverage.test.ts`); the two hardcoded expectation maps now include the NVIDIA slug and credential. `WorkspaceBackupSettings.test.ts` and `BotIdentityAvatars.test.ts` were updated as recorded in L14. Final full `src` suite: 780 files passed, 7,936 tests passed, 3 todo, 0 failed. `pnpm typecheck` and `oxlint --deny-warnings` green.

L17: Final commits: `4822dc717f` (code-splitting, back button, cache, rebrand fix), `3681f5b20e` (stale expectations + server ESM splitting), `9e003647c7` (Android build stamp 0.7683.0). Final APK rebuilt from that state, installed on `R52RC08JS2E` (versionCode 7683000), launched PID 12268, CDP verified all 11 lazy chunks and WebView cache (19 assets with transferSize 0), screenshot clean, logcat clean. All four assigned Ruflo tasks were shut down with the swarm.
