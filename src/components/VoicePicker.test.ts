// @vitest-environment happy-dom
import { act, createElement, useState } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import {
  VoicePicker,
  dotWindow,
  resolveSwipeStep,
  SWIPE_COMMIT_PX,
  SWIPE_FLICK_PX_PER_MS,
  voiceListPlace,
  type PickerVoice,
} from "./VoicePicker";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const NARRATOR: PickerVoice = {
  id: "a".repeat(32),
  label: "British Narrator",
  description: "A calm, measured male voice with a strong, clear delivery for long reads, audiobooks and explainers.",
};
const STUDIO: PickerVoice = { id: "b".repeat(32), label: "Studio Voice" };
const LIBRARY: PickerVoice = { id: "lib-1", label: "Library Rachel", description: "irish", publicOwnerId: "owner2" };

type Props = Parameters<typeof VoicePicker>[0];

let host: HTMLDivElement;
let root: Root;
beforeEach(() => {
  // Menus unmount at once with reduced motion, so a closed list is simply gone.
  document.documentElement.dataset.reducedMotion = "true";
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
});
afterEach(() => {
  act(() => root.unmount());
  host.remove();
  delete document.documentElement.dataset.reducedMotion;
});

function Harness(props: Partial<Props>) {
  const [query, setQuery] = useState("");
  return createElement(VoicePicker, {
    value: "",
    voices: [NARRATOR, STUDIO],
    loading: false,
    query,
    onQuery: setQuery,
    onPick: () => {},
    defaultLabel: "Pick a voice",
    ariaLabel: "Pepper's voice",
    ...props,
  });
}

const mount = (props: Partial<Props> = {}) => act(async () => root.render(createElement(Harness, props)));
const trigger = () => host.querySelector<HTMLButtonElement>("[data-voice-picker]")!;
const sheet = () => document.body.querySelector<HTMLElement>("[data-voice-picker-list]");
const search = () => sheet()!.querySelector<HTMLInputElement>("input")!;
const options = () => [...sheet()!.querySelectorAll<HTMLElement>('[role="option"]')];
const open = () => act(async () => trigger().click());
const press = async (key: string) => {
  const event = new KeyboardEvent("keydown", { key, bubbles: true, cancelable: true });
  await act(async () => search().dispatchEvent(event));
  return event;
};
const type = (text: string) =>
  act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")!.set!.call(search(), text);
    search().dispatchEvent(new Event("input", { bubbles: true }));
  });

