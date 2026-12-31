"use client";

import { Copy, EllipsisVertical, KeyRound, Pause, Play, Trash2, UserMinus, Wrench } from "lucide-react";
import { useState, type FormEvent } from "react";
import { api, path } from "@/lib/api";
import { plural } from "@/lib/format";
import { resources, useResource } from "@/lib/resources";
import type { Enrollment, Root, RootLimits } from "@/lib/types";
import { useAction, useConfirm } from "./actions";
import { Ago } from "./page";
import { Button } from "./ui/button";
import { Dialog } from "./ui/dialog";
import { Field, Input, ListInput, NumberInput } from "./ui/form";
import { Menu, MenuItem, MenuSeparator } from "./ui/menu";
import { toast } from "./ui/toast";

const refresh = () => resources.invalidate(["/roots", "/nodes", "/system/statistics"]);

export function CopyField({ label, value }: { label: string; value: string }) {
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(value);
      toast.success("Copied");
    } catch {
      toast.error("The browser does not allow copying here. Select the text instead.");
    }
  };
  return (
    <div className="flex items-start gap-2 rounded-md border border-line bg-console p-3">
      <code aria-label={label} className="min-w-0 flex-1 font-mono text-xs leading-relaxed break-all text-[#d5d8e4] select-all">{value}</code>
      <Button size="icon" variant="ghost" aria-label={`Copy ${label.toLowerCase()}`} onClick={() => void copy()}><Copy /></Button>
    </div>
  );
}

export function EnrollmentDialog({ enrollment, name, onClose }: { enrollment: Enrollment; name: string; onClose: () => void }) {
  return (
    <Dialog
      open
      onClose={onClose}
      wide
      title={`Connect ${name}`}
      description="Install the AETHER node agent on the machine, then run this command there. The token works once and is not shown again."
      footer={<Button variant="primary" onClick={onClose}>Done</Button>}
    >
      <CopyField label="Command" value={enrollment.command} />
      <p className="mt-3 text-[13px] text-muted">The token expires <Ago at={enrollment.expiresAt} />. The root appears as online as soon as the agent is connected.</p>
    </Dialog>
  );
}

interface RootFormProps {
  root?: Root;
  onClose: () => void;
  onRegistered?: (enrollment: Enrollment, name: string) => void;
}

const text = (value: FormDataEntryValue | null) => String(value ?? "").trim();
const optional = (value: FormDataEntryValue | null) => (text(value) === "" ? undefined : Number(value));

/** Registers a root, or changes the settings of an existing one. */
export function RootForm({ root, onClose, onRegistered }: RootFormProps) {
  const { run, pending } = useAction();
  const [tags, setTags] = useState(root?.tags ?? []);
  const [groups, setGroups] = useState(root?.groups ?? []);
  const [limits, setLimits] = useState<Partial<RootLimits>>(root?.limits ?? {});
  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const name = text(form.get("name"));
    const request = {
      name, tags, groups,
      description: text(form.get("description")),
      publicAddress: text(form.get("publicAddress")),
      privateAddress: text(form.get("privateAddress")),
      network: text(form.get("network")),
      region: text(form.get("region")),
      latitude: optional(form.get("latitude")),
      longitude: optional(form.get("longitude")),
      priority: optional(form.get("priority")),
      limits: root ? limits : undefined,
    };
    await run(async () => {
      if (root) {
        await api.patch(path("roots", root.id), request);
        toast.success(`${name} was changed`);
        onClose();
      } else {
        onRegistered?.(await api.post<Enrollment>("/roots", request), name);
      }
      refresh();
    });
  };
  return (
    <Dialog
      open
      onClose={onClose}
      wide
      title={root ? `Settings of ${root.name}` : "Add a root"}
      description={root ? undefined : "A root is a machine that runs servers and proxies. Only the name is required."}
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="root" variant="primary" pending={pending}>{root ? "Save" : "Add root"}</Button></>}
    >
      <form id="root" onSubmit={submit} className="grid gap-4 sm:grid-cols-2">
        <Field label="Name">{(id) => <Input id={id} name="name" required maxLength={64} pattern="[A-Za-z0-9_\-]+" title="Letters, digits, - and _" defaultValue={root?.name} />}</Field>
        <Field label="Region" hint="Groups can be bound to regions, for example eu-central.">{(id) => <Input id={id} name="region" defaultValue={root?.region} />}</Field>
        <Field label="Description" className="sm:col-span-2">{(id) => <Input id={id} name="description" defaultValue={root?.description} />}</Field>
        <Field label="Public address" hint="Players reach the proxies of this root here.">{(id) => <Input id={id} name="publicAddress" placeholder="203.0.113.10" defaultValue={root?.publicAddress} />}</Field>
        <Field label="Private address" hint="Proxies on other roots reach the servers of this root here.">{(id) => <Input id={id} name="privateAddress" placeholder="10.0.0.10" defaultValue={root?.privateAddress} />}</Field>
        <Field label="Private network" hint="Roots with the same name reach each other at their private address.">{(id) => <Input id={id} name="network" defaultValue={root?.network} />}</Field>
        <Field label="Priority" hint="Roots with a higher number are used first.">{(id) => <Input id={id} name="priority" type="number" defaultValue={root?.priority ?? 0} />}</Field>
        <Field label="Tags" hint="Separated by commas. Groups can require them.">{(id) => <ListInput id={id} value={tags} onChange={setTags} />}</Field>
        <Field label="Root groups" hint="Separated by commas.">{(id) => <ListInput id={id} value={groups} onChange={setGroups} />}</Field>
        <Field label="Latitude" hint="For choosing proxies by distance.">{(id) => <Input id={id} name="latitude" type="number" step="any" min={-90} max={90} defaultValue={root?.latitude} />}</Field>
        <Field label="Longitude">{(id) => <Input id={id} name="longitude" type="number" step="any" min={-180} max={180} defaultValue={root?.longitude} />}</Field>
        {root && (
          <fieldset className="grid gap-4 border-t border-line pt-4 sm:col-span-2 sm:grid-cols-3">
            <legend className="sr-only">Limits</legend>
            <Limit label="Memory kept free (MB)" field="reservedMemoryMb" limits={limits} onChange={setLimits} />
            <Limit label="Memory overcommit" field="memoryOvercommit" step="any" limits={limits} onChange={setLimits} />
            <Limit label="CPU overcommit" field="cpuOvercommit" step="any" limits={limits} onChange={setLimits} />
            <Limit label="Most instances" field="maxInstances" limits={limits} onChange={setLimits} />
            <Limit label="First port" field="portStart" limits={limits} onChange={setLimits} />
            <Limit label="Last port" field="portEnd" limits={limits} onChange={setLimits} />
          </fieldset>
        )}
      </form>
    </Dialog>
  );
}

