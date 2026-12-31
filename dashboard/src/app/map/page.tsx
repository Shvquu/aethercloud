"use client";

import { CircleAlert, CircleCheck, CircleDashed, CircleX, Cpu, LoaderCircle, Server, Waypoints } from "lucide-react";
import Link from "next/link";
import { useCallback, useEffect, useLayoutEffect, useRef, useState } from "react";
import { instanceHref } from "@/components/instance/actions";
import { Mark } from "@/components/logo";
import { Loaded, Page, TextLink } from "@/components/page";
import { NodeBadge, RootStateBadge } from "@/components/status";
import { Card } from "@/components/ui/card";
import { Meter } from "@/components/usage";
import { label, megabytes, percent, plural } from "@/lib/format";
import { useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Instance, Player, Root, SystemStatus } from "@/lib/types";
import { cn } from "@/lib/utils";

interface Line {
  key: string;
  d: string;
  kind: "control" | "lost" | "players";
  players?: number;
}

export default function MapPage() {
  const { can } = useSession();
  const roots = useResource<Root[]>("/roots");
  const servers = useResource<Instance[]>(can("instances.read") ? "/servers" : undefined);
  const proxies = useResource<Instance[]>(can("instances.read") ? "/proxies" : undefined);
  const players = useResource<Player[]>(can("players.read") ? "/players" : undefined);
  const instances = [...(proxies.data ?? []), ...(servers.data ?? [])];
  return (
    <Page title="Infrastructure Map" description="Roots with their proxies and servers. Point at an instance to see where its players are.">
      <Loaded resource={roots} height="h-96">
        {(data) => data.length === 0
          ? <Card className="p-8 text-center text-sm text-muted">There is nothing to show yet. <TextLink href="/roots/?add=1">Add a root</TextLink> to begin.</Card>
          : <InfrastructureMap roots={data} instances={instances} players={players.data ?? []} />}
      </Loaded>
    </Page>
  );
}

function InfrastructureMap({ roots, instances, players }: { roots: Root[]; instances: Instance[]; players: Player[] }) {
  const status = useResource<SystemStatus>("/system/status").data;
  const container = useRef<HTMLDivElement>(null);
  const elements = useRef(new Map<string, HTMLElement>());
  const [focus, setFocus] = useState<string>();
  const [lines, setLines] = useState<Line[]>([]);
  const [size, setSize] = useState({ width: 0, height: 0 });
  const register = useCallback((id: string) => (element: HTMLElement | null) => {
    if (element) {
      elements.current.set(id, element);
    } else {
      elements.current.delete(id);
    }
  }, []);

  const routes = new Map<string, number>();
  for (const player of players) {
    if (player.proxyId && player.serverId && (player.proxyId === focus || player.serverId === focus)) {
      const key = `${player.proxyId} ${player.serverId}`;
      routes.set(key, (routes.get(key) ?? 0) + 1);
    }
  }
  const connected = new Set([...routes.keys()].flatMap((key) => key.split(" ")));
  const routeKey = [...routes].map(([key, count]) => `${key} ${count}`).join("|");
  const rootKey = roots.map((r) => `${r.id} ${r.status}`).join("|");

  const draw = useCallback(() => {
    const area = container.current?.getBoundingClientRect();
    if (!area) {
      return;
    }
    const box = (id: string) => {
      const rect = elements.current.get(id)?.getBoundingClientRect();
      return rect && { left: rect.left - area.left, top: rect.top - area.top, width: rect.width, height: rect.height };
    };
    const result: Line[] = [];
    const controller = box("controller");
    for (const entry of rootKey.split("|")) {
      const [id, state] = entry.split(" ") as [string, string];
      const root = box(id);
      if (controller && root) {
        const [x1, y1, x2, y2] = [controller.left + controller.width / 2, controller.top + controller.height, root.left + 28, root.top];
        // Lines run down beside the boxes of earlier rows instead of across them.
        const lane = root.left - 10;
        const direct = y2 - y1 < 90;
        result.push({
          key: id, kind: state === "ONLINE" || state === "DEGRADED" ? "control" : "lost",
          d: direct ? `M${x1},${y1} V${y1 + 20} H${x2} V${y2}` : `M${x1},${y1} V${y1 + 20} H${lane} V${root.top + 22} H${root.left}`,
        });
      }
    }
    for (const entry of routeKey ? routeKey.split("|") : []) {
      const [from, to, count] = entry.split(" ") as [string, string, string];
      const [a, b] = [box(from), box(to)];
      if (a && b) {
        const [y1, y2] = [a.top + a.height / 2, b.top + b.height / 2];
        const right = a.left + a.width <= b.left;
        const left = b.left + b.width <= a.left;
        const x1 = right ? a.left + a.width : a.left;
        const x2 = left ? b.left + b.width : b.left;
        // Sideways out of one box and into the other; boxes above each other are connected around their left side.
        const bend = right || left ? Math.max(20, Math.abs(x2 - x1) / 2) : 24;
        const [out, back] = right ? [bend, -bend] : left ? [-bend, bend] : [-bend, -bend];
        result.push({ key: `${from} ${to}`, kind: "players", players: Number(count), d: `M${x1},${y1} C${x1 + out},${y1} ${x2 + back},${y2} ${x2},${y2}` });
      }
    }
    setLines(result);
    setSize({ width: area.width, height: area.height });
  }, [rootKey, routeKey]);

  useLayoutEffect(draw, [draw, instances.length]);
  useEffect(() => {
    const observer = new ResizeObserver(draw);
    observer.observe(container.current!);
    return () => observer.disconnect();
  }, [draw]);

  const regions = [...Map.groupBy(roots, (r) => r.region ?? "")].sort(([a], [b]) => a.localeCompare(b));
  return (
    <div className="overflow-x-auto">
      <div ref={container} className="relative min-w-fit pb-4 pl-4">
        <svg className="pointer-events-none absolute inset-0 z-10" width={size.width} height={size.height} aria-hidden>
          {lines.map((line) => (
            <path
              key={line.key}
              d={line.d}
              fill="none"
              stroke={line.kind === "players" ? "var(--series-1)" : line.kind === "lost" ? "var(--bad)" : "var(--line-strong)"}
              strokeWidth={line.kind === "players" ? Math.min(2 + Math.log2(line.players!), 6) : 1.5}
              strokeDasharray={line.kind === "lost" ? "4 4" : undefined}
              strokeLinejoin="round"
              strokeLinecap="round"
              opacity={line.kind === "players" ? 0.85 : 1}
            />
          ))}
        </svg>
        <div className="flex justify-center">
          <div ref={register("controller")} className="flex items-center gap-3 rounded-lg border border-line-strong bg-surface px-4 py-3">
            <Mark className="size-7" />
            <div className="text-[13px] leading-tight"><div className="font-semibold">Controller</div><div className="text-xs text-muted">{status ? `${label(status.health)}, version ${status.version}` : "\u00a0"}</div></div>
          </div>
        </div>
        <div className="mt-10 flex flex-wrap items-start justify-center gap-x-10 gap-y-8">
          {regions.map(([region, members]) => (
            <section key={region} aria-label={region || "No region"} className="space-y-3">
              {members.map((root) => (
                <RootBox
                  key={root.id}
                  root={root}
                  instances={instances.filter((i) => i.rootId === root.id)}
                  register={register}
                  focus={focus}
                  connected={connected}
                  onFocus={setFocus}
                />
              ))}
            </section>
          ))}
        </div>
      </div>
    </div>
  );
}

