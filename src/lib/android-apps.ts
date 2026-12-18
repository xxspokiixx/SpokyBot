import { androidBridge } from "./android-bridge";

export interface InstalledAndroidApp {
  name: string;
  package: string;
}

export function installedAndroidApps(): InstalledAndroidApp[] {
  const bridge = androidBridge();
  if (!bridge?.installedAppsJson) return [];
  try {
    return JSON.parse(bridge.installedAppsJson()) as InstalledAndroidApp[];
  } catch {
    return [];
  }
}

export function openAndroidApp(packageName: string): boolean {
  const bridge = androidBridge();
  if (!bridge?.openApp || !/^[A-Za-z0-9_.]+$/.test(packageName)) return false;
  bridge.openApp(packageName);
  return true;
}

/** Commands queued by a bot tool are delivered here; the bridge is only callable from the page. */
export async function pollAndroidCommands(): Promise<void> {
  const bridge = androidBridge();
  if (!bridge?.openApp && !bridge?.backgroundWake) return;
  try {
    const response = await fetch("/api/internal/android-commands");
    if (!response.ok) return;
    const body = await response.json() as { commands?: Array<{ kind?: string; packageName?: string; fields?: Record<string, unknown> }> };
    for (const command of body.commands ?? []) {
      if (command.kind === "open_app" && command.packageName) openAndroidApp(command.packageName);
      if (command.kind === "wake") bridge?.backgroundWake?.();
      if (command.kind === "input") bridge?.backgroundInputJson?.(JSON.stringify(command.fields ?? {}));
    }
  } catch {
    // The harness may be restarting; the next poll retries.
  }
}
