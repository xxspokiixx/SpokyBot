import { describe, expect, it } from "vitest";

import { androidActionAllowed, screenLines } from "./android-screen.ts";

describe("Android screen text", () => {
  it("allows navigation but not typing or messaging", () => {
    expect(androidActionAllowed("tap_text")).toBe(true);
    expect(androidActionAllowed("open")).toBe(true);
    expect(androidActionAllowed("type", { text: "Outlook Calendar" })).toBe(true);
    expect(androidActionAllowed("type", { text: "hunter2\n" })).toBe(false);
    expect(androidActionAllowed("send")).toBe(false);
  });

  it("keeps accessible labels in screen order and drops empty ones", () => {
    expect(screenLines([
      { text: "Outlook Calendar" },
      { text: "", description: "Tomorrow" },
      { text: "Focus Fridays (daniel.solis@autodesk.com)" },
      { text: "12:00 PM-5:00 PM" },
      {},
    ])).toEqual([
      "Outlook Calendar",
      "Tomorrow",
      "Focus Fridays (daniel.solis@autodesk.com)",
      "12:00 PM-5:00 PM",
    ]);
  });
});
