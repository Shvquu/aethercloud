"use client";

import { ChevronDown } from "lucide-react";
import { useState } from "react";
import type { CrashReport } from "@/lib/types";
import { cn } from "@/lib/utils";
import { Ago } from "./page";

export function CrashList({ crashes, showInstance }: { crashes: CrashReport[]; showInstance?: boolean }) {
  const [open, setOpen] = useState<string>();
  if (crashes.length === 0) {
    return <p className="border-t border-line px-5 py-10 text-center text-sm text-muted">No crashes were recorded.</p>;
  }
  return (
    <ul className="divide-y divide-line border-t border-line">
      {crashes.map((crash) => (
        <li key={crash.id}>
          <button type="button" aria-expanded={open === crash.id} onClick={() => setOpen(open === crash.id ? undefined : crash.id)} className="flex w-full items-center gap-4 px-5 py-3 text-left text-[13px] hover:bg-raised/60">
            <ChevronDown className={cn("size-4 shrink-0 text-muted transition-transform", open !== crash.id && "-rotate-90")} aria-hidden />
            {showInstance && <span className="w-32 shrink-0 truncate font-medium">{crash.instanceName}</span>}
            <span className="min-w-0 flex-1">{crash.reason}{crash.exitCode !== undefined && <span className="text-muted"> (exit code {crash.exitCode})</span>}</span>
            <span className="shrink-0 text-muted"><Ago at={crash.at} /></span>
          </button>
          {open === crash.id && (
            <pre className="mx-5 mb-4 max-h-96 overflow-auto rounded-md bg-console px-4 py-3 font-mono text-xs leading-relaxed text-[#d5d8e4]">
              {crash.logTail.length > 0 ? crash.logTail.join("\n") : "There was no output."}
            </pre>
          )}
        </li>
      ))}
    </ul>
  );
}
