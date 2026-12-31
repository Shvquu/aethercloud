import { CircleAlert, CircleCheck, CircleDashed, CirclePause, CircleX, Info, LoaderCircle, TriangleAlert, Wrench } from "lucide-react";
import type { ReactNode } from "react";
import { label } from "@/lib/format";
import type { Backup, InstanceState, NodeStatus, RootState, Severity } from "@/lib/types";
import { Badge, type Tone } from "./ui/badge";

const icon = {
  good: <CircleCheck aria-hidden />,
  warn: <TriangleAlert aria-hidden />,
  bad: <CircleX aria-hidden />,
  busy: <LoaderCircle className="animate-spin" aria-hidden />,
  idle: <CircleDashed aria-hidden />,
};

const INSTANCE: Record<InstanceState, [Tone, ReactNode]> = {
  PENDING: ["neutral", icon.idle],
  PREPARING: ["busy", icon.busy],
  STARTING: ["busy", icon.busy],
  RUNNING: ["good", icon.good],
  STOPPING: ["busy", icon.busy],
  STOPPED: ["neutral", icon.idle],
  CRASHED: ["bad", icon.bad],
  LOST: ["bad", <CircleAlert key="lost" aria-hidden />],
};

export function InstanceBadge({ state, maintenance }: { state: InstanceState; maintenance?: boolean }) {
  const [tone, symbol] = INSTANCE[state];
  return (
    <span className="inline-flex gap-1.5">
      <Badge tone={tone} icon={symbol}>{label(state)}</Badge>
      {maintenance && <Badge tone="warn" icon={<Wrench aria-hidden />}>Maintenance</Badge>}
    </span>
  );
}

const BACKUP: Record<Backup["state"], [Tone, ReactNode]> = {
  RUNNING: ["busy", icon.busy],
  READY: ["good", icon.good],
  FAILED: ["bad", icon.bad],
  RESTORING: ["busy", icon.busy],
};

export function BackupBadge({ state }: { state: Backup["state"] }) {
  const [tone, symbol] = BACKUP[state];
  return <Badge tone={tone} icon={symbol}>{label(state)}</Badge>;
}

const NODE: Record<NodeStatus, [Tone, ReactNode]> = {
  AWAITING_ENROLLMENT: ["neutral", icon.idle],
  ONLINE: ["good", icon.good],
  DEGRADED: ["warn", icon.warn],
  UNREACHABLE: ["bad", icon.bad],
};

export function NodeBadge({ status }: { status: NodeStatus }) {
  const [tone, symbol] = NODE[status];
  return <Badge tone={tone} icon={symbol}>{label(status)}</Badge>;
}

export function RootStateBadge({ state }: { state: RootState }) {
  if (state === "ENABLED") {
    return null;
  }
  return <Badge tone={state === "DISABLED" ? "neutral" : "warn"} icon={state === "DISABLED" ? <CirclePause aria-hidden /> : <Wrench aria-hidden />}>{label(state)}</Badge>;
}

const SEVERITY: Record<Severity, [Tone, ReactNode]> = {
  INFO: ["neutral", <Info key="info" aria-hidden />],
  WARNING: ["warn", icon.warn],
  CRITICAL: ["bad", icon.bad],
};

export function SeverityBadge({ severity }: { severity: Severity }) {
  const [tone, symbol] = SEVERITY[severity];
  return <Badge tone={tone} icon={symbol}>{label(severity)}</Badge>;
}
