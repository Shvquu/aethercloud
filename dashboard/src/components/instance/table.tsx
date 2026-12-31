"use client";

import type { ReactNode } from "react";
import { megabytes, percent } from "@/lib/format";
import type { Instance } from "@/lib/types";
import { TextLink } from "../page";
import { InstanceBadge } from "../status";
import { DataTable, type Column } from "../ui/table";
import { Meter } from "../usage";
import { InstanceActions, instanceHref } from "./actions";

interface InstanceTableProps {
  label: string;
  instances: Instance[];
  empty: ReactNode;
  /** Columns to leave out because the page already says so. */
  hide?: string[];
}

export function InstanceTable({ label, instances, empty, hide = [] }: InstanceTableProps) {
  const columns: Column<Instance>[] = [
    { id: "name", header: "Name", sort: (i) => i.name, cell: (i) => <TextLink href={instanceHref(i)}>{i.name}</TextLink> },
    { id: "state", header: "State", sort: (i) => i.state, cell: (i) => <InstanceBadge state={i.state} maintenance={i.maintenance} /> },
    { id: "group", header: "Group", sort: (i) => i.group, cell: (i) => <TextLink href={`/groups/edit/?name=${encodeURIComponent(i.group)}&kind=${i.kind}`}>{i.group}</TextLink> },
    { id: "root", header: "Root", sort: (i) => i.rootName ?? "", cell: (i) => i.rootId ? <TextLink href={`/roots/view/?id=${i.rootId}`}>{i.rootName}</TextLink> : <span className="text-muted">Not placed</span> },
    { id: "version", header: "Version", sort: (i) => i.minecraftVersion, cell: (i) => <span className="text-muted">{i.minecraftVersion}</span> },
    {
      id: "players", header: "Players", align: "right", sort: (i) => i.stats?.players ?? -1,
      cell: (i) => i.stats ? <>{i.stats.players}<span className="text-muted"> / {i.stats.maxPlayers}</span></> : <span className="text-muted">–</span>,
    },
    { id: "cpu", header: "CPU", align: "right", sort: (i) => i.stats?.cpuPercent ?? -1, cell: (i) => i.stats ? percent(i.stats.cpuPercent) : <span className="text-muted">–</span> },
    {
      id: "memory", header: "Memory", sort: (i) => i.stats?.memoryMb ?? -1, className: "min-w-40",
      cell: (i) => i.stats
        ? <Meter label={`Memory of ${i.name}`} value={i.stats.memoryMb} max={i.ramLimitMb} text={`${megabytes(i.stats.memoryMb)} of ${megabytes(i.ramLimitMb)}`} />
        : <span className="text-xs text-muted">{megabytes(i.memoryMb)} reserved</span>,
    },
    { id: "tps", header: "TPS", align: "right", sort: (i) => i.stats?.tps ?? -1, cell: (i) => i.stats?.tps?.toFixed(1) ?? <span className="text-muted">–</span> },
    { id: "actions", header: "", align: "right", cell: (i) => <InstanceActions instance={i} /> },
  ];
  return <DataTable label={label} columns={columns.filter((c) => !hide.includes(c.id))} rows={instances} rowKey={(i) => i.id} empty={empty} sort={{ column: "name" }} />;
}
