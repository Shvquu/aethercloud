"use client";

import { CircleCheck, CircleX, X } from "lucide-react";
import { useSyncExternalStore } from "react";

interface Toast {
  id: number;
  kind: "success" | "error";
  text: string;
  details: string[];
}

let toasts: Toast[] = [];
let next = 0;
const NONE: Toast[] = [];
const listeners = new Set<() => void>();

function change(update: Toast[]) {
  toasts = update;
  listeners.forEach((l) => l());
}

function dismiss(id: number) {
  change(toasts.filter((t) => t.id !== id));
}

function show(kind: Toast["kind"], text: string, details: string[] = []) {
  const id = ++next;
  change([...toasts.slice(-3), { id, kind, text, details }]);
  setTimeout(() => dismiss(id), kind === "error" ? 10_000 : 4_000);
}

export const toast = {
  success: (text: string) => show("success", text),
  error: (text: string, details?: string[]) => show("error", text, details),
};

export function Toaster() {
  const shown = useSyncExternalStore((l) => (listeners.add(l), () => listeners.delete(l)), () => toasts, () => NONE);
  return (
    <div className="fixed right-4 bottom-4 z-60 flex w-88 max-w-[calc(100vw-2rem)] flex-col gap-2" role="status" aria-live="polite">
      {shown.map((t) => (
        <div key={t.id} className="flex items-start gap-3 rounded-md border border-line-strong bg-raised px-4 py-3 text-[13px] shadow-xl">
          {t.kind === "success" ? <CircleCheck className="mt-0.5 size-4 shrink-0 text-good" /> : <CircleX className="mt-0.5 size-4 shrink-0 text-bad" />}
          <div className="min-w-0 flex-1 break-words">
            {t.text}
            {t.details.length > 0 && <ul className="mt-1 text-muted">{t.details.map((d) => <li key={d}>{d}</li>)}</ul>}
          </div>
          <button type="button" aria-label="Dismiss" onClick={() => dismiss(t.id)} className="text-muted hover:text-ink"><X className="size-3.5" /></button>
        </div>
      ))}
    </div>
  );
}
