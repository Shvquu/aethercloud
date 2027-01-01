"use client";

import { Plus, Trash2 } from "lucide-react";
import type { ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Panel } from "@/components/ui/card";
import { Field, Input, NumberInput, Textarea } from "@/components/ui/form";
import type { InstanceKind, Motd, ProxyLook, TablistPage } from "@/lib/types";

const FORMAT = "Colors and styles are written as MiniMessage, such as <green>text</green> or <gradient:aqua:blue>text</gradient>.";

interface EntriesProps<T> {
  /** What one entry is called, such as "Text". */
  name: string;
  add: string;
  empty: string;
  entries: T[];
  blank: T;
  onChange: (entries: T[]) => void;
  children: (entry: T, change: (change: Partial<T>) => void, label: (text: string) => string) => ReactNode;
}

/** A list of entries that can grow and shrink. */
function Entries<T>({ name, add, empty, entries, blank, onChange, children }: EntriesProps<T>) {
  return (
    <div className="space-y-4">
      {entries.length === 0 && <p className="text-[13px] text-muted">{empty}</p>}
      {entries.map((entry, index) => (
        <div key={index} className="flex items-start gap-3 rounded-md border border-line p-3">
          <div className="grid flex-1 gap-4 sm:grid-cols-2">
            {children(entry, (change) => onChange(entries.map((e, i) => (i === index ? { ...e, ...change } : e))), (text) => (entries.length > 1 ? `${text} (${index + 1})` : text))}
          </div>
          <Button size="icon" variant="ghost" aria-label={`Remove ${name} ${index + 1}`} onClick={() => onChange(entries.filter((_, i) => i !== index))}><Trash2 aria-hidden /></Button>
        </div>
      ))}
      <Button size="sm" onClick={() => onChange([...entries, blank])}><Plus aria-hidden />{add}</Button>
    </div>
  );
}

function MotdEntries({ entries, onChange, empty, add }: { entries: Motd[]; onChange: (entries: Motd[]) => void; empty: string; add: string }) {
  return (
    <Entries name={add.replace("Add ", "")} add={add} empty={empty} entries={entries} blank={{ firstLine: "", secondLine: "", hover: [] }} onChange={onChange}>
      {(motd, change, label) => (
        <>
          <Field label={label("First line")}>{(id) => <Input id={id} value={motd.firstLine} onChange={(e) => change({ firstLine: e.target.value })} />}</Field>
          <Field label={label("Second line")}>{(id) => <Input id={id} value={motd.secondLine} onChange={(e) => change({ secondLine: e.target.value })} />}</Field>
          <Field label={label("In place of the player count")} hint="Empty to show the number of players.">{(id) => <Input id={id} value={motd.version ?? ""} onChange={(e) => change({ version: e.target.value || undefined })} />}</Field>
          <Field label={label("Lines under the mouse")} hint="Shown when the mouse is over the player count.">
            {(id) => <Textarea id={id} value={motd.hover.join("\n")} onChange={(e) => change({ hover: e.target.value ? e.target.value.split("\n") : [] })} />}
          </Field>
        </>
      )}
    </Entries>
  );
}

/** Server list and tab list of a proxy group. */
export function ProxyLookEditor({ value, onChange }: { value: ProxyLook; onChange: (value: ProxyLook) => void }) {
  const pages = value.tablist.pages;
  const setTablist = (change: Partial<ProxyLook["tablist"]>) => onChange({ ...value, tablist: { ...value.tablist, ...change } });
  return (
    <>
      <Panel title="Server list" description={`What players see before they join. With several texts, one is chosen each time. ${FORMAT} <online>, <max> and <proxy> are replaced.`}>
        <MotdEntries entries={value.motd} onChange={(motd) => onChange({ ...value, motd })} add="Add text" empty="Without a text, the property motd or a template decides." />
      </Panel>
      <Panel title="Server list during maintenance" description="Takes the place of the texts above while this proxy group is in maintenance.">
        <MotdEntries entries={value.maintenanceMotd} onChange={(maintenanceMotd) => onChange({ ...value, maintenanceMotd })} add="Add maintenance text" empty="Without a text, players see a short standard text." />
      </Panel>
      <Panel title="Tab list" description={`Texts above and below the list of players. ${FORMAT} <player>, <server>, <group>, <proxy>, <online>, <max> and <ping> are replaced.`}>
        <div className="space-y-4">
          <Entries<TablistPage> name="page" add="Add page" empty="Without a page, the tab list is left to the servers." entries={pages} blank={{ header: "", footer: "" }} onChange={(next) => setTablist({ pages: next })}>
            {(page, change, label) => (
              <>
                <Field label={label("Header")}>{(id) => <Textarea id={id} value={page.header} onChange={(e) => change({ header: e.target.value })} />}</Field>
                <Field label={label("Footer")}>{(id) => <Textarea id={id} value={page.footer} onChange={(e) => change({ footer: e.target.value })} />}</Field>
              </>
            )}
          </Entries>
          {pages.length > 0 && (
            <Field label="Renew every (s)" hint="With several pages, the next one is shown then." className="max-w-60">
              {(id) => <NumberInput id={id} min={1} max={3600} required value={value.tablist.intervalSeconds} onChange={(intervalSeconds) => setTablist({ intervalSeconds })} />}
            </Field>
          )}
        </div>
      </Panel>
    </>
  );
}

const PROXY_MESSAGES: Record<string, [label: string, hint: string]> = {
  maintenance: ["Network in maintenance", "For players who join or are disconnected then."],
  "server-maintenance": ["Server group in maintenance", "<server> is the server or group."],
  moved: ["Moved to a fallback server", "After a stop or crash. <server> is the new one, <from> the previous one."],
  kicked: ["Kicked to a fallback server", "<server> is the previous one, <target> the new one, <reason> the text of the kick."],
  "no-server": ["No server available", ""],
  unavailable: ["Server cannot be reached", "<server> is the server or group."],
  "already-there": ["Already in the lobby", "For /hub."],
  restart: ["Proxy restarts", "For players who cannot be handed over to another proxy."],
  "server-started": ["Server started", "For players with the permission aether.notify."],
  "server-stopped": ["Server stopped", "For players with the permission aether.notify."],
};
const SERVER_MESSAGES: typeof PROXY_MESSAGES = {
  maintenance: ["This group in maintenance", "Also for players who have to leave then. <server> is the server."],
  moved: PROXY_MESSAGES.moved!,
  kicked: PROXY_MESSAGES.kicked!,
};

export function Messages({ kind, value, onChange }: { kind: InstanceKind; value: Record<string, string>; onChange: (value: Record<string, string>) => void }) {
  const change = (key: string, text: string) => {
    onChange(Object.fromEntries([...Object.entries(value).filter(([k]) => k !== key), ...(text ? [[key, text]] : [])]));
  };
  return (
    <Panel title="Messages" description={`Empty ones use ${kind === "PROXY" ? "the standard text" : "the text of the proxy group"}. ${FORMAT}`}>
      <div className="grid gap-4 sm:grid-cols-2">
        {Object.entries(kind === "PROXY" ? PROXY_MESSAGES : SERVER_MESSAGES).map(([key, [label, hint]]) => (
          <Field key={key} label={label} hint={hint}>{(id) => <Input id={id} value={value[key] ?? ""} onChange={(e) => change(key, e.target.value)} />}</Field>
        ))}
      </div>
    </Panel>
  );
}
