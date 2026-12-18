// Tools over the Android phone snapshot the WebView shell pushes. Reads never change the phone;
// android_open_app only launches an installed app and queues the command for the page to execute.
import type { ToolCallContext, ToolCallResult } from "./agents-call.ts";
import type { Json } from "./agents-client.ts";

export const PHONE_DATA_TOOL = "phone_data";
export const OPEN_APP_TOOL = "android_open_app";
export const PHONE_DATA_TOOL_NAMES = new Set([PHONE_DATA_TOOL, OPEN_APP_TOOL]);

export const PHONE_DATA_TOOL_DEFINITIONS = [{
  name: PHONE_DATA_TOOL,
  description: "Read the person's own Android phone data: recent calls, last SMS, contacts, calendar events, recent notifications and the list of installed apps. Only works in the SpokyBot Android app after the person granted access. Read-only: never calls, messages or changes anything. Use it for questions like how many times a contact called, unknown numbers in the last three days, the last SMS, tomorrow's events, which apps are installed, or what a Slack channel last notified. Counts and dates come from the snapshot, which may be up to five minutes old.",
  inputSchema: { type: "object", additionalProperties: false, properties: {} },
}, {
  name: OPEN_APP_TOOL,
  description: "Launch an installed app on the person's Android phone by its package name, for example com.Slack for Slack. Only works in the SpokyBot Android app. Use phone_data first to find the exact package name. This only opens the app; it does not read its private messages. To report what the app posted, read the recent notifications from phone_data after it opens.",
  inputSchema: {
    type: "object",
    additionalProperties: false,
    properties: { package_name: { type: "string", minLength: 1, description: "Exact package name from phone_data." } },
    required: ["package_name"],
  },
}] as const;

export async function callPhoneDataTool(name: string, args: Json, context: ToolCallContext): Promise<ToolCallResult> {
  if (name === OPEN_APP_TOOL) return callOpenAppTool(args, context);
  const { ok, body } = await context.client.apiResponse("/api/internal/android-phone-data");
  if (!ok || !body || typeof body !== "object" || !("snapshot" in body) || !body.snapshot) {
    return { text: "No phone data is available yet. The person must open SpokyBot on the phone and grant access to calls, SMS, contacts and calendar.", isError: true };
  }
  return { text: JSON.stringify(body.snapshot) };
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
