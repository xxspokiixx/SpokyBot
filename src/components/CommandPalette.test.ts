// @vitest-environment happy-dom
import { act, createElement } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const dispatch = vi.fn();
const state = {
  bots: [
    { id: "b1", threadId: "t1", name: "Atlas", title: "Planner", hidden: false },
    { id: "b2", threadId: "t2", name: "Nova", title: "Coder", hidden: false },
  ],
  groups: [
    { id: "g1", name: "Release Room" },
  ],
};

vi.mock("@/state/store", () => ({
  api: vi.fn(() => Promise.resolve({ hits: [] })),
  openBot: vi.fn((d: typeof dispatch, bot: { id: string }) => d({ type: "select", id: bot.id })),
  useStore: () => ({ state, dispatch }),
}));

vi.mock("@/lib/thread-preferences", () => ({
  useShowThreads: () => false,
}));

const { CommandPalette, openCommandPalette } = await import("./CommandPalette");

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement;
let opener: HTMLButtonElement;
let root: Root;

beforeEach(() => {
  document.documentElement.dataset.reducedMotion = "true";
  opener = document.createElement("button");
  opener.textContent = "Open palette";
  document.body.append(opener);
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
  dispatch.mockReset();
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  opener.remove();
  delete document.documentElement.dataset.reducedMotion;
});

const mount = () => act(async () => root.render(createElement(CommandPalette)));
const dialog = () => host.querySelector<HTMLElement>("[data-command-palette]");
const input = () => dialog()!.querySelector<HTMLInputElement>("input")!;
const options = () => [...dialog()!.querySelectorAll<HTMLButtonElement>('[role="option"]')];
const filterBtn = (id: string) => dialog()!.querySelector<HTMLButtonElement>(`[data-palette-filter="${id}"]`)!;

describe("CommandPalette", () => {
  it("opens from the event, shows filter tabs, and supports keyboard navigation and Home/End", async () => {
    await mount();
    expect(dialog()).toBeNull();

    opener.focus();
    await act(async () => openCommandPalette());
    expect(dialog()).not.toBeNull();
    expect(options()).toHaveLength(3);
    expect(options()[0]!.getAttribute("aria-selected")).toBe("true");
    expect(dialog()!.querySelector('[aria-live="polite"]')!.textContent).toBe("3 results");

    await act(async () => {
      dialog()!.dispatchEvent(new KeyboardEvent("keydown", { key: "End", bubbles: true, cancelable: true }));
    });
    expect(options()[2]!.getAttribute("aria-selected")).toBe("true");

    await act(async () => {
      dialog()!.dispatchEvent(new KeyboardEvent("keydown", { key: "Home", bubbles: true, cancelable: true }));
    });
    expect(options()[0]!.getAttribute("aria-selected")).toBe("true");
  });

  it("filters results by category pill and Alt+Arrow keys", async () => {
    await mount();
    await act(async () => openCommandPalette());

    await act(async () => filterBtn("room").click());
    expect(filterBtn("room").getAttribute("aria-selected")).toBe("true");
    expect(options()).toHaveLength(1);
    expect(options()[0]!.textContent).toContain("Release Room");

    await act(async () => {
      dialog()!.dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowLeft", altKey: true, bubbles: true, cancelable: true }));
    });
    expect(filterBtn("bot").getAttribute("aria-selected")).toBe("true");
    expect(options()).toHaveLength(2);
  });

  it("clears query on first Escape and closes on second Escape while keeping reduced motion instant", async () => {
    await mount();
    await act(async () => openCommandPalette());

    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")!.set!.call(input(), "atlas");
      input().dispatchEvent(new Event("input", { bubbles: true }));
    });
    expect(input().value).toBe("atlas");

    await act(async () => {
      dialog()!.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true, cancelable: true }));
    });
    expect(input().value).toBe("");
    expect(dialog()).not.toBeNull();

    await act(async () => {
      dialog()!.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true, cancelable: true }));
    });
    expect(dialog()).toBeNull();
  });
});
