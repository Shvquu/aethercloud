"use client";

import { ArrowDown, SendHorizontal } from "lucide-react";
import { memo, useEffect, useLayoutEffect, useRef, useState, type FormEvent, type KeyboardEvent } from "react";
import { parseAnsi } from "@/lib/ansi";
import { api, path } from "@/lib/api";
import { live } from "@/lib/live";
import type { Instance, LogLines } from "@/lib/types";
import { useAction } from "../actions";
import { Button } from "../ui/button";
import { Card } from "../ui/card";
import { collection } from "./actions";

const MAX_LINES = 2_000;

interface Line {
  id: number;
  text: string;
}

const Row = memo(function Row({ text }: { text: string }) {
  return (
    <div className="min-h-[1.5em] break-words whitespace-pre-wrap">
      {parseAnsi(text).map((span, i) => <span key={i} style={{ color: span.color, fontWeight: span.bold ? 600 : undefined }}>{span.text}</span>)}
    </div>
  );
});

let nextLine = 0;
const numbered = (lines: string[]): Line[] => lines.map((text) => ({ id: nextLine++, text }));

export function Console({ instance }: { instance: Instance }) {
  const [lines, setLines] = useState<Line[]>([]);
  const [error, setError] = useState<string>();
  const [follow, setFollow] = useState(true);
  const [history, setHistory] = useState<string[]>([]);
  const [position, setPosition] = useState(0);
  const [command, setCommand] = useState("");
  const { run, pending } = useAction();
  const view = useRef<HTMLDivElement>(null);
  const base = path(collection(instance.kind), instance.id);
  const running = instance.state === "RUNNING" || instance.state === "STARTING" || instance.state === "STOPPING";

  useEffect(() => {
    const append = (added: string[]) => setLines((shown) => [...shown, ...numbered(added)].slice(-MAX_LINES));
    let latest = 0;
    // Lines that arrive while the log loads are part of the loaded log or follow it, so they wait until it is there.
    let waiting: string[] | undefined;
    const load = async () => {
      const turn = ++latest;
      const arrived: string[] = (waiting = []);
      let log: string[] | undefined;
      let problem: string | undefined;
      try {
        log = (await api.get<LogLines>(`${base}/logs`, { lines: 500 })).lines;
      } catch (failure) {
        problem = (failure as Error).message;
      }
      if (turn !== latest) {
        return;
      }
      waiting = undefined;
      setError(problem);
      if (log) {
        const seen = new Set(log.slice(-50));
        setLines(numbered([...log, ...arrived.filter((l) => !seen.has(l))]));
      } else {
        append(arrived);
      }
    };
    // Loaded at once to show something, and again when the stream runs, so that nothing written in between is missing.
    void load();
    const stop = live.watchConsole(instance.id, {
      onLines: (added) => (waiting ? waiting.push(...added) : append(added)),
      onStart: () => void load(),
    });
    return () => {
      latest = -1;
      stop();
    };
  }, [base, instance.id]);

  useLayoutEffect(() => {
    if (follow && view.current) {
      view.current.scrollTop = view.current.scrollHeight;
    }
  }, [lines, follow]);

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    const text = command.trim().replace(/^\//, "");
    if (text && await run(() => api.post(`${base}/command`, { command: text }))) {
      const next = [...history.filter((h) => h !== text), text].slice(-100);
      setHistory(next);
      setPosition(next.length);
      setCommand("");
      setFollow(true);
    }
  };
  const recall = (event: KeyboardEvent) => {
    const change = event.key === "ArrowUp" ? -1 : event.key === "ArrowDown" ? 1 : 0;
    const next = position + change;
    if (change && next >= 0 && next <= history.length) {
      event.preventDefault();
      setPosition(next);
      setCommand(history[next] ?? "");
    }
  };

  return (
    <Card className="overflow-hidden">
      <div className="relative">
        <div
          ref={view}
          tabIndex={0}
          role="log"
          aria-label={`Console of ${instance.name}`}
          className="h-[60vh] overflow-y-auto bg-console px-4 py-3 font-mono text-[12.5px] leading-relaxed text-[#d5d8e4]"
          onScroll={(e) => setFollow(e.currentTarget.scrollHeight - e.currentTarget.scrollTop - e.currentTarget.clientHeight < 24)}
        >
          {error && <p className="text-[#ff7a7a]">{error}</p>}
          {!error && lines.length === 0 && <p className="text-[#8b91a7]">There is no output yet.</p>}
          {lines.map((line) => <Row key={line.id} text={line.text} />)}
        </div>
        {!follow && (
          <Button size="sm" className="absolute right-5 bottom-3 shadow-lg" onClick={() => setFollow(true)}><ArrowDown aria-hidden />Latest output</Button>
        )}
      </div>
      <form onSubmit={submit} className="flex items-center gap-2 border-t border-line p-2">
        <label htmlFor="command" className="pl-2 font-mono text-muted" aria-hidden>&gt;</label>
        <input
          id="command"
          aria-label="Console command"
          autoComplete="off"
          spellCheck={false}
          disabled={!running}
          placeholder={running ? "Enter a command" : "Commands need a running instance"}
          value={command}
          onChange={(e) => setCommand(e.target.value)}
          onKeyDown={recall}
          className="h-9 min-w-0 flex-1 bg-transparent px-1 font-mono text-[13px] placeholder:text-muted"
        />
        <Button type="submit" variant="primary" size="sm" pending={pending} disabled={!running || !command.trim()}><SendHorizontal aria-hidden />Send</Button>
      </form>
    </Card>
  );
}
