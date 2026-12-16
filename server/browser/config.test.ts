import { describe, expect, it } from "vitest";

import { browserEngineKind } from "./config.ts";

describe("browserEngineKind", () => {
  it("defaults to agent-browser on desktop and chrome on Android", () => {
    expect(browserEngineKind({}, {})).toBe("agent-browser");
    expect(browserEngineKind({}, {
      OMB_ANDROID_STANDALONE: "1",
      OMB_ANDROID_LINUX_DIR: "/data/linux",
      OMB_ANDROID_ROOTFS: "/data/linux/rootfs",
    })).toBe("chrome");
  });

  it("respects an explicit engine choice in config", () => {
    const androidEnv = {
      OMB_ANDROID_STANDALONE: "1",
      OMB_ANDROID_LINUX_DIR: "/data/linux",
      OMB_ANDROID_ROOTFS: "/data/linux/rootfs",
    };
    expect(browserEngineKind({ browserEngine: { engine: "agent-browser" } }, androidEnv)).toBe("agent-browser");
    expect(browserEngineKind({ browserEngine: { engine: "chrome" } }, {})).toBe("chrome");
  });
});
