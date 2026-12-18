// Drive and read the live Android screen through the app's granted AccessibilityService. The service
// listens on loopback and checks a per-install token; no adb or root is involved.
import { connect, type Socket } from "node:net";

export interface AndroidScreen {
  lines: string[];
  text: string;
}

interface ServiceAnswer {
  ok?: boolean;
  error?: string;
  nodes?: Array<{ text?: string; description?: string; className?: string; id?: string }>;
}

interface Options {
  displayId?: number;
  port?: number;
  token?: string;
  connectFn?: (port: number, host: string, onConnect: () => void) => Socket;
  timeoutMs?: number;
}

/** One line per accessible label, in screen order. Pure layout nodes contribute nothing. */
export function screenLines(nodes: ServiceAnswer["nodes"]): string[] {
  return (nodes ?? [])
    .map((node) => [node.text, node.description].filter(Boolean).join(" • ").trim())
    .filter((line) => line.length > 0)
    .slice(0, 250);
}

/** Navigation only. Typing is limited to plain app/channel names so a bot cannot enter a secret or a command. */
const ALLOWED_ACTIONS = new Set(["open", "tap_text", "tap", "press", "swipe", "type"]);
const SAFE_TEXT = /^[A-Za-z0-9 _.,@-]{1,80}$/;

export function androidActionAllowed(action: string, fields: Record<string, unknown> = {}): boolean {
  if (!ALLOWED_ACTIONS.has(action)) return false;
  if (action !== "type") return true;
  return typeof fields.text === "string" && SAFE_TEXT.test(fields.text);
}

function askService(payload: Record<string, unknown>, options: Options = {}): Promise<ServiceAnswer> {
  const port = options.port ?? Number(process.env.OMB_ANDROID_APPS_PORT ?? 8798);
  const token = options.token ?? process.env.OMB_ANDROID_APPS_TOKEN?.trim() ?? "";
  if (!token) return Promise.reject(new Error("App control is not available in this build."));
  const open = options.connectFn ?? connect;
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      client.destroy();
      reject(new Error("The app control service did not answer in time."));
    }, options.timeoutMs ?? 8_000);
    let buffer = "";
    const finish = (callback: () => void) => {
      clearTimeout(timer);
      client.destroy();
      callback();
    };
    const client = open(port, "127.0.0.1", () => {
      client.write(JSON.stringify({ ...payload, token }) + "\n");
    });
    client.setEncoding("utf8");
    client.on("data", (chunk: string) => {
      buffer += chunk;
      const end = buffer.indexOf("\n");
      if (end < 0) return;
      let answer: ServiceAnswer;
      try {
        answer = JSON.parse(buffer.slice(0, end)) as ServiceAnswer;
      } catch {
        finish(() => reject(new Error("The app control service sent a malformed answer.")));
        return;
      }
      if (!answer.ok) {
        finish(() => reject(new Error(answer.error ?? "The app control service refused the request.")));
        return;
      }
      finish(() => resolve(answer));
    });
    client.on("error", () => {
      finish(() => reject(new Error("Enable SpokyBot app control in Settings → Accessibility, then try again.")));
    });
  });
}

/** The lock screen and a blank display both expose only SystemUI nodes; neither can show an app's view. */
export function screenIsLocked(nodes: ServiceAnswer["nodes"]): boolean {
  const all = nodes ?? [];
  if (all.length === 0) return true;
  return all.every((node) => (node.id ?? "").startsWith("com.android.systemui") || (node.className ?? "").includes("SurfaceView"));
}

export async function readAndroidScreen(options: Options = {}): Promise<AndroidScreen> {
  const answer = await askService(options.displayId && options.displayId > 0
    ? { action: "screen", displayId: options.displayId }
    : { action: "screen" }, options);
  if (screenIsLocked(answer.nodes)) {
    throw new Error("The phone is locked or its screen is off. Unlock it and leave the app open, then try again. Notifications still work while locked.");
  }
  const lines = screenLines(answer.nodes);
  return { lines, text: lines.join("\n") || "No accessible text is visible on the screen." };
}

export interface PhoneStep {
  action: string;
  fields?: Record<string, unknown>;
  wait_ms?: number;
}

/** Runs a known navigation sequence in one call: the wins are the model round trips, not the socket. */
export async function runAndroidBatch(steps: PhoneStep[], options: Options = {}): Promise<AndroidScreen> {
  const pause = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));
  for (const step of steps) {
    const fields = step.fields ?? {};
    try {
      await sendAndroidAction(step.action, fields, options);
    } catch (error) {
      // Tapping Search opens an animated field; typing immediately can land before it has focus.
      if (step.action !== "type") throw error;
      await pause(400);
      await sendAndroidAction(step.action, fields, options);
    }
    const wait = step.wait_ms ?? 300;
    if (wait > 0 && wait <= 1500) await pause(wait);
  }
  return readAndroidScreen(options);
}

export function sendAndroidAction(action: string, fields: Record<string, unknown>, options: Options = {}): Promise<ServiceAnswer> {
  if (!androidActionAllowed(action, fields)) return Promise.reject(new Error(`Action "${action}" is not allowed with those fields.`));
  return askService({ action, ...fields }, options);
}
