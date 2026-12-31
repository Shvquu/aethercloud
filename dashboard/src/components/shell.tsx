"use client";

import {
  Activity, Archive, Boxes, Cloud, Cpu, FileStack, KeyRound, LayoutDashboard, LogOut, Map, Menu as MenuIcon, Moon, Network, ScrollText, Server, Settings, Sun, UserRound, Users,
  UsersRound, Waypoints, Wifi, WifiOff, X, type LucideIcon,
} from "lucide-react";
import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { Suspense, useEffect, useState, useSyncExternalStore, type ReactNode } from "react";
import { live } from "@/lib/live";
import { useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import { setTheme, useTheme } from "@/lib/theme";
import type { Alert, NetworkSettings } from "@/lib/types";
import { cn } from "@/lib/utils";
import { useAction } from "./actions";
import { Login } from "./login";
import { Logo, Mark } from "./logo";
import { Button } from "./ui/button";
import { Menu, MenuItem, MenuLabel, MenuSeparator } from "./ui/menu";

interface Item {
  href: string;
  label: string;
  icon: LucideIcon;
  permission: string;
}

const NAVIGATION: { title?: string; items: Item[] }[] = [
  {
    items: [
      { href: "/", label: "Overview", icon: LayoutDashboard, permission: "monitoring.read" },
      { href: "/map/", label: "Infrastructure Map", icon: Map, permission: "roots.read" },
    ],
  },
  {
    title: "Minecraft",
    items: [
      { href: "/servers/", label: "Servers", icon: Server, permission: "instances.read" },
      { href: "/proxies/", label: "Proxies", icon: Waypoints, permission: "instances.read" },
      { href: "/groups/", label: "Groups", icon: Boxes, permission: "groups.read" },
      { href: "/backups/", label: "Backups", icon: Archive, permission: "instances.read" },
      { href: "/templates/", label: "Templates", icon: FileStack, permission: "templates.read" },
      { href: "/players/", label: "Players", icon: UsersRound, permission: "players.read" },
    ],
  },
  {
    title: "Infrastructure",
    items: [
      { href: "/roots/", label: "Roots", icon: Cpu, permission: "roots.read" },
      { href: "/nodes/", label: "Nodes", icon: Network, permission: "roots.read" },
      { href: "/monitoring/", label: "Monitoring", icon: Activity, permission: "monitoring.read" },
      { href: "/cloudflare/", label: "Cloudflare", icon: Cloud, permission: "modules.cloudflare.read" },
    ],
  },
  {
    title: "Administration",
    items: [
      { href: "/api-access/", label: "API Management", icon: KeyRound, permission: "tokens.write" },
      { href: "/users/", label: "Users & Permissions", icon: Users, permission: "users.read" },
      { href: "/audit/", label: "Audit Logs", icon: ScrollText, permission: "audit.read" },
      { href: "/settings/", label: "System Settings", icon: Settings, permission: "system.read" },
    ],
  },
];

export function Shell({ children }: { children: ReactNode }) {
  const { identity, failure, retry } = useSession();
  if (identity === null) {
    return <Login />;
  }
  if (!identity) {
    return (
      <main className="flex min-h-screen flex-col items-center justify-center gap-4 px-6 text-center">
        <Mark className={cn("size-10", !failure && "animate-pulse")} />
        {failure && (
          <>
            <p role="alert" className="text-sm">{failure.message}</p>
            <Button onClick={retry}>Try again</Button>
          </>
        )}
      </main>
    );
  }
  return <Frame>{children}</Frame>;
}

function Frame({ children }: { children: ReactNode }) {
  const pathname = usePathname();
  const [openAt, setOpenAt] = useState<string>();
  const open = openAt === pathname;
  useEffect(() => {
    const close = (event: KeyboardEvent) => event.key === "Escape" && setOpenAt(undefined);
    addEventListener("keydown", close);
    return () => removeEventListener("keydown", close);
  }, []);
  return (
    <div className="flex min-h-screen">
      <a href="#content" className="sr-only z-60 rounded bg-primary px-3 py-2 text-white focus:not-sr-only focus:fixed focus:top-2 focus:left-2">Skip to content</a>
      {open && <button type="button" aria-label="Close the navigation" className="fixed inset-0 z-30 bg-black/60 lg:hidden" onClick={() => setOpenAt(undefined)} />}
      <aside
        className={cn(
          "fixed inset-y-0 left-0 z-40 flex w-60 shrink-0 flex-col border-r border-line bg-surface transition-[translate,visibility] lg:visible lg:sticky lg:top-0 lg:h-screen lg:translate-x-0",
          !open && "invisible -translate-x-full",
        )}
      >
        <div className="flex h-14 items-center justify-between px-4">
          <Link href="/"><Logo /></Link>
          <Button variant="ghost" size="icon" aria-label="Close the navigation" className="lg:hidden" onClick={() => setOpenAt(undefined)}><X /></Button>
        </div>
        <Navigation pathname={pathname} />
        <Account />
      </aside>
      <div className="flex min-w-0 flex-1 flex-col">
        <div className="sticky top-0 z-20 flex h-14 items-center gap-3 border-b border-line bg-background/95 px-4 sm:px-8">
          <Button variant="ghost" size="icon" aria-label="Open the navigation" className="lg:hidden" onClick={() => setOpenAt(pathname)}><MenuIcon /></Button>
          <NetworkName />
          <div className="ml-auto flex items-center gap-4"><OpenAlerts /><Connection /></div>
        </div>
        <main id="content" className="min-w-0 flex-1"><Suspense>{children}</Suspense></main>
      </div>
    </div>
  );
}

function Navigation({ pathname }: { pathname: string }) {
  const { can } = useSession();
  return (
    <nav aria-label="Main" className="min-h-0 flex-1 space-y-5 overflow-y-auto px-3 py-3">
      {NAVIGATION.map((section) => {
        const items = section.items.filter((item) => can(item.permission));
        return items.length > 0 && (
          <div key={section.title ?? ""}>
            {section.title && <div className="mb-1 px-2.5 text-xs text-muted">{section.title}</div>}
            <ul className="space-y-0.5">
              {items.map(({ href, label, icon: Icon }) => {
                const active = href === "/" ? pathname === "/" : pathname.startsWith(href);
                return (
                  <li key={href}>
                    <Link
                      href={href}
                      aria-current={active ? "page" : undefined}
                      className={cn("flex items-center gap-2.5 rounded-md px-2.5 py-1.5 text-[13px] font-medium", active ? "bg-primary-soft text-primary-ink" : "text-muted hover:bg-hover hover:text-ink")}
                    >
                      <Icon className="size-4" aria-hidden />{label}
                    </Link>
                  </li>
                );
              })}
            </ul>
          </div>
        );
      })}
    </nav>
  );
}

function Account() {
  const { identity, signOut } = useSession();
  const { run } = useAction();
  const theme = useTheme();
  const router = useRouter();
  return (
    <div className="border-t border-line p-3">
      <Menu
        align="start"
        trigger={
          <button type="button" className="flex w-full items-center gap-2.5 rounded-md px-2.5 py-1.5 text-left hover:bg-hover">
            <span className="flex size-7 items-center justify-center rounded-full bg-raised"><UserRound className="size-4 text-muted" aria-hidden /></span>
            <span className="min-w-0 leading-tight">
              <span className="block truncate text-[13px] font-medium">{identity!.displayName || identity!.username}</span>
              <span className="block truncate text-xs text-muted">{identity!.roles.join(", ")}</span>
            </span>
          </button>
        }
      >
        <MenuLabel>Signed in as {identity!.username}</MenuLabel>
        <MenuItem onSelect={() => router.push("/account/")}><UserRound aria-hidden />Account and sessions</MenuItem>
        <MenuItem onSelect={() => setTheme(theme === "dark" ? "light" : "dark")}>
          {theme === "dark" ? <Sun aria-hidden /> : <Moon aria-hidden />}{theme === "dark" ? "Light theme" : "Dark theme"}
        </MenuItem>
        <MenuSeparator />
        <MenuItem onSelect={() => void run(signOut)}><LogOut aria-hidden />Sign out</MenuItem>
      </Menu>
    </div>
  );
}

function NetworkName() {
  const { can } = useSession();
  const { data } = useResource<NetworkSettings>(can("system.read") ? "/system/settings" : undefined);
  return <span className="truncate text-sm font-medium">{data?.name}</span>;
}

function OpenAlerts() {
  const { can } = useSession();
  const { data } = useResource<Alert[]>(can("monitoring.read") ? "/monitoring/alerts" : undefined);
  if (!data?.length) {
    return null;
  }
  const critical = data.some((a) => a.severity === "CRITICAL");
  return (
    <Link href="/monitoring/?tab=alerts" className={cn("rounded px-2 py-0.5 text-xs font-medium", critical ? "bg-bad-soft text-bad" : "bg-warn-soft text-warn")}>
      {data.length === 1 ? "1 open alert" : `${data.length} open alerts`}
    </Link>
  );
}

function Connection() {
  const status = useSyncExternalStore(live.onStatus, live.status, () => "connecting" as const);
  const text = { live: "Live", connecting: "Connecting", offline: "Reconnecting" }[status];
  return (
    <span className="flex items-center gap-1.5 text-xs text-muted" role="status" title={status === "live" ? "Changes appear as they happen" : "Content may be out of date"}>
      {status === "live" ? <Wifi className="size-3.5 text-good" aria-hidden /> : <WifiOff className="size-3.5 text-warn" aria-hidden />}{text}
    </span>
  );
}
