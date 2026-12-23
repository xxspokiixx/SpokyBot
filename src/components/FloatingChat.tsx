import { useEffect } from "react";
import { useStore } from "@/state/store";
import { ChatView } from "./ChatView";

export function isFloatingChat(): boolean {
  return typeof window !== "undefined" && new URLSearchParams(window.location.search).get("ombFloat") === "1";
}

/** The overlay's single-bot conversation: no sidebar, no app navigation, only the chat and Options. */
export function FloatingChat() {
  const { state, dispatch } = useStore();
  const botId = new URLSearchParams(window.location.search).get("bot");
  const target = state.bots.find((candidate) => candidate.id === botId) ?? state.bots[0];
  useEffect(() => {
    if (!state.hydrated || !target || state.selectedId === target.id) return;
    dispatch({ type: "select", id: target.id });
  }, [state.hydrated, state.selectedId, target, dispatch]);
  const bot = state.bots.find((candidate) => candidate.id === (botId ?? state.selectedId)) ?? target;
  if (!bot) {
    return <div className="flex h-full items-center justify-center bg-app text-[14px] text-ink-secondary">Loading…</div>;
  }
  return <ChatView bot={bot} floating />;
}
