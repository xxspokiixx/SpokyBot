import { useCallback, useEffect, useRef, useState } from "react";
import { Check, Copy, KeyRound, Loader2, Play, TriangleAlert } from "lucide-react";
import { api, useStore, type ConfigStatus } from "@/state/store";
import { copyText } from "@/lib/copy-text";
import { cn } from "@/lib/cn";
import { t } from "@/lib/i18n";
import { Switch } from "../SettingsPrimitives";
import { KEY_FIELD } from "./KeyRow";
import { cleanKey, looksLikeKey } from "./key-save";

/** Security: write-only; the server returns names, never keys, and hands the keys to OpenCode alone. */
export function OpenCodeProviderKeys() {
  const { state, dispatch } = useStore();
  const names = state.config?.opencodeGo?.providerKeys ?? [];
  const [name, setName] = useState("");
  const [key, setKey] = useState("");
  const [adding, setAdding] = useState(false);
  const [removing, setRemoving] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const busy = adding || removing !== null;

  const put = (target: string, value: string) =>
    api("/api/config", { method: "PUT", body: JSON.stringify({ opencodeGo: { providerKeys: { [target]: value } } }) })
      .then((status: ConfigStatus) => dispatch({ type: "configStatus", config: status }));

  const add = () => {
    const target = name.trim().toUpperCase();
    const value = cleanKey(key);
    if (busy || !target || !value) return;
    if (!looksLikeKey(value)) {
      setError(t("keys.notAKey"));
      return;
    }
    setAdding(true);
    setError(null);
    put(target, value)
      .then(() => { setName(""); setKey(""); })
      .catch((e) => setError(e.message))
      .finally(() => setAdding(false));
  };

  const remove = (target: string) => {
    if (busy) return;
    setRemoving(target);
    setError(null);
    put(target, "")
      .catch((e) => setError(e.message))
      .finally(() => setRemoving(null));
  };

  return (
    <div data-opencode-provider-keys className="flex flex-col gap-2">
      <p className="text-[12px] leading-4 text-ink-secondary">{t("keys.opencode.otherProviders.hint")}</p>
      {state.config?.cloudHome !== true && (
        <p className="text-[12px] leading-4 text-ink-secondary">
          {t("keys.opencode.providersHint").split("{command}").flatMap((part, index) =>
            index === 0 ? [part] : [<code key={index} className="font-mono">opencode auth login</code>, part])}
        </p>
      )}
      {names.map((saved) => (
        <div key={saved} data-opencode-provider-key={saved} className="flex flex-wrap items-center gap-2">
          <span className={cn(KEY_FIELD, "block flex-1 truncate text-ink")}>{saved}</span>
          <button
            type="button"
            onClick={() => remove(saved)}
            disabled={busy}
            aria-label={t("keys.opencode.otherProviders.removeAria", { name: saved })}
            className="ui-button shrink-0"
          >
            {removing === saved ? <Loader2 size={13} className="animate-spin" aria-hidden="true" /> : t("keys.row.remove")}
          </button>
        </div>
      ))}
      <div className="flex flex-wrap items-center gap-2">
        <input
          type="text"
          value={name}
          onChange={(e) => { setError(null); setName(e.target.value); }}
          onKeyDown={(e) => e.key === "Enter" && add()}
          disabled={busy}
          placeholder="VENICE_API_KEY"
          aria-label={t("keys.opencode.otherProviders.name")}
          autoComplete="off"
          spellCheck={false}
          className={cn(KEY_FIELD, "w-auto min-w-[min(100%,10rem)] flex-1 uppercase placeholder:normal-case")}
        />
        <input
          type="password"
          value={key}
          onChange={(e) => { setError(null); setKey(e.target.value); }}
          onKeyDown={(e) => e.key === "Enter" && add()}
          disabled={busy}
          placeholder={t("keys.opencode.otherProviders.keyPlaceholder")}
          aria-label={t("keys.opencode.otherProviders.key")}
          autoComplete="off"
          className={cn(KEY_FIELD, "w-auto min-w-[min(100%,10rem)] flex-1")}
        />
        <button type="button" onClick={add} disabled={busy || !name.trim() || !key.trim()} className="ui-button ui-button-primary shrink-0">
          {adding ? <Loader2 size={13} className="animate-spin" aria-hidden="true" /> : t("common.save")}
        </button>
      </div>
      {error && <div role="alert" className="text-[12px] leading-4 text-danger">{error}</div>}
    </div>
  );
}

