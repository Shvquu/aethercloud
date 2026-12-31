"use client";

import { KeyRound, Trash2 } from "lucide-react";
import { useState, type FormEvent } from "react";
import { api, path } from "@/lib/api";
import { resources } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { CloudflareAccount } from "@/lib/types";
import { useAction, useConfirm } from "../actions";
import { Ago } from "../page";
import { Badge } from "../ui/badge";
import { Button } from "../ui/button";
import { Panel } from "../ui/card";
import { Dialog } from "../ui/dialog";
import { Field, Input } from "../ui/form";
import { DataTable } from "../ui/table";
import { MODULE } from "./shared";

export function Accounts({ accounts }: { accounts: CloudflareAccount[] }) {
  const { can } = useSession();
  const manage = can("modules.cloudflare.accounts");
  const { run } = useAction();
  const [dialog, confirm] = useConfirm();
  const [editing, setEditing] = useState<CloudflareAccount>();
  return (
    <Panel title="Accounts" description="API tokens and the zones they reach. Tokens are stored encrypted and never shown again." flush>
      {dialog}
      {editing && <AccountForm account={editing} onClose={() => setEditing(undefined)} />}
      <DataTable
        label="Accounts"
        rows={accounts}
        rowKey={(a) => a.id}
        empty="No Cloudflare account is connected."
        columns={[
          { id: "name", header: "Name", sort: (a) => a.name, cell: (a) => <span className="font-medium">{a.name}</span> },
          {
            id: "zones", header: "Zones",
            cell: (a) => (
              <>
                <span className="flex flex-wrap gap-1">{a.zones.map((z) => <Badge key={z.id}>{z.name}</Badge>)}</span>
                {a.error && <span className="mt-1 block text-bad">{a.error}</span>}
              </>
            ),
          },
          { id: "created", header: "Connected", sort: (a) => a.createdAt, cell: (a) => <span className="text-muted"><Ago at={a.createdAt} /></span> },
          {
            id: "actions", header: "", align: "right",
            cell: (a) => manage && (
              <span className="inline-flex gap-1">
                <Button size="sm" onClick={() => setEditing(a)}><KeyRound aria-hidden />Change</Button>
                <Button size="icon" variant="ghost" aria-label={`Remove ${a.name}`} onClick={() => confirm({
                  title: `Remove ${a.name}?`, text: "AETHER forgets the token. Records at Cloudflare stay as they are.", action: "Remove",
                  confirm: () => run(async () => {
                    await api.delete(MODULE + path("accounts", a.id));
                    resources.invalidate(["/modules/cloudflare"]);
                  }, `${a.name} was removed`),
                })}><Trash2 /></Button>
              </span>
            ),
          },
        ]}
      />
    </Panel>
  );
}

export function AccountForm({ account, onClose }: { account?: CloudflareAccount; onClose: () => void }) {
  const { run, pending } = useAction();
  const [name, setName] = useState(account?.name ?? "");
  const [token, setToken] = useState("");
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (await run(async () => {
      await (account ? api.put(MODULE + path("accounts", account.id), { name, token }) : api.post(`${MODULE}/accounts`, { name, token }));
      resources.invalidate(["/modules/cloudflare"]);
    }, account ? "The account was changed" : "The account is connected")) {
      onClose();
    }
  };
  return (
    <Dialog
      open
      onClose={onClose}
      title={account ? `Change ${account.name}` : "Connect a Cloudflare account"}
      description="Create an API token at Cloudflare under My Profile, API Tokens, with the permissions Zone: Read and DNS: Edit for the zones AETHER should manage."
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="account" variant="primary" pending={pending}>{account ? "Save" : "Connect"}</Button></>}
    >
      <form id="account" onSubmit={submit} className="space-y-4">
        <Field label="Name" hint="Only for you, to tell accounts apart.">{(id) => <Input id={id} required maxLength={64} value={name} onChange={(e) => setName(e.target.value)} />}</Field>
        <Field label="API token" hint={account ? "Empty to keep the current one." : "The token is checked before it is stored."}>
          {(id) => <Input id={id} type="password" autoComplete="off" required={!account} value={token} onChange={(e) => setToken(e.target.value)} />}
        </Field>
      </form>
    </Dialog>
  );
}
