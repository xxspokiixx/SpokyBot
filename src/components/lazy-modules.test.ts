// @vitest-environment happy-dom
import { expect, it } from "vitest";
import * as overlays from "./lazy-overlays";
import * as screens from "./lazy-screens";
import * as views from "./lazy-views";

it("keeps late panels, mode views and onboarding overlays behind a preload", () => {
  for (const module of [screens, views, overlays]) {
    const lazy = Object.values(module).filter((value): value is { preload: unknown } =>
      typeof value === "function" && "preload" in value);
    expect(lazy.length).toBeGreaterThan(0);
    for (const screen of lazy) expect(typeof screen.preload).toBe("function");
  }
  for (const [module, names] of [
    [screens, ["InboxPanel"]],
    [views, ["GroupView", "WebPanelPage", "CloudWelcome", "CloudIntent", "CloudEngineSignIn", "NoEngines"]],
    [overlays, ["LazyAppNotices", "LazyMausBotWelcome", "LazyGuidedTour", "LazyFirstConversationTour"]],
  ] as const) {
    for (const name of names) expect(module, `${name} must stay lazy`).toHaveProperty(name);
  }
});
