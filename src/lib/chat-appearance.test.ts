import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  DEFAULT_CHAT_APPEARANCE,
  applyChatAppearance,
  hasCustomChatAppearance,
  normalizeChatAppearance,
  readChatAppearance,
} from "./chat-appearance";

describe("chat appearance customization", () => {
  let store: Map<string, string>;
  let props: Map<string, string>;
  let dataset: Record<string, string | undefined>;

  beforeEach(() => {
    store = new Map();
    props = new Map();
    dataset = {};
    vi.stubGlobal("localStorage", {
      getItem: (k: string) => store.get(k) ?? null,
      setItem: (k: string, v: string) => void store.set(k, v),
      removeItem: (k: string) => void store.delete(k),
    });
    vi.stubGlobal("document", {
      documentElement: {
        dataset,
        style: {
          setProperty: (k: string, v: string) => void props.set(k, v),
          removeProperty: (k: string) => void props.delete(k),
        },
      },
    });
  });

  afterEach(() => vi.unstubAllGlobals());

  it("defaults to skin appearance with no custom dataset flag", () => {
    const cfg = readChatAppearance();
    expect(cfg).toEqual(DEFAULT_CHAT_APPEARANCE);
    expect(hasCustomChatAppearance(cfg)).toBe(false);
    applyChatAppearance(cfg, false);
    expect(dataset.chatCustom).toBeUndefined();
    expect(props.size).toBe(0);
  });

  it("applies gradient background, bubble colors, and font size", () => {
    const cfg = normalizeChatAppearance({
      bgType: "gradient",
      bgGradient: { from: "#111111", to: "#222222", angle: 90 },
      botBubbleColor: "#1a1a1a",
      botTextColor: "#fafafa",
      userBubbleColor: "#2563eb",
      userTextColor: "#ffffff",
      fontSize: 17,
    });
    applyChatAppearance(cfg);
    expect(dataset.chatCustom).toBe("1");
    expect(props.get("--chat-custom-bg")).toBe("linear-gradient(90deg, #111111, #222222)");
    expect(props.get("--chat-custom-bot-bg")).toBe("#1a1a1a");
    expect(props.get("--chat-custom-bot-ink")).toBe("#fafafa");
    expect(props.get("--chat-custom-user-bg")).toBe("#2563eb");
    expect(props.get("--chat-custom-user-ink")).toBe("#ffffff");
    expect(props.get("--chat-custom-font-size")).toBe("17px");
    expect(readChatAppearance()).toEqual(cfg);
  });

  it("rejects unsafe image URLs while allowing https and data:image", () => {
    applyChatAppearance(normalizeChatAppearance({ bgType: "image", bgImage: "javascript:alert(1)" }), false);
    expect(props.get("--chat-custom-bg-image")).toBeUndefined();

    applyChatAppearance(normalizeChatAppearance({ bgType: "image", bgImage: "https://example.com/bg.jpg", bgDim: 0.5, bgBlur: 4 }), false);
    expect(props.get("--chat-custom-bg-image")).toBe('url("https://example.com/bg.jpg")');
    expect(props.get("--chat-custom-bg-dim")).toBe("rgba(0, 0, 0, 0.5)");
    expect(props.get("--chat-custom-bg-blur")).toBe("4px");
  });

  it("clears stored appearance when reset to default", () => {
    applyChatAppearance(normalizeChatAppearance({ bgType: "solid", bgColor: "#123456" }));
    expect(store.has("omb-chat-appearance")).toBe(true);
    applyChatAppearance(DEFAULT_CHAT_APPEARANCE);
    expect(store.has("omb-chat-appearance")).toBe(false);
    expect(dataset.chatCustom).toBeUndefined();
  });
});
