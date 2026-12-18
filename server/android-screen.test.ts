import { describe, expect, it } from "vitest";

import { screenLines } from "./android-screen.ts";

describe("Android screen text", () => {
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
