import { lazyScreen } from "./lazy-screens";

// Overlays that gate on onboarding or a notice; they are mounted on every page but rarely visible.
export const LazyAppNotices = lazyScreen("AppNotices", async () => (await import("./AppNotices")).AppNotices);
export const LazyMausBotWelcome = lazyScreen("MausBotWelcome", async () => (await import("./MausBotWelcome")).MausBotWelcome);
export const LazyGuidedTour = lazyScreen("GuidedTour", async () => (await import("./onboarding/GuidedTour")).GuidedTour);
export const LazyFirstConversationTour = lazyScreen("FirstConversationTour", async () => (await import("./onboarding/FirstConversationTour")).FirstConversationTour);
