"use client";

import { Archive, EllipsisVertical, History, Trash2, TriangleAlert } from "lucide-react";
import { useState, type FormEvent } from "react";
import { api, path } from "@/lib/api";
import { bytes, dateTime, label, plural } from "@/lib/format";
import { resources, useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Backup, Instance } from "@/lib/types";
import { useAction, useConfirm } from "./actions";
import { collection, instanceHref } from "./instance/actions";
import { Ago, Loaded, TextLink } from "./page";
import { BackupBadge } from "./status";
import { Button } from "./ui/button";
import { Panel } from "./ui/card";
import { Dialog } from "./ui/dialog";
import { Field, Input, Select, Switch } from "./ui/form";
import { Menu, MenuItem } from "./ui/menu";
import { DataTable, type Column } from "./ui/table";

const REASONS: Record<Backup["reason"], string> = { MANUAL: "By hand", SCHEDULED: "Schedule", BEFORE_RESTORE: "Before a restore" };

const refresh = () => resources.invalidate(["/backups", "/servers", "/proxies"]);

/** Backups of one instance, or of all when none is given. */
export function Backups({ path: source, instance }: { path: string; instance?: Instance }) {
  const { can } = useSession();
  const backups = useResource<Backup[]>(source);
  const [creating, setCreating] = useState(false);
  const [restoring, setRestoring] = useState<Backup>();
  const [dialog, confirm] = useConfirm();
  const { run } = useAction();
  const editable = can("instances.backups");

  const remove = (backup: Backup) => confirm({
    title: "Delete this backup?",
    text: `The copy of ${backup.instanceName} from ${dateTime(backup.createdAt)} is deleted. This cannot be undone.`,
    action: "Delete",
    confirm: () => run(() => api.delete(path("backups", backup.id)).then(refresh), "The backup was deleted"),
  });

  const columns: Column<Backup>[] = [
    ...(instance ? [] : [{
      id: "server", header: "Server", sort: (b: Backup) => b.instanceName,
      cell: (b: Backup) => <TextLink href={instanceHref({ kind: b.kind, id: b.instanceId })}>{b.instanceName}</TextLink>,
    }]),
    { id: "created", header: "Created", sort: (b) => Date.parse(b.createdAt), cell: (b) => <span className="whitespace-nowrap">{dateTime(b.createdAt)}</span> },
    { id: "state", header: "State", sort: (b) => b.state, cell: (b) => <BackupBadge state={b.state} /> },
    { id: "reason", header: "Made", sort: (b) => b.reason, cell: (b) => REASONS[b.reason] },
    { id: "version", header: "Version", cell: (b) => b.version ?? "–" },
    { id: "size", header: "Size", align: "right", sort: (b) => b.sizeBytes, cell: (b) => (b.sizeBytes ? bytes(b.sizeBytes) : "–") },
    { id: "root", header: "Root", sort: (b) => b.rootName, cell: (b) => b.rootName },
    { id: "notes", header: "Notes", className: "min-w-56", cell: (b) => <Notes backup={b} /> },
    ...(editable ? [{
      id: "actions", header: "", align: "right" as const,
      cell: (b: Backup) => (
        <Menu trigger={<Button variant="ghost" size="icon" disabled={b.state === "RUNNING" || b.state === "RESTORING"} aria-label={`Actions for the backup of ${b.instanceName} from ${dateTime(b.createdAt)}`}><EllipsisVertical /></Button>}>
          {b.state === "READY" && <MenuItem onSelect={() => setRestoring(b)}><History aria-hidden />Restore</MenuItem>}
          <MenuItem danger onSelect={() => remove(b)}><Trash2 aria-hidden />Delete</MenuItem>
        </Menu>
      ),
    }] : []),
  ];

  return (
    <Panel
      title="Backups"
      description={instance && "Copies of all files of this instance. Its group says how often they are made."}
      actions={instance && editable && <Button size="sm" onClick={() => setCreating(true)}><Archive aria-hidden />Back up now</Button>}
      flush
    >
      {dialog}
      <Loaded resource={backups}>
        {(data) => (
          <DataTable
            label="Backups" columns={columns} rows={data} rowKey={(b) => b.id} sort={{ column: "created", descending: true }}
            empty={instance ? "There is no backup yet." : "There is no backup yet. Persistent servers have a tab for them, and their groups a schedule."}
          />
        )}
      </Loaded>
      {creating && instance && <Create instance={instance} onClose={() => setCreating(false)} />}
      {restoring && <Restore backup={restoring} onClose={() => setRestoring(undefined)} />}
    </Panel>
  );
}

