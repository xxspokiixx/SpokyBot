// POST /api/internal/android-phone-data: the phone WebView pushes a read-only snapshot; GET reads it for the agents tool.
import { getPhoneSnapshot, setPhoneSnapshot, type PhoneSnapshot } from "../android-phone-data.ts";
import { PASS, type RouteHandler } from "./table.ts";

export const androidPhoneDataRoutes: RouteHandler = async ({ req, res, path, method, json, readBody }) => {
  if (path !== "/api/internal/android-phone-data") return PASS;
  if (method === "POST") {
    const body = await readBody(req);
    if (!body || typeof body !== "object" || Array.isArray(body)) return json(res, 400, { error: "body must be an object" });
    const data = body as Partial<PhoneSnapshot>;
    if (!Array.isArray(data.granted)) return json(res, 400, { error: "granted must be an array" });
    setPhoneSnapshot({ ...data, granted: data.granted, at: Date.now() });
    return json(res, 200, { ok: true });
  }
  if (method === "GET") {
    const snapshot = getPhoneSnapshot();
    return json(res, 200, snapshot ? { snapshot } : { error: "No phone data yet. Open the app on the phone first." });
  }
  return json(res, 405, { error: "method not allowed" });
};
