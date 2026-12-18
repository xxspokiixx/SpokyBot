import { androidBridge } from "./android-bridge";
import { installedAndroidApps } from "./android-apps";

/** Push the phone's current read-only snapshot to the harness so a bot's `phone_data` tool can answer from it. */
export async function pushPhoneData(): Promise<void> {
  const bridge = androidBridge();
  if (!bridge?.phoneDataJson) return;
  let data: Record<string, unknown>;
  try {
    data = JSON.parse(bridge.phoneDataJson()) as Record<string, unknown>;
  } catch {
    return;
  }
  data.apps = installedAndroidApps();
  try {
    await fetch("/api/internal/android-phone-data", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify(data),
    });
  } catch {
    // The harness may be restarting; the next interval or app resume retries.
  }
}