const STATE = {
  PENDING: [CircleDashed, "text-muted"], PREPARING: [LoaderCircle, "text-primary-ink animate-spin"], STARTING: [LoaderCircle, "text-primary-ink animate-spin"],
  RUNNING: [CircleCheck, "text-good"], STOPPING: [LoaderCircle, "text-primary-ink animate-spin"], STOPPED: [CircleDashed, "text-muted"],
  CRASHED: [CircleX, "text-bad"], LOST: [CircleAlert, "text-bad"],
} as const;

interface RootBoxProps {
  root: Root;
  instances: Instance[];
  register: (id: string) => (element: HTMLElement | null) => void;
  focus?: string;
  connected: Set<string>;
  onFocus: (id?: string) => void;
}

function RootBox({ root, instances, register, focus, connected, onFocus }: RootBoxProps) {
  return (
    <div ref={register(root.id)} className="w-88 rounded-lg border border-line bg-surface">
      <div className="space-y-2.5 border-b border-line px-4 py-3">
        <div className="flex flex-wrap items-center gap-2">
          <Cpu className="size-4 text-muted" aria-hidden /><TextLink href={`/roots/view/?id=${root.id}`}>{root.name}</TextLink>
          {root.region && <span className="text-xs text-muted">{root.region}</span>}
          <span className="ml-auto inline-flex gap-1.5"><RootStateBadge state={root.state} /><NodeBadge status={root.status} /></span>
        </div>
        {root.usage && (
          <div className="grid grid-cols-2 gap-4">
            <Meter label={`CPU of ${root.name}`} value={root.usage.cpuPercent} max={100} text={`${percent(root.usage.cpuPercent)} CPU`} />
            <Meter label={`Memory of ${root.name}`} value={root.usage.memoryUsedMb} max={root.usage.memoryTotalMb} text={megabytes(root.usage.memoryUsedMb)} />
          </div>
        )}
      </div>
      <ul className="grid grid-cols-2 gap-2 p-3">
        {instances.length === 0 && <li className="col-span-2 py-2 text-center text-xs text-muted">Nothing runs here</li>}
        {instances.map((instance) => {
          const [Icon, color] = STATE[instance.state];
          const Kind = instance.kind === "PROXY" ? Waypoints : Server;
          const dimmed = focus !== undefined && connected.size > 0 && focus !== instance.id && !connected.has(instance.id);
          return (
            <li key={instance.id} ref={register(instance.id)} className="relative z-20 rounded-md bg-surface">
              <Link
                href={instanceHref(instance)}
                onMouseEnter={() => onFocus(instance.id)}
                onMouseLeave={() => onFocus(undefined)}
                onFocus={() => onFocus(instance.id)}
                onBlur={() => onFocus(undefined)}
                className={cn("flex items-center gap-2 rounded-md border border-line bg-raised px-2.5 py-2 text-xs transition-opacity hover:border-primary", dimmed && "opacity-40")}
              >
                <Kind className="size-3.5 shrink-0 text-muted" aria-label={instance.kind === "PROXY" ? "Proxy" : "Server"} />
                <span className="min-w-0 flex-1">
                  <span className="block truncate font-medium">{instance.name}</span>
                  <span className="block text-muted">{instance.stats ? plural(instance.stats.players, "player") : label(instance.state)}</span>
                </span>
                <Icon className={cn("size-3.5 shrink-0", color)} aria-label={label(instance.state)} />
              </Link>
            </li>
          );
        })}
      </ul>
    </div>
  );
}
