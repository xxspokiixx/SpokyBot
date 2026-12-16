import { useEffect, useState } from "react";

export type ChatBackgroundType = "default" | "solid" | "gradient" | "image";

export interface ChatGradient {
  from: string;
  to: string;
  angle: number;
}

export interface ChatAppearanceConfig {
  bgType: ChatBackgroundType;
  bgColor: string;
  bgGradient: ChatGradient;
  bgImage: string;
  bgDim: number;
  bgBlur: number;
  botBubbleColor: string;
  botTextColor: string;
  userBubbleColor: string;
  userTextColor: string;
  fontSize: number;
}

export const CHAT_GRADIENT_PRESETS: ReadonlyArray<{ id: string; label: string; gradient: ChatGradient }> = [
  { id: "midnight", label: "Midnight Ocean", gradient: { from: "#0f172a", to: "#1e3a5f", angle: 135 } },
  { id: "sunset", label: "Sunset Glow", gradient: { from: "#2d1b3d", to: "#7c2d12", angle: 135 } },
  { id: "emerald", label: "Emerald Forest", gradient: { from: "#062c22", to: "#0f4c3a", angle: 150 } },
  { id: "purple", label: "Purple Haze", gradient: { from: "#1e1b4b", to: "#4c1d95", angle: 135 } },
  { id: "slate", label: "Slate Minimal", gradient: { from: "#18181b", to: "#27272a", angle: 180 } },
  { id: "sand", label: "Warm Sand", gradient: { from: "#fef3c7", to: "#fde68a", angle: 135 } },
];

export const DEFAULT_CHAT_APPEARANCE: ChatAppearanceConfig = {
  bgType: "default",
  bgColor: "#0f172a",
  bgGradient: { from: "#0f172a", to: "#1e3a5f", angle: 135 },
  bgImage: "",
  bgDim: 0.35,
  bgBlur: 0,
  botBubbleColor: "",
  botTextColor: "",
  userBubbleColor: "",
  userTextColor: "",
  fontSize: 0,
};

const STORAGE_KEY = "omb-chat-appearance";
const EVENT_NAME = "omb:chat-appearance";

function getStore(): Storage | undefined {
  try {
    return typeof localStorage === "undefined" ? undefined : localStorage;
  } catch {
    return undefined;
  }
}

function clamp(n: number, min: number, max: number): number {
  return Number.isFinite(n) ? Math.min(max, Math.max(min, n)) : min;
}

export function normalizeChatAppearance(raw: unknown): ChatAppearanceConfig {
  if (!raw || typeof raw !== "object") return { ...DEFAULT_CHAT_APPEARANCE };
  const obj = raw as Record<string, unknown>;
  const bgType: ChatBackgroundType =
    obj.bgType === "solid" || obj.bgType === "gradient" || obj.bgType === "image" ? obj.bgType : "default";
  const gradRaw = (obj.bgGradient && typeof obj.bgGradient === "object" ? obj.bgGradient : {}) as Record<string, unknown>;
  return {
    bgType,
    bgColor: typeof obj.bgColor === "string" && obj.bgColor ? obj.bgColor : DEFAULT_CHAT_APPEARANCE.bgColor,
    bgGradient: {
      from: typeof gradRaw.from === "string" && gradRaw.from ? gradRaw.from : DEFAULT_CHAT_APPEARANCE.bgGradient.from,
      to: typeof gradRaw.to === "string" && gradRaw.to ? gradRaw.to : DEFAULT_CHAT_APPEARANCE.bgGradient.to,
      angle: typeof gradRaw.angle === "number" ? clamp(gradRaw.angle, 0, 360) : DEFAULT_CHAT_APPEARANCE.bgGradient.angle,
    },
    bgImage: typeof obj.bgImage === "string" ? obj.bgImage : "",
    bgDim: typeof obj.bgDim === "number" ? clamp(obj.bgDim, 0, 0.85) : DEFAULT_CHAT_APPEARANCE.bgDim,
    bgBlur: typeof obj.bgBlur === "number" ? clamp(obj.bgBlur, 0, 24) : DEFAULT_CHAT_APPEARANCE.bgBlur,
    botBubbleColor: typeof obj.botBubbleColor === "string" ? obj.botBubbleColor : "",
    botTextColor: typeof obj.botTextColor === "string" ? obj.botTextColor : "",
    userBubbleColor: typeof obj.userBubbleColor === "string" ? obj.userBubbleColor : "",
    userTextColor: typeof obj.userTextColor === "string" ? obj.userTextColor : "",
    fontSize: typeof obj.fontSize === "number" && obj.fontSize >= 12 && obj.fontSize <= 22 ? Math.round(obj.fontSize) : 0,
  };
}

