"use client";

import { ArrowRightLeft, EllipsisVertical, UserX } from "lucide-react";
import { useState, type FormEvent, type ReactNode } from "react";
import { api, path } from "@/lib/api";
import { resources, useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Instance, Player } from "@/lib/types";
import { useAction } from "./actions";
import { Ago, TextLink } from "./page";
import { Button } from "./ui/button";
import { Dialog } from "./ui/dialog";
import { Field, Input, Select } from "./ui/form";
import { Menu, MenuItem } from "./ui/menu";
import { DataTable, type Column } from "./ui/table";

export function PlayerTable({ players, empty }: { players: Player[]; empty: ReactNode }) {
  const { can } = useSession();
  const [sending, setSending] = useState<Player>();
  const [kicking, setKicking] = useState<Player>();
  const columns: Column<Player>[] = [
    { id: "name", header: "Player", sort: (p) => p.name.toLowerCase(), cell: (p) => <TextLink href={`/players/view/?id=${p.uuid}`}>{p.name}</TextLink> },
    { id: "server", header: "Server", sort: (p) => p.serverName ?? "", cell: (p) => p.serverId ? <TextLink href={`/servers/view/?id=${p.serverId}`}>{p.serverName}</TextLink> : <span className="text-muted">Joining</span> },
    { id: "proxy", header: "Proxy", sort: (p) => p.proxyName ?? "", cell: (p) => p.proxyId ? <TextLink href={`/proxies/view/?id=${p.proxyId}`}>{p.proxyName}</TextLink> : <span className="text-muted">–</span> },
    { id: "since", header: "Online since", sort: (p) => p.connectedAt, cell: (p) => <span className="text-muted"><Ago at={p.connectedAt} /></span> },
  ];
  if (can("players.write")) {
    columns.push({
      id: "actions", header: "", align: "right",
      cell: (p) => (
        <Menu trigger={<Button variant="ghost" size="icon" aria-label={`Actions for ${p.name}`}><EllipsisVertical /></Button>}>
          <MenuItem onSelect={() => setSending(p)}><ArrowRightLeft aria-hidden />Send to a server</MenuItem>
          <MenuItem danger onSelect={() => setKicking(p)}><UserX aria-hidden />Kick from the network</MenuItem>
        </Menu>
      ),
    });
  }
  return (
    <>
      <DataTable label="Players" columns={columns} rows={players} rowKey={(p) => p.uuid} empty={empty} sort={{ column: "name" }} />
      {sending && <SendDialog player={sending} onClose={() => setSending(undefined)} />}
      {kicking && <KickDialog player={kicking} onClose={() => setKicking(undefined)} />}
    </>
  );
}

export function SendDialog({ player, onClose }: { player: Player; onClose: () => void }) {
  const servers = useResource<Instance[]>("/servers?state=RUNNING");
  const { run, pending } = useAction();
  const [server, setServer] = useState("");
  const options = servers.data?.filter((s) => s.id !== player.serverId) ?? [];
  const chosen = server || options[0]?.name || "";
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (await run(() => api.post(`${path("players", player.uuid)}/send`, { server: chosen }), `${player.name} is moving to ${chosen}`)) {
      resources.invalidate(["/players"]);
      onClose();
    }
  };
  return (
    <Dialog
      open
      onClose={onClose}
      title={`Send ${player.name} to a server`}
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="send-player" variant="primary" pending={pending} disabled={!chosen}>Send</Button></>}
    >
      <form id="send-player" onSubmit={submit}>
        <Field label="Server" hint={servers.data && options.length === 0 ? "There is no other running server." : undefined}>
          {(id) => <Select id={id} value={chosen} onChange={(e) => setServer(e.target.value)}>{options.map((s) => <option key={s.id}>{s.name}</option>)}</Select>}
        </Field>
      </form>
    </Dialog>
  );
}

export function KickDialog({ player, onClose }: { player: Player; onClose: () => void }) {
  const { run, pending } = useAction();
  const [reason, setReason] = useState("");
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (await run(() => api.post(`${path("players", player.uuid)}/kick`, { reason: reason.trim() || undefined }), `${player.name} was kicked`)) {
      resources.invalidate(["/players"]);
      onClose();
    }
  };
  return (
    <Dialog
      open
      onClose={onClose}
      title={`Kick ${player.name}?`}
      description="The player is disconnected from the network and can join again."
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="kick-player" variant="danger" pending={pending}>Kick</Button></>}
    >
      <form id="kick-player" onSubmit={submit}>
        <Field label="Reason" hint="Shown to the player. Optional.">{(id) => <Input id={id} maxLength={200} value={reason} onChange={(e) => setReason(e.target.value)} />}</Field>
      </form>
    </Dialog>
  );
}