describe("VoicePicker", () => {
  it("floats the list over the page, not inside the settings panel, and puts the cursor in the search box", async () => {
    await mount({ value: NARRATOR.id });
    expect(sheet()).toBeNull();
    await open();

    expect(trigger().getAttribute("aria-expanded")).toBe("true");
    expect(sheet()!.parentElement).toBe(document.body);
    expect(host.contains(sheet())).toBe(false);
    expect(sheet()!.style.position).toBe("fixed");
    expect(sheet()!.style.visibility).toBe("");
    expect(document.activeElement).toBe(search());
    expect(search().placeholder).toBe("Search voices or paste a link");
  });

  it("shows each voice's name on one line and its description on one clamped line, with a check on the current voice", async () => {
    await mount({ value: NARRATOR.id });
    await open();

    expect(options().map((row) => row.querySelector("span > span")!.textContent)).toEqual(["Pick a voice", "British Narrator", "Studio Voice"]);
    const description = [...options()[1]!.querySelectorAll("span")].find((span) => span.textContent === NARRATOR.description)!;
    expect(description.className).toContain("truncate");
    expect(description.getAttribute("title")).toBe(NARRATOR.description);
    expect(options().map((row) => row.getAttribute("aria-selected"))).toEqual(["false", "true", "false"]);
    expect(options().map((row) => Boolean(row.querySelector("svg")))).toEqual([false, true, false]);
  });

  it("walks the rows with the arrow keys and picks the highlighted one with Enter", async () => {
    const onPick = vi.fn();
    await mount({ onPick });
    await open();
    const active = () => options().findIndex((row) => row.dataset.active !== undefined);

    expect(active()).toBe(0);
    await press("ArrowDown");
    await press("ArrowDown");
    expect(active()).toBe(2);
    expect(search().getAttribute("aria-activedescendant")).toBe(options()[2]!.id);
    await press("ArrowDown");
    expect(active()).toBe(2);
    await press("ArrowUp");
    expect(active()).toBe(1);

    await press("Enter");
    expect(onPick).toHaveBeenCalledWith(NARRATOR);
    expect(sheet()).toBeNull();
    expect(document.activeElement).toBe(trigger());
  });

  it("clears the search on the first Escape and closes on the second, without letting it reach the panel", async () => {
    await mount();
    await open();
    await type("stu");
    expect(search().value).toBe("stu");

    const first = await press("Escape");
    expect(first.defaultPrevented).toBe(true);
    expect(search().value).toBe("");
    expect(sheet()).not.toBeNull();

    const second = await press("Escape");
    expect(second.defaultPrevented).toBe(true);
    expect(sheet()).toBeNull();
    expect(document.activeElement).toBe(trigger());
  });

  it("closes on a click outside, and stays open for a click inside the list", async () => {
    await mount();
    await open();
    await act(async () => options()[1]!.dispatchEvent(new Event("pointerdown", { bubbles: true })));
    expect(sheet()).not.toBeNull();
    await act(async () => document.body.dispatchEvent(new Event("pointerdown", { bubbles: true })));
    expect(sheet()).toBeNull();
  });

  it("will not pick from a list that has not caught up with the search yet", async () => {
    const onPick = vi.fn();
    await mount({ onPick, loading: true, query: "stud" });
    await open();

    expect(options()).toHaveLength(2);
    expect(sheet()!.querySelector('[role="listbox"]')!.getAttribute("aria-busy")).toBe("true");
    await press("Enter");
    await act(async () => options()[1]!.click());
    expect(onPick).not.toHaveBeenCalled();
  });

  it("shows skeleton rows while the first list loads, and a short note when nothing matches", async () => {
    await mount({ value: "c".repeat(32), voices: [], loading: true });
    expect(trigger().textContent).toBe("Loading voices…");
    await open();
    expect(sheet()!.querySelectorAll("[data-voice-skeleton]")).toHaveLength(4);
    expect(options()).toHaveLength(0);

    await mount({ voices: [], query: "zzzz" });
    expect(options()).toHaveLength(0);
    expect(sheet()!.textContent).toContain("No voices match");
    expect(sheet()!.textContent).toContain("Try another name, or paste a link to the voice.");
  });

  it("puts your own voices above the ElevenLabs library and says once what picking a library voice does", async () => {
    await mount({ voices: [LIBRARY, STUDIO], query: "ra" });
    await open();

    expect(options().map((row) => row.querySelector("span > span")!.textContent)).toEqual(["Studio Voice", "Library Rachel"]);
    const text = sheet()!.querySelector('[role="listbox"]')!.textContent!;
    expect(text.indexOf("Your voices")).toBeLessThan(text.indexOf("Studio Voice"));
    expect(text.indexOf("ElevenLabs Voice Library")).toBeLessThan(text.indexOf("Library Rachel"));
    expect(text.match(/Picking one adds it to your voices\./g)).toHaveLength(1);

    await mount({ voices: [STUDIO], query: "stu" });
    expect(sheet()!.textContent).not.toContain("Your voices");
  });

  it("names a selected voice the list has not loaded yet", async () => {
    await mount({ value: "c".repeat(32), voices: [] });
    expect(trigger().textContent).toBe("Current agent voice");
  });

  it("shows the library voice being added in the field and holds the field until it is", async () => {
    await mount({ value: STUDIO.id, pending: LIBRARY });
    expect(trigger().textContent).toBe("Library RachelAdding…");
    expect(trigger().disabled).toBe(true);
    expect(trigger().querySelector(".animate-spin")).not.toBeNull();
  });
});

