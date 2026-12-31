"use client";

import { useState, type FormEvent } from "react";
import { api, path } from "@/lib/api";
import { useResource, resources } from "@/lib/resources";
import type { CloudflareAccount, DnsPlan, DnsPolicy, Group } from "@/lib/types";
import { useAction } from "../actions";
import { Button } from "../ui/button";
import { Dialog } from "../ui/dialog";
import { Field, Input, NumberInput, Select, Switch, Textarea } from "../ui/form";
import { canBeProxied, canFollowProxies, draftOf, requestOf, type PolicyDraft } from "./policy";
import { Changes, firstZone, MODULE, Remarks, ZoneSelect } from "./shared";

const TYPES = {
  SRV: "SRV – host name and port, for any port",
  A: "A – IPv4 addresses",
  AAAA: "AAAA – IPv6 addresses",
  CNAME: "CNAME – another host name",
  TXT: "TXT – text",
};
const VALUES = { SRV: "Targets", A: "IPv4 addresses", AAAA: "IPv6 addresses", CNAME: "Target host name", TXT: "Texts" };
const EXAMPLES = { SRV: "eu.example.com:25565", A: "203.0.113.10", AAAA: "2001:db8::10", CNAME: "example.net", TXT: "v=spf1 -all" };

/** Creates or changes a DNS policy. Nothing is saved before the resulting changes were shown. */
export function RecordForm({ accounts, policy, onClose }: { accounts: CloudflareAccount[]; policy?: DnsPolicy; onClose: () => void }) {
  const { run, pending } = useAction();
  const groups = useResource<Group[]>("/proxy-groups").data;
  const [draft, setDraft] = useState<PolicyDraft>(() => draftOf(policy, firstZone(accounts)));
  const [plan, setPlan] = useState<DnsPlan>();
  const set = (values: Partial<PolicyDraft>) => setDraft((d) => ({ ...d, ...values }));
  const zoneName = accounts.flatMap((a) => a.zones).find((z) => `${z.account}/${z.id}` === draft.zone)?.name ?? policy?.zone ?? "";
  const follows = draft.source === "proxies" && canFollowProxies(draft.type);
  const group = draft.proxyGroup || groups?.[0]?.name || "";
  const request = () => requestOf({ ...draft, proxyGroup: group }, zoneName);

  const preview = (event: FormEvent) => {
    event.preventDefault();
    void run(async () => setPlan(await api.post<DnsPlan>(`${MODULE}/records/preview`, request())));
  };
  const save = async () => {
    const saved = await run(async () => {
      await (policy ? api.put(MODULE + path("records", policy.id), request()) : api.post(`${MODULE}/records`, request()));
      resources.invalidate(["/modules/cloudflare"]);
    }, policy ? "The policy was changed" : "The policy was created");
    if (saved) {
      onClose();
    }
  };

  if (plan) {
    const count = plan.changes.length;
    return (
      <Dialog open onClose={onClose} wide title="Review the changes"
        description={count === 0 ? "Saving this policy changes no record right now." : `Saving this policy makes ${count === 1 ? "this change" : `these ${count} changes`} at Cloudflare. Records that AETHER did not create are never touched.`}
        footer={<><Button onClick={() => setPlan(undefined)}>Back</Button><Button variant="primary" pending={pending} onClick={() => void save()}>{draft.enabled ? "Save and apply" : "Save"}</Button></>}
      >
        <div className="space-y-4">
          {!draft.enabled && <p className="text-[13px] text-muted">The policy is paused, so nothing happens until it is turned on.</p>}
          {count > 0 && <Changes changes={plan.changes} />}
          <Remarks conflicts={plan.conflicts} notes={plan.notes} />
          {plan.conflicts.length > 0 && <p className="text-[13px] text-muted">You can save the policy and let it take over the existing records from its menu.</p>}
        </div>
      </Dialog>
    );
  }
  return (
    <Dialog open onClose={onClose} wide title={policy ? `Edit ${policy.name}` : "Add a DNS policy"}
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="record" variant="primary" pending={pending}>Review changes</Button></>}
    >
      <form id="record" onSubmit={preview} className="space-y-5">
        <div className="grid gap-4 sm:grid-cols-2">
          <Field label="Zone">{(id) => <ZoneSelect id={id} accounts={accounts} value={draft.zone} disabled={!!policy} onChange={(zone) => set({ zone })} />}</Field>
          <Field label="Name" hint={`Such as play for play.${zoneName}. Empty for ${zoneName} itself.`}>{(id) => <Input id={id} autoFocus value={draft.name} onChange={(e) => set({ name: e.target.value })} />}</Field>
          <Field label="Record type">
            {(id) => (
              <Select id={id} value={draft.type} onChange={(e) => set({ type: e.target.value as PolicyDraft["type"] })}>
                {Object.entries(TYPES).map(([type, text]) => <option key={type} value={type}>{text}</option>)}
              </Select>
            )}
          </Field>
          <Field label="Used for">
            {(id) => (
              <Select id={id} value={draft.purpose} onChange={(e) => set({ purpose: e.target.value as PolicyDraft["purpose"] })}>
                <option value="MINECRAFT">Minecraft network</option><option value="PROXY">Single proxies</option><option value="INFRASTRUCTURE">Infrastructure services</option>
                <option value="DASHBOARD">Dashboard</option><option value="API">API</option>
              </Select>
            )}
          </Field>
        </div>
        {canFollowProxies(draft.type) && (
          <fieldset className="space-y-2">
            <legend className="text-[13px] font-medium">Values</legend>
            {([["proxies", "Follow the proxies of a group", "Proxies that can take players are in DNS, others are not."], ["fixed", "Fixed values", "You decide what the name points to."]] as const).map(([value, title, hint]) => (
              <label key={value} className="flex gap-2.5 text-[13px]">
                <input type="radio" name="source" className="mt-0.5 accent-primary" checked={draft.source === value} onChange={() => set({ source: value })} />
                <span><span className="font-medium">{title}</span><span className="block text-xs text-muted">{hint}</span></span>
              </label>
            ))}
          </fieldset>
        )}
        {follows ? (
          <div className="grid gap-4 sm:grid-cols-2">
            <Field label="Proxy group">
              {(id) => groups ? (
                <Select id={id} required value={group} onChange={(e) => set({ proxyGroup: e.target.value })}>
                  {groups.map((g) => <option key={g.name}>{g.name}</option>)}
                </Select>
              ) : <Input id={id} required value={draft.proxyGroup} onChange={(e) => set({ proxyGroup: e.target.value })} />}
            </Field>
            <Field label="Most proxies at once" hint="Empty for all.">{(id) => <NumberInput id={id} min={1} max={50} value={draft.maxValues} onChange={(maxValues) => set({ maxValues })} />}</Field>
          </div>
        ) : (
          <Field label={VALUES[draft.type]} hint={draft.type === "CNAME" ? undefined : "One per line."}>
            {(id) => <Textarea id={id} required spellCheck={false} className="font-mono text-[13px]" placeholder={EXAMPLES[draft.type]} value={draft.values} onChange={(e) => set({ values: e.target.value })} />}
          </Field>
        )}
        {(draft.type === "A" || draft.type === "AAAA") && (follows || draft.probe) && (
          <Field label="Port players connect to" hint="Address records can't carry a port. Proxies that listen on another one are left out; an SRV record can include them.">
            {(id) => <NumberInput id={id} required min={1} max={65535} className="sm:max-w-40" value={draft.port} disabled={draft.anyPort && !draft.probe} onChange={(port) => set({ port })} />}
          </Field>
        )}
        {follows && draft.type !== "SRV" && !draft.probe && <Switch checked={draft.anyPort} onChange={(anyPort) => set({ anyPort })} label="Publish proxies on any port" hint="For networks where something in front of the proxies forwards the port." />}
        {canFollowProxies(draft.type) && <Switch checked={draft.probe} onChange={(probe) => set({ probe })} label="Check connections from outside" hint="The controller also tries to connect to each value and withdraws those that refuse twice in a row." />}
        {(follows || draft.probe) && (
          <div className="grid gap-4 sm:grid-cols-2">
            <Field label="When nothing is healthy">
              {(id) => (
                <Select id={id} value={draft.whenEmpty} onChange={(e) => set({ whenEmpty: e.target.value as PolicyDraft["whenEmpty"] })}>
                  <option value="KEEP">Keep the last records</option><option value="FALLBACK">Publish a fallback</option><option value="REMOVE">Remove all records</option>
                </Select>
              )}
            </Field>
            <Field label="Withdraw after (seconds)" hint="Restarts shorter than this leave DNS alone.">{(id) => <NumberInput id={id} required min={0} max={3600} value={draft.withdrawDelaySeconds} onChange={(withdrawDelaySeconds) => set({ withdrawDelaySeconds })} />}</Field>
          </div>
        )}
        {(follows || draft.probe) && draft.whenEmpty === "FALLBACK" && (
          <Field label="Fallback" hint="One per line.">{(id) => <Textarea id={id} required spellCheck={false} className="font-mono text-[13px]" placeholder={EXAMPLES[draft.type]} value={draft.fallback} onChange={(e) => set({ fallback: e.target.value })} />}</Field>
        )}
        {canBeProxied(draft) && <Switch checked={draft.proxied} onChange={(proxied) => set({ proxied })} label="Use Cloudflare's HTTP proxy" hint="For web traffic only. Minecraft clients can't connect through it." />}
        <details className="rounded-md border border-line px-4 py-3">
          <summary className="cursor-pointer text-[13px] font-medium">More options</summary>
          <div className="mt-4 grid gap-4 sm:grid-cols-3">
            <Field label="TTL (seconds)" hint={follows ? "Empty for 60." : "Empty for automatic."}>{(id) => <NumberInput id={id} min={30} max={86400} value={draft.ttl} onChange={(ttl) => set({ ttl })} />}</Field>
            {draft.type === "SRV" && (
              <>
                <Field label="Priority">{(id) => <NumberInput id={id} min={0} max={65535} value={draft.priority} onChange={(priority) => set({ priority })} />}</Field>
                <Field label="Weight">{(id) => <NumberInput id={id} min={0} max={65535} value={draft.weight} onChange={(weight) => set({ weight })} />}</Field>
                <Field label="Service" className="sm:col-span-2">{(id) => <Input id={id} value={draft.service} onChange={(e) => set({ service: e.target.value })} />}</Field>
              </>
            )}
            <Field label="Description" className="sm:col-span-3">{(id) => <Input id={id} maxLength={200} value={draft.description} onChange={(e) => set({ description: e.target.value })} />}</Field>
          </div>
        </details>
        <Switch checked={draft.enabled} onChange={(enabled) => set({ enabled })} label="Active" hint="A paused policy leaves its records as they are." />
      </form>
    </Dialog>
  );
}
