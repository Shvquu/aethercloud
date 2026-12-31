"use client";

import { RotateCw } from "lucide-react";
import { useAction, useConfirm } from "@/components/actions";
import { Ago, Facts, Loaded, Page, TextLink } from "@/components/page";
import { InstanceBadge, NodeBadge } from "@/components/status";
import { Button } from "@/components/ui/button";
import { Panel } from "@/components/ui/card";
import { DataTable } from "@/components/ui/table";
import { api, path } from "@/lib/api";
import { useParam } from "@/lib/params";
import { useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { LogLines, ManagedProcess, Node } from "@/lib/types";

export default function NodePage() {
  const { can } = useSession();
  const { run } = useAction();
  const [dialog, confirm] = useConfirm();
  const [id] = useParam("id");
  const base = path("nodes", id);
  const resource = useResource<Node>(id ? base : undefined);
  const node = resource.data;
  const online = node?.status === "ONLINE" || node?.status === "DEGRADED";
  const restart = () => confirm({
    title: `Restart the agent on ${node!.name}?`,
    text: "Servers and proxies keep running. The agent takes over them again when it is back, usually within seconds.",
    action: "Restart agent",
    confirm: () => run(() => api.post(`${base}/restart`), "The agent is restarting"),
  });
  return (
    <Page
      parent={{ href: "/nodes/", label: "Nodes" }}
      name={node?.name ?? "Node"}
      title={node ? <>{node.name}<NodeBadge status={node.status} /></> : <>&nbsp;</>}
      actions={online && can("roots.write") && <Button onClick={restart}><RotateCw aria-hidden />Restart agent</Button>}
    >
      {dialog}
      <Loaded resource={resource}>
        {(data) => (
          <Panel title="Agent">
            <Facts items={[
              ["Root", <TextLink key="root" href={`/roots/view/?id=${data.rootId}`}>{data.name}</TextLink>],
              ["Version", data.agentVersion],
              ["Protocol", data.protocolVersion || undefined],
              ["Connected from", data.remoteAddress],
              ["Connected", data.connectedSince && <Ago key="c" at={data.connectedSince} />],
              ["Last contact", <Ago key="h" at={data.lastHeartbeat} />],
              ["Enrolled", data.enrolledAt && <Ago key="e" at={data.enrolledAt} />],
            ]} />
          </Panel>
        )}
      </Loaded>
      {online && <Processes base={base} />}
      {online && can("roots.write") && <Logs base={base} />}
    </Page>
  );
}

function Processes({ base }: { base: string }) {
  const processes = useResource<ManagedProcess[]>(`${base}/processes`);
  return (
    <Panel title="Processes" description="What the agent sees on the machine right now." flush>
      <Loaded resource={processes} height="h-32">
        {(data) => (
          <DataTable
            label="Processes"
            rows={data}
            rowKey={(p) => p.instanceId}
            sort={{ column: "name" }}
            empty="The agent does not run anything."
            columns={[
              { id: "name", header: "Instance", sort: (p) => p.name, cell: (p) => <span className="font-medium">{p.name}</span> },
              { id: "state", header: "State", cell: (p) => <InstanceBadge state={p.state} /> },
              { id: "pid", header: "Process", align: "right", cell: (p) => (p.pid > 0 ? p.pid : "–") },
              { id: "plugin", header: "AETHER plugin", cell: (p) => (p.linked ? "Connected" : <span className="text-muted">Not connected</span>) },
              { id: "started", header: "Started", cell: (p) => <span className="text-muted">{p.startedAt ? <Ago at={p.startedAt} /> : "–"}</span> },
            ]}
          />
        )}
      </Loaded>
    </Panel>
  );
}

function Logs({ base }: { base: string }) {
  const logs = useResource<LogLines>(`${base}/logs?lines=500`, { every: 5_000 });
  return (
    <Panel title="Agent log">
      <Loaded resource={logs}>
        {(data) => (
          <pre tabIndex={0} aria-label="Agent log" className="flex max-h-[50vh] flex-col-reverse overflow-auto rounded-md bg-console px-4 py-3 font-mono text-xs leading-relaxed text-[#d5d8e4]">
            <code>{data.lines.join("\n")}</code>
          </pre>
        )}
      </Loaded>
    </Panel>
  );
}
