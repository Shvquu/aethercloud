"use client";

import { ChevronRight, File, Folder, Save } from "lucide-react";
import { useCallback, useState } from "react";
import { api, path as join, ApiFailure } from "@/lib/api";
import { bytes } from "@/lib/format";
import { useResource } from "@/lib/resources";
import type { FileContent, FileEntry, Instance } from "@/lib/types";
import { cn } from "@/lib/utils";
import { useAction, useConfirm } from "../actions";
import { Ago, Loaded } from "../page";
import { Button } from "../ui/button";
import { Card } from "../ui/card";
import { collection } from "./actions";

const nameOf = (file: string) => file.slice(file.lastIndexOf("/") + 1);

export function Files({ instance }: { instance: Instance }) {
  const [directory, setDirectory] = useState("");
  const [open, setOpen] = useState<string>();
  const [dirty, setDirty] = useState(false);
  const [dialog, confirm] = useConfirm();
  const base = join(collection(instance.kind), instance.id);
  const entries = useResource<FileEntry[]>(`${base}/files?path=${encodeURIComponent(directory)}`);
  const parts = directory ? directory.split("/") : [];

  /** Leaves the open file, after a question when it has changes. */
  const leave = (next: () => void) => {
    const go = () => {
      setDirty(false);
      next();
    };
    if (!dirty) {
      go();
      return;
    }
    confirm({
      title: "Discard your changes?", text: `The changes to ${nameOf(open!)} are not saved.`, action: "Discard",
      confirm: async () => (go(), true),
    });
  };

  return (
    <div className="grid gap-4 lg:grid-cols-[320px_1fr]">
      {dialog}
      <Card className="self-start overflow-hidden">
        <nav aria-label="Folder" className="flex flex-wrap items-center gap-1 border-b border-line px-4 py-2.5 text-[13px]">
          <button type="button" className="hover:text-primary-ink" onClick={() => setDirectory("")}>{instance.name}</button>
          {parts.map((part, i) => (
            <span key={i} className="flex items-center gap-1">
              <ChevronRight className="size-3.5 text-muted" aria-hidden />
              <button type="button" className="hover:text-primary-ink" onClick={() => setDirectory(parts.slice(0, i + 1).join("/"))}>{part}</button>
            </span>
          ))}
        </nav>
        <Loaded resource={entries} height="h-40">
          {(files) => files.length === 0 ? <p className="px-4 py-6 text-[13px] text-muted">This folder is empty.</p> : (
            <ul className="max-h-[60vh] overflow-y-auto py-1">
              {files.map((entry) => (
                <li key={entry.path}>
                  <button
                    type="button"
                    aria-current={open === entry.path || undefined}
                    onClick={() => (entry.directory ? setDirectory(entry.path) : open !== entry.path && leave(() => setOpen(entry.path)))}
                    className={cn("flex w-full items-center gap-2.5 px-4 py-1.5 text-left text-[13px] hover:bg-hover", open === entry.path && "bg-primary-soft")}
                  >
                    {entry.directory ? <Folder className="size-4 shrink-0 text-primary-ink" aria-label="Folder" /> : <File className="size-4 shrink-0 text-muted" aria-hidden />}
                    <span className="min-w-0 flex-1 truncate">{nameOf(entry.path)}</span>
                    {!entry.directory && <span className="text-xs text-muted tabular-nums">{bytes(entry.size)}</span>}
                  </button>
                </li>
              ))}
            </ul>
          )}
        </Loaded>
      </Card>
      {open
        ? <Editor key={open} base={base} file={open} entry={entries.data?.find((e) => e.path === open)} onDirty={setDirty} onSaved={entries.refresh} />
        : <Card className="flex min-h-64 items-center justify-center p-6 text-sm text-muted">Pick a file to read or edit it.</Card>}
    </div>
  );
}

interface EditorProps {
  base: string;
  file: string;
  entry?: FileEntry;
  onDirty: (dirty: boolean) => void;
  onSaved: () => Promise<void>;
}

function Editor({ base, file, entry, onDirty, onSaved }: EditorProps) {
  const target = `${base}/files/content?path=${encodeURIComponent(file)}`;
  const content = useResource<FileContent>(target);
  const [draft, setDraft] = useState<string>();
  const [conflict, setConflict] = useState(false);
  const { run, pending } = useAction();
  const { refresh } = content;
  const changed = draft !== undefined && draft !== content.data?.content;

  const save = useCallback(async (overwrite: boolean) => {
    if (draft === undefined || !content.data) {
      return;
    }
    await run(async () => {
      try {
        // The hash of the text that was opened makes the controller refuse to replace changes someone else made meanwhile.
        const { sha256 } = overwrite ? await api.get<FileContent>(target) : content.data!;
        await api.put(`${base}/files/content`, { path: file, content: draft, sha256 });
      } catch (error) {
        setConflict(error instanceof ApiFailure && error.status === 409);
        throw error;
      }
      await refresh();
      setDraft(undefined);
      setConflict(false);
      onDirty(false);
      void onSaved();
    }, `${nameOf(file)} was saved. Most settings apply after a restart.`);
  }, [draft, content.data, run, base, target, file, refresh, onDirty, onSaved]);

  return (
    <Card className="flex min-w-0 flex-col overflow-hidden">
      <div className="flex items-center gap-3 border-b border-line px-4 py-2">
        <div className="min-w-0 flex-1">
          <h2 className="truncate font-mono text-[13px]">{file}</h2>
          {entry && <p className="text-xs text-muted">Changed <Ago at={entry.modifiedAt} /></p>}
        </div>
        {changed && <span className="text-xs text-warn">Not saved</span>}
        <Button size="sm" variant="primary" disabled={!changed} pending={pending} onClick={() => void save(false)}><Save aria-hidden />Save</Button>
      </div>
      {conflict && (
        <div role="alert" className="flex flex-wrap items-center gap-3 bg-warn-soft px-4 py-2.5 text-[13px]">
          <span className="flex-1">Someone changed this file after you opened it.</span>
          <Button size="sm" onClick={() => { setDraft(undefined); setConflict(false); onDirty(false); void refresh(); }}>Load their version</Button>
          <Button size="sm" onClick={() => void save(true)}>Keep mine</Button>
        </div>
      )}
      <Loaded resource={content}>
        {(data) => (
          <textarea
            aria-label={`Content of ${file}`}
            spellCheck={false}
            wrap="off"
            value={draft ?? data.content}
            onChange={(e) => {
              setDraft(e.target.value);
              onDirty(e.target.value !== data.content);
            }}
            onKeyDown={(e) => {
              if ((e.ctrlKey || e.metaKey) && e.key === "s") {
                e.preventDefault();
                if (changed) {
                  void save(false);
                }
              }
            }}
            className="h-[60vh] w-full resize-none bg-background px-4 py-3 font-mono text-[13px] leading-relaxed"
          />
        )}
      </Loaded>
    </Card>
  );
}
