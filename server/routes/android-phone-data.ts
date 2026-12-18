// POST /api/internal/android-phone-data: the phone WebView pushes a read-only snapshot; GET reads it for the agents tool.
import { getPhoneSnapshot, queueDeviceCommand, setPhoneSnapshot, takeDeviceCommands, type PhoneSnapshot } from "../android-phone-data.ts";
import { androidActionAllowed, readAndroidScreen, runAndroidBatch, sendAndroidAction, type PhoneStep } from "../android-screen.ts";
import { PASS, type RouteHandler } from "./table.ts";

export const androidPhoneDataRoutes: RouteHandler = async ({ req, res, url, path, method, json, readBody }) => {
  if (path === "/api/internal/android-screen" && method === "GET") {
    try {
      const raw = new URL(url).searchParams.get("displayId");
      const displayId = raw ? Number(raw) : undefined;
      return json(res, 200, { screen: await readAndroidScreen(displayId && displayId > 0 ? { displayId } : {}) });
    } catch (error) {
      return json(res, 200, { error: error instanceof Error ? error.message : String(error) });
    }
  }
  if (path === "/api/internal/android-action" && method === "POST") {
    const body = await readBody(req);
    if (!body || typeof body !== "object" || Array.isArray(body)) return json(res, 400, { error: "body must be an object" });
    const action = "action" in body ? body.action : undefined;
    if (typeof action !== "string") return json(res, 400, { error: "action is required" });
    const candidate: Record<string, unknown> = {};
    for (const key of ["name", "text", "x", "y", "key", "direction", "exact", "index", "duration_ms", "distance"]) {
      if (key in body) candidate[key] = (body as Record<string, unknown>)[key];
    }
    if (!androidActionAllowed(action, candidate)) return json(res, 400, { error: "action is not allowed" });
    try {
      return json(res, 200, { result: await sendAndroidAction(action, candidate) });
    } catch (error) {
      return json(res, 200, { error: error instanceof Error ? error.message : String(error) });
    }
  }
  if (path === "/api/internal/android-batch" && method === "POST") {
    const body = await readBody(req);
    if (!body || typeof body !== "object" || Array.isArray(body)) return json(res, 400, { error: "body must be an object" });
    const raw = "steps" in body ? body.steps : undefined;
    if (!Array.isArray(raw) || raw.length === 0 || raw.length > 10) return json(res, 400, { error: "steps must be 1 to 10 actions" });
    const steps: PhoneStep[] = [];
    for (const step of raw) {
      if (!step || typeof step !== "object" || Array.isArray(step)) return json(res, 400, { error: "each step must be an object" });
      const action = "action" in step ? step.action : undefined;
      const fields = "fields" in step && step.fields && typeof step.fields === "object" && !Array.isArray(step.fields)
        ? step.fields as Record<string, unknown> : {};
      if (typeof action !== "string" || !androidActionAllowed(action, fields)) return json(res, 400, { error: "a step is not allowed" });
      steps.push({ action, fields, ...("wait_ms" in step && typeof step.wait_ms === "number" ? { wait_ms: step.wait_ms } : {}) });
    }
    try {
      return json(res, 200, { screen: await runAndroidBatch(steps) });
    } catch (error) {
      return json(res, 200, { error: error instanceof Error ? error.message : String(error) });
    }
  }
  if (path === "/api/internal/android-commands") {
    if (method === "GET") return json(res, 200, { commands: takeDeviceCommands() });
    if (method === "POST") {
      const body = await readBody(req);
      if (!body || typeof body !== "object" || Array.isArray(body)) return json(res, 400, { error: "body must be an object" });
      const kind = "kind" in body ? body.kind : undefined;
      const packageName = "packageName" in body ? body.packageName : undefined;
      if (kind === "wake") {
        queueDeviceCommand({ kind: "wake" });
        return json(res, 200, { ok: true });
      }
      if (kind === "input") {
        const fields = "fields" in body && body.fields && typeof body.fields === "object" && !Array.isArray(body.fields)
          ? body.fields as Record<string, unknown> : {};
        const action = fields.action;
        const valid = action === "key" ? typeof fields.key === "string" && /^[a-zA-Z_0-9]+$/.test(fields.key)
          : action === "tap" ? typeof fields.x === "number" && typeof fields.y === "number"
            : action === "swipe" ? ["x", "y", "x2", "y2"].every((key) => typeof fields[key] === "number")
              : false;
        if (!valid) return json(res, 400, { error: "invalid input action" });
        queueDeviceCommand({ kind: "input", fields });
        return json(res, 200, { ok: true });
      }
      if (kind !== "open_app" || typeof packageName !== "string" || !/^[A-Za-z0-9_.]+$/.test(packageName)) {
        return json(res, 400, { error: "expected an open_app command with a package name or a wake command" });
      }
      queueDeviceCommand({ kind, packageName });
      return json(res, 200, { ok: true });
    }
  }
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
