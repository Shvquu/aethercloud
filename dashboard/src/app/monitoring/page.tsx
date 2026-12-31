"use client";

import { CircleCheck } from "lucide-react";
import { MetricChart, MetricCharts } from "@/components/chart";
import { CrashList } from "@/components/crashes";
import { Ago, Loaded, Page, TextLink } from "@/components/page";
import { SeverityBadge } from "@/components/status";
import { Panel } from "@/components/ui/card";
import { DataTable } from "@/components/ui/table";
import { Tabs } from "@/components/ui/tabs";
import { megabytes, number, percent, rate } from "@/lib/format";
import { useParam } from "@/lib/params";
import { useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Alert, CrashReport, Finding, Instance } from "@/lib/types";

export default function MonitoringPage() {
  const { can } = useSession();
  const [tab, setTab] = useParam("tab", "metrics");
  return (
    <Page title="Monitoring">
      <Tabs
        label="Monitoring"
        value={tab}
        onChange={setTab}
        tabs={[
          { id: "metrics", label: "Metrics", content: <Metrics /> },
          { id: "alerts", label: "Alerts", content: <Alerts /> },
          { id: "crashes", label: "Crashes", content: <Crashes /> },
          ...(can("system.read") ? [{ id: "diagnostics", label: "Diagnostics", content: <Diagnostics /> }] : []),
        ]}
      />
    </Page>
  );
}

function Metrics() {
  return (
    <MetricCharts path="/monitoring/metrics">
      {(metrics, dimmed) => (
        <>
          <MetricChart title="Players" metrics={metrics} dimmed={dimmed} series={[{ metric: "players", label: "Players" }]} format={(v) => number(Math.round(v * 10) / 10)} />
          <MetricChart title="CPU" metrics={metrics} dimmed={dimmed} series={[{ metric: "cpu", label: "CPU" }]} format={percent} />
          <MetricChart title="Memory in use" metrics={metrics} dimmed={dimmed} series={[{ metric: "memory_mb", label: "Memory" }]} format={megabytes} binary />
          <MetricChart title="Network" metrics={metrics} dimmed={dimmed} series={[{ metric: "rx", label: "Received" }, { metric: "tx", label: "Sent" }]} format={rate} binary />
        </>
      )}
    </MetricCharts>
  );
}

function Subject({ alert }: { alert: Alert }) {
  const { can } = useSession();
  const instances = useResource<Instance[]>(alert.subjectType === "instance" && can("instances.read") ? "/proxies" : undefined);
  if (alert.subjectType === "root") {
    return <TextLink href={`/roots/view/?id=${alert.subjectId}`}>{alert.subjectName}</TextLink>;
  }
  if (alert.subjectType === "instance") {
    const kind = instances.data?.some((i) => i.id === alert.subjectId) ? "proxies" : "servers";
    return <TextLink href={`/${kind}/view/?id=${alert.subjectId}`}>{alert.subjectName}</TextLink>;
  }
  return alert.subjectName;
}

function Alerts() {
  const alerts = useResource<Alert[]>("/monitoring/alerts?open=false&limit=200");
  return (
    <Panel title="Alerts" description="Raised and closed by the controller on its own." flush>
      <Loaded resource={alerts}>
        {(data) => (
          <DataTable
            label="Alerts"
            rows={data}
            rowKey={(a) => a.id}
            empty="No alert was raised yet."
            columns={[
              { id: "severity", header: "Severity", cell: (a) => <SeverityBadge severity={a.severity} /> },
              { id: "subject", header: "Affects", cell: (a) => <Subject alert={a} /> },
              { id: "message", header: "Message", className: "min-w-64", cell: (a) => a.message },
              { id: "opened", header: "Raised", cell: (a) => <span className="whitespace-nowrap text-muted"><Ago at={a.openedAt} /></span> },
              { id: "resolved", header: "Closed", cell: (a) => <span className="whitespace-nowrap">{a.resolvedAt ? <span className="text-muted"><Ago at={a.resolvedAt} /></span> : <span className="font-medium">Still open</span>}</span> },
            ]}
          />
        )}
      </Loaded>
    </Panel>
  );
}

function Crashes() {
  const crashes = useResource<CrashReport[]>("/monitoring/crashes?limit=100");
  return (
    <Panel title="Crashes" flush>
      <Loaded resource={crashes}>{(data) => <CrashList crashes={data} showInstance />}</Loaded>
    </Panel>
  );
}

function Diagnostics() {
  const findings = useResource<Finding[]>("/system/diagnostics");
  return (
    <Panel title="Diagnostics" description="Checks of the configuration and the state of the network." flush>
      <Loaded resource={findings}>
        {(data) => data.length === 0 ? (
          <p className="flex items-center gap-2 border-t border-line px-5 py-6 text-[13px] text-muted"><CircleCheck className="size-4 text-good" aria-hidden />No problems were found.</p>
        ) : (
          <ul className="divide-y divide-line border-t border-line">
            {data.map((finding, i) => (
              <li key={i} className="flex flex-wrap gap-x-4 gap-y-1 px-5 py-3 text-[13px]">
                <span className="w-24"><SeverityBadge severity={finding.severity} /></span>
                <div className="min-w-0 flex-1 basis-64"><strong className="font-medium">{finding.subject}</strong>: {finding.message}<p className="text-muted">{finding.remedy}</p></div>
              </li>
            ))}
          </ul>
        )}
      </Loaded>
    </Panel>
  );
}