function Notes({ backup }: { backup: Backup }) {
  return (
    <div className="space-y-1">
      {backup.note && <p>{backup.note}</p>}
      {backup.error && <p className="text-bad">{backup.error}</p>}
      {backup.warnings.map((warning) => (
        <p key={warning} className="flex gap-1.5 text-warn"><TriangleAlert className="mt-0.5 size-3.5 shrink-0" aria-hidden />{warning}</p>
      ))}
      {backup.restoredAt && <p className="text-muted">Restored <Ago at={backup.restoredAt} /></p>}
    </div>
  );
}

function Create({ instance, onClose }: { instance: Instance; onClose: () => void }) {
  const { run, pending } = useAction();
  const [note, setNote] = useState("");
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (await run(() => api.post(path(collection(instance.kind), instance.id, "backups"), { note: note || undefined }).then(refresh), `${instance.name} is being backed up`)) {
      onClose();
    }
  };
  return (
    <Dialog
      open onClose={onClose} title={`Back up ${instance.name}?`}
      description="Players can stay. The server saves its worlds first, which can make it stutter for a moment."
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="backup" variant="primary" pending={pending}>Back up</Button></>}
    >
      <form id="backup" onSubmit={submit}>
        <Field label="Note" hint="For example: before the update of a plugin.">{(id) => <Input id={id} maxLength={200} value={note} onChange={(e) => setNote(e.target.value)} />}</Field>
      </form>
    </Dialog>
  );
}

function Restore({ backup, onClose }: { backup: Backup; onClose: () => void }) {
  const { run, pending } = useAction();
  const instances = useResource<Instance[]>(`/${collection(backup.kind)}`);
  const [chosen, setChosen] = useState(backup.instanceId);
  const [keepCurrent, setKeepCurrent] = useState(true);
  const targets = instances.data?.filter((i) => i.persistent) ?? [];
  const target = targets.find((i) => i.id === chosen);
  const stopped = target?.desiredState === "STOPPED" && ["STOPPED", "CRASHED"].includes(target.state);
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (await run(() => api.post(path("backups", backup.id, "restore"), { target: chosen, keepCurrent }).then(refresh), `The files of ${target?.name} are being replaced`)) {
      onClose();
    }
  };
  return (
    <Dialog
      open onClose={onClose} title={`Restore the backup from ${dateTime(backup.createdAt)}?`}
      description={`All files of the server are replaced with ${plural(backup.files, "file")} from the backup of ${backup.instanceName}.`}
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="restore" variant="danger" pending={pending} disabled={!stopped}>Restore</Button></>}
    >
      <form id="restore" onSubmit={submit} className="space-y-4">
        <Loaded resource={instances} height="h-16">
          {() => (
            <Field
              label="Restore to"
              error={!target ? `${backup.instanceName} was deleted. Choose another persistent server, or create one.` : stopped ? undefined : `${target.name} is ${label(target.state).toLowerCase()}. Stop it first.`}
              hint="A server on the same root."
            >
              {(id) => (
                <Select id={id} value={target ? chosen : ""} onChange={(e) => setChosen(e.target.value)}>
                  {!target && <option value="">Choose a server</option>}
                  {targets.map((i) => <option key={i.id} value={i.id}>{i.name}{i.rootName ? ` on ${i.rootName}` : ""}</option>)}
                </Select>
              )}
            </Field>
          )}
        </Loaded>
        <Switch label="Back up the current files first" hint="So that this step can be undone." checked={keepCurrent} onChange={setKeepCurrent} />
      </form>
    </Dialog>
  );
}
