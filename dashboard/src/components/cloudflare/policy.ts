import type { DnsPolicy, DnsType } from "@/lib/types";

/** What the form edits. Lists stay text while they are typed. */
export interface PolicyDraft {
  id?: string;
  zone: string;
  name: string;
  type: DnsType;
  purpose: DnsPolicy["purpose"];
  source: "proxies" | "fixed";
  enabled: boolean;
  values: string;
  proxyGroup: string;
  port?: number;
  anyPort: boolean;
  maxValues?: number;
  whenEmpty: DnsPolicy["whenEmpty"];
  fallback: string;
  withdrawDelaySeconds?: number;
  probe: boolean;
  proxied: boolean;
  ttl?: number;
  service: string;
  priority?: number;
  weight?: number;
  description: string;
}

export const canFollowProxies = (type: DnsType) => type === "A" || type === "AAAA" || type === "SRV";
export const canBeProxied = (draft: PolicyDraft) =>
  (draft.type === "A" || draft.type === "AAAA" || draft.type === "CNAME") && draft.source === "fixed" && draft.purpose !== "MINECRAFT" && draft.purpose !== "PROXY";

export function draftOf(policy: DnsPolicy | undefined, zone: string): PolicyDraft {
  if (!policy) {
    return {
      zone, name: "", type: "SRV", purpose: "MINECRAFT", source: "proxies", enabled: true, values: "", proxyGroup: "", port: 25565, anyPort: false, whenEmpty: "KEEP",
      fallback: "", withdrawDelaySeconds: 30, probe: false, proxied: false, service: "_minecraft._tcp", priority: 0, weight: 0, description: "",
    };
  }
  return {
    ...policy,
    zone: `${policy.account}/${policy.zoneId}`,
    source: policy.proxyGroup ? "proxies" : "fixed",
    values: policy.values.join("\n"),
    fallback: policy.fallback.join("\n"),
    proxyGroup: policy.proxyGroup ?? "",
    port: policy.port || 25565,
    anyPort: policy.port === 0,
    maxValues: policy.maxValues || undefined,
    ttl: policy.ttl === 1 ? undefined : policy.ttl,
    service: policy.service ?? "_minecraft._tcp",
  };
}

/** One value per line; commas separate as well, except in texts. */
export const lines = (text: string, type: DnsType) => text.split(type === "TXT" ? "\n" : /[\s,]+/).map((line) => line.trim()).filter(Boolean);

/** Accepts `play`, `play.example.com` and an empty name for the zone itself. */
export function completeName(name: string, zone: string): string {
  const typed = name.trim().replace(/\.$/, "").toLowerCase();
  if (typed === "" || typed === "@" || typed === zone) {
    return zone;
  }
  return typed.endsWith(`.${zone}`) ? typed : `${typed}.${zone}`;
}

export function requestOf(draft: PolicyDraft, zoneName: string) {
  const [account, zoneId] = draft.zone.split("/");
  const proxies = draft.source === "proxies" && canFollowProxies(draft.type);
  const dynamic = proxies || draft.probe;
  return {
    id: draft.id,
    account,
    zoneId,
    zone: zoneName,
    name: completeName(draft.name, zoneName),
    type: draft.type,
    purpose: draft.purpose,
    enabled: draft.enabled,
    ttl: draft.ttl ?? (proxies ? undefined : 1),
    proxied: canBeProxied(draft) && draft.proxied,
    description: draft.description,
    values: proxies ? [] : lines(draft.values, draft.type),
    service: draft.type === "SRV" ? draft.service : undefined,
    priority: draft.type === "SRV" ? draft.priority : undefined,
    weight: draft.type === "SRV" ? draft.weight : undefined,
    port: draft.type === "A" || draft.type === "AAAA" ? (draft.anyPort && !draft.probe ? 0 : draft.port) : undefined,
    proxyGroup: proxies ? draft.proxyGroup : undefined,
    maxValues: proxies ? draft.maxValues : undefined,
    whenEmpty: dynamic ? draft.whenEmpty : undefined,
    fallback: dynamic && draft.whenEmpty === "FALLBACK" ? lines(draft.fallback, draft.type) : [],
    withdrawDelaySeconds: dynamic ? draft.withdrawDelaySeconds : undefined,
    probe: canFollowProxies(draft.type) && draft.probe,
  };
}