describe("voiceListPlace", () => {
  const viewport = { width: 1000, height: 800 };
  const field = (top: number, left = 100, width = 300) => ({ left, right: left + width, top, bottom: top + 38, width });

  it("opens below the field when the list fits there", () => {
    expect(voiceListPlace(field(100), viewport)).toEqual({ left: 100, width: 300, maxHeight: 380, top: 142 });
  });

  it("still opens below when a good part of the list fits, and flips above when it does not", () => {
    expect(voiceListPlace(field(480), viewport)).toEqual({ left: 100, width: 300, maxHeight: 270, top: 522 });
    expect(voiceListPlace(field(560), viewport)).toEqual({ left: 100, width: 300, maxHeight: 380, bottom: 244 });
  });

  it("keeps a sensible width and stays on screen", () => {
    expect(voiceListPlace(field(100, 900, 200), viewport)).toMatchObject({ left: 752, width: 240 });
    expect(voiceListPlace(field(100, 100, 300), viewport, true)).toMatchObject({ left: 100, width: 300 });
    expect(voiceListPlace(field(100, 0, 900), { width: 400, height: 800 })).toMatchObject({ left: 8, width: 384 });
  });
});

describe("resolveSwipeStep", () => {
  it("cancels a short slow drag and commits a long drag or fast flick", () => {
    expect(resolveSwipeStep(-SWIPE_COMMIT_PX + 1, -0.1, 1, 4)).toBe(1);
    expect(resolveSwipeStep(-SWIPE_COMMIT_PX, -0.1, 1, 4)).toBe(2);
    expect(resolveSwipeStep(SWIPE_COMMIT_PX, 0.1, 1, 4)).toBe(0);
    expect(resolveSwipeStep(-12, -SWIPE_FLICK_PX_PER_MS, 1, 4)).toBe(2);
    expect(resolveSwipeStep(12, SWIPE_FLICK_PX_PER_MS, 1, 4)).toBe(0);
  });

  it("clamps at the first and last voice", () => {
    expect(resolveSwipeStep(120, 1, 0, 3)).toBe(0);
    expect(resolveSwipeStep(-120, -1, 2, 3)).toBe(2);
    expect(resolveSwipeStep(-120, -1, 0, 1)).toBe(0);
  });
});

describe("dotWindow", () => {
  it("shows all dots for short lists and centers a sliding window for long lists", () => {
    expect(dotWindow(1, 3)).toEqual({ start: 0, end: 3 });
    expect(dotWindow(0, 12, 7)).toEqual({ start: 0, end: 7 });
    expect(dotWindow(6, 12, 7)).toEqual({ start: 3, end: 10 });
    expect(dotWindow(11, 12, 7)).toEqual({ start: 5, end: 12 });
  });
});

