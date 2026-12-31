"use client";

import { useCallback, useEffect, useMemo, useSyncExternalStore } from "react";
import { api, type ApiFailure } from "./api";
import { live } from "./live";
import type { CloudEvent } from "./types";

export interface Resource<T> {
  data?: T;
  error?: ApiFailure;
  loading: boolean;
}

interface Entry extends Resource<unknown> {
  listeners: Set<() => void>;
  snapshot: Resource<unknown>;
  request?: AbortController;
  timer?: ReturnType<typeof setTimeout>;
  stale: boolean;
}

const IDLE: Resource<never> = { loading: false };
const LOADING: Resource<never> = { loading: true };

/** Changes tend to arrive in groups, for example when several servers start, and are answered with one request. */
const REFRESH_DELAY = 400;

/** The paths whose content a cloud event changes. A path also covers everything below it. */
const CHANGES: Record<string, string[]> = {
  NodeConnected: ["/roots", "/nodes", "/system"],
  NodeDisconnected: ["/roots", "/nodes", "/system"],
  RootChanged: ["/roots", "/nodes", "/root-groups", "/system"],
  ServerCreated: ["/servers", "/proxies", "/groups", "/proxy-groups", "/roots", "/system/statistics"],
  ServerDeleted: ["/servers", "/proxies", "/groups", "/proxy-groups", "/roots", "/system/statistics"],
  InstanceStateChanged: ["/servers", "/proxies", "/groups", "/proxy-groups", "/roots", "/nodes", "/monitoring/crashes"],
  ProxyStatusChanged: ["/proxies"],
  PlayerConnected: ["/players", "/servers", "/proxies"],
  PlayerDisconnected: ["/players", "/servers", "/proxies"],
  PlayerSwitchedServer: ["/players", "/servers", "/proxies"],
  ResourceUsageChanged: ["/roots", "/servers", "/proxies", "/monitoring/metrics"],
  AlertOpened: ["/monitoring/alerts", "/system/status"],
  AlertResolved: ["/monitoring/alerts", "/system/status"],
  BackupChanged: ["/backups", "/servers", "/proxies"],
  BackupDeleted: ["/backups", "/servers", "/proxies"],
  "cloudflare.DnsChanged": ["/modules/cloudflare"],
  "cloudflare.StatusChanged": ["/modules/cloudflare"],
  "cloudflare.PolicyRemoved": ["/modules/cloudflare"],
};
const CONFIGURATION: Record<string, string[]> = {
  group: ["/groups", "/proxy-groups"],
  template: ["/templates"],
  settings: ["/system/settings"],
};

/** Parts of a path that never change with an event: reading them again would discard what the person works on. */
const UNAFFECTED = /\/(files|logs|versions)(\/|\?|$)/;

export class ResourceStore {
  private readonly entries = new Map<string, Entry>();

  constructor(private readonly load: (key: string, signal: AbortSignal) => Promise<unknown>) {}

  subscribe(key: string, listener: () => void): () => void {
    let entry = this.entries.get(key);
    if (!entry) {
      entry = { listeners: new Set(), snapshot: LOADING, loading: true, stale: true };
      this.entries.set(key, entry);
    }
    entry.listeners.add(listener);
    if (entry.stale && !entry.request) {
      void this.fetch(key, entry);
    }
    return () => {
      entry.listeners.delete(listener);
      if (entry.listeners.size === 0) {
        // The last content stays for a quick return to the page, and is loaded again then.
        entry.stale = true;
        clearTimeout(entry.timer);
        entry.timer = undefined;
      }
    };
  }

  snapshot(key: string): Resource<unknown> {
    return this.entries.get(key)?.snapshot ?? LOADING;
  }

  set(key: string, data: unknown): void {
    const entry = this.entries.get(key);
    if (entry) {
      this.update(entry, { data, loading: false });
    }
  }

  async refresh(key: string): Promise<void> {
    const entry = this.entries.get(key);
    if (entry) {
      await this.fetch(key, entry);
    }
  }

  /** Loads everything again that is shown and lies under one of the paths. */
  invalidate(paths: string[]): void {
    for (const [key, entry] of this.entries) {
      if (UNAFFECTED.test(key) || !paths.some((p) => key === p || key.startsWith(p + "/") || key.startsWith(p + "?"))) {
        continue;
      }
      if (entry.listeners.size === 0) {
        entry.stale = true;
      } else if (!entry.timer) {
        entry.timer = setTimeout(() => {
          entry.timer = undefined;
          void this.fetch(key, entry);
        }, REFRESH_DELAY);
      }
    }
  }

  handle(event: CloudEvent): void {
    if (event.type === "ResourceUsageChanged") {
      this.set("/system/statistics", event.data);
    }
    const kind = (event.data as { kind?: string } | undefined)?.kind;
    this.invalidate(event.type === "CloudConfigurationChanged" ? (CONFIGURATION[kind ?? ""] ?? []) : (CHANGES[event.type] ?? []));
  }

  refreshAll(): void {
    for (const [key, entry] of this.entries) {
      if (entry.listeners.size > 0 && !UNAFFECTED.test(key)) {
        void this.fetch(key, entry);
      }
    }
  }

  clear(): void {
    this.entries.forEach((entry) => {
      entry.request?.abort();
      clearTimeout(entry.timer);
    });
    this.entries.clear();
  }

  private async fetch(key: string, entry: Entry): Promise<void> {
    entry.request?.abort();
    const request = new AbortController();
    entry.request = request;
    entry.stale = false;
    if (entry.snapshot.error) {
      this.update(entry, { data: entry.snapshot.data, loading: true });
    }
    try {
      const data = await this.load(key, request.signal);
      if (entry.request === request) {
        this.update(entry, { data, loading: false });
      }
    } catch (error) {
      if (entry.request === request && !request.signal.aborted) {
        // What was loaded before stays visible next to the error.
        this.update(entry, { data: entry.snapshot.data, error: error as ApiFailure, loading: false });
      }
    } finally {
      if (entry.request === request) {
        entry.request = undefined;
      }
    }
  }

  private update(entry: Entry, resource: Resource<unknown>): void {
    entry.snapshot = resource;
    entry.listeners.forEach((listener) => listener());
  }
}

export const resources = new ResourceStore((key, signal) => api.get(key, undefined, signal));

/** The content of a path of the API. It follows cloud events; a path of `undefined` loads nothing. */
export function useResource<T>(target: string | undefined, options: { every?: number } = {}): Resource<T> & { refresh: () => Promise<void> } {
  const subscribe = useCallback((listener: () => void) => (target ? resources.subscribe(target, listener) : () => {}), [target]);
  const snapshot = useCallback(() => (target ? resources.snapshot(target) : IDLE), [target]);
  const resource = useSyncExternalStore(subscribe, snapshot, () => (target ? LOADING : IDLE)) as Resource<T>;
  const refresh = useCallback(async () => {
    if (target) {
      await resources.refresh(target);
    }
  }, [target]);
  const { every } = options;
  useEffect(() => {
    if (every && target) {
      const timer = setInterval(() => void resources.refresh(target), every);
      return () => clearInterval(timer);
    }
  }, [every, target]);
  return useMemo(() => ({ ...resource, refresh }), [resource, refresh]);
}

export function connectResources(): () => void {
  const stop = [live.onEvent((event) => resources.handle(event)), live.onReopen(() => resources.refreshAll())];
  live.start();
  return () => {
    stop.forEach((s) => s());
    live.stop();
    resources.clear();
  };
}
