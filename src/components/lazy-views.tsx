import { lazyScreen } from "./lazy-screens";

// Views drawn only in a mode or a first-run step; the chat is the first paint on a phone.
export const GroupView = lazyScreen("GroupView", async () => (await import("./GroupView")).GroupView);
export const WebPanelPage = lazyScreen("WebPanelPage", async () => (await import("./WebPanelPage")).WebPanelPage);
export const CloudWelcome = lazyScreen("CloudWelcome", async () => (await import("./cloud-welcome/CloudWelcome")).CloudWelcome);
export const CloudIntent = lazyScreen("CloudIntent", async () => (await import("./CloudIntent")).CloudIntent);
export const CloudEngineSignIn = lazyScreen("CloudEngineSignIn", async () => (await import("./CloudEngineSignIn")).CloudEngineSignIn);
export const NoEngines = lazyScreen("NoEngines", async () => (await import("./NoEngines")).NoEngines);
