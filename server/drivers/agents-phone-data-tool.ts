// A read-only tool over the Android phone snapshot the WebView shell pushes. The model answers questions from the data;
// this tool never calls, sends or changes anything on the phone.
import type { ToolCallContext, ToolCallResult } from "./agents-call.ts";
import type { Json } from "./agents-client.ts";

export const PHONE_DATA_TOOL = "phone_data";
export const PHONE_DATA_TOOL_NAMES = new Set([PHONE_DATA_TOOL]);

export const PHONE_DATA_TOOL_DEFINITIONS = [{
  name: PHONE_DATA_TOOL,
  description: "Read the person's own Android phone data: recent calls, last SMS, contacts, calendar events and recent notifications. Only works in the SpokyBot Android app after the person granted access. Read-only: never calls, messages or changes anything. Use it for questions like how many times a contact called, unknown numbers in the last three days, the last SMS or tomorrow's events. Counts and dates come from the snapshot, which may be up to five minutes old.",
  inputSchema: { type: "object", additionalProperties: false, properties: {} },
}] as const;

export async function callPhoneDataTool(context: ToolCallContext): Promise<ToolCallResult> {
  const { ok, body } = await context.client.apiResponse("/api/internal/android-phone-data");
  if (!ok || !body || typeof body !== "object" || !("snapshot" in body) || !body.snapshot) {
    return { text: "No phone data is available yet. The person must open SpokyBot on the phone and grant access to calls, SMS, contacts and calendar.", isError: true };
  }
  const snapshot = body.snapshot as Json;
  return { text: JSON.stringify(snapshot) };
}
