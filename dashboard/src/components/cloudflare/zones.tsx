"use client";

import { useState } from "react";
import { api, path } from "@/lib/api";
import { resources, useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { CloudflareAccount, DnsLogEntry, ListedRecord } from "@/lib/types";
import { useAction, useConfirm } from "../actions";
import { Ago, Loaded } from "../page";
import { Badge, type Tone } from "../ui/badge";
import { Button } from "../ui/button";
import { Panel } from "../ui/card";
import { DataTable } from "../ui/table";
import { ActionBadge, firstZone, MODULE, RecordText, ZoneSelect } from "./shared";

const OWNERS: Record<ListedRecord["owner"], [Tone, string]> = {
  FOREIGN: ["neutral", "Not managed"],
  POLICY: ["good", "AETHER policy"],
  ORPHAN: ["warn", "Left behind"],
  OTHER_INSTALLATION: ["neutral", "Another AETHER"],
};

/** Everything in a zone, to see what AETHER looks after and what it leaves alone. */
export function Zones({ accounts }: { accounts: CloudflareAccount[] }) {
  const { can } = useSession();
  const { run } = useAction();
  const [dialog, confirm] = useConfirm();
  const [zone, setZone] = useState(() => firstZone(accounts));
  const [account, id] = zone.split("/");
  const base = zone ? `${MODULE}${path("accounts", account!, "zones", id!, "records")}` : undefined;
  const records = useResource<ListedRecord[]>(base);
  return (
    <Panel
      title="Records in the zone"
      description="Records marked as not managed belong to you or to other services. AETHER never changes them."
      actions={<div className="w-56"><label htmlFor="zone" className="sr-only">Zone</label><ZoneSelect id="zone" accounts={accounts} value={zone} onChange={setZone} /></div>}
      flush
    >
      {dialog}
      <Loaded resource={records}>
        {(data) => (
          <DataTable
            label="Records in the zone"
            rows={data}
            rowKey={(r) => r.record.id!}
            sort={{ column: "name" }}
            empty="The zone has no A, AAAA, CNAME, SRV or TXT records."
            columns={[
              { id: "name", header: "Name", sort: (r) => r.record.name, cell: (r) => <span className="font-medium wrap-anywhere">{r.record.name}</span> },
              { id: "type", header: "Type", sort: (r) => r.record.type, cell: (r) => <Badge>{r.record.type}</Badge> },
              { id: "content", header: "Value", className: "max-w-96", cell: (r) => <RecordText record={r.record} /> },
              { id: "owner", header: "Looked after by", sort: (r) => r.owner, cell: (r) => <Badge tone={OWNERS[r.owner][0]}>{OWNERS[r.owner][1]}</Badge> },
              {
                id: "actions", header: "", align: "right",
                cell: (r) => r.owner === "ORPHAN" && can("modules.cloudflare.write") && (
                  <Button size="sm" onClick={() => confirm({
                    title: `Delete ${r.record.type} ${r.record.name}?`, text: "AETHER made this record for a policy that no longer exists.", action: "Delete",
                    confirm: () => run(async () => {
                      await api.delete(base + path(r.record.id!));
                      resources.invalidate(["/modules/cloudflare"]);
                    }, "The record was deleted"),
                  })}>Delete</Button>
                ),
              },
            ]}
          />
        )}
      </Loaded>
    </Panel>
  );
}

/** What the module changed at Cloudflare, why, and for whom. */
export function ChangeLog() {
  const changes = useResource<DnsLogEntry[]>(`${MODULE}/changes?limit=200`);
  return (
    <Panel title="Changes at Cloudflare" description="Every modification AETHER made or tried to make." flush>
      <Loaded resource={changes}>
        {(data) => (
          <DataTable
            label="Changes at Cloudflare"
            rows={data}
            rowKey={(c) => c.id}
            empty="Nothing was changed yet."
            columns={[
              { id: "at", header: "When", cell: (c) => <span className="whitespace-nowrap text-muted"><Ago at={c.at} /></span> },
              { id: "action", header: "Change", cell: (c) => <span className="inline-flex gap-1.5"><ActionBadge action={c.action} />{c.error && <Badge tone="bad">Failed</Badge>}</span> },
              { id: "target", header: "Record", cell: (c) => <span className="font-medium wrap-anywhere">{c.target}</span> },
              {
                id: "values", header: "Values", className: "max-w-96",
                cell: (c) => (
                  <span className="font-mono text-xs wrap-anywhere">
                    {c.before && c.before !== c.after && <span className="block text-muted line-through">{c.before}</span>}
                    {c.after && <span className="block">{c.after}</span>}
                  </span>
                ),
              },
              { id: "reason", header: "Reason", cell: (c) => <>{c.reason}{c.error && <span className="block text-bad">{c.error}</span>}</> },
              { id: "actor", header: "By", cell: (c) => c.actor === "automatic" ? <span className="text-muted">Automatic</span> : c.actor },
            ]}
          />
        )}
      </Loaded>
    </Panel>
  );
}
