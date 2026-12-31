"use client";

import { Ellipsis, Hand, Pencil, RefreshCw, Trash2 } from "lucide-react";
import { useState } from "react";
import { api, path } from "@/lib/api";
import { plural } from "@/lib/format";
import { resources, useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { CloudflareAccount, DnsChange, DnsPlan, DnsPolicy, DnsPolicyView } from "@/lib/types";
import { useAction } from "../actions";
import { Ago, Facts, Loaded } from "../page";
import { Badge } from "../ui/badge";
import { Button } from "../ui/button";
import { Panel } from "../ui/card";
import { Dialog } from "../ui/dialog";
import { Switch } from "../ui/form";
import { Menu, MenuItem, MenuSeparator } from "../ui/menu";
import { DataTable } from "../ui/table";
import { RecordForm } from "./record-form";
import { Changes, HealthBadge, MODULE, RecordText, Remarks, StateBadge } from "./shared";

const refresh = () => resources.invalidate(["/modules/cloudflare"]);
const source = (policy: DnsPolicy) => (policy.proxyGroup ? `Proxies of ${policy.proxyGroup}` : policy.probe ? "Fixed, while reachable" : "Fixed");

/** The DNS policies with what they published. */
export function Records({ records, accounts, dryRun }: { records: DnsPolicyView[]; accounts: CloudflareAccount[]; dryRun: boolean }) {
  const { can } = useSession();
  const write = can("modules.cloudflare.write");
  const { run } = useAction();
  const [open, setOpen] = useState<{ view: "details" | "edit" | "delete" | "adopt"; id: string }>();
  const selected = records.find((r) => r.policy.id === open?.id);
  const close = () => setOpen(undefined);
  return (
    <Panel title="DNS policies" flush>
      {selected && open?.view === "details" && <Details view={selected} onClose={close} />}
      {selected && open?.view === "edit" && <RecordForm accounts={accounts} policy={selected.policy} onClose={close} />}
      {selected && open?.view === "delete" && <DeletePolicy view={selected} dryRun={dryRun} onClose={close} />}
      {selected && open?.view === "adopt" && <Adopt policy={selected.policy} dryRun={dryRun} onClose={close} />}
      <DataTable
        label="DNS policies"
        rows={records}
        rowKey={(r) => r.policy.id}
        empty="There is no DNS policy yet. A policy describes what a name should point to, and AETHER keeps the records that way."
        columns={[
          {
            id: "name", header: "Name", sort: (r) => r.policy.name,
            cell: ({ policy }) => (
              <button type="button" className="text-left" onClick={() => setOpen({ view: "details", id: policy.id })}>
                <span className="font-medium wrap-anywhere hover:underline">{policy.name}</span>
                <span className="block text-xs text-muted">{policy.description || policy.zone}</span>
              </button>
            ),
          },
          { id: "type", header: "Type", sort: (r) => r.policy.type, cell: (r) => <Badge>{r.policy.type}</Badge> },
          { id: "source", header: "Follows", sort: (r) => source(r.policy), cell: (r) => source(r.policy) },
          {
            id: "records", header: "At Cloudflare", className: "max-w-80",
            cell: ({ policy, status }) => {
              // The address records of SRV targets are left to the details.
              const main = status.records.filter((r) => r.type === policy.type);
              return main.length === 0 ? <span className="text-muted">Nothing</span> : (
                <ul>
                  {main.slice(0, 4).map((r) => <li key={r.id}><RecordText record={r} /></li>)}
                  {main.length > 4 && <li className="text-xs text-muted">and {main.length - 4} more</li>}
                </ul>
              );
            },
          },
          { id: "state", header: "State", sort: (r) => r.status.state, cell: (r) => <StateBadge state={r.status.state} /> },
          { id: "health", header: "Public DNS", cell: (r) => <HealthBadge health={r.status.health} /> },
          {
            id: "actions", header: "", align: "right",
            cell: ({ policy, status }) => write && !policy.removing && (
              <Menu trigger={<Button size="icon" variant="ghost" aria-label={`Actions for ${policy.type} ${policy.name}`}><Ellipsis /></Button>}>
                <MenuItem onSelect={() => setOpen({ view: "edit", id: policy.id })}><Pencil />Edit</MenuItem>
                <MenuItem disabled={!policy.enabled} onSelect={() => void run(async () => {
                  await api.post(`${MODULE}${path("records", policy.id)}/sync`);
                  refresh();
                }, `${policy.name} was compared with Cloudflare`)}><RefreshCw />Compare now</MenuItem>
                {status.state === "CONFLICT" && <MenuItem onSelect={() => setOpen({ view: "adopt", id: policy.id })}><Hand />Take over existing records</MenuItem>}
                <MenuSeparator />
                <MenuItem danger onSelect={() => setOpen({ view: "delete", id: policy.id })}><Trash2 />Delete</MenuItem>
              </Menu>
            ),
          },
        ]}
      />
    </Panel>
  );
}

function Details({ view, onClose }: { view: DnsPolicyView; onClose: () => void }) {
  const { policy, status } = view;
  const plan = useResource<DnsPlan>(policy.enabled && !policy.removing ? `${MODULE}${path("records", policy.id)}/plan` : undefined);
  const empty = { KEEP: "Keep the last records", REMOVE: "Remove all records", FALLBACK: `Publish ${policy.fallback.join(", ")}` }[policy.whenEmpty];
  return (
    <Dialog open onClose={onClose} wide title={`${policy.type} ${policy.name}`} description={policy.description || undefined}>
      <div className="space-y-5">
        <div className="flex flex-wrap items-center gap-2 text-[13px]"><StateBadge state={status.state} />{status.message}</div>
        <Remarks conflicts={status.conflicts} notes={status.notes} />
        <Facts items={[
          ["Zone", policy.zone],
          ["Follows", source(policy)],
          ["At Cloudflare", status.records.length > 0 && <ul key="r">{status.records.map((r) => <li key={r.id}><span className="text-muted">{r.type} {r.name}</span> <RecordText record={r} /></li>)}</ul>],
          ["Public DNS", status.health && (
            <div key="h" className="space-y-1">
              <HealthBadge health={status.health} /> <span className="text-muted">checked <Ago at={status.health.checkedAt} /></span>
              {status.health.message && <p>{status.health.message}</p>}
              <ul>{status.health.answers.map((a) => <li key={a.record} className="font-mono text-xs wrap-anywhere"><span className="text-muted">{a.record}</span> {a.values.join(", ") || "no answer"}</li>)}</ul>
            </div>
          )],
          ...(policy.proxyGroup || policy.probe ? [["When nothing is healthy", empty], ["Withdrawn after", `${policy.withdrawDelaySeconds} seconds`]] as [string, string][] : []),
          ["Last compared", <Ago key="s" at={status.syncedAt} />],
        ]} />
        {policy.enabled && !policy.removing && (
          <section className="space-y-2">
            <h3 className="text-[13px] font-medium">Differences right now</h3>
            <Loaded resource={plan} height="h-12">
              {(data) => data.changes.length === 0 ? <p className="text-[13px] text-muted">None. Cloudflare has exactly what the policy asks for{data.conflicts.length > 0 ? ", as far as the conflict allows" : ""}.</p> : <Changes changes={data.changes} />}
            </Loaded>
          </section>
        )}
      </div>
    </Dialog>
  );
}

function DeletePolicy({ view, dryRun, onClose }: { view: DnsPolicyView; dryRun: boolean; onClose: () => void }) {
  const { policy, status } = view;
  const { run, pending } = useAction();
  const [keep, setKeep] = useState(false);
  const count = status.records.length;
  return (
    <Dialog
      open
      onClose={onClose}
      title={`Delete the policy for ${policy.name}?`}
      description={keep ? "The records stay at Cloudflare, and AETHER no longer looks after them." : count === 0 ? "It has no records at Cloudflare." : `Its ${plural(count, "record")} at Cloudflare ${count === 1 ? "is" : "are"} deleted as well, so the name may stop working.`}
      footer={
        <>
          <Button onClick={onClose}>Cancel</Button>
          <Button variant="danger" pending={pending} onClick={async () => {
            if (await run(async () => {
              await api.delete(`${MODULE}${path("records", policy.id)}?keep=${keep}`);
              refresh();
            }, "The policy was deleted")) {
              onClose();
            }
          }}>Delete</Button>
        </>
      }
    >
      {!dryRun && <Switch checked={keep} onChange={setKeep} label="Leave the records at Cloudflare" />}
    </Dialog>
  );
}

function Adopt({ policy, dryRun, onClose }: { policy: DnsPolicy; dryRun: boolean; onClose: () => void }) {
  const { run, pending } = useAction();
  const [changes, setChanges] = useState<DnsChange[]>();
  const base = `${MODULE}${path("records", policy.id)}/adopt`;
  return (
    <Dialog
      open
      onClose={onClose}
      wide
      title="Take over existing records"
      description={`These records were made by somebody else. Afterwards they belong to the policy for ${policy.name}, which changes or deletes them to match its values.`}
      footer={
        <>
          <Button onClick={onClose}>Cancel</Button>
          {changes ? (
            <Button variant="danger" pending={pending} disabled={changes.length === 0 || dryRun} onClick={async () => {
              if (await run(async () => {
                await api.post(base);
                refresh();
              }, "The records were taken over")) {
                onClose();
              }
            }}>Take over</Button>
          ) : <Button variant="primary" pending={pending} onClick={() => void run(async () => setChanges(await api.post<DnsChange[]>(`${base}?dryRun=true`)))}>Show the records</Button>}
        </>
      }
    >
      {changes && (changes.length === 0 ? <p className="text-[13px] text-muted">The records in the way have another type, so they can&apos;t be taken over. Remove them at Cloudflare or choose another name.</p> : <Changes changes={changes} />)}
      {dryRun && <p className="mt-3 text-[13px] text-muted">Dry-run mode is on, so nothing can be taken over.</p>}
    </Dialog>
  );
}
