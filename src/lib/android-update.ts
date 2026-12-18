import { androidBridge } from "./android-bridge";

export interface AndroidUpdateStatus {
  state: "idle" | "downloading" | "paused" | "downloaded" | "installing" | "failed";
  percent?: number;
  mismatch?: boolean;
  bytes?: number;
  total?: number;
}

export const ANDROID_UPDATE_EVENT = "omb:android-update";

export function startAndroidUpdate(url: string, filename: string): void {
  const bridge = androidBridge();
  if (!bridge?.installUpdate) return;
  bridge.installUpdate(url, filename);
  window.dispatchEvent(new CustomEvent(ANDROID_UPDATE_EVENT));
}

export function androidUpdateStatus(): AndroidUpdateStatus | null {
  const bridge = androidBridge();
  if (!bridge?.downloadStatusJson) return null;
  try {
    return JSON.parse(bridge.downloadStatusJson()) as AndroidUpdateStatus;
  } catch {
    return null;
  }
}