export function AnthropicEveryClaudeBot() {
  const { state, dispatch } = useStore();
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  if (!state.config?.anthropic?.configured) return null;
  const on = state.config.anthropic.everyClaudeBot === true;
  const toggle = () => {
    if (saving) return;
    setSaving(true);
    setError(null);
    api("/api/config", { method: "PUT", body: JSON.stringify({ anthropic: { everyClaudeBot: !on } }) })
      .then((status: ConfigStatus) => dispatch({ type: "configStatus", config: status }))
      .catch((e) => setError(e.message))
      .finally(() => setSaving(false));
  };
  return (
    <div data-anthropic-every-claude-bot className="flex flex-col gap-1.5">
      <div className="flex items-start gap-3">
        <div className="min-w-0 flex-1">
          <div className="text-[13px] leading-[18px] text-ink">{t("keys.anthropic.everyBot")}</div>
          <div className="text-[12px] leading-4 text-ink-secondary">{on ? t("keys.anthropic.everyBotOn") : t("keys.anthropic.everyBotOff")}</div>
        </div>
        <Switch checked={on} disabled={saving} onClick={toggle} aria-label={t("keys.anthropic.everyBot")} />
      </div>
      {on && (
        <p className="flex gap-1.5 text-[12px] leading-4 text-warning">
          <TriangleAlert size={13} className="mt-px shrink-0" aria-hidden="true" />
          <span>{t("keys.anthropic.warning")}</span>
        </p>
      )}
      {error && <div role="alert" className="text-[12px] leading-4 text-danger">{error}</div>}
    </div>
  );
}

interface VpsPublicKeyInfo {
  name: string;
  key: string;
  source: "app" | "user";
}

interface VpsSshSetupInfo {
  sshAlias: string;
  configured: boolean;
  hasPrivateKey: boolean;
  publicKeys: VpsPublicKeyInfo[];
}

interface VpsSshTestResult {
  target: string;
  sshReachable: boolean;
  authOk: boolean;
  dockerAvailable: boolean;
  dockerVersion: string | null;
  error: string | null;
  hint: string | null;
}

