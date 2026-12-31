"use client";

import { ChevronRight, CloudOff, RotateCw } from "lucide-react";
import Link from "next/link";
import { useEffect, useSyncExternalStore, type ReactNode } from "react";
import type { ApiFailure } from "@/lib/api";
import { dateTime, since } from "@/lib/format";
import { cn } from "@/lib/utils";
import { Button } from "./ui/button";
import { Card } from "./ui/card";

interface PageProps {
  title: ReactNode;
  /** Name in the browser tab when `title` is not plain text. */
  name?: string;
  description?: ReactNode;
  parent?: { href: string; label: string };
  actions?: ReactNode;
  children: ReactNode;
}

export function Page({ title, name, description, parent, actions, children }: PageProps) {
  const tab = name ?? (typeof title === "string" ? title : undefined);
  useEffect(() => {
    document.title = tab ? `${tab} · AETHER CloudSystem` : "AETHER CloudSystem";
  }, [tab]);
  return (
    <div className="mx-auto w-full max-w-[1400px] space-y-5 px-4 py-6 sm:px-8">
      <header className="flex flex-wrap items-start justify-between gap-4">
        <div className="min-w-0">
          {parent && (
            <Link href={parent.href} className="mb-1 inline-flex items-center gap-1 text-[13px] text-muted hover:text-ink">
              {parent.label}<ChevronRight className="size-3.5" aria-hidden />
            </Link>
          )}
          <h1 className="flex flex-wrap items-center gap-3 text-xl font-semibold tracking-tight">{title}</h1>
          {description && <p className="mt-1 text-sm text-muted">{description}</p>}
        </div>
        {actions && <div className="flex flex-wrap items-center gap-2">{actions}</div>}
      </header>
      {children}
    </div>
  );
}

export const Skeleton = ({ className }: { className?: string }) => <div aria-hidden className={cn("animate-pulse rounded-md bg-raised", className)} />;

interface LoadedProps<T> {
  resource: { data?: T; error?: ApiFailure; refresh: () => Promise<void> };
  height?: string;
  children: (data: T) => ReactNode;
}

/** Shows the content of a resource, or why there is none. An error next to content that was loaded before is shown above it. */
export function Loaded<T>({ resource, height = "h-64", children }: LoadedProps<T>) {
  const { data, error, refresh } = resource;
  if (data === undefined && !error) {
    return <div role="status" aria-label="Loading"><Skeleton className={cn("w-full", height)} /></div>;
  }
  return (
    <>
      {error && (
        <Card className="flex items-center gap-4 px-5 py-4" role="alert">
          <CloudOff className="size-5 shrink-0 text-bad" aria-hidden />
          <div className="min-w-0 flex-1 text-sm">
            {error.message}
            {data !== undefined && <span className="block text-[13px] text-muted">The content below may be out of date.</span>}
          </div>
          <Button size="sm" onClick={() => void refresh()}><RotateCw aria-hidden />Try again</Button>
        </Card>
      )}
      {data !== undefined && children(data)}
    </>
  );
}

let now = 0;
let timer: ReturnType<typeof setInterval> | undefined;
const clocks = new Set<() => void>();

function watchClock(listener: () => void) {
  clocks.add(listener);
  timer ??= setInterval(() => {
    now = Date.now();
    clocks.forEach((c) => c());
  }, 10_000);
  return () => {
    clocks.delete(listener);
    if (clocks.size === 0) {
      clearInterval(timer);
      timer = undefined;
      now = 0;
    }
  };
}

/** The current time, updated every ten seconds. */
export const useNow = () => useSyncExternalStore(watchClock, () => (now ||= Date.now()), () => 0);

export function Ago({ at }: { at?: string }) {
  const time = useNow();
  return at ? <time dateTime={at} title={dateTime(at)}>{since(at, time)}</time> : <>never</>;
}

/** Names and values, for the details of one object. */
export function Facts({ items }: { items: [string, ReactNode][] }) {
  return (
    <dl className="grid grid-cols-[minmax(7rem,auto)_1fr] gap-x-6 gap-y-2.5 text-[13px]">
      {items.map(([name, value]) => (
        <div key={name} className="contents">
          <dt className="text-muted">{name}</dt>
          <dd className="min-w-0 break-words">{value === undefined || value === "" || value === null || value === false ? <span className="text-muted">–</span> : value}</dd>
        </div>
      ))}
    </dl>
  );
}

export const TextLink = ({ href, children }: { href: string; children: ReactNode }) => (
  <Link href={href} className="font-medium text-ink underline-offset-4 hover:text-primary-ink hover:underline">{children}</Link>
);
