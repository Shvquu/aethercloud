"use client";

import { ArrowRightLeft, UserX } from "lucide-react";
import { useState } from "react";
import { Ago, Facts, Loaded, Page, TextLink } from "@/components/page";
import { KickDialog, SendDialog } from "@/components/players";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Panel } from "@/components/ui/card";
import { DataTable } from "@/components/ui/table";
import { path } from "@/lib/api";
import { dateTime, duration } from "@/lib/format";
import { useParam } from "@/lib/params";
import { useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Player, PlayerSession } from "@/lib/types";

export default function PlayerPage() {
  const { can } = useSession();
  const [id] = useParam("id");
  const online = useResource<Player[]>("/players");
  const history = useResource<PlayerSession[]>(id ? `${path("players", id)}/history` : undefined);
  const [dialog, setDialog] = useState<"send" | "kick">();
  const player = online.data?.find((p) => p.uuid === id);
  const name = player?.name ?? history.data?.[0]?.name ?? "Player";
  return (
    <Page
      parent={{ href: "/players/", label: "Players" }}
      name={name}
      title={<>{name}<Badge tone={player ? "good" : "neutral"}>{player ? "Online" : "Offline"}</Badge></>}
      actions={player && can("players.write") && (
        <>
          <Button onClick={() => setDialog("send")}><ArrowRightLeft aria-hidden />Send to a server</Button>
          <Button onClick={() => setDialog("kick")}><UserX aria-hidden />Kick</Button>
        </>
      )}
    >
      {player && dialog === "send" && <SendDialog player={player} onClose={() => setDialog(undefined)} />}
      {player && dialog === "kick" && <KickDialog player={player} onClose={() => setDialog(undefined)} />}
      <Panel title="Connection">
        <Facts items={[
          ["Server", player?.serverId && <TextLink key="s" href={`/servers/view/?id=${player.serverId}`}>{player.serverName}</TextLink>],
          ["Proxy", player?.proxyId && <TextLink key="p" href={`/proxies/view/?id=${player.proxyId}`}>{player.proxyName}</TextLink>],
          ["Online since", player && <Ago key="a" at={player.connectedAt} />],
          ["UUID", <code key="u" className="font-mono text-xs">{id}</code>],
        ]} />
      </Panel>
      <Panel title="Sessions" flush>
        <Loaded resource={history}>
          {(data) => (
            <DataTable
              label="Sessions"
              rows={data}
              rowKey={(s) => s.connectedAt}
              empty="This player has not been on the network yet."
              columns={[
                { id: "from", header: "Connected", cell: (s) => dateTime(s.connectedAt) },
                { id: "length", header: "Duration", cell: (s) => s.disconnectedAt ? duration((Date.parse(s.disconnectedAt) - Date.parse(s.connectedAt)) / 1000) : "Still online" },
                { id: "proxy", header: "Proxy", cell: (s) => s.proxyName ?? "–" },
                { id: "server", header: "Last server", cell: (s) => s.lastServer ?? "–" },
              ]}
            />
          )}
        </Loaded>
      </Panel>
    </Page>
  );
}