describe("VoicePicker preview carousel", () => {
  const stage = () => sheet()!.querySelector<HTMLElement>("[data-voice-stage]")!;
  const activeCard = () => sheet()!.querySelector<HTMLElement>("[data-voice-card-active]")!;
  const stageTrack = () => sheet()!.querySelector<HTMLElement>("[data-voice-stage-track]")!;
  const prevBtn = () => sheet()!.querySelector<HTMLButtonElement>("[data-voice-prev]")!;
  const nextBtn = () => sheet()!.querySelector<HTMLButtonElement>("[data-voice-next]")!;
  const stageKey = (key: string) =>
    act(async () => {
      stage().dispatchEvent(new KeyboardEvent("keydown", { key, bubbles: true, cancelable: true }));
    });
  const pointer = (type: string, clientX: number, pointerId = 1) => {
    const event = new Event(type, { bubbles: true, cancelable: true }) as PointerEvent;
    Object.defineProperties(event, {
      clientX: { value: clientX },
      pointerId: { value: pointerId },
      button: { value: 0 },
    });
    return act(async () => stage().dispatchEvent(event));
  };

  it("supports touch swipe drag preview, short-drag cancel, long-drag commit, fast flick, and pointercancel", async () => {
    let now = 1000;
    const clock = vi.spyOn(performance, "now").mockImplementation(() => now);
    try {
      await mount({ voices: [NARRATOR, STUDIO, LIBRARY] });
      await open();

      expect(activeCard().textContent).toContain("Pick a voice");
      expect(prevBtn().disabled).toBe(true);

      // Slow short drag (20px over 200ms) cancels back to the resting voice.
      now = 1000;
      await pointer("pointerdown", 100);
      now = 1100;
      await pointer("pointermove", 80);
      expect(stageTrack().dataset.dragging).toBe("true");
      expect(stageTrack().style.transform).toBe("translate3d(-20px, 0, 0)");
      now = 1200;
      await pointer("pointerup", 80);
      expect(stageTrack().dataset.dragging).toBeUndefined();
      expect(stageTrack().style.transform).toBe("translate3d(0px, 0, 0)");
      expect(activeCard().textContent).toContain("Pick a voice");

      // Deliberate swipe left advances to the next voice.
      now = 1300;
      await pointer("pointerdown", 200);
      now = 1450;
      await pointer("pointermove", 120);
      now = 1600;
      await pointer("pointerup", 120);
      expect(activeCard().textContent).toContain("British Narrator");
      expect(sheet()!.querySelector('[data-voice-dot="1"]')!.getAttribute("aria-current")).toBe("true");

      // Fast short flick left (20px in 20ms) commits to Studio Voice.
      now = 1700;
      await pointer("pointerdown", 200);
      now = 1720;
      await pointer("pointerup", 180);
      expect(activeCard().textContent).toContain("Studio Voice");

      // Cancelled drag restores without stepping.
      now = 1800;
      await pointer("pointerdown", 200);
      now = 1900;
      await pointer("pointermove", 90);
      await pointer("pointercancel", 90);
      expect(stageTrack().style.transform).toBe("translate3d(0px, 0, 0)");
      expect(activeCard().textContent).toContain("Studio Voice");
    } finally {
      clock.mockRestore();
    }
  });

  it("supports keyboard stepping, prev/next buttons, Enter pick, and Escape restore", async () => {
    const onPick = vi.fn();
    await mount({ voices: [NARRATOR, STUDIO], onPick });
    await open();

    await act(async () => nextBtn().click());
    expect(activeCard().textContent).toContain("British Narrator");

    await stageKey("ArrowRight");
    expect(activeCard().textContent).toContain("Studio Voice");
    expect(nextBtn().disabled).toBe(true);

    await stageKey("Home");
    expect(activeCard().textContent).toContain("Pick a voice");

    await stageKey("End");
    expect(activeCard().textContent).toContain("Studio Voice");

    await stageKey("ArrowLeft");
    expect(activeCard().textContent).toContain("British Narrator");

    await stageKey("Enter");
    expect(onPick).toHaveBeenCalledWith(NARRATOR);
    expect(sheet()).toBeNull();
    expect(document.activeElement).toBe(trigger());
  });

  it("marks trigger and active card as playing when a sample plays", async () => {
    await mount({ value: NARRATOR.id, playing: true });
    expect(trigger().dataset.playing).toBe("true");
    expect(trigger().className).toContain("voice-card-playing");

    await open();
    expect(activeCard().dataset.playing).toBe("true");
    expect(activeCard().className).toContain("voice-card-playing");
    expect(activeCard().querySelector(".voice-orb-playing")).not.toBeNull();
  });

  it("announces the settled voice politely and hides the stage when only one row matches", async () => {
    await mount({ voices: [STUDIO], query: "stu" });
    await open();
    expect(sheet()!.querySelector("[data-voice-stage]")).toBeNull();

    await mount({ voices: [NARRATOR, STUDIO], query: "" });
    expect(stage().querySelector('[aria-live="polite"]')!.textContent).toContain("(1 of 3)");
  });
});