/** Non-secret Docker-over-SSH target (`user@host[:port]` or SSH alias) with inline connection testing and key setup. */
export function VpsConnection({ onConnected }: { onConnected?: () => void } = {}) {
  const { state, dispatch } = useStore();
  const [alias, setAlias] = useState("");
  const [saving, setSaving] = useState(false);
  const [testing, setTesting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [testResult, setTestResult] = useState<VpsSshTestResult | null>(null);
  const [setupInfo, setSetupInfo] = useState<VpsSshSetupInfo | null>(null);
  const [keysOpen, setKeysOpen] = useState(false);
  const [generatingKey, setGeneratingKey] = useState(false);
  const [importOpen, setImportOpen] = useState(false);
  const [privateKeyInput, setPrivateKeyInput] = useState("");
  const [importingKey, setImportingKey] = useState(false);
  const [copiedKey, setCopiedKey] = useState<string | null>(null);

  const configured = Boolean(state.config?.vps?.configured);
  const clearing = !alias.trim() && configured;

  useEffect(() => {
    setAlias(state.config?.vps?.sshAlias ?? "");
  }, [state.config?.vps?.sshAlias]);

  const loadSetup = useCallback(() => {
    api("/api/computers/vps/ssh-setup")
      .then((info: VpsSshSetupInfo) => setSetupInfo(info))
      .catch(() => {});
  }, []);

  useEffect(() => {
    if (keysOpen) loadSetup();
  }, [keysOpen, loadSetup]);

  const runTest = async (targetToTest: string) => {
    const trimmed = targetToTest.trim();
    if (!trimmed || testing) return;
    setTesting(true);
    setError(null);
    try {
      const result: VpsSshTestResult = await api("/api/computers/vps/test", {
        method: "POST",
        body: JSON.stringify({ target: trimmed }),
      });
      setTestResult(result);
      if (result.authOk && result.dockerAvailable) {
        onConnected?.();
      }
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setTesting(false);
    }
  };

  const save = () => {
    if (saving || (!alias.trim() && !configured)) return;
    const trimmed = alias.trim();
    setSaving(true);
    setError(null);
    setTestResult(null);
    api("/api/config", { method: "PUT", body: JSON.stringify({ vps: { sshAlias: trimmed } }) })
      .then((status: ConfigStatus) => {
        dispatch({ type: "configStatus", config: status });
        setAlias(status.vps?.sshAlias ?? "");
        loadSetup();
        if (trimmed) void runTest(trimmed);
      })
      .catch((e) => setError(e.message))
      .finally(() => setSaving(false));
  };

  const generateKey = () => {
    if (generatingKey) return;
    setGeneratingKey(true);
    setError(null);
    api("/api/computers/vps/ssh-key", {
      method: "POST",
      body: JSON.stringify({ action: "generate" }),
    })
      .then(() => {
        loadSetup();
        setKeysOpen(true);
      })
      .catch((e) => setError(e.message))
      .finally(() => setGeneratingKey(false));
  };

  const importKey = () => {
    if (importingKey || !privateKeyInput.trim()) return;
    setImportingKey(true);
    setError(null);
    api("/api/computers/vps/ssh-key", {
      method: "POST",
      body: JSON.stringify({ action: "import", privateKey: privateKeyInput }),
    })
      .then(() => {
        setPrivateKeyInput("");
        setImportOpen(false);
        loadSetup();
      })
      .catch((e) => setError(e.message))
      .finally(() => setImportingKey(false));
  };

  const copyPub = async (key: string) => {
    const res = await copyText(key);
    if (res === "copied") {
      setCopiedKey(key);
      setTimeout(() => setCopiedKey(null), 2000);
    }
  };

  return (
    <div className="flex flex-col gap-2">
      <p className="text-[12px] leading-4 text-ink-secondary">
        {t("keys.vps.descBefore")}
        <a href="https://github.com/milind-soni/OpenMausBot/blob/main/docs/byo-vps.md" target="_blank" rel="noopener noreferrer" className="text-accent-text hover:underline">
          {t("keys.vps.descLink")}
        </a>
        {t("keys.vps.descAfter")}
      </p>
      <div className="flex flex-wrap items-center gap-2">
        <input
          type="text"
          data-key-input
          value={alias}
          onChange={(e) => setAlias(e.target.value)}
          onKeyDown={(e) => e.key === "Enter" && save()}
          placeholder="user@host (e.g. debian@149.56.209.10)"
          aria-label={t("keys.vps.aria")}
          autoComplete="off"
          spellCheck={false}
          className={cn(KEY_FIELD, "w-auto min-w-[min(100%,12rem)] flex-1")}
        />
        <button
          type="button"
          onClick={save}
          disabled={saving || (!alias.trim() && !configured) || alias.trim() === (state.config?.vps?.sshAlias ?? "")}
          className={cn("ui-button shrink-0", !clearing && "ui-button-primary")}
          title={clearing ? t("keys.vps.removeAlias") : undefined}
        >
          {saving ? <Loader2 size={13} className="animate-spin" aria-hidden="true" /> : clearing ? t("keys.row.remove") : t("common.save")}
        </button>
        {alias.trim() && (
          <button
            type="button"
            onClick={() => void runTest(alias)}
            disabled={testing}
            className="ui-button shrink-0 gap-1.5"
            title="Test SSH & Docker connection"
          >
            {testing ? <Loader2 size={13} className="animate-spin" aria-hidden="true" /> : <Play size={12} aria-hidden="true" />}
            <span>Test</span>
          </button>
        )}
      </div>

      {testResult && (
        <div
          className={cn(
            "rounded-lg border px-3 py-2 text-[12px] leading-4",
            testResult.authOk && testResult.dockerAvailable
              ? "border-success/30 bg-success/10 text-success"
              : "border-warning/35 bg-warning/10 text-ink",
          )}
        >
          <div className="font-medium">
            {testResult.authOk && testResult.dockerAvailable
              ? `Connected to ${testResult.target}${testResult.dockerVersion ? ` (Docker ${testResult.dockerVersion})` : ""}`
              : testResult.error ?? "Connection check failed"}
          </div>
          {testResult.hint && <div className="mt-1 text-ink-secondary">{testResult.hint}</div>}
        </div>
      )}

      <div className="flex flex-wrap items-center gap-2 pt-0.5">
        <button
          type="button"
          onClick={() => setKeysOpen((v) => !v)}
          className="inline-flex items-center gap-1.5 text-[12px] font-medium text-accent-text hover:underline"
        >
          <KeyRound size={12} aria-hidden="true" />
          <span>{keysOpen ? "Hide SSH keys" : "SSH key setup"}</span>
        </button>
        {setupInfo && !setupInfo.hasPrivateKey && (
          <button
            type="button"
            onClick={generateKey}
            disabled={generatingKey}
            className="ui-button h-7 px-2.5 text-[11px]"
          >
            {generatingKey ? <Loader2 size={12} className="animate-spin" /> : "Generate SSH key"}
          </button>
        )}
      </div>

      {keysOpen && (
        <div className="flex flex-col gap-2 rounded-lg border border-hairline/50 bg-inset p-3 text-[12px]">
          <div className="text-ink-secondary">
            Add this public key to <code className="rounded bg-control px-1 py-0.5 text-[11px]">~/.ssh/authorized_keys</code> on your remote host, or import an existing private key.
          </div>
          {setupInfo?.publicKeys.length ? (
            <div className="flex flex-col gap-1.5">
              {setupInfo.publicKeys.map((pub) => (
                <div key={pub.key} className="flex items-center gap-2 rounded-md border border-hairline/40 bg-panel px-2.5 py-1.5">
                  <div className="min-w-0 flex-1">
                    <div className="text-[11px] font-medium text-ink-secondary">{pub.name}</div>
                    <div className="truncate font-mono text-[11px] text-ink">{pub.key}</div>
                  </div>
                  <button
                    type="button"
                    onClick={() => void copyPub(pub.key)}
                    className="ui-button h-7 shrink-0 gap-1 px-2 text-[11px]"
                    title="Copy public key"
                  >
                    {copiedKey === pub.key ? <Check size={12} /> : <Copy size={12} />}
                    <span>{copiedKey === pub.key ? "Copied" : "Copy"}</span>
                  </button>
                </div>
              ))}
            </div>
          ) : (
            <div className="flex items-center gap-2">
              <span className="text-ink-secondary">No SSH public key found yet.</span>
              <button type="button" onClick={generateKey} disabled={generatingKey} className="ui-button h-7 px-2.5 text-[11px]">
                {generatingKey ? <Loader2 size={12} className="animate-spin" /> : "Generate ed25519 key"}
              </button>
            </div>
          )}

          <div className="flex items-center gap-2 pt-1">
            <button
              type="button"
              onClick={() => setImportOpen((v) => !v)}
              className="text-[11px] font-medium text-ink-secondary hover:text-ink hover:underline"
            >
              {importOpen ? "Cancel import" : "Import private key…"}
            </button>
          </div>

          {importOpen && (
            <div className="flex flex-col gap-2">
              <textarea
                value={privateKeyInput}
                onChange={(e) => setPrivateKeyInput(e.target.value)}
                rows={4}
                placeholder="-----BEGIN OPENSSH PRIVATE KEY-----&#10;..."
                spellCheck={false}
                className="w-full rounded-lg border border-hairline bg-panel p-2 font-mono text-[11px] text-ink outline-none focus:border-accent"
              />
              <div className="flex justify-end">
                <button
                  type="button"
                  onClick={importKey}
                  disabled={importingKey || !privateKeyInput.trim()}
                  className="ui-button ui-button-primary h-7 px-3 text-[11px]"
                >
                  {importingKey ? <Loader2 size={12} className="animate-spin" /> : "Save private key"}
                </button>
              </div>
            </div>
          )}
        </div>
      )}

      {error && <div role="alert" className="text-[12px] leading-4 text-danger">{error}</div>}
    </div>
  );
}

export function OpenAiCompatUrl() {
  const { state, dispatch } = useStore();
  const saved = state.config?.openaiCompat?.url ?? "";
  const [value, setValue] = useState(saved);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const savingRef = useRef(false);
  useEffect(() => { setValue(saved); }, [saved]);
  const dirty = value.trim() !== saved;

  const save = () => {
    if (savingRef.current || !dirty) return;
    savingRef.current = true;
    setSaving(true);
    setError(null);
    api("/api/config", { method: "PUT", body: JSON.stringify({ openaiCompat: { url: value.trim() } }) })
      .then((status: ConfigStatus) => dispatch({ type: "configStatus", config: status }))
      .catch((e) => setError(e.message))
      .finally(() => { savingRef.current = false; setSaving(false); });
  };

  return (
    <div className="flex flex-col gap-1.5">
      <div className="text-[13px] leading-[18px] text-ink">{t("keys.openaiCompat.url")}</div>
      <div className="relative">
        <input
          type="url"
          value={value}
          onChange={(e) => setValue(e.target.value)}
          onBlur={save}
          onKeyDown={(e) => e.key === "Enter" && save()}
          placeholder="https://api.groq.com/openai/v1"
          aria-label={t("keys.openaiCompat.url")}
          spellCheck={false}
          className={cn(KEY_FIELD, "pr-8")}
        />
        {saving && <Loader2 size={13} aria-hidden="true" className="absolute right-2.5 top-1/2 -translate-y-1/2 animate-spin text-ink-secondary" />}
      </div>
      <p className="text-[12px] leading-4 text-ink-secondary">{t("keys.openaiCompat.urlHint")}</p>
      {error && <div role="alert" className="text-[12px] leading-4 text-danger">{error}</div>}
    </div>
  );
}
