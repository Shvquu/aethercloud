"use client";

import { Settings2 } from "lucide-react";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { MetricChart, MetricCharts } from "@/components/chart";
import { InstanceTable } from "@/components/instance/table";
import { Ago, Facts, Loaded, Page, TextLink } from "@/components/page";
import { RootActions, RootForm } from "@/components/roots";
import { NodeBadge, RootStateBadge } from "@/components/status";
import { Button } from "@/components/ui/button";
import { Panel } from "@/components/ui/card";
import { Tabs } from "@/components/ui/tabs";
import { Meter, Stat } from "@/components/usage";
import { path } from "@/lib/api";
import { duration, megabytes, percent, plural, rate } from "@/lib/format";
import { useParam } from "@/lib/params";
import { useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Instance, Root } from "@/lib/types";

export default function RootPage() {
  const { can } = useSession();
  const router = useRouter();
  const [id] = useParam("id");
  const [tab, setTab] = useParam("tab", "overview");
  const [editing, setEditing] = useState(false);
  const base = path("roots", id);
  const resource = useResource<Root>(id ? base : undefined);
  const root = resource.data;
  return (
    <Page
      parent={{ href: "/roots/", label: "Roots" }}
      name={root?.name ?? "Root"}
      title={root ? <>{root.name}<NodeBadge status={root.status} /><RootStateBadge state={root.state} /></> : <>&nbsp;</>}
      description={root?.description}
      actions={root && can("roots.write") && (
        <>
          <Button onClick={() => setEditing(true)}><Settings2 aria-hidden />Settings</Button>
          <RootActions root={root} onDeleted={() => router.push("/roots/")} />
        </>
      )}
    >
      {root && editing && <RootForm root={root} onClose={() => setEditing(false)} />}
      <Loaded resource={resource} height="h-96">
        {(data) => (
          <Tabs
            label={data.name}
            value={tab}
            onChange={setTab}
            tabs={[
              { id: "overview", label: "Overview", content: <Overview root={data} /> },
              ...(can("instances.read") ? [{ id: "instances", label: "Instances", content: <Instances base={base} name={data.name} /> }] : []),
              ...(can("monitoring.read") ? [{ id: "metrics", label: "Metrics", content: <Metrics base={base} /> }] : []),
            ]}
          />
        )}
      </Loaded>
    </Page>
  );
}

function Overview({ root }: { root: Root }) {
  const { usage, allocation, hardware } = root;
  return (
    <div className="space-y-4">
      <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <Stat label="Instances" value={allocation.servers + allocation.proxies} detail={`${plural(allocation.servers, "server")}, ${plural(allocation.proxies, "proxy", "proxies")}`} />
        <Stat label="CPU" value={usage ? percent(usage.cpuPercent) : "–"} detail={usage && `Load ${usage.loadAverage.toFixed(2)}`}>{usage && <Meter label="CPU" value={usage.cpuPercent} max={100} />}</Stat>
        <Stat label="Memory" value={usage ? megabytes(usage.memoryUsedMb) : "–"}>{usage && <Meter label="Memory" value={usage.memoryUsedMb} max={usage.memoryTotalMb} text={`of ${megabytes(usage.memoryTotalMb)}`} />}</Stat>
        <Stat label="Disk" value={usage ? megabytes(usage.diskUsedMb) : "–"}>{usage && <Meter label="Disk" value={usage.diskUsedMb} max={usage.diskTotalMb} text={`of ${megabytes(usage.diskTotalMb)}`} />}</Stat>
      </div>
      <div className="grid gap-4 xl:grid-cols-3">
        <Panel title="Machine">
          <Facts items={[
            ["Host name", root.hostname],
            ["System", hardware && `${hardware.os}, ${hardware.arch}`],
            ["Processor", hardware && `${hardware.cpuModel}, ${plural(hardware.cpuCores, "core")}`],
            ["Java", hardware?.javaVersion],
            ["Uptime", usage && duration(usage.uptimeSeconds)],
            ["Network", usage && `${rate(usage.rxBytesPerSecond)} in, ${rate(usage.txBytesPerSecond)} out`],
          ]} />
        </Panel>
        <Panel title="Capacity" description="What the scheduler plans with.">
          <div className="space-y-4 text-[13px]">
            <div><div className="mb-1.5 text-muted">Memory assigned</div><Meter label="Memory assigned" warn={0.9} critical={1.01} value={allocation.allocatedMemoryMb} max={allocation.allocatableMemoryMb} text={`${megabytes(allocation.allocatedMemoryMb)} of ${megabytes(allocation.allocatableMemoryMb)}`} /></div>
            <div><div className="mb-1.5 text-muted">CPU assigned</div><Meter label="CPU assigned" warn={0.9} critical={1.01} value={allocation.allocatedCpu} max={allocation.allocatableCpu} text={`${allocation.allocatedCpu} of ${allocation.allocatableCpu} cores`} /></div>
            <Facts items={[["Ports", `${root.limits.portStart} to ${root.limits.portEnd}`], ["Priority", root.priority]]} />
          </div>
        </Panel>
        <Panel title="Location">
          <Facts items={[
            ["Region", root.region],
            ["Public address", root.publicAddress],
            ["Private address", root.privateAddress],
            ["Private network", root.network],
            ["Tags", root.tags.join(", ")],
            ["Root groups", root.groups.join(", ")],
            ["Node", <TextLink key="node" href={`/nodes/view/?id=${root.nodeId}`}>Agent details</TextLink>],
            ["Last contact", <Ago key="ago" at={root.lastHeartbeat} />],
          ]} />
        </Panel>
      </div>
    </div>
  );
}

function Instances({ base, name }: { base: string; name: string }) {
  const instances = useResource<Instance[]>(`${base}/instances`);
  return (
    <Panel title="Instances" flush>
      <Loaded resource={instances}>{(data) => <InstanceTable label="Instances" instances={data} hide={["root"]} empty={`Nothing runs on ${name}.`} />}</Loaded>
    </Panel>
  );
}

function Metrics({ base }: { base: string }) {
  return (
    <MetricCharts path={`${base}/statistics`}>
      {(metrics, dimmed) => (
        <>
          <MetricChart title="CPU" metrics={metrics} dimmed={dimmed} series={[{ metric: "cpu", label: "CPU" }]} format={percent} />
          <MetricChart title="Memory in use" metrics={metrics} dimmed={dimmed} series={[{ metric: "memory_mb", label: "Memory" }]} format={megabytes} binary />
          <MetricChart title="Network" metrics={metrics} dimmed={dimmed} series={[{ metric: "rx", label: "Received" }, { metric: "tx", label: "Sent" }]} format={rate} binary />
          <MetricChart title="Disk in use" metrics={metrics} dimmed={dimmed} series={[{ metric: "disk_mb", label: "Disk" }]} format={megabytes} binary />
        </>
      )}
    </MetricCharts>
  );
}
