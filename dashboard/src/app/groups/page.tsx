"use client";

import { EllipsisVertical, Pencil, Plus, Scaling, Trash2, Wrench } from "lucide-react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState, type FormEvent, type ReactNode } from "react";
import { useAction, useConfirm } from "@/components/actions";
import { Loaded, Page, TextLink } from "@/components/page";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Panel } from "@/components/ui/card";
import { Dialog } from "@/components/ui/dialog";
import { Field, NumberInput, Switch } from "@/components/ui/form";
import { Menu, MenuItem, MenuSeparator } from "@/components/ui/menu";
import { DataTable, type Column } from "@/components/ui/table";
import { api, path } from "@/lib/api";
import { label, megabytes, plural } from "@/lib/format";
import { resources, useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Group, Instance, InstanceKind } from "@/lib/types";

const collections: Record<InstanceKind, string> = { SERVER: "groups", PROXY: "proxy-groups" };

export default function GroupsPage() {
  return (
    <Page title="Groups" description="A group describes one kind of server or proxy. The cloud keeps the right number of them running.">
      <GroupTable kind="SERVER" title="Server groups" empty="There is no server group yet. Create one for your lobby to begin with." />
      <GroupTable kind="PROXY" title="Proxy groups" empty="There is no proxy group yet. Players join the network through proxies, so you need at least one." />
    </Page>
  );
}

const editHref = (kind: InstanceKind, name: string) => `/groups/edit/?name=${encodeURIComponent(name)}&kind=${kind}`;

function GroupTable({ kind, title, empty }: { kind: InstanceKind; title: string; empty: ReactNode }) {
  const { can } = useSession();
  const groups = useResource<Group[]>(`/${collections[kind]}`);
  const instances = useResource<Instance[]>(can("instances.read") ? (kind === "PROXY" ? "/proxies" : "/servers") : undefined);
  const of = (g: Group) => instances.data?.filter((i) => i.group === g.name) ?? [];
  const running = (g: Group) => of(g).filter((i) => i.state === "RUNNING");
  const players = (g: Group) => running(g).reduce((sum, i) => sum + (i.stats?.players ?? 0), 0);
  const columns: Column<Group>[] = [
    {
      id: "name", header: "Name", sort: (g) => g.name,
      cell: (g) => <><TextLink href={editHref(kind, g.name)}>{g.name}</TextLink>{g.description && <span className="block text-xs text-muted">{g.description}</span>}</>,
    },
    { id: "software", header: "Software", sort: (g) => g.type + g.minecraftVersion, cell: (g) => `${label(g.type)} ${g.minecraftVersion}` },
    {
      id: "running", header: "Running", align: "right", sort: (g) => running(g).length,
      cell: (g) => <Link className="hover:text-primary-ink" href={`/${kind === "PROXY" ? "proxies" : "servers"}/?group=${encodeURIComponent(g.name)}`}>{running(g).length} of {of(g).length}</Link>,
    },
    { id: "players", header: "Players", align: "right", sort: players, cell: players },
    { id: "size", header: "Size", cell: (g) => <span className="text-muted">{g.scaling.manualCount !== undefined ? `Fixed at ${g.scaling.manualCount}` : g.scaling.enabled ? `${g.minServers} to ${g.maxServers}, automatic` : plural(g.minServers, "instance")}</span> },
    { id: "memory", header: "Memory each", align: "right", sort: (g) => g.memory.max, cell: (g) => megabytes(g.memory.max) },
    {
      id: "flags", header: "", cell: (g) => (
        <span className="inline-flex gap-1.5">
          {g.maintenance && <Badge tone="warn" icon={<Wrench aria-hidden />}>Maintenance</Badge>}
          {g.persistent && <Badge>Persistent</Badge>}
          {g.routing.initial && <Badge tone="busy">Players join here</Badge>}
        </span>
      ),
    },
    ...(can("groups.write") ? [{ id: "actions", header: "", align: "right" as const, cell: (g: Group) => <GroupActions kind={kind} group={g} count={of(g).length} /> }] : []),
  ];
  return (
    <Panel title={title} flush actions={can("groups.write") && <Button asChild size="sm" variant="primary"><Link href={`/groups/edit/?kind=${kind}`}><Plus aria-hidden />Create {kind === "PROXY" ? "proxy" : "server"} group</Link></Button>}>
      <Loaded resource={groups} height="h-40">
        {(data) => <DataTable label={title} columns={columns} rows={data} rowKey={(g) => g.name} empty={empty} sort={{ column: "name" }} />}
      </Loaded>
    </Panel>
  );
}

