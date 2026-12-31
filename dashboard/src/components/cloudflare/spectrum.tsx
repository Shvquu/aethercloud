"use client";

import { Pencil, Plus, Trash2 } from "lucide-react";
import { useState, type FormEvent } from "react";
import { api, path } from "@/lib/api";
import { resources, useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { CloudflareAccount, Group, SpectrumPolicy, SpectrumView } from "@/lib/types";
import { useAction, useConfirm } from "../actions";
import { Button } from "../ui/button";
import { Panel } from "../ui/card";
import { Dialog } from "../ui/dialog";
import { Field, Input, NumberInput, Select, Switch, Textarea } from "../ui/form";
import { DataTable } from "../ui/table";
import { completeName, lines } from "./policy";
import { firstZone, MODULE, Remarks, StateBadge, ZoneSelect } from "./shared";

export function Spectrum({ apps, accounts }: { apps: SpectrumView[]; accounts: CloudflareAccount[] }) {
  const { can } = useSession();
  const write = can("modules.cloudflare.write");
  const { run } = useAction();
  const [dialog, confirm] = useConfirm();
  const [editing, setEditing] = useState<SpectrumPolicy | "new">();
  return (
    <Panel
      title="Spectrum applications"
      description="Cloudflare accepts the players' connections and forwards them to healthy proxies. Spectrum is a paid product and has to be part of the zone's plan."
      actions={write && accounts.length > 0 && <Button size="sm" onClick={() => setEditing("new")}><Plus aria-hidden />Add application</Button>}
      flush
    >
      {dialog}
      {editing && <SpectrumForm accounts={accounts} app={editing === "new" ? undefined : editing} onClose={() => setEditing(undefined)} />}
      <DataTable
        label="Spectrum applications"
        rows={apps}
        rowKey={(a) => a.policy.id}
        empty="There is no Spectrum application."
        columns={[
          { id: "name", header: "Name", sort: (a) => a.policy.name, cell: (a) => <span className="font-medium wrap-anywhere">{a.policy.name}:{a.policy.port}</span> },
          { id: "source", header: "Follows", cell: (a) => a.policy.proxyGroup ? `Proxies of ${a.policy.proxyGroup}` : "Fixed origins" },
          { id: "origins", header: "Forwards to", cell: (a) => a.origins.length === 0 ? <span className="text-muted">Nothing</span> : <span className="font-mono text-xs whitespace-pre-line">{a.origins.join("\n")}</span> },
          { id: "state", header: "State", cell: (a) => <div className="space-y-1.5"><StateBadge state={a.state} />{a.message && <p className="text-xs text-muted">{a.message}</p>}<Remarks conflicts={[]} notes={a.notes} /></div> },
          {
            id: "actions", header: "", align: "right",
            cell: ({ policy }) => write && (
              <span className="inline-flex gap-1">
                <Button size="icon" variant="ghost" aria-label={`Edit ${policy.name}`} onClick={() => setEditing(policy)}><Pencil /></Button>
                <Button size="icon" variant="ghost" aria-label={`Delete ${policy.name}`} onClick={() => confirm({
                  title: `Delete ${policy.name}?`, text: "The application at Cloudflare is deleted as well. Players can't connect through it anymore.", action: "Delete",
                  confirm: () => run(async () => {
                    await api.delete(MODULE + path("spectrum", policy.id));
                    resources.invalidate(["/modules/cloudflare"]);
                  }, "The application was deleted"),
                })}><Trash2 /></Button>
              </span>
            ),
          },
        ]}
      />
    </Panel>
  );
}

function SpectrumForm({ accounts, app, onClose }: { accounts: CloudflareAccount[]; app?: SpectrumPolicy; onClose: () => void }) {
  const { run, pending } = useAction();
  const groups = useResource<Group[]>("/proxy-groups").data;
  const [zone, setZone] = useState(app ? `${app.account}/${app.zoneId}` : firstZone(accounts));
  const [name, setName] = useState(app?.name ?? "");
  const [port, setPort] = useState<number | undefined>(app?.port ?? 25565);
  const [follow, setFollow] = useState(app ? !!app.proxyGroup : true);
  const [chosen, setChosen] = useState(app?.proxyGroup ?? "");
  const [origins, setOrigins] = useState(app?.origins.join("\n") ?? "");
  const [proxyProtocol, setProxyProtocol] = useState(app?.proxyProtocol ?? true);
  const [probe, setProbe] = useState(app?.probe ?? false);
  const [enabled, setEnabled] = useState(app?.enabled ?? true);
  const group = chosen || groups?.[0]?.name || "";
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    const [account, zoneId] = zone.split("/");
    const zoneName = accounts.flatMap((a) => a.zones).find((z) => z.id === zoneId)?.name ?? app?.zone ?? "";
    const body = {
      account, zoneId, zone: zoneName, name: completeName(name, zoneName), port, enabled, proxyProtocol, probe,
      proxyGroup: follow ? group : undefined, origins: follow ? [] : lines(origins, "A"),
    };
    if (await run(async () => {
      await (app ? api.put(MODULE + path("spectrum", app.id), body) : api.post(`${MODULE}/spectrum`, body));
      resources.invalidate(["/modules/cloudflare"]);
    }, app ? "The application was changed" : "The application was created")) {
      onClose();
    }
  };
  return (
    <Dialog open onClose={onClose} title={app ? `Edit ${app.name}` : "Add a Spectrum application"}
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="spectrum" variant="primary" pending={pending}>Save and apply</Button></>}
    >
      <form id="spectrum" onSubmit={submit} className="space-y-4">
        <Field label="Zone">{(id) => <ZoneSelect id={id} accounts={accounts} value={zone} disabled={!!app} onChange={setZone} />}</Field>
        <div className="grid grid-cols-[1fr_7rem] gap-4">
          <Field label="Name" hint="Cloudflare creates its DNS record.">{(id) => <Input id={id} value={name} onChange={(e) => setName(e.target.value)} />}</Field>
          <Field label="Port">{(id) => <NumberInput id={id} required min={1} max={65535} value={port} onChange={setPort} />}</Field>
        </div>
        <Switch checked={follow} onChange={setFollow} label="Follow the proxies of a group" />
        {follow ? (
          <Field label="Proxy group">
            {(id) => groups ? (
              <Select id={id} required value={group} onChange={(e) => setChosen(e.target.value)}>{groups.map((g) => <option key={g.name}>{g.name}</option>)}</Select>
            ) : <Input id={id} required value={chosen} onChange={(e) => setChosen(e.target.value)} />}
          </Field>
        ) : <Field label="Origins" hint="Address and port, one per line.">{(id) => <Textarea id={id} required spellCheck={false} className="font-mono text-[13px]" placeholder="203.0.113.10:25565" value={origins} onChange={(e) => setOrigins(e.target.value)} />}</Field>}
        <Switch checked={proxyProtocol} onChange={setProxyProtocol} label="Pass on the players' addresses" hint="Sends the PROXY protocol. Velocity needs haproxy-protocol = true in velocity.toml, and then accepts connections through Spectrum only." />
        <Switch checked={probe} onChange={setProbe} label="Check connections from outside" />
        <Switch checked={enabled} onChange={setEnabled} label="Active" />
      </form>
    </Dialog>
  );
}
