import { beforeEach, expect, it, vi } from "vitest";

import { chatFollowups, settleChatFollowups } from "./message-db.ts";
import { drainSteeredMessages, queueSteeredMessage, restoreSteeredMessages, type SteerStore } from "./steer-queue.ts";
import type { BotRecord, Message } from "./store.ts";

beforeEach(() => {
  settleChatFollowups(chatFollowups().map((row) => row.id), null);
  restoreSteeredMessages();
});

function bot(id: string): BotRecord {
  return {
    id, threadId: id, name: id, title: "", description: "", notifications: false,
    color: "green", unread: false, modelSelection: { instanceId: "fake", model: "fake-model" },
    resumeCursors: {}, busy: false, createdAt: 0,
  };
}

it.each([0, 1])("settles an append failure on coalesced item %i and continues other threads", async (failureAt) => {
  const bots = [bot("failed"), bot("next")];
  const messages = new Map<string, Message[]>();
  let failedAppends = 0;
  const store: SteerStore = {
    bot: (id) => bots.find((item) => item.id === id) ?? null,
    appendMessage: (threadId, message) => {
      if (threadId === "failed" && failedAppends++ === failureAt) throw new Error("append failed");
      const saved = { ...message, id: `${threadId}-${messages.get(threadId)?.length ?? 0}`, at: 0 } as Message;
      messages.set(threadId, [...(messages.get(threadId) ?? []), saved]);
      return saved;
    },
    patchMessage: () => null,
    messagesFor: (threadId) => messages.get(threadId) ?? [],
  };
  const failedFirst = queueSteeredMessage("failed", "failed", "first", { sendId: "failed-first" });
  const failedSecond = queueSteeredMessage("failed", "failed", "second", { sendId: "failed-second" });
  const next = queueSteeredMessage("next", "next", "other thread", { sendId: "next" });
  const run = vi.fn();

  expect(() => drainSteeredMessages(store, run)).not.toThrow();
  expect(run).toHaveBeenCalledTimes(1);
  expect(run.mock.calls[0]?.[0]).toBe("next");
  expect((messages.get("failed") ?? []).map((message) => message.text)).toEqual(failureAt === 0 ? [] : ["first"]);
  expect((messages.get("next") ?? []).map((message) => message.text)).toEqual(["other thread"]);
  await Promise.resolve();
  expect(chatFollowups().find((row) => row.id === failedFirst.id)?.status).toBe("interrupted");
  expect(chatFollowups().find((row) => row.id === failedSecond.id)?.status).toBe("interrupted");
  expect(chatFollowups().find((row) => row.id === next.id)).toBeUndefined();
});
