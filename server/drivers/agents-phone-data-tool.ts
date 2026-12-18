// Tools over the Android phone. Data reads never change anything; android_open_app only launches an
// installed app, and phone_screen reads the live accessibility tree of whatever the person left open.
import type { ToolCallContext, ToolCallResult } from "./agents-call.ts";
import type { Json } from "./agents-client.ts";

export const PHONE_DATA_TOOL = "phone_data";
export const OPEN_APP_TOOL = "android_open_app";
export const SCREEN_TOOL = "phone_screen";
export const ACTION_TOOL = "phone_action";
export const BATCH_TOOL = "phone_batch";
export const WAKE_TOOL = "phone_wake";
export const PHONE_DATA_TOOL_NAMES = new Set([PHONE_DATA_TOOL, OPEN_APP_TOOL, SCREEN_TOOL, ACTION_TOOL, BATCH_TOOL, WAKE_TOOL]);

export const PHONE_DATA_TOOL_DEFINITIONS = [{
  name: PHONE_DATA_TOOL,
  description: "Read the person's own Android phone data: recent calls, last SMS, contacts, calendar events, recent notifications and the list of installed apps. Only works in the SpokyBot Android app after the person granted access. Read-only. Use it for questions like how many times a contact called, unknown numbers in the last three days, the last SMS, which apps are installed, or what a Slack channel last notified. Counts and dates come from a snapshot up to five minutes old. To read what is currently open on the phone screen — an app the person left open, a Slack channel, or a view such as Outlook Calendar › Home › Tomorrow — use phone_screen instead of this tool.",
  inputSchema: { type: "object", additionalProperties: false, properties: {} },
}, {
  name: OPEN_APP_TOOL,
  description: "Launch an installed app on the person's Android phone by its package name, for example com.Slack for Slack. Only works in the SpokyBot Android app. Use phone_data first to find the exact package name. This only opens the app; it does not read its private messages. To report what the app posted, read the screen with phone_screen or the recent notifications from phone_data after it opens.",
  inputSchema: {
    type: "object",
    additionalProperties: false,
    properties: { package_name: { type: "string", minLength: 1, description: "Exact package name from phone_data." } },
    required: ["package_name"],
  },
}, {
  name: SCREEN_TOOL,
  description: "Read the text currently visible on the person's Android phone screen through the granted accessibility service. Use this when the person asks you to review, check or look at what is open on their phone — for example 'revisa mi juntas de mañana' while Slack shows Outlook Calendar › Home › Tomorrow, or 'what does this channel say'. It returns the accessible labels in screen order, including meeting titles and times. Read-only: it does not tap, type or change anything. If the person asks for tomorrow's meetings from their own calendar rather than the open screen, use phone_data instead.",
  inputSchema: { type: "object", additionalProperties: false, properties: {} },
}, {
  name: ACTION_TOOL,
  description: "Act on the person's Android phone to reach a view they asked you to review. Use it when the app or screen is not already open: open an app by name, tap_text an accessible label, tap coordinates from phone_screen, press a key, swipe, or type a plain app/channel name into a search field. Then call phone_screen to read the result. Typing accepts only short plain text — never passwords, codes, payment details or commands. It cannot send messages, post, buy or change settings.",
  inputSchema: {
    type: "object",
    additionalProperties: false,
    properties: {
      action: { type: "string", enum: ["open", "tap_text", "tap", "press", "swipe", "type"], description: "What to do." },
      name: { type: "string", description: "App name for open, e.g. Slack." },
      text: { type: "string", description: "Visible label for tap_text." },
      x: { type: "number" }, y: { type: "number" },
      key: { type: "string", description: "back, home, recent, enter, up, down, left, right." },
      direction: { type: "string", description: "up, down, left, right for swipe." },
      virtual: { type: "boolean", description: "Send this action to the agent's background display instead of the main screen. Supports tap, press and swipe with coordinates from phone_screen." },
    },
    required: ["action"],
  },
}, {
  name: BATCH_TOOL,
  description: "Run a known phone navigation sequence and return the final screen text in one call. Use this instead of several phone_action and phone_screen calls when you already know the steps, for example open Slack, tap_text 'Search', type 'Outlook Calendar', tap the result, tap_text 'Home', tap_text 'Tomorrow'. Each step is {action, fields, wait_ms?}; use wait_ms 300 after opening an app. At most 10 steps. Same restrictions as phone_action: no secrets, sending or settings changes.",
  inputSchema: {
    type: "object",
    additionalProperties: false,
    properties: {
      steps: {
        type: "array",
        minItems: 1,
        maxItems: 10,
        items: {
          type: "object",
          additionalProperties: false,
          properties: {
            action: { type: "string", enum: ["open", "tap_text", "tap", "press", "swipe", "type"] },
            fields: { type: "object", description: "name, text, x, y, key or direction for this action." },
            wait_ms: { type: "integer", minimum: 0, maximum: 1500 },
          },
          required: ["action"],
        },
      },
    },
    required: ["steps"],
  },
}, {
  name: WAKE_TOOL,
  description: "Wake the person's Android screen when phone_screen says it is locked or off. This only turns the display on; it cannot bypass a PIN, pattern or biometrics. If the screen stays locked after waking, ask the person to unlock it, or answer from phone_data notifications.",
  inputSchema: { type: "object", additionalProperties: false, properties: {} },
}] as const;