export function readChatAppearance(): ChatAppearanceConfig {
  try {
    const raw = getStore()?.getItem(STORAGE_KEY);
    if (!raw) return { ...DEFAULT_CHAT_APPEARANCE };
    return normalizeChatAppearance(JSON.parse(raw));
  } catch {
    return { ...DEFAULT_CHAT_APPEARANCE };
  }
}

export function hasCustomChatAppearance(config: ChatAppearanceConfig): boolean {
  return (
    config.bgType !== "default" ||
    Boolean(config.botBubbleColor) ||
    Boolean(config.botTextColor) ||
    Boolean(config.userBubbleColor) ||
    Boolean(config.userTextColor) ||
    config.fontSize > 0
  );
}

function safeCssUrl(value: string): string {
  const trimmed = value.trim();
  if (!trimmed) return "";
  if (/^(https?:\/\/|data:image\/)/i.test(trimmed)) {
    return `url("${trimmed.replace(/["\\]/g, "\\$&")}")`;
  }
  return "";
}

export function applyChatAppearance(config: ChatAppearanceConfig, persist = true): void {
  const root = document.documentElement;
  const active = hasCustomChatAppearance(config);
  if (active) root.dataset.chatCustom = "1";
  else delete root.dataset.chatCustom;

  const setOrRemove = (name: string, value: string) => {
    if (value) root.style.setProperty(name, value);
    else root.style.removeProperty(name);
  };

  if (config.bgType === "solid") {
    setOrRemove("--chat-custom-bg", config.bgColor);
    setOrRemove("--chat-custom-bg-image", "");
  } else if (config.bgType === "gradient") {
    setOrRemove("--chat-custom-bg", `linear-gradient(${config.bgGradient.angle}deg, ${config.bgGradient.from}, ${config.bgGradient.to})`);
    setOrRemove("--chat-custom-bg-image", "");
  } else if (config.bgType === "image") {
    setOrRemove("--chat-custom-bg", "");
    setOrRemove("--chat-custom-bg-image", safeCssUrl(config.bgImage));
  } else {
    setOrRemove("--chat-custom-bg", "");
    setOrRemove("--chat-custom-bg-image", "");
  }

  setOrRemove("--chat-custom-bg-dim", config.bgType === "image" ? `rgba(0, 0, 0, ${config.bgDim})` : "");
  setOrRemove("--chat-custom-bg-blur", config.bgType === "image" && config.bgBlur > 0 ? `${config.bgBlur}px` : "");
  setOrRemove("--chat-custom-bot-bg", config.botBubbleColor);
  setOrRemove("--chat-custom-bot-ink", config.botTextColor);
  setOrRemove("--chat-custom-user-bg", config.userBubbleColor);
  setOrRemove("--chat-custom-user-ink", config.userTextColor);
  setOrRemove("--chat-custom-font-size", config.fontSize > 0 ? `${config.fontSize}px` : "");

  if (persist) {
    try {
      if (active) getStore()?.setItem(STORAGE_KEY, JSON.stringify(config));
      else getStore()?.removeItem(STORAGE_KEY);
    } catch {
      // Storage may be full (e.g. oversized image); session styles still apply.
    }
    if (typeof window !== "undefined") {
      window.dispatchEvent(new CustomEvent(EVENT_NAME, { detail: config }));
    }
  }
}

export function useChatAppearance(): [ChatAppearanceConfig, (next: ChatAppearanceConfig) => void] {
  const [config, setConfig] = useState<ChatAppearanceConfig>(readChatAppearance);

  useEffect(() => {
    const onCustom = (event: Event) => {
      const detail = (event as CustomEvent<ChatAppearanceConfig>).detail;
      if (detail) setConfig(detail);
    };
    const onStorage = (event: StorageEvent) => {
      if (event.key === STORAGE_KEY) setConfig(readChatAppearance());
    };
    window.addEventListener(EVENT_NAME, onCustom);
    window.addEventListener("storage", onStorage);
    return () => {
      window.removeEventListener(EVENT_NAME, onCustom);
      window.removeEventListener("storage", onStorage);
    };
  }, []);

  const update = (next: ChatAppearanceConfig) => {
    setConfig(next);
    applyChatAppearance(next, true);
  };

  return [config, update];
}
