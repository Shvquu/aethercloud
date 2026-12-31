"use client";

import { Plus } from "lucide-react";
import Link from "next/link";
import { Ago, Loaded, Page, TextLink } from "@/components/page";
import { NodeBadge } from "@/components/status";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { DataTable } from "@/components/ui/table";
import { useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Node, SystemVersion } from "@/lib/types";

export default function NodesPage() {
  const { can } = useSession();
  const nodes = useResource<Node[]>("/nodes");
  const version = useResource<SystemVersion>("/system/version");
  return (
    <Page
      title="Nodes"
      description="The AETHER agents on your roots. They start and watch the servers and proxies there."
      actions={can("roots.write") && <Button asChild variant="primary"><Link href="/roots/?add=1"><Plus aria-hidden />Register node</Link></Button>}
    >
      <Loaded resource={nodes}>
        {(data) => (
          <Card className="overflow-hidden [&>div]:border-t-0">
            <DataTable
              label="Nodes"
              rows={data}
              rowKey={(n) => n.id}
              sort={{ column: "name" }}
              empty="No node is registered."
              columns={[
                { id: "name", header: "Name", sort: (n) => n.name, cell: (n) => <TextLink href={`/nodes/view/?id=${n.id}`}>{n.name}</TextLink> },
                { id: "status", header: "Status", sort: (n) => n.status, cell: (n) => <NodeBadge status={n.status} /> },
                { id: "address", header: "Connected from", cell: (n) => n.remoteAddress ?? <span className="text-muted">–</span> },
                {
                  id: "version", header: "Agent version", sort: (n) => n.agentVersion ?? "",
                  cell: (n) => <>{n.agentVersion ?? <span className="text-muted">–</span>}{n.agentVersion && version.data && n.agentVersion !== version.data.version && <span className="text-xs text-warn"> differs from the controller</span>}</>,
                },
                { id: "instances", header: "Instances", align: "right", sort: (n) => n.instances, cell: (n) => n.instances },
                { id: "since", header: "Connected", sort: (n) => n.connectedSince ?? "", cell: (n) => <span className="text-muted">{n.connectedSince ? <Ago at={n.connectedSince} /> : "Not connected"}</span> },
                { id: "heartbeat", header: "Last contact", sort: (n) => n.lastHeartbeat ?? "", cell: (n) => <span className="text-muted"><Ago at={n.lastHeartbeat} /></span> },
              ]}
            />
          </Card>
        )}
      </Loaded>
    </Page>
  );
}
