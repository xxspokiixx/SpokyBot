import { useCallback, useEffect, useRef, useState } from "react";
import { Bot as BotIcon, MessageSquare, Search, Users } from "lucide-react";
import { api, openBot, useStore, type Bot, type Group } from "@/state/store";
import { t } from "@/lib/i18n";
import { rankByName } from "@/lib/palette-rank";
import { useShowThreads } from "@/lib/thread-preferences";
import { cn } from "@/lib/cn";
import type { SearchHit } from "@/lib/search-hit";
import { landOnSearchHit } from "@/lib/focus-message";
import { useMenuMotion } from "./MenuMotion";

type PaletteEntry =
  | { kind: "bot"; bot: Bot }
  | { kind: "room"; group: Group }
  | { kind: "message"; hit: SearchHit };

export type PaletteFilter = "all" | "bot" | "room" | "message";

const FILTERS: ReadonlyArray<{ id: PaletteFilter; label: string }> = [
  { id: "all", label: "All" },
  { id: "bot", label: "Bots" },
  { id: "room", label: "Groups" },
  { id: "message", label: "Messages" },
];

const OPEN_EVENT = "omb:open-command-palette";

export function openCommandPalette() {
  window.dispatchEvent(new Event(OPEN_EVENT));
}

export function CommandPalette({ onOpenChange }: { onOpenChange?: (open: boolean) => void }) {
  const { state, dispatch } = useStore();
  const showThreads = useShowThreads();
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState("");
  const [filter, setFilter] = useState<PaletteFilter>("all");
  const [messageHits, setMessageHits] = useState<SearchHit[]>([]);
  const [cursor, setCursor] = useState(0);
  const motion = useMenuMotion(open);
  const selectedRef = useRef<HTMLButtonElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const openerRef = useRef<HTMLElement | null>(null);

  const close = useCallback((restoreFocus = true) => {
    setOpen(false);
    if (restoreFocus) {
      const target = openerRef.current;
      openerRef.current = null;
      if (target && target.isConnected) requestAnimationFrame(() => target.focus());
    } else {
      openerRef.current = null;
    }
  }, []);

  useEffect(() => {
    const captureOpener = () => {
      openerRef.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    };
    const onKey = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "k" && !e.shiftKey && !e.altKey) {
        e.preventDefault();
        setOpen((wasOpen) => {
          if (!wasOpen) captureOpener();
          return !wasOpen;
        });
      }
    };
    const onOpen = () => {
      captureOpener();
      setOpen(true);
    };
    window.addEventListener("keydown", onKey);
    window.addEventListener(OPEN_EVENT, onOpen);
    return () => {
      window.removeEventListener("keydown", onKey);
      window.removeEventListener(OPEN_EVENT, onOpen);
    };
  }, []);

  useEffect(() => {
    if (!open) return;
    setQuery("");
    setFilter("all");
    setMessageHits([]);
    setCursor(0);
    requestAnimationFrame(() => inputRef.current?.focus());
  }, [open]);

  useEffect(() => {
    onOpenChange?.(open);
  }, [onOpenChange, open]);

  const q = query.trim().toLowerCase();

  useEffect(() => {
    if (!open || !q) {
      setMessageHits([]);
      return;
    }
    setMessageHits([]);
    let alive = true;
    const timer = setTimeout(() => {
      api(`/api/search?q=${encodeURIComponent(q)}&limit=12`)
        .then((result: { hits?: SearchHit[] }) => alive && setMessageHits(result.hits ?? []))
        .catch(() => alive && setMessageHits([]));
    }, 150);
    return () => {
      alive = false;
      clearTimeout(timer);
    };
  }, [open, q]);

  useEffect(() => setCursor(0), [q, filter]);

  useEffect(() => {
    selectedRef.current?.scrollIntoView?.({ block: "nearest" });
  }, [cursor, messageHits, filter]);

  if (!motion.shown) return null;

  const bots = filter === "all" || filter === "bot" ? rankByName(state.bots.filter((b) => !b.hidden), q) : [];
  const rooms = filter === "all" || filter === "room" ? rankByName(state.groups, q) : [];
  const messages = q && (filter === "all" || filter === "message") ? messageHits : [];
  const entries: PaletteEntry[] = [
    ...bots.map((bot): PaletteEntry => ({ kind: "bot", bot })),
    ...rooms.map((group): PaletteEntry => ({ kind: "room", group })),
    ...messages.map((hit): PaletteEntry => ({ kind: "message", hit })),
  ];
  const selected = entries.length ? Math.min(cursor, entries.length - 1) : 0;

  const activate = async (entry: PaletteEntry) => {
    if (entry.kind === "message") {
      const hit = entry.hit;
      try {
        await landOnSearchHit(hit, state, dispatch, showThreads);
      } catch (error) {
        dispatch({ type: "error", message: error instanceof Error ? error.message : String(error) });
      }
    } else if (entry.kind === "bot") {
      openBot(dispatch, entry.bot, showThreads);
    } else {
      dispatch({ type: "select", id: entry.group.id });
    }
    close(false);
  };

  const stepFilter = (delta: number) => {
    const idx = FILTERS.findIndex((item) => item.id === filter);
    const next = (idx + delta + FILTERS.length) % FILTERS.length;
    setFilter(FILTERS[next]!.id);
  };

  const onKeyDown = (e: React.KeyboardEvent) => {
    if (e.key === "Escape") {
      e.preventDefault();
      e.stopPropagation();
      if (query) setQuery("");
      else close(true);
    } else if (e.key === "ArrowDown") {
      e.preventDefault();
      setCursor(entries.length ? (selected + 1) % entries.length : 0);
    } else if (e.key === "ArrowUp") {
      e.preventDefault();
      setCursor(entries.length ? (selected - 1 + entries.length) % entries.length : 0);
    } else if (e.key === "Home") {
      e.preventDefault();
      setCursor(0);
    } else if (e.key === "End") {
      e.preventDefault();
      setCursor(entries.length ? entries.length - 1 : 0);
    } else if (e.key === "Enter") {
      e.preventDefault();
      const entry = entries[selected];
      if (entry) void activate(entry);
    } else if (e.key === "ArrowRight" && e.altKey) {
      e.preventDefault();
      stepFilter(1);
    } else if (e.key === "ArrowLeft" && e.altKey) {
      e.preventDefault();
      stepFilter(-1);
    }
  };

  const roomOffset = bots.length;
  const messageOffset = bots.length + rooms.length;

  const row = (key: string, index: number, onPick: () => void, children: React.ReactNode, twoLine = false) => (
    <button
      key={key}
      type="button"
      role="option"
      aria-selected={index === selected}
      data-palette-index={index}
      ref={index === selected ? selectedRef : undefined}
      onClick={onPick}
      onMouseMove={() => setCursor(index)}
      className={cn(
        "flex w-full items-center gap-3 rounded-xl px-3 py-2 text-left transition-[background-color,color,transform] duration-150 active:scale-[0.99]",
        twoLine && "flex-col items-stretch gap-0.5",
        index === selected ? "bg-raised text-ink" : "hover:bg-raised/50",
      )}
    >
      {children}
    </button>
  );

  return (
    <div
      data-command-palette-scrim
      {...motion.exitProps}
      className={cn(
        "palette-scrim fixed inset-0 z-50 flex items-start justify-center p-6 pt-[12vh]",
        motion.closing ? "opacity-0 pointer-events-none" : "opacity-100",
      )}
      onMouseDown={(e) => e.target === e.currentTarget && close(true)}
      onKeyDown={onKeyDown}
    >
      <div
        role="dialog"
        aria-modal="true"
        aria-label="Command palette"
        data-command-palette
        className={cn(
          "popover-surface flex max-h-[min(520px,74vh)] w-full max-w-[580px] flex-col overflow-hidden rounded-2xl border border-hairline/50 bg-card shadow-2xl shadow-black/60",
          motion.className,
        )}
      >
        <div className="flex items-center gap-3 border-b border-hairline/40 px-4 py-3">
          <Search size={16} className="shrink-0 text-ink-secondary" />
          <input
            ref={inputRef}
            autoFocus
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            aria-label={t("commandPalette.searchLabel")}
            placeholder={t("commandPalette.searchPlaceholder")}
            className="w-full bg-transparent text-[14px] text-ink placeholder:text-ink-secondary focus:outline-none"
          />
          <kbd className="shrink-0 rounded-md border border-hairline/40 px-1.5 py-0.5 text-[11px] text-ink-secondary">
            esc
          </kbd>
        </div>
        <div
          role="tablist"
          aria-label="Filter results"
          data-command-palette-filters
          className="flex items-center gap-1.5 overflow-x-auto border-b border-hairline/30 px-3 py-2"
        >
          {FILTERS.map((item) => {
            const active = filter === item.id;
            return (
              <button
                key={item.id}
                type="button"
                role="tab"
                data-palette-filter={item.id}
                aria-selected={active}
                onClick={() => {
                  setFilter(item.id);
                  inputRef.current?.focus();
                }}
                className={cn(
                  "shrink-0 rounded-full border px-2.5 py-1 text-[12px] font-medium transition-[background-color,color,border-color,transform] duration-150 active:scale-[0.96]",
                  active
                    ? "border-accent-border/50 bg-accent/15 text-accent-text"
                    : "border-transparent bg-transparent text-ink-secondary hover:bg-raised hover:text-ink",
                )}
              >
                {item.label}
              </button>
            );
          })}
        </div>
        <div role="listbox" aria-label="Command palette results" className="min-h-0 flex-1 overflow-y-auto p-2">
          {entries.length === 0 && (
            <div className="px-3 py-6 text-center text-[13px] text-ink-secondary">
              {q ? `Nothing matches “${query}”` : filter === "message" ? "Type to search messages" : "Nothing to switch to yet"}
            </div>
          )}
          {bots.length > 0 && (
            <div className="px-3 pb-1 pt-1.5 text-[11px] font-medium uppercase tracking-[0.08em] text-ink-secondary">
              Bots
            </div>
          )}
          {bots.map((bot, i) =>
            row(
              `bot:${bot.id}`,
              i,
              () => void activate({ kind: "bot", bot }),
              <>
                <BotIcon size={16} className="shrink-0 text-ink-secondary" />
                <span className="truncate text-[14px] text-ink">{bot.name}</span>
                {bot.title && (
                  <span className="min-w-0 truncate text-[13px] text-ink-secondary">{bot.title}</span>
                )}
              </>,
            ),
          )}
          {rooms.length > 0 && (
            <div className="px-3 pb-1 pt-2 text-[11px] font-medium uppercase tracking-[0.08em] text-ink-secondary">
              Groups
            </div>
          )}
          {rooms.map((group, i) =>
            row(
              `room:${group.id}`,
              roomOffset + i,
              () => void activate({ kind: "room", group }),
              <>
                <Users size={16} className="shrink-0 text-ink-secondary" />
                <span className="truncate text-[14px] text-ink">{group.name}</span>
              </>,
            ),
          )}
          {messages.length > 0 && (
            <div className="px-3 pb-1 pt-2 text-[11px] font-medium uppercase tracking-[0.08em] text-ink-secondary">
              Messages
            </div>
          )}
          {messages.map((hit, i) => {
            const before = hit.snippet.slice(0, hit.matchStart);
            const match = hit.snippet.slice(hit.matchStart, hit.matchStart + hit.matchLength);
            const after = hit.snippet.slice(hit.matchStart + hit.matchLength);
            return row(
              `msg:${hit.threadId}:${hit.messageId}`,
              messageOffset + i,
              () => void activate({ kind: "message", hit }),
              <>
                <span className="flex items-center gap-2 truncate text-[13px] font-medium text-ink">
                  <MessageSquare size={13} className="shrink-0 text-ink-secondary" />
                  {hit.name}
                  {hit.task ? <span className="font-normal text-ink-secondary"> · {hit.task}</span> : null}
                </span>
                <span className="line-clamp-2 text-[13px] text-ink-secondary">
                  {before}<mark className="rounded-sm bg-accent/25 px-0.5 text-ink">{match}</mark>{after}
                </span>
              </>,
              true,
            );
          })}
        </div>
        <span aria-live="polite" className="sr-only">
          {entries.length === 1 ? "1 result" : `${entries.length} results`}
        </span>
      </div>
    </div>
  );
}
