import { describe, expect, it, vi } from "vitest";
import { pairPhoneAction } from "./SidebarProfileMenu";

describe("pairPhoneAction", () => {
  it("explains already-paired state instead of asking for a used code", () => {
    const confirm = vi.fn((_message: string) => false);
    const prompt = vi.fn();
    const pairDeviceJson = vi.fn();
    pairPhoneAction(
      { pairStatusJson: () => '{"paired":true}', pairDeviceJson },
      prompt,
      vi.fn(),
      confirm,
    );
    expect(prompt).not.toHaveBeenCalled();
    expect(pairDeviceJson).not.toHaveBeenCalled();
    expect(confirm).toHaveBeenCalledWith(expect.stringContaining("Already paired"));
    expect(confirm.mock.calls[0][0]).toContain("Paired devices");
  });

  it("allows re-pairing when the user confirms", () => {
    const prompt = vi.fn(() => "112233");
    const alert = vi.fn();
    const pairDeviceJson = vi.fn(() => '{"ok":true}');
    pairPhoneAction(
      { pairStatusJson: () => '{"paired":true}', pairDeviceJson },
      prompt,
      alert,
      () => true,
    );
    expect(pairDeviceJson).toHaveBeenCalledWith("112233");
    expect(alert).toHaveBeenCalledWith('{"ok":true}');
  });

  it("pairing with a fresh code when not paired", () => {
    const alert = vi.fn();
    const prompt = vi.fn(() => "123456");
    const pairDeviceJson = vi.fn(() => '{"ok":true,"host":"127.0.0.1","port":34153}');
    pairPhoneAction(
      { pairStatusJson: () => '{"paired":false}', pairDeviceJson },
      prompt,
      alert,
    );
    expect(prompt).toHaveBeenCalledOnce();
    expect(pairDeviceJson).toHaveBeenCalledWith("123456");
    expect(alert).toHaveBeenCalledWith('{"ok":true,"host":"127.0.0.1","port":34153}');
  });

  it("falls back to prompting when status is missing or malformed", () => {
    for (const status of [undefined, "not-json"]) {
      const alert = vi.fn();
      const prompt = vi.fn(() => "654321");
      const pairDeviceJson = vi.fn(() => '{"ok":true}');
      pairPhoneAction(
        { ...(status === undefined ? {} : { pairStatusJson: () => status }), pairDeviceJson },
        prompt,
        alert,
      );
      expect(pairDeviceJson).toHaveBeenCalledWith("654321");
      expect(alert).toHaveBeenCalledWith('{"ok":true}');
    }
  });

  it("does nothing when the user cancels the prompt", () => {
    const pairDeviceJson = vi.fn();
    pairPhoneAction(
      { pairStatusJson: () => '{"paired":false}', pairDeviceJson },
      () => null,
      vi.fn(),
    );
    expect(pairDeviceJson).not.toHaveBeenCalled();
  });
});