function Limit({ label, field, step, limits, onChange }: { label: string; field: keyof RootLimits; step?: string; limits: Partial<RootLimits>; onChange: (l: Partial<RootLimits>) => void }) {
  return (
    <Field label={label}>{(id) => <NumberInput id={id} min={0} step={step} value={limits[field]} onChange={(value) => onChange({ ...limits, [field]: value })} />}</Field>
  );
}

export function RootActions({ root, onDeleted }: { root: Root; onDeleted?: () => void }) {
  const { run } = useAction();
  const [dialog, confirm] = useConfirm();
  const [enrollment, setEnrollment] = useState<Enrollment>();
  const base = path("roots", root.id);
  const change = (work: () => Promise<unknown>, message: string) => run(async () => {
    await work();
    refresh();
  }, message);
  const count = root.allocation.servers + root.allocation.proxies;
  const askDrain = () => confirm({
    title: `Drain ${root.name}?`,
    text: `No new instances are placed here, and its ${plural(count, "instance")} move to other roots. Players are moved along. Persistent instances stay, because their files are here.`,
    action: "Drain",
    confirm: () => change(() => api.post(`${base}/drain`), `${root.name} is being drained`),
  });
  const askDisable = () => confirm({
    title: `Disable ${root.name}?`,
    text: "The controller no longer places or manages instances here, and no alerts are raised for it.",
    action: "Disable",
    confirm: () => change(() => api.post(`${base}/disable`), `${root.name} is disabled`),
  });
  const askDelete = () => confirm({
    title: `Remove ${root.name}?`,
    text: count > 0
      ? `Its ${plural(count, "instance")} are removed from the cloud as well, including persistent ones. Files on the machine stay there. This cannot be undone.`
      : "The machine loses its access to the cloud. Files on it stay there. This cannot be undone.",
    action: "Remove",
    confirm: async () => {
      const done = await change(() => api.delete(base, { force: count > 0 }), `${root.name} was removed`);
      if (done) {
        onDeleted?.();
      }
      return done;
    },
  });
  return (
    <>
      {dialog}
      {enrollment && <EnrollmentDialog enrollment={enrollment} name={root.name} onClose={() => setEnrollment(undefined)} />}
      <Menu trigger={<Button variant="ghost" size="icon" aria-label={`Actions for ${root.name}`}><EllipsisVertical /></Button>}>
        {root.state !== "ENABLED" && <MenuItem onSelect={() => void change(() => api.post(`${base}/enable`), `${root.name} is enabled`)}><Play aria-hidden />Enable</MenuItem>}
        {root.state !== "MAINTENANCE" && <MenuItem onSelect={() => void change(() => api.post(`${base}/maintenance`), `${root.name} is in maintenance`)}><Wrench aria-hidden />Start maintenance</MenuItem>}
        {root.state !== "DRAINING" && <MenuItem onSelect={askDrain}><UserMinus aria-hidden />Drain</MenuItem>}
        {root.state !== "DISABLED" && <MenuItem onSelect={askDisable}><Pause aria-hidden />Disable</MenuItem>}
        <MenuSeparator />
        <MenuItem onSelect={() => void run(async () => setEnrollment(await api.post<Enrollment>(`${base}/enrollment`)))}><KeyRound aria-hidden />New enrollment token</MenuItem>
        <MenuItem danger onSelect={askDelete}><Trash2 aria-hidden />Remove</MenuItem>
      </Menu>
    </>
  );
}

export const useRoots = (allowed: boolean) => useResource<Root[]>(allowed ? "/roots" : undefined);
