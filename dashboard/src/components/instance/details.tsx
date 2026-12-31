"use client";

import { useRouter } from "next/navigation";
import { useState, type FormEvent } from "react";
import { api, path } from "@/lib/api";
import { duration, label, megabytes, percent, plural } from "@/lib/format";
import { useParam } from "@/lib/params";
import { useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { CrashReport, Instance, InstanceKind, Player } from "@/lib/types";
import { useAction } from "../actions";
import { MetricChart, MetricCharts } from "../chart";
import { CrashList } from "../crashes";
import { Ago, Facts, Loaded, Page, TextLink } from "../page";
import { PlayerTable } from "../players";
import { InstanceBadge } from "../status";
import { Button } from "../ui/button";
import { Panel } from "../ui/card";
import { Dialog } from "../ui/dialog";
import { Field, NumberInput } from "../ui/form";
import { Tabs } from "../ui/tabs";
import { Backups } from "../backups";
import { Meter, Stat } from "../usage";
import { collection, InstanceActions } from "./actions";
import { Console } from "./console";
import { Files } from "./files";

export function InstanceDetails({ kind }: { kind: InstanceKind }) {
  const [id] = useParam("id");
  const router = useRouter();
  const base = path(collection(kind), id);
  const resource = useResource<Instance>(id ? base : undefined);
  const instance = resource.data;
  const list = { href: `/${collection(kind)}/`, label: kind === "PROXY" ? "Proxies" : "Servers" };
  return (
    <Page
      parent={list}
      name={instance?.name ?? list.label}
      title={instance ? <>{instance.name}<InstanceBadge state={instance.state} maintenance={instance.maintenance} /></> : <>&nbsp;</>}
      description={instance && `${label(instance.software)} ${instance.minecraftVersion} in ${instance.group}`}
      actions={instance && <InstanceActions instance={instance} full onDeleted={() => router.push(list.href)} />}
    >
      <Loaded resource={resource} height="h-96">{(data) => <Details instance={data} base={base} />}</Loaded>
    </Page>
  );
}

function Details({ instance, base }: { instance: Instance; base: string }) {
  const { can } = useSession();
  const [tab, setTab] = useParam("tab", "overview");
  const tabs = [
    { id: "overview", label: "Overview", content: <Overview instance={instance} base={base} /> },
    ...(can("instances.console") ? [{ id: "console", label: "Console", content: <Console instance={instance} /> }] : []),
    ...(can("instances.files") && instance.rootId ? [{ id: "files", label: "Files", content: <Files instance={instance} /> }] : []),
    ...(can("players.read") ? [{ id: "players", label: "Players", content: <Players base={base} name={instance.name} /> }] : []),
    ...(can("monitoring.read") ? [{ id: "metrics", label: "Metrics", content: <Metrics base={base} instance={instance} /> }] : []),
    ...(instance.persistent ? [{ id: "backups", label: "Backups", content: <InstanceBackups instance={instance} base={base} /> }] : []),
    { id: "crashes", label: "Crashes", content: <Crashes base={base} /> },
  ];
  return <Tabs label={instance.name} tabs={tabs} value={tabs.some((t) => t.id === tab) ? tab : "overview"} onChange={setTab} />;
}

function Overview({ instance, base }: { instance: Instance; base: string }) {
  const { can } = useSession();
  const [resizing, setResizing] = useState(false);
  const stats = instance.stats;
  return (
    <div className="space-y-4">
      {instance.lastError && (
        <p role="alert" className="rounded-md bg-bad-soft px-4 py-3 text-[13px] text-bad">{instance.lastError}</p>
      )}
      <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <Stat label="Players" value={stats ? stats.players : "–"} detail={stats && `of ${stats.maxPlayers} places`} />
        <Stat label="CPU" value={stats ? percent(stats.cpuPercent) : "–"} detail={`Limit ${plural(instance.cpuLimit, "core")}`} />
        <Stat label="Memory" value={stats ? megabytes(stats.memoryMb) : "–"}>
          {stats && <Meter label="Memory" value={stats.memoryMb} max={instance.ramLimitMb} text={`of ${megabytes(instance.ramLimitMb)}`} />}
        </Stat>
        {instance.kind === "SERVER"
          ? <Stat label="Ticks per second" value={stats?.tps?.toFixed(1) ?? "–"} detail={stats?.mspt !== undefined && `${stats.mspt.toFixed(1)} ms per tick`} />
          : <Stat label="Uptime" value={stats ? duration(stats.uptimeSeconds) : "–"} />}
      </div>
      <div className="grid gap-4 xl:grid-cols-2">
        <Panel title="Placement">
          <Facts items={[
            ["Root", instance.rootId ? <TextLink key="root" href={`/roots/view/?id=${instance.rootId}`}>{instance.rootName}</TextLink> : "Not placed yet"],
            ["Address", instance.address && `${instance.address}:${instance.port}`],
            ["Group", <TextLink key="group" href={`/groups/edit/?name=${encodeURIComponent(instance.group)}&kind=${instance.kind}`}>{instance.group}</TextLink>],
            ["Storage", instance.persistent ? "Persistent, files stay after a stop" : "Reset from its templates before each start"],
            ["Identifier", <code key="id" className="font-mono text-xs">{instance.id}</code>],
          ]} />
        </Panel>
        <Panel title="Lifecycle and limits" actions={can("instances.write") && <Button size="sm" onClick={() => setResizing(true)}>Change limits</Button>}>
          <Facts items={[
            ["Wanted state", label(instance.desiredState)],
            ["Created", <Ago key="created" at={instance.createdAt} />],
            ["Started", instance.startedAt && <Ago key="started" at={instance.startedAt} />],
            ["Stopped", instance.stoppedAt && <Ago key="stopped" at={instance.stoppedAt} />],
            ["Heap size", megabytes(instance.memoryMb)],
            ["Memory limit", megabytes(instance.ramLimitMb)],
            ["Crashes in a row", instance.crashes],
          ]} />
        </Panel>
      </div>
      {resizing && <Limits instance={instance} base={base} onClose={() => setResizing(false)} />}
    </div>
  );
}

function Limits({ instance, base, onClose }: { instance: Instance; base: string; onClose: () => void }) {
  const { run, pending } = useAction();
  const { refresh } = useResource<Instance>(base);
  const [memory, setMemory] = useState<number | undefined>(instance.memoryMb);
  const [ram, setRam] = useState<number | undefined>(instance.ramLimitMb);
  const [cpu, setCpu] = useState<number | undefined>(instance.cpuLimit);
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (await run(() => api.patch(base, { memoryMb: memory, ramLimitMb: ram, cpuLimit: cpu }), "The limits were changed. They apply from the next start.")) {
      void refresh();
      onClose();
    }
  };
  return (
    <Dialog
      open
      onClose={onClose}
      title={`Limits of ${instance.name}`}
      description="They apply to this instance only, from its next start. Change the group to affect all of its instances."
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="limits" variant="primary" pending={pending}>Save</Button></>}
    >
      <form id="limits" onSubmit={submit} className="space-y-4">
        <Field label="Heap size in MB">{(id) => <NumberInput id={id} min={128} required value={memory} onChange={setMemory} />}</Field>
        <Field label="Memory limit in MB" hint="Heap plus the memory Java needs besides it.">{(id) => <NumberInput id={id} min={memory ?? 128} required value={ram} onChange={setRam} />}</Field>
        <Field label="CPU cores" hint="How many cores the process may use.">{(id) => <NumberInput id={id} min={0.1} step="any" required value={cpu} onChange={setCpu} />}</Field>
      </form>
    </Dialog>
  );
}

