"use client";

import { Search } from "lucide-react";
import { useState } from "react";
import { Loaded, Page } from "@/components/page";
import { PlayerTable } from "@/components/players";
import { Card } from "@/components/ui/card";
import { Input } from "@/components/ui/form";
import { plural } from "@/lib/format";
import { useResource } from "@/lib/resources";
import type { Player } from "@/lib/types";

export default function PlayersPage() {
  const players = useResource<Player[]>("/players");
  const [search, setSearch] = useState("");
  const needle = search.trim().toLowerCase();
  const match = (text?: string) => text?.toLowerCase().includes(needle);
  return (
    <Page title="Players" description={players.data && `${plural(players.data.length, "player")} online`}>
      <Loaded resource={players}>
        {(data) => (
          <Card>
            <div className="p-3">
              <div className="relative sm:w-72">
                <Search className="pointer-events-none absolute top-2.5 left-3 size-4 text-muted" aria-hidden />
                <Input type="search" aria-label="Search players" placeholder="Search by player, server or proxy" className="pl-9" value={search} onChange={(e) => setSearch(e.target.value)} />
              </div>
            </div>
            <PlayerTable
              players={needle ? data.filter((p) => match(p.name) || match(p.serverName) || match(p.proxyName) || p.uuid === needle) : data}
              empty={data.length > 0 ? "Nobody online matches the search." : "Nobody is online."}
            />
          </Card>
        )}
      </Loaded>
    </Page>
  );
}
