import { ArrowRight, CircleCheck, CircleDashed, CirclePause, CircleX, Clock, LoaderCircle, TriangleAlert } from "lucide-react";
import type { ReactNode } from "react";
import { label } from "@/lib/format";
import type { CloudflareAccount, DnsChange, DnsPolicyView, DnsRecord, DnsState } from "@/lib/types";
import { Badge, type Tone } from "../ui/badge";
import { Select } from "../ui/form";

export const MODULE = "/modules/cloudflare/api";

const STATES: Record<DnsState, [Tone, string, ReactNode]> = {
  UNKNOWN: ["neutral", "Not checked yet", <CircleDashed key="i" aria-hidden />],
  SYNCED: ["good", "In sync", <CircleCheck key="i" aria-hidden />],
  PENDING: ["warn", "Held back", <Clock key="i" aria-hidden />],
  CONFLICT: ["bad", "Conflict", <TriangleAlert key="i" aria-hidden />],
  HOLDING: ["warn", "Nothing healthy", <TriangleAlert key="i" aria-hidden />],
  ERROR: ["bad", "Failed", <CircleX key="i" aria-hidden />],
  PAUSED: ["neutral", "Paused", <CirclePause key="i" aria-hidden />],
  REMOVING: ["busy", "Removing", <LoaderCircle key="i" className="animate-spin" aria-hidden />],
};

export function StateBadge({ state }: { state: DnsState }) {
  const [tone, text, icon] = STATES[state];
  return <Badge tone={tone} icon={icon}>{text}</Badge>;
}

type Health = NonNullable<DnsPolicyView["status"]["health"]>;

const HEALTH: Record<Health["result"], [Tone, string, ReactNode]> = {
  OK: ["good", "Answers match", <CircleCheck key="i" aria-hidden />],
  PROPAGATING: ["busy", "Spreading", <Clock key="i" aria-hidden />],
  MISMATCH: ["bad", "Answers differ", <CircleX key="i" aria-hidden />],
  UNKNOWN: ["neutral", "Not reachable", <CircleDashed key="i" aria-hidden />],
};

export function HealthBadge({ health }: { health?: Health }) {
  if (!health) {
    return <span className="text-muted">–</span>;
  }
  const [tone, text, icon] = HEALTH[health.result];
  return <Badge tone={tone} icon={icon}>{text}</Badge>;
}

const options = (record: DnsRecord) => [record.proxied && "proxied", record.ttl > 1 && `TTL ${record.ttl}`].filter(Boolean).join(", ");

export function RecordText({ record }: { record: DnsRecord }) {
  return (
    <span className="font-mono text-xs wrap-anywhere">
      {record.content}
      {options(record) && <span className="text-muted"> ({options(record)})</span>}
    </span>
  );
}

const ACTIONS: Record<DnsChange["action"], Tone> = { CREATE: "good", UPDATE: "busy", DELETE: "bad", ADOPT: "warn", RELEASE: "neutral" };

export const ActionBadge = ({ action }: { action: DnsChange["action"] }) => <Badge tone={ACTIONS[action]}>{{ CREATE: "Create", UPDATE: "Change", DELETE: "Delete", ADOPT: "Take over", RELEASE: "Release" }[action]}</Badge>;

/** Changes that are about to happen, for a decision. */
export function Changes({ changes }: { changes: DnsChange[] }) {
  return (
    <ul className="divide-y divide-line rounded-md border border-line" aria-label="Changes">
      {changes.map((change, i) => {
        const record = (change.after ?? change.before)!;
        return (
          <li key={i} className="flex flex-wrap items-center gap-x-3 gap-y-1 px-3 py-2.5 text-[13px]">
            <ActionBadge action={change.action} />
            <span className="font-medium wrap-anywhere">{record.type} {record.name}</span>
            <span className="flex w-full flex-wrap items-center gap-2 sm:w-auto">
              {change.before && change.action !== "ADOPT" && <RecordText record={change.before} />}
              {change.before && change.after && change.action === "UPDATE" && <ArrowRight className="size-3.5 text-muted" aria-label="becomes" />}
              {change.after && <RecordText record={change.after} />}
            </span>
          </li>
        );
      })}
    </ul>
  );
}

/** Conflicts and remarks of a plan or a status. */
export function Remarks({ conflicts, notes }: { conflicts: string[]; notes: string[] }) {
  if (conflicts.length + notes.length === 0) {
    return null;
  }
  return (
    <ul className="space-y-1.5 text-[13px]">
      {conflicts.map((text) => <li key={text} className="flex gap-2 text-bad"><TriangleAlert className="mt-0.5 size-3.5 shrink-0" aria-hidden />{text}</li>)}
      {notes.map((text) => <li key={text} className="flex gap-2 text-muted"><TriangleAlert className="mt-0.5 size-3.5 shrink-0" aria-hidden />{text}</li>)}
    </ul>
  );
}

/** Chooses a zone; the value is `account/zone`. */
export function ZoneSelect({ id, accounts, value, onChange, disabled }: { id: string; accounts: CloudflareAccount[]; value: string; onChange: (value: string) => void; disabled?: boolean }) {
  return (
    <Select id={id} required value={value} disabled={disabled} onChange={(e) => onChange(e.target.value)}>
      {accounts.map((account) => (
        <optgroup key={account.id} label={account.name}>
          {account.zones.map((zone) => <option key={zone.id} value={`${account.id}/${zone.id}`}>{zone.name}{zone.status !== "active" ? ` (${label(zone.status)})` : ""}</option>)}
        </optgroup>
      ))}
    </Select>
  );
}

export const firstZone = (accounts: CloudflareAccount[]) => {
  const zone = accounts.flatMap((a) => a.zones)[0];
  return zone ? `${zone.account}/${zone.id}` : "";
};