export async function callPhoneDataTool(name: string, args: Json, context: ToolCallContext): Promise<ToolCallResult> {
  if (name === WAKE_TOOL) return callWakeTool(context);
  if (name === OPEN_APP_TOOL) return callOpenAppTool(args, context);
  if (name === SCREEN_TOOL) return callScreenTool(context);
  if (name === ACTION_TOOL) return callActionTool(args, context);
  if (name === BATCH_TOOL) return callBatchTool(args, context);
  const { ok, body } = await context.client.apiResponse("/api/internal/android-phone-data");
  if (!ok || !body || typeof body !== "object" || !("snapshot" in body) || !body.snapshot) {
    return { text: "No phone data is available yet. The person must open SpokyBot on the phone and grant access to calls, SMS, contacts and calendar.", isError: true };
  }
  return { text: JSON.stringify(body.snapshot) };
}

async function callScreenTool(context: ToolCallContext): Promise<ToolCallResult> {
  const snapshot = await context.client.apiResponse("/api/internal/android-phone-data");
  const virtualId = snapshot.ok && snapshot.body && typeof snapshot.body === "object" && "snapshot" in snapshot.body
    ? (snapshot.body.snapshot as { virtualDisplayId?: number } | null)?.virtualDisplayId
    : undefined;
  const suffix = typeof virtualId === "number" && virtualId > 0 ? `?displayId=${virtualId}` : "";
  const { ok, body } = await context.client.apiResponse("/api/internal/android-screen" + suffix);
  if (!ok || !body || typeof body !== "object") return { text: "The phone screen could not be read.", isError: true };
  if ("error" in body && body.error) return { text: String(body.error), isError: true };
  if (!("screen" in body) || !body.screen || typeof body.screen !== "object" || !("text" in body.screen)) {
    return { text: "The phone screen could not be read.", isError: true };
  }
  return { text: String(body.screen.text) };
}

async function callWakeTool(context: ToolCallContext): Promise<ToolCallResult> {
  const { ok, body } = await context.client.apiResponse("/api/internal/android-commands", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ kind: "wake" }),
  });
  return ok && body && typeof body === "object"
    ? { text: "Waking the phone screen. Read the screen again to see whether the person needs to unlock it." }
    : { text: "Could not wake the phone.", isError: true };
}

async function callBatchTool(args: Json, context: ToolCallContext): Promise<ToolCallResult> {
  const { ok, body } = await context.client.apiResponse("/api/internal/android-batch", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(args),
  });
  if (!ok || !body || typeof body !== "object") return { text: "The phone sequence could not be run.", isError: true };
  if ("error" in body && body.error) return { text: String(body.error), isError: true };
  if (!("screen" in body) || !body.screen || typeof body.screen !== "object" || !("text" in body.screen)) {
    return { text: "The phone sequence could not be read back.", isError: true };
  }
  return { text: String(body.screen.text) };
}

async function callActionTool(args: Json, context: ToolCallContext): Promise<ToolCallResult> {
  const fields = typeof args === "object" && args ? args : {};
  if ("virtual" in fields && fields.virtual === true) {
    const action = "action" in fields ? fields.action : undefined;
    const input: Record<string, unknown> = {};
    if (action === "tap" && "x" in fields && "y" in fields) Object.assign(input, { action: "tap", x: fields.x, y: fields.y });
    else if (action === "press" && "key" in fields) Object.assign(input, { action: "key", key: fields.key });
    else if (action === "swipe" && "x" in fields && "y" in fields && "x2" in fields && "y2" in fields) Object.assign(input, { action: "swipe", x: fields.x, y: fields.y, x2: fields.x2, y2: fields.y2 });
    else return { text: "On the background display use tap, press or swipe with coordinates from phone_screen.", isError: true };
    const queued = await context.client.apiResponse("/api/internal/android-commands", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ kind: "input", fields: input }),
    });
    return queued.ok ? { text: "Sent to the background display. Read the screen again to see the result." } : { text: "Could not send that input.", isError: true };
  }
  const { ok, body } = await context.client.apiResponse("/api/internal/android-action", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(fields),
  });
  if (!ok || !body || typeof body !== "object") return { text: "The phone action could not be performed.", isError: true };
  if ("error" in body && body.error) return { text: String(body.error), isError: true };
  return { text: `Done: ${String("action" in fields ? fields.action : "action")}. Read the screen to see the result.` };
}

async function callOpenAppTool(args: Json, context: ToolCallContext): Promise<ToolCallResult> {
  const pkg = typeof args === "object" && args && "package_name" in args ? String(args.package_name ?? "") : "";
  if (!/^[A-Za-z0-9_.]+$/.test(pkg)) return { text: "Invalid package name.", isError: true };
  const { ok, body } = await context.client.apiResponse("/api/internal/android-phone-data");
  const snapshot = ok && body && typeof body === "object" && "snapshot" in body
    ? body.snapshot as { apps?: Array<{ package?: string }> }
    : null;
  if (snapshot?.apps?.some((app) => app?.package === pkg) !== true) {
    return { text: "That app is not in the phone's installed-app list. Use phone_data to find the exact package name.", isError: true };
  }
  const queued = await context.client.apiResponse("/api/internal/android-commands", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ kind: "open_app", packageName: pkg }),
  });
  if (!queued.ok) return { text: "Could not queue the app launch.", isError: true };
  return { text: `Opening ${pkg} on the phone.` };
}
