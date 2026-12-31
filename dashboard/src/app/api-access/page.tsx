"use client";

import { Plus } from "lucide-react";
import { useState, type FormEvent } from "react";
import { useAction, useConfirm } from "@/components/actions";
import { Ago, Facts, Loaded, Page } from "@/components/page";
import { PermissionPicker } from "@/components/permissions";
import { CopyField } from "@/components/roots";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Panel } from "@/components/ui/card";
import { Dialog } from "@/components/ui/dialog";
import { Field, Input, ListInput, Select } from "@/components/ui/form";
import { DataTable } from "@/components/ui/table";
import { api, path } from "@/lib/api";
import { resources, useResource } from "@/lib/resources";
import type { ApiToken, SystemVersion } from "@/lib/types";

export default function ApiPage() {
  const tokens = useResource<ApiToken[]>("/tokens");
  const version = useResource<SystemVersion>("/system/version").data;
  const { run } = useAction();
  const [dialog, confirm] = useConfirm();
  const [creating, setCreating] = useState(false);
  const [created, setCreated] = useState<ApiToken>();
  const [opened] = useState(() => Date.now());
  const origin = typeof location === "undefined" ? "" : location.origin;
  const ended = (t: ApiToken) => (t.revokedAt ? "Revoked" : t.expiresAt && Date.parse(t.expiresAt) < opened ? "Expired" : undefined);
  return (
    <Page
      title="API Management"
      description="Tokens let scripts and other programs use the API with exactly the permissions they need."
      actions={<Button variant="primary" onClick={() => setCreating(true)}><Plus aria-hidden />Create token</Button>}
    >
      {dialog}
      {creating && <TokenForm onClose={() => setCreating(false)} onCreated={(token) => {
        setCreating(false);
        setCreated(token);
      }} />}
      {created && (
        <Dialog open onClose={() => setCreated(undefined)} title={`Token ${created.name}`} description="Copy it now. It is stored as a hash only and cannot be shown again." footer={<Button variant="primary" onClick={() => setCreated(undefined)}>Done</Button>}>
          <CopyField label="Token" value={created.token!} />
        </Dialog>
      )}
      <Loaded resource={tokens}>
        {(data) => (
          <Panel title="Tokens" flush>
            <DataTable
              label="Tokens"
              rows={data}
              rowKey={(t) => t.id}
              sort={{ column: "created", descending: true }}
              empty="There is no token yet."
              columns={[
                { id: "name", header: "Name", sort: (t) => t.name, cell: (t) => <><span className="font-medium">{t.name}</span><span className="block text-xs text-muted">by {t.owner}</span></> },
                { id: "scopes", header: "Permissions", className: "max-w-80", cell: (t) => <span className="flex flex-wrap gap-1">{t.scopes.map((s) => <Badge key={s}>{s}</Badge>)}</span> },
                { id: "ips", header: "Allowed addresses", cell: (t) => t.allowedIps.length > 0 ? t.allowedIps.join(", ") : <span className="text-muted">Any</span> },
                { id: "used", header: "Last used", sort: (t) => t.lastUsedAt ?? "", cell: (t) => <span className="text-muted"><Ago at={t.lastUsedAt} /></span> },
                { id: "expires", header: "Expires", sort: (t) => t.expiresAt ?? "9", cell: (t) => ended(t) ? <Badge tone="warn">{ended(t)}</Badge> : <span className="text-muted">{t.expiresAt ? <Ago at={t.expiresAt} /> : "Never"}</span> },
                { id: "created", header: "Created", sort: (t) => t.createdAt, cell: (t) => <span className="text-muted"><Ago at={t.createdAt} /></span> },
                {
                  id: "actions", header: "", align: "right",
                  cell: (t) => !t.revokedAt && (
                    <Button size="sm" onClick={() => confirm({
                      title: `Revoke ${t.name}?`, text: "Programs that use this token lose their access at once. This cannot be undone.", action: "Revoke",
                      confirm: () => run(async () => {
                        await api.delete(path("tokens", t.id));
                        await resources.refresh("/tokens");
                      }, `${t.name} was revoked`),
                    })}>Revoke</Button>
                  ),
                },
              ]}
            />
          </Panel>
        )}
      </Loaded>
      <Panel title="Endpoints" description="Send the token in the header Authorization: Bearer.">
        <Facts items={[
          ["REST API", <code key="r" className="font-mono text-xs">{origin}/api/v1</code>],
          ["Event stream", <code key="w" className="font-mono text-xs">{origin.replace(/^http/, "ws")}/api/v1/ws</code>],
          ["Prometheus", <code key="p" className="font-mono text-xs">{origin}/api/v1/system/metrics</code>],
          ["API version", version?.api],
          ["Controller version", version?.version],
        ]} />
      </Panel>
    </Page>
  );
}

function TokenForm({ onClose, onCreated }: { onClose: () => void; onCreated: (token: ApiToken) => void }) {
  const { run, pending } = useAction();
  const [name, setName] = useState("");
  const [scopes, setScopes] = useState<string[]>([]);
  const [allowedIps, setAllowedIps] = useState<string[]>([]);
  const [days, setDays] = useState("90");
  const submit = (event: FormEvent) => {
    event.preventDefault();
    void run(async () => {
      const token = await api.post<ApiToken>("/tokens", { name, scopes, allowedIps, expiresInDays: days ? Number(days) : undefined });
      onCreated(token);
      await resources.refresh("/tokens");
    });
  };
  return (
    <Dialog
      open
      onClose={onClose}
      wide
      title="Create a token"
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="token" variant="primary" pending={pending} disabled={scopes.length === 0}>Create</Button></>}
    >
      <form id="token" onSubmit={submit} className="space-y-4">
        <div className="grid gap-4 sm:grid-cols-2">
          <Field label="Name" hint="What the token is for.">{(id) => <Input id={id} required maxLength={64} value={name} onChange={(e) => setName(e.target.value)} />}</Field>
          <Field label="Valid for">
            {(id) => (
              <Select id={id} value={days} onChange={(e) => setDays(e.target.value)}>
                <option value="7">7 days</option><option value="30">30 days</option><option value="90">90 days</option><option value="365">One year</option><option value="">Without end</option>
              </Select>
            )}
          </Field>
        </div>
        <Field label="Allowed addresses" hint="Addresses or networks such as 10.0.0.0/8, separated by commas. Empty for any.">{(id) => <ListInput id={id} value={allowedIps} onChange={setAllowedIps} />}</Field>
        <PermissionPicker value={scopes} onChange={setScopes} />
      </form>
    </Dialog>
  );
}