function GroupActions({ kind, group, count }: { kind: InstanceKind; group: Group; count: number }) {
  const { run } = useAction();
  const router = useRouter();
  const [dialog, confirm] = useConfirm();
  const [scaling, setScaling] = useState(false);
  const base = path(collections[kind], group.name);
  const change = (work: () => Promise<unknown>, message: string) => run(async () => {
    await work();
    resources.invalidate([`/${collections[kind]}`]);
  }, message);
  return (
    <>
      {dialog}
      {scaling && <ScaleDialog kind={kind} group={group} onClose={() => setScaling(false)} />}
      <Menu trigger={<Button variant="ghost" size="icon" aria-label={`Actions for ${group.name}`}><EllipsisVertical /></Button>}>
        <MenuItem onSelect={() => router.push(editHref(kind, group.name))}><Pencil aria-hidden />Edit</MenuItem>
        <MenuItem onSelect={() => setScaling(true)}><Scaling aria-hidden />Scale</MenuItem>
        <MenuItem onSelect={() => void change(() => api.post(`${base}/maintenance`, { enabled: !group.maintenance }), group.maintenance ? `${group.name} accepts players again` : `${group.name} is in maintenance`)}>
          <Wrench aria-hidden />{group.maintenance ? "End maintenance" : "Start maintenance"}
        </MenuItem>
        <MenuSeparator />
        <MenuItem danger onSelect={() => confirm({
          title: `Delete ${group.name}?`,
          text: count > 0 ? `Its ${plural(count, "instance")} are stopped and deleted with their files. This cannot be undone.` : "The settings of the group are lost. This cannot be undone.",
          action: "Delete",
          confirm: () => change(() => api.delete(base, { force: count > 0 }), `${group.name} was deleted`),
        })}><Trash2 aria-hidden />Delete</MenuItem>
      </Menu>
    </>
  );
}

function ScaleDialog({ kind, group, onClose }: { kind: InstanceKind; group: Group; onClose: () => void }) {
  const { run, pending } = useAction();
  const [fixed, setFixed] = useState(group.scaling.manualCount !== undefined);
  const [count, setCount] = useState<number | undefined>(group.scaling.manualCount ?? group.minServers);
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    const done = await run(async () => {
      await api.post(`${path(collections[kind], group.name)}/scale`, { count: fixed ? count : undefined });
      resources.invalidate([`/${collections[kind]}`]);
    }, fixed ? `${group.name} is scaled to ${count}` : `${group.name} scales by its settings again`);
    if (done) {
      onClose();
    }
  };
  return (
    <Dialog
      open
      onClose={onClose}
      title={`Scale ${group.name}`}
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="scale" variant="primary" pending={pending}>Apply</Button></>}
    >
      <form id="scale" onSubmit={submit} className="space-y-4">
        <Switch label="Fixed number of instances" hint={group.scaling.enabled ? "Automatic scaling pauses while this is on." : `Otherwise the group runs ${plural(group.minServers, "instance")}.`} checked={fixed} onChange={setFixed} />
        {fixed && <Field label="Instances" hint={`The group allows up to ${group.maxServers}.`}>{(id) => <NumberInput id={id} min={0} max={group.maxServers} required value={count} onChange={setCount} />}</Field>}
      </form>
    </Dialog>
  );
}
