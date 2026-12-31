"use client";

import { CircleCheck } from "lucide-react";
import Link from "next/link";
import { MetricChart, MetricCharts } from "@/components/chart";
import { Ago, Loaded, Page, TextLink } from "@/components/page";
import { NodeBadge, RootStateBadge, SeverityBadge } from "@/components/status";
import { Button } from "@/components/ui/button";
import { Card, Panel } from "@/components/ui/card";
import { DataTable } from "@/components/ui/table";
import { Meter, Stat } from "@/components/usage";
import { megabytes, number, percent, rate } from "@/lib/format";
import { useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Alert, Root, SystemStatistics } from "@/lib/types";

export default function OverviewPage() {
  const { can } = useSession();
  const statistics = useResource<SystemStatistics>(can("monitoring.read") ? "/system/statistics" : undefined);
  if (!can("monitoring.read")) {
    return <Page title="Overview"><p className="text-sm text-muted">Your role does not include monitoring. Pick a page from the navigation.</p></Page>;
  }
  return (
    <Page title="Overview" description="Everything that runs in the network, on all roots.">
      <Loaded resource={statistics} height="h-28">
        {(s) => s.roots === 0 ? <Welcome /> : (
          <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
            <Stat label="Players online" value={number(s.players)} detail={`${rate(s.rxBytesPerSecond)} in, ${rate(s.txBytesPerSecond)} out`} />
            <Stat label="Servers running" value={number(s.serversRunning)} detail={`${number(s.servers)} in total, ${number(s.proxiesRunning)} of ${number(s.proxies)} proxies running`} />
            <Stat label="CPU" value={percent(s.cpuPercent)} detail={`${number(s.cpuCores)} cores on ${s.rootsOnline} of ${s.roots} roots`}>
              <Meter label="CPU" value={s.cpuPercent} max={100} />
            </Stat>
            <Stat label="Memory" value={megabytes(s.memoryUsedMb)} detail={`${megabytes(s.memoryAllocatedMb)} of ${megabytes(s.memoryAllocatableMb)} assigned to instances`}>
              <Meter label="Memory" value={s.memoryUsedMb} max={s.memoryTotalMb} text={`of ${megabytes(s.memoryTotalMb)}`} />
            </Stat>
          </div>
        )}
      </Loaded>
      <div className="grid gap-4 xl:grid-cols-[2fr_1fr]">
        {can("roots.read") && <Roots />}
        <Alerts />
      </div>
      <MetricCharts path="/monitoring/metrics">
        {(metrics, dimmed) => (
          <>
            <MetricChart title="Players" metrics={metrics} dimmed={dimmed} series={[{ metric: "players", label: "Players" }]} format={(v) => number(Math.round(v * 10) / 10)} />
            <MetricChart title="CPU" metrics={metrics} dimmed={dimmed} series={[{ metric: "cpu", label: "CPU" }]} format={percent} />
          </>
        )}
      </MetricCharts>
    </Page>
  );
}

function Welcome() {
  const { can } = useSession();
  return (
    <Card className="px-6 py-8">
      <h2 className="text-base font-semibold">Add your first root</h2>
      <p className="mt-1 max-w-prose text-sm text-muted">
        A root is a machine that runs Minecraft servers and proxies. Register it here, then run the command you get on that machine. After that, create a server group and a proxy group.
      </p>
      {can("roots.write") && <Button asChild variant="primary" className="mt-4"><Link href="/roots/?add=1">Add a root</Link></Button>}
    </Card>
  );
}

function Roots() {
  const roots = useResource<Root[]>("/roots");
  return (
    <Panel title="Roots" flush actions={<Button asChild size="sm" variant="ghost"><Link href="/roots/">All roots</Link></Button>}>
      <Loaded resource={roots} height="h-40">
        {(data) => (
          <DataTable
            label="Roots"
            rows={data}
            rowKey={(r) => r.id}
            empty="No root is registered."
            columns={[
              { id: "name", header: "Name", cell: (r) => <TextLink href={`/roots/view/?id=${r.id}`}>{r.name}</TextLink> },
              { id: "status", header: "Status", cell: (r) => <span className="inline-flex gap-1.5"><NodeBadge status={r.status} /><RootStateBadge state={r.state} /></span> },
              { id: "instances", header: "Instances", align: "right", cell: (r) => r.allocation.servers + r.allocation.proxies },
              { id: "cpu", header: "CPU", className: "min-w-28", cell: (r) => r.usage ? <Meter label={`CPU of ${r.name}`} value={r.usage.cpuPercent} max={100} text={percent(r.usage.cpuPercent)} /> : "–" },
              { id: "memory", header: "Memory", className: "min-w-32", cell: (r) => r.usage ? <Meter label={`Memory of ${r.name}`} value={r.usage.memoryUsedMb} max={r.usage.memoryTotalMb} text={megabytes(r.usage.memoryUsedMb)} /> : "–" },
            ]}
          />
        )}
      </Loaded>
    </Panel>
  );
}

function Alerts() {
  const alerts = useResource<Alert[]>("/monitoring/alerts");
  return (
    <Panel title="Open alerts" flush>
      <Loaded resource={alerts} height="h-40">
        {(data) => data.length === 0 ? (
          <p className="flex items-center gap-2 border-t border-line px-5 py-6 text-[13px] text-muted"><CircleCheck className="size-4 text-good" aria-hidden />Nothing needs attention.</p>
        ) : (
          <ul className="divide-y divide-line border-t border-line">
            {data.slice(0, 5).map((alert) => (
              <li key={alert.id} className="px-5 py-3 text-[13px]">
                <div className="flex items-center gap-2"><SeverityBadge severity={alert.severity} /><span className="truncate font-medium">{alert.subjectName}</span>
                  <span className="ml-auto text-xs whitespace-nowrap text-muted"><Ago at={alert.openedAt} /></span></div>
                <p className="mt-1 text-muted">{alert.message}</p>
              </li>
            ))}
            {data.length > 5 && <li className="px-5 py-2.5 text-[13px]"><TextLink href="/monitoring/?tab=alerts">All {data.length} alerts</TextLink></li>}
          </ul>
        )}
      </Loaded>
    </Panel>
  );
}
