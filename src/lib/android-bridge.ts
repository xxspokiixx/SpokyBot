/** The bridge the phone shell injects into the WebView as `window.ombAndroidCaps`
 * (android-test/app/src/main/kotlin/.../MainActivity.kt). It is the only native
 * surface available on the phone: everything else keeps its plain-browser path.
 *
 * The shell and this UI ship together inside the APK, so adding a method here
 * requires the matching `@JavascriptInterface` in the shell before the next
 * staging; a missing method falls back to the browser behaviour. */
export interface AndroidBridge {
  capabilitiesJson(): string;
  buildVersion(): string;
  notify(title: string, body: string, silent: boolean): void;
  notifyWithBot?(title: string, body: string, silent: boolean, botId: string, threadId: string, avatarUrl: string): void;
  openFullApp?(botId: string, threadId: string): void;
  setSkin?(skin: string): void;
  setBotAvatars?(json: string): void;
  openExternal(url: string): void;
  download(url: string, filename: string, mimeType: string): void;
  downloadBase64(filename: string, mimeType: string, base64: string): void;
  /** Download a release APK and install it when the download finishes. */
  installUpdate?(url: string, filename: string): void;
  downloadStatusJson?(): string;
  uninstallApp?(): void;
  backgroundShellJson?(): string;
  backgroundLaunchJson?(packageName: string): string;
  backgroundWake?(): string;
  backgroundDisplayIdJson?(): string;
  backgroundInputJson?(json: string): string;
  /** Reports whether this host's adb key is already authorized on loopback. */
  pairStatusJson?(): string;
  pairDeviceJson?(code: string): string;
  backgroundStopJson?(): string;
  backgroundShellSizedJson?(width: number, height: number, dpi: number): string;
  installedAppsJson?(): string;
  openApp?(packageName: string): void;
  backupData?(): void;
  restoreData?(): void;
  phoneDataJson?(): string;
  requestPhonePermissions?(): void;
  openNotificationSettings?(): void;
  saveBackup(url: string, filename: string): void;
  /** Native dictation, the phone's stand-in for the desktop's speech helper. */
  speechStart?(): boolean;
  speechStop?(): void;
}

export function androidBridge(): AndroidBridge | null {
  if (typeof window === "undefined") return null;
  const bridge = (window as Window & { ombAndroidCaps?: Partial<AndroidBridge> }).ombAndroidCaps;
  return bridge?.capabilitiesJson ? (bridge as AndroidBridge) : null;
}
