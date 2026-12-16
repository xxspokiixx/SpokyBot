import { useRef } from "react";
import { ImagePlus, RotateCcw } from "lucide-react";
import {
  CHAT_GRADIENT_PRESETS,
  DEFAULT_CHAT_APPEARANCE,
  hasCustomChatAppearance,
  useChatAppearance,
  type ChatAppearanceConfig,
  type ChatBackgroundType,
} from "@/lib/chat-appearance";
import { cn } from "@/lib/cn";
import { Card } from "./SettingsPrimitives";

function ColorField({
  label,
  value,
  fallback,
  onChange,
  onReset,
}: {
  label: string;
  value: string;
  fallback: string;
  onChange: (hex: string) => void;
  onReset: () => void;
}) {
  return (
    <div className="flex items-center justify-between gap-3 rounded-lg border border-hairline/40 bg-inset px-3 py-2">
      <span className="text-[12px] text-ink">{label}</span>
      <div className="flex items-center gap-2">
        <input
          type="color"
          value={value || fallback}
          onChange={(e) => onChange(e.target.value)}
          aria-label={label}
          className="h-7 w-9 cursor-pointer rounded border border-hairline bg-transparent p-0.5"
        />
        {value && (
          <button
            type="button"
            onClick={onReset}
            className="text-[11px] text-ink-secondary hover:text-ink hover:underline"
          >
            Reset
          </button>
        )}
      </div>
    </div>
  );
}

/** Downscales uploaded images so they fit cleanly in localStorage while staying crisp. */
function readAndCompressImage(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onerror = () => reject(new Error("Could not read image"));
    reader.onload = () => {
      const dataUrl = String(reader.result ?? "");
      const img = new Image();
      img.onerror = () => resolve(dataUrl);
      img.onload = () => {
        const maxDim = 1600;
        const scale = Math.min(1, maxDim / Math.max(img.width || 1, img.height || 1));
        const width = Math.max(1, Math.round(img.width * scale));
        const height = Math.max(1, Math.round(img.height * scale));
        const canvas = document.createElement("canvas");
        canvas.width = width;
        canvas.height = height;
        const ctx = canvas.getContext("2d");
        if (!ctx) return resolve(dataUrl);
        ctx.drawImage(img, 0, 0, width, height);
        resolve(canvas.toDataURL("image/jpeg", 0.82));
      };
      img.src = dataUrl;
    };
    reader.readAsDataURL(file);
  });
}

