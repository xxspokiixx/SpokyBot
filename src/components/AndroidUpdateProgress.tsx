import { useEffect, useState } from "react";

import { androidBridge } from "@/lib/android-bridge";
import { ANDROID_UPDATE_EVENT, androidUpdateStatus, type AndroidUpdateStatus } from "@/lib/android-update";

/** Foreground download/install screen: the native DownloadManager notification is not enough on a phone. */
export function AndroidUpdateProgress() {
  const [open, setOpen] = useState(false);
  const [status, setStatus] = useState<AndroidUpdateStatus | null>(null);

  useEffect(() => {
    const show = () => { setOpen(true); setStatus(androidUpdateStatus()); };
    window.addEventListener(ANDROID_UPDATE_EVENT, show);
    return () => window.removeEventListener(ANDROID_UPDATE_EVENT, show);
  }, []);

  useEffect(() => {
    if (!open) return;
    const timer = setInterval(() => setStatus(androidUpdateStatus()), 1000);
    return () => clearInterval(timer);
  }, [open]);

  if (!open) return null;
  const bridge = androidBridge();
  const percent = status?.percent ?? 0;
  const mismatch = status?.state === "downloaded" && status.mismatch === true;
  const label = mismatch ? "This update was signed with a different key, so Android will not install it over this version."
    : status?.state === "installing" ? "Installing the update…"
      : status?.state === "downloaded" ? "Download complete. Installing…"
        : status?.state === "failed" ? "The download failed. Check your connection and try again."
          : status?.state === "paused" ? "Download paused. Waiting for the connection…"
            : "Downloading the newest SpokyBot…";

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-app/90 px-6">
      <div className="w-full max-w-sm rounded-2xl border border-hairline/50 bg-panel p-6">
        <h2 className="text-center text-[16px] font-semibold text-ink">
          {mismatch ? "Clean install required" : "SpokyBot update"}
        </h2>
        <p className="mt-2 text-center text-[13px] text-ink-secondary">{label}</p>
        {mismatch ? (
          <ol className="mt-4 list-decimal space-y-2 pl-5 text-[12px] text-ink-secondary">
            <li>Back up your data here.</li>
            <li>Tap uninstall below and confirm.</li>
            <li>Open the downloaded SpokyBot APK from Downloads and install it.</li>
            <li>Reopen SpokyBot and restore your backup.</li>
          </ol>
        ) : (
          <>
            <div className="mt-4 h-1.5 overflow-hidden rounded-full bg-raised">
              <div className="h-full rounded-full bg-accent transition-all" style={{ width: `${status?.state === "installing" ? 100 : percent}%` }} />
            </div>
            {status?.state !== "installing" && status?.state !== "downloaded" && (
              <p className="mt-2 text-center text-[12px] text-ink-secondary">
                {percent}% · {Math.round((status?.bytes ?? 0) / 1048576)} MB of {Math.round((status?.total ?? 0) / 1048576)} MB
              </p>
            )}
          </>
        )}
        <div className="mt-5 flex justify-center gap-4 text-[13px] text-ink-secondary">
          <button type="button" className="underline" onClick={() => bridge?.backupData?.()}>Back up my data</button>
          <button type="button" className="underline" onClick={() => bridge?.restoreData?.()}>Restore a backup</button>
          {mismatch && (
            <button type="button" className="underline" onClick={() => bridge?.uninstallApp?.()}>Uninstall</button>
          )}
        </div>
        <button
          type="button"
          onClick={() => setOpen(false)}
          className="mt-5 w-full rounded-xl bg-raised px-4 py-2 text-[13px] font-medium text-ink"
        >
          Hide
        </button>
      </div>
    </div>
  );
}
