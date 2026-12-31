"use client";

import { Plus, Search } from "lucide-react";
import { useState, type FormEvent } from "react";
import { api } from "@/lib/api";
import { label, plural } from "@/lib/format";
import { useParam } from "@/lib/params";
import { resources, useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Group, Instance, InstanceKind, Root } from "@/lib/types";
import { useAction } from "../actions";
import { Loaded, Page, TextLink } from "../page";
import { Button } from "../ui/button";
import { Card } from "../ui/card";
import { Dialog } from "../ui/dialog";
import { Field, Input, NumberInput, Select, Switch } from "../ui/form";
import { collection } from "./actions";
import { InstanceTable } from "./table";

const STATES = ["RUNNING", "STARTING", "PREPARING", "PENDING", "STOPPING", "STOPPED", "CRASHED", "LOST"] as const;

export function InstanceList({ kind }: { kind: InstanceKind }) {
  const { can } = useSession();
  const instances = useResource<Instance[]>(`/${collection(kind)}`);
  const [search, setSearch] = useState("");
  const [group, setGroup] = useParam("group");
  const [state, setState] = useParam("state");
  const [root, setRoot] = useParam("root");
  const [creating, setCreating] = useState(false);
  const noun = kind === "PROXY" ? "proxy" : "server";
  const all = instances.data ?? [];
  const running = all.filter((i) => i.state === "RUNNING");
  const players = running.reduce((sum, i) => sum + (i.stats?.players ?? 0), 0);
  const names = [...new Set(all.map((i) => i.group))].sort();
  const roots = [...new Map(all.flatMap((i) => (i.rootId ? [[i.rootId, i.rootName ?? i.rootId] as const] : [])))];
  const needle = search.trim().toLowerCase();
  const shown = all.filter((i) => (!group || i.group === group) && (!state || i.state === state) && (!root || i.rootId === root)
    && (!needle || i.name.toLowerCase().includes(needle)));
  return (
    <Page
      title={kind === "PROXY" ? "Proxies" : "Servers"}
      description={instances.data && `${running.length} of ${plural(all.length, noun, kind === "PROXY" ? "proxies" : "servers")} running, ${plural(players, "player")} online`}
      actions={can("instances.write") && <Button variant="primary" onClick={() => setCreating(true)}><Plus aria-hidden />Create {noun}</Button>}
    >
      <Loaded resource={instances}>
        {() => (
          <Card>
            <div className="flex flex-wrap gap-2 p-3">
              <div className="relative w-full sm:w-64">
                <Search className="pointer-events-none absolute top-2.5 left-3 size-4 text-muted" aria-hidden />
                <Input type="search" aria-label="Search by name" placeholder="Search by name" value={search} onChange={(e) => setSearch(e.target.value)} className="pl-9" />
              </div>
              <Select aria-label="Group" value={group} onChange={(e) => setGroup(e.target.value)} className="w-40">
                <option value="">All groups</option>
                {names.map((n) => <option key={n}>{n}</option>)}
              </Select>
              <Select aria-label="State" value={state} onChange={(e) => setState(e.target.value)} className="w-40">
                <option value="">All states</option>
                {STATES.map((s) => <option key={s} value={s}>{label(s)}</option>)}
              </Select>
              <Select aria-label="Root" value={root} onChange={(e) => setRoot(e.target.value)} className="w-40">
                <option value="">All roots</option>
                {roots.map(([id, name]) => <option key={id} value={id}>{name}</option>)}
              </Select>
            </div>
            <InstanceTable
              label={kind === "PROXY" ? "Proxies" : "Servers"}
              instances={shown}
              hide={kind === "PROXY" ? ["tps"] : []}
              empty={all.length > 0 ? "Nothing matches these filters." : (
                <>There are no {kind === "PROXY" ? "proxies" : "servers"} yet. They are created by their group, so start with <TextLink href="/groups/">Groups</TextLink>.</>
              )}
            />
          </Card>
        )}
      </Loaded>
      {creating && <CreateInstance kind={kind} onClose={() => setCreating(false)} />}
    </Page>
  );
}

function CreateInstance({ kind, onClose }: { kind: InstanceKind; onClose: () => void }) {
  const { can } = useSession();
  const { run, pending } = useAction();
  const groups = useResource<Group[]>(can("groups.read") ? (kind === "PROXY" ? "/proxy-groups" : "/groups") : undefined);
  const roots = useResource<Root[]>(can("roots.read") ? "/roots" : undefined);
  const [group, setGroup] = useState("");
  const [root, setRoot] = useState("");
  const [count, setCount] = useState<number | undefined>(1);
  const [start, setStart] = useState(true);
  const noun = kind === "PROXY" ? "proxy" : "server";
  const chosen = group || groups.data?.[0]?.name || "";
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    const done = await run(async () => {
      const created = await api.post<Instance[]>(`/${collection(kind)}`, { group: chosen, root: root || undefined, count: count ?? 1, start });
      resources.invalidate([`/${collection(kind)}`]);
      return created;
    }, count === 1 ? `The ${noun} was created` : `${count} ${kind === "PROXY" ? "proxies" : "servers"} were created`);
    if (done) {
      onClose();
    }
  };
  return (
    <Dialog
      open
      onClose={onClose}
      title={`Create ${noun}`}
      description="It gets the settings of its group. Groups with automatic scaling create their instances on their own."
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="create-instance" variant="primary" pending={pending} disabled={!chosen}>Create</Button></>}
    >
      <form id="create-instance" onSubmit={submit} className="space-y-4">
        <Field label="Group">
          {(id) => (
            <Select id={id} value={chosen} onChange={(e) => setGroup(e.target.value)} required>
              {groups.data?.map((g) => <option key={g.name}>{g.name}</option>)}
            </Select>
          )}
        </Field>
        <Field label="Root" hint="Automatic placement picks the root with the most free capacity that fits the rules of the group.">
          {(id) => (
            <Select id={id} value={root} onChange={(e) => setRoot(e.target.value)}>
              <option value="">Automatic</option>
              {roots.data?.filter((r) => r.state === "ENABLED").map((r) => <option key={r.id} value={r.id}>{r.name}</option>)}
            </Select>
          )}
        </Field>
        <Field label="Number">{(id) => <NumberInput id={id} min={1} max={50} required value={count} onChange={setCount} />}</Field>
        <Switch label="Start right away" checked={start} onChange={setStart} />
      </form>
    </Dialog>
  );
}