export function ChatCustomizationCard() {
  const [config, setConfig] = useChatAppearance();
  const fileRef = useRef<HTMLInputElement>(null);

  const patch = (partial: Partial<ChatAppearanceConfig>) => {
    setConfig({ ...config, ...partial });
  };

  const bgModes: ReadonlyArray<{ id: ChatBackgroundType; label: string }> = [
    { id: "default", label: "Skin default" },
    { id: "solid", label: "Solid color" },
    { id: "gradient", label: "Gradient" },
    { id: "image", label: "Image" },
  ];

  return (
    <Card
      title="Chat customization"
      subtitle="Customize chat background, gradients, images, bubble colors, text colors, and font size."
    >
      <div className="flex flex-col gap-4">
        {/* Background mode */}
        <div className="flex flex-col gap-2">
          <div className="text-[12px] font-medium text-ink">Chat background</div>
          <div className="grid grid-cols-4 overflow-hidden rounded-lg border border-hairline/50">
            {bgModes.map((mode, idx) => (
              <button
                key={mode.id}
                type="button"
                onClick={() => patch({ bgType: mode.id })}
                className={cn(
                  "py-1.5 text-[12px] transition-colors",
                  idx > 0 && "border-l border-hairline/50",
                  config.bgType === mode.id ? "bg-raised font-medium text-ink" : "text-ink-secondary hover:bg-raised/60 hover:text-ink",
                )}
              >
                {mode.label}
              </button>
            ))}
          </div>

          {config.bgType === "solid" && (
            <ColorField
              label="Background color"
              value={config.bgColor}
              fallback="#0f172a"
              onChange={(hex) => patch({ bgColor: hex })}
              onReset={() => patch({ bgColor: DEFAULT_CHAT_APPEARANCE.bgColor })}
            />
          )}

          {config.bgType === "gradient" && (
            <div className="flex flex-col gap-2.5 rounded-lg border border-hairline/40 bg-inset p-3">
              <div className="grid grid-cols-3 gap-2 sm:grid-cols-6">
                {CHAT_GRADIENT_PRESETS.map((preset) => {
                  const active =
                    config.bgGradient.from === preset.gradient.from &&
                    config.bgGradient.to === preset.gradient.to;
                  return (
                    <button
                      key={preset.id}
                      type="button"
                      title={preset.label}
                      aria-label={preset.label}
                      onClick={() => patch({ bgGradient: preset.gradient })}
                      className={cn(
                        "h-9 rounded-lg border transition-transform hover:scale-[1.03]",
                        active ? "border-accent ring-2 ring-accent/50" : "border-hairline/60",
                      )}
                      style={{
                        background: `linear-gradient(${preset.gradient.angle}deg, ${preset.gradient.from}, ${preset.gradient.to})`,
                      }}
                    />
                  );
                })}
              </div>
              <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
                <ColorField
                  label="Start color"
                  value={config.bgGradient.from}
                  fallback="#0f172a"
                  onChange={(from) => patch({ bgGradient: { ...config.bgGradient, from } })}
                  onReset={() => patch({ bgGradient: { ...config.bgGradient, from: DEFAULT_CHAT_APPEARANCE.bgGradient.from } })}
                />
                <ColorField
                  label="End color"
                  value={config.bgGradient.to}
                  fallback="#1e3a5f"
                  onChange={(to) => patch({ bgGradient: { ...config.bgGradient, to } })}
                  onReset={() => patch({ bgGradient: { ...config.bgGradient, to: DEFAULT_CHAT_APPEARANCE.bgGradient.to } })}
                />
              </div>
              <label className="flex items-center gap-3 text-[12px] text-ink-secondary">
                <span className="w-20 shrink-0">Angle ({config.bgGradient.angle}°)</span>
                <input
                  type="range"
                  min={0}
                  max={360}
                  value={config.bgGradient.angle}
                  onChange={(e) => patch({ bgGradient: { ...config.bgGradient, angle: Number(e.target.value) } })}
                  className="flex-1 accent-accent"
                />
              </label>
            </div>
          )}

          {config.bgType === "image" && (
            <div className="flex flex-col gap-2.5 rounded-lg border border-hairline/40 bg-inset p-3">
              <div className="flex flex-wrap items-center gap-2">
                <input
                  type="url"
                  value={config.bgImage.startsWith("data:") ? "" : config.bgImage}
                  onChange={(e) => patch({ bgImage: e.target.value })}
                  placeholder="Paste image URL (https://...) or upload a file"
                  className="min-w-0 flex-1 rounded-lg border border-hairline bg-panel px-3 py-1.5 text-[12px] text-ink outline-none focus:border-accent"
                />
                <input
                  ref={fileRef}
                  type="file"
                  accept="image/*"
                  className="hidden"
                  onChange={(e) => {
                    const file = e.target.files?.[0];
                    if (!file) return;
                    void readAndCompressImage(file).then((dataUrl) => patch({ bgImage: dataUrl }));
                    e.target.value = "";
                  }}
                />
                <button
                  type="button"
                  onClick={() => fileRef.current?.click()}
                  className="ui-button shrink-0 gap-1.5 text-[12px]"
                >
                  <ImagePlus size={14} />
                  <span>Upload</span>
                </button>
              </div>
              <label className="flex items-center gap-3 text-[12px] text-ink-secondary">
                <span className="w-24 shrink-0">Dim ({Math.round(config.bgDim * 100)}%)</span>
                <input
                  type="range"
                  min={0}
                  max={85}
                  value={Math.round(config.bgDim * 100)}
                  onChange={(e) => patch({ bgDim: Number(e.target.value) / 100 })}
                  className="flex-1 accent-accent"
                />
              </label>
              <label className="flex items-center gap-3 text-[12px] text-ink-secondary">
                <span className="w-24 shrink-0">Blur ({config.bgBlur}px)</span>
                <input
                  type="range"
                  min={0}
                  max={20}
                  value={config.bgBlur}
                  onChange={(e) => patch({ bgBlur: Number(e.target.value) })}
                  className="flex-1 accent-accent"
                />
              </label>
            </div>
          )}
        </div>

        {/* Bubble & text colors */}
        <div className="flex flex-col gap-2">
          <div className="text-[12px] font-medium text-ink">Bubble &amp; text colors</div>
          <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
            <ColorField
              label="Bot bubble"
              value={config.botBubbleColor}
              fallback="#1f2430"
              onChange={(botBubbleColor) => patch({ botBubbleColor })}
              onReset={() => patch({ botBubbleColor: "" })}
            />
            <ColorField
              label="Bot text"
              value={config.botTextColor}
              fallback="#f4f4f5"
              onChange={(botTextColor) => patch({ botTextColor })}
              onReset={() => patch({ botTextColor: "" })}
            />
            <ColorField
              label="User bubble"
              value={config.userBubbleColor}
              fallback="#2563eb"
              onChange={(userBubbleColor) => patch({ userBubbleColor })}
              onReset={() => patch({ userBubbleColor: "" })}
            />
            <ColorField
              label="User text"
              value={config.userTextColor}
              fallback="#ffffff"
              onChange={(userTextColor) => patch({ userTextColor })}
              onReset={() => patch({ userTextColor: "" })}
            />
          </div>
        </div>

        {/* Chat font size */}
        <div className="flex items-center justify-between gap-3 rounded-lg border border-hairline/40 bg-inset px-3 py-2">
          <span className="text-[12px] text-ink">
            Message font size ({config.fontSize > 0 ? `${config.fontSize}px` : "Default"})
          </span>
          <div className="flex items-center gap-2">
            <input
              type="range"
              min={12}
              max={20}
              value={config.fontSize || 15}
              onChange={(e) => patch({ fontSize: Number(e.target.value) })}
              aria-label="Message font size"
              className="w-28 accent-accent"
            />
            {config.fontSize > 0 && (
              <button
                type="button"
                onClick={() => patch({ fontSize: 0 })}
                className="text-[11px] text-ink-secondary hover:text-ink hover:underline"
              >
                Reset
              </button>
            )}
          </div>
        </div>

        {hasCustomChatAppearance(config) && (
          <div className="flex justify-end">
            <button
              type="button"
              onClick={() => setConfig({ ...DEFAULT_CHAT_APPEARANCE })}
              className="ui-button gap-1.5 text-[12px]"
            >
              <RotateCcw size={13} />
              <span>Reset chat customization</span>
            </button>
          </div>
        )}
      </div>
    </Card>
  );
}
