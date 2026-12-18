import { describe, expect, it } from "vitest";

import { getPhoneSnapshot, queueDeviceCommand, setPhoneSnapshot, takeDeviceCommands } from "./android-phone-data.ts";

describe("the Android phone snapshot", () => {
  it("keeps only the latest authorized snapshot in memory", () => {
    setPhoneSnapshot({ at: Date.now(), granted: ["calls"], calls: [{ number: "100", at: 1 }] });
    setPhoneSnapshot({ at: Date.now(), granted: ["sms"], sms: [{ body: "hi", at: 2 }] });
    const snapshot = getPhoneSnapshot();
    expect(snapshot?.granted).toEqual(["sms"]);
    expect(snapshot?.sms?.[0]?.body).toBe("hi");
    expect(snapshot?.calls).toBeUndefined();
  });

  it("expires a stale snapshot", () => {
    setPhoneSnapshot({ at: Date.now() - 6 * 60_000, granted: [] });
    expect(getPhoneSnapshot()).toBeNull();
  });

  it("delivers a queued command once", () => {
    takeDeviceCommands();
    queueDeviceCommand({ kind: "open_app", packageName: "com.Slack" });
    expect(takeDeviceCommands()).toEqual([{ kind: "open_app", packageName: "com.Slack" }]);
    expect(takeDeviceCommands()).toEqual([]);
    queueDeviceCommand({ kind: "wake" });
    expect(takeDeviceCommands()).toEqual([{ kind: "wake" }]);
    queueDeviceCommand({ kind: "input", fields: { action: "tap", x: 10, y: 20 } });
    expect(takeDeviceCommands()).toEqual([{ kind: "input", fields: { action: "tap", x: 10, y: 20 } }]);
  });
});
