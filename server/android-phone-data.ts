// Read-only snapshot of the Android phone's own data, pushed by the WebView shell from Kotlin bridge calls.
// Nothing is written to disk or logged: the harness only keeps the latest snapshot in memory.

export interface PhoneSnapshot {
  at: number;
  granted: string[];
  calls?: Array<{ name?: string; number?: string; type?: string; duration?: number; at: number }>;
  sms?: Array<{ address?: string; body?: string; at: number }>;
  contacts?: Array<{ name?: string; number?: string }>;
  events?: Array<{ title?: string; start: string; end?: string; allDay?: boolean }>;
  notifications?: Array<{ app?: string; title?: string; channel?: string; text?: string; at: number }>;
  apps?: Array<{ name?: string; package?: string }>;
  virtualDisplayId?: number;
}

const MAX_AGE_MS = 5 * 60_000;
let snapshot: PhoneSnapshot | null = null;

export function setPhoneSnapshot(next: PhoneSnapshot): void {
  snapshot = next;
}

export function getPhoneSnapshot(): PhoneSnapshot | null {
  if (!snapshot || Date.now() - snapshot.at > MAX_AGE_MS) return null;
  return snapshot;
}

export interface DeviceCommand {
  kind: "open_app" | "wake" | "input";
  packageName?: string;
  fields?: Record<string, unknown>;
}

let commands: DeviceCommand[] = [];

export function queueDeviceCommand(command: DeviceCommand): void {
  commands.push(command);
  if (commands.length > 20) commands.shift();
}

/** The page polls this and executes the commands; taking them also acknowledges delivery. */
export function takeDeviceCommands(): DeviceCommand[] {
  const pending = commands;
  commands = [];
  return pending;
}