function Players({ base, name }: { base: string; name: string }) {
  const players = useResource<Player[]>(`${base}/players`);
  return (
    <Panel title="Players" flush>
      <Loaded resource={players}>{(data) => <PlayerTable players={data} empty={`Nobody is on ${name}.`} />}</Loaded>
    </Panel>
  );
}

function Metrics({ base, instance }: { base: string; instance: Instance }) {
  return (
    <MetricCharts path={`${base}/statistics`}>
      {(metrics, dimmed) => (
        <>
          <MetricChart title="Players" metrics={metrics} dimmed={dimmed} series={[{ metric: "players", label: "Players" }]} format={(v) => String(Math.round(v * 10) / 10)} />
          <MetricChart title="CPU" metrics={metrics} dimmed={dimmed} series={[{ metric: "cpu", label: "CPU" }]} format={percent} />
          <MetricChart
            title="Memory"
            metrics={metrics}
            dimmed={dimmed}
            series={[{ metric: "memory_mb", label: "Process" }, { metric: "heap_mb", label: "Java heap" }]}
            format={megabytes} binary
          />
          {instance.kind === "SERVER" && <MetricChart title="Ticks per second" metrics={metrics} dimmed={dimmed} max={20} series={[{ metric: "tps", label: "TPS" }]} format={(v) => v.toFixed(v % 1 ? 1 : 0)} />}
        </>
      )}
    </MetricCharts>
  );
}

function InstanceBackups({ instance, base }: { instance: Instance; base: string }) {
  return <Backups path={`${base}/backups`} instance={instance} />;
}

function Crashes({ base }: { base: string }) {
  const crashes = useResource<CrashReport[]>(`${base}/crashes`);
  return (
    <Panel title="Crashes" description="The last lines before each crash are kept with it." flush>
      <Loaded resource={crashes}>{(data) => <CrashList crashes={data} />}</Loaded>
    </Panel>
  );
}
