"use client";

import { Plus } from "lucide-react";
import { useState } from "react";
import { Ago, Loaded, Page, TextLink } from "@/components/page";
import { EnrollmentDialog, RootActions, RootForm } from "@/components/roots";
import { NodeBadge, RootStateBadge } from "@/components/status";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { DataTable, type Column } from "@/components/ui/table";
import { Meter } from "@/components/usage";
import { megabytes, percent } from "@/lib/format";
import { useParam } from "@/lib/params";
import { useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Enrollment, Root } from "@/lib/types";

export default function RootsPage() {
  const { can } = useSession();
  const roots = useResource<Root[]>("/roots");
  const [add, setAdd] = useParam("add");
  const [enrollment, setEnrollment] = useState<{ enrollment: Enrollment; name: string }>();
  const online = roots.data?.filter((r) => r.status === "ONLINE").length ?? 0;
  const columns: Column<Root>[] = [
    {
      id: "name", header: "Name", sort: (r) => r.name,
      cell: (r) => <><TextLink href={`/roots/view/?id=${r.id}`}>{r.name}</TextLink>{r.description && <span className="block text-xs text-muted">{r.description}</span>}</>,
    },
    { id: "status", header: "Status", sort: (r) => r.status, cell: (r) => <span className="inline-flex gap-1.5"><NodeBadge status={r.status} /><RootStateBadge state={r.state} /></span> },
    { id: "region", header: "Region", sort: (r) => r.region ?? "", cell: (r) => r.region ?? <span className="text-muted">–</span> },
    { id: "tags", header: "Tags", cell: (r) => <span className="inline-flex flex-wrap gap-1">{r.tags.map((t) => <Badge key={t}>{t}</Badge>)}</span> },
    { id: "servers", header: "Servers", align: "right", sort: (r) => r.allocation.servers, cell: (r) => r.allocation.servers },
    { id: "proxies", header: "Proxies", align: "right", sort: (r) => r.allocation.proxies, cell: (r) => r.allocation.proxies },
    { id: "cpu", header: "CPU", className: "min-w-28", sort: (r) => r.usage?.cpuPercent ?? -1, cell: (r) => r.usage ? <Meter label={`CPU of ${r.name}`} value={r.usage.cpuPercent} max={100} text={percent(r.usage.cpuPercent)} /> : "–" },
    {
      id: "memory", header: "Memory assigned", className: "min-w-44", sort: (r) => r.allocation.allocatedMemoryMb,
      cell: (r) => <Meter label={`Memory assigned on ${r.name}`} warn={0.9} critical={1.01} value={r.allocation.allocatedMemoryMb} max={r.allocation.allocatableMemoryMb} text={`${megabytes(r.allocation.allocatedMemoryMb)} of ${megabytes(r.allocation.allocatableMemoryMb)}`} />,
    },
    { id: "heartbeat", header: "Last contact", sort: (r) => r.lastHeartbeat ?? "", cell: (r) => <span className="text-muted"><Ago at={r.lastHeartbeat} /></span> },
    ...(can("roots.write") ? [{ id: "actions", header: "", align: "right" as const, cell: (r: Root) => <RootActions root={r} /> }] : []),
  ];
  return (
    <Page
      title="Roots"
      description={roots.data ? `${online} of ${roots.data.length} online` : undefined}
      actions={can("roots.write") && <Button variant="primary" onClick={() => setAdd("1")}><Plus aria-hidden />Add root</Button>}
    >
      {add && can("roots.write") && (
        <RootForm onClose={() => setAdd("")} onRegistered={(e, name) => {
          setAdd("");
          setEnrollment({ enrollment: e, name });
        }} />
      )}
      {enrollment && <EnrollmentDialog {...enrollment} onClose={() => setEnrollment(undefined)} />}
      <Loaded resource={roots}>
        {(data) => (
          <Card className="overflow-hidden [&>div]:border-t-0">
            <DataTable label="Roots" columns={columns} rows={data} rowKey={(r) => r.id} sort={{ column: "name" }} empty="No root is registered. Add the machine that should run your servers." />
          </Card>
        )}
      </Loaded>
    </Page>
  );
}
