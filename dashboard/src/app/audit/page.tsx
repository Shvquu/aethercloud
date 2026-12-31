"use client";

import Link from "next/link";
import { useState } from "react";
import { useAction } from "@/components/actions";
import { Loaded, Page } from "@/components/page";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Input } from "@/components/ui/form";
import { DataTable } from "@/components/ui/table";
import { api, url } from "@/lib/api";
import { dateTime } from "@/lib/format";
import { useParam } from "@/lib/params";
import { useResource } from "@/lib/resources";
import type { AuditEntry, Page as ResultPage } from "@/lib/types";

const LIMIT = 100;

export default function AuditPage() {
  const [actor, setActor] = useParam("actor");
  const [action, setAction] = useParam("action");
  return (
    <Page title="Audit Logs" description="Every change made through the API, the dashboard and the command line.">
      <form
        className="flex flex-wrap gap-2"
        onSubmit={(e) => {
          e.preventDefault();
          const form = new FormData(e.currentTarget);
          const [nextActor, nextAction] = [String(form.get("actor")).trim(), String(form.get("action")).trim()];
          if (nextActor !== actor) {
            setActor(nextActor);
          }
          if (nextAction !== action) {
            setAction(nextAction);
          }
        }}
      >
        <Input name="actor" aria-label="User" placeholder="User" defaultValue={actor} className="w-48" />
        <Input name="action" aria-label="Action" placeholder="Action, for example servers" defaultValue={action} className="w-64" />
        <Button type="submit">Filter</Button>
      </form>
      <Entries key={`${actor} ${action}`} actor={actor} action={action} />
    </Page>
  );
}

/** Links what is identified by its id, as far as it still exists the page behind the link shows it. */
function Target({ target }: { target?: string }) {
  if (!target) {
    return <span className="text-muted">–</span>;
  }
  const page = { srv: "servers", prx: "proxies", root: "roots", node: "nodes" }[target.slice(0, target.indexOf("_"))];
  return page ? <Link className="hover:text-primary-ink" href={`/${page}/view/?id=${target}`}>{target}</Link> : target;
}

function Entries({ actor, action }: { actor: string; action: string }) {
  const first = useResource<ResultPage<AuditEntry>>(url("/audit", { actor, action, limit: LIMIT }).slice("/api/v1".length));
  const [older, setOlder] = useState<ResultPage<AuditEntry>[]>([]);
  const { run, pending } = useAction();
  const last = older.at(-1) ?? first.data;
  const more = () => run(async () => {
    const next = await api.get<ResultPage<AuditEntry>>("/audit", { actor, action, before: last!.next, limit: LIMIT });
    setOlder((pages) => [...pages, next]);
  });
  return (
    <Loaded resource={first}>
      {(data) => (
        <Card className="overflow-hidden [&>div]:border-t-0">
          <DataTable
            label="Audit log"
            rows={[data, ...older].flatMap((p) => p.items)}
            rowKey={(e) => String(e.id)}
            empty="No entry matches."
            columns={[
              { id: "at", header: "Time", cell: (e) => <time dateTime={e.at} className="whitespace-nowrap text-muted tabular-nums">{dateTime(e.at)}</time> },
              { id: "actor", header: "User", cell: (e) => <span className="font-medium">{e.actor}</span> },
              { id: "action", header: "Action", cell: (e) => <code className="font-mono text-xs">{e.action}</code> },
              { id: "target", header: "Target", className: "max-w-60 break-all", cell: (e) => <Target target={e.target} /> },
              { id: "result", header: "Result", cell: (e) => e.success ? <Badge tone="good">Done</Badge> : <Badge tone="bad">Refused</Badge> },
              { id: "ip", header: "Address", cell: (e) => <span className="text-muted">{e.ip ?? "–"}</span> },
              { id: "details", header: "Details", className: "max-w-80", cell: (e) => e.details && Object.keys(e.details).length > 0 && <code className="font-mono text-xs break-all text-muted">{Object.entries(e.details).map(([k, v]) => `${k}: ${typeof v === "string" ? v : JSON.stringify(v)}`).join(", ")}</code> },
            ]}
          />
          {last?.next && <div className="border-t border-line p-3 text-center"><Button size="sm" pending={pending} onClick={() => void more()}>Show older entries</Button></div>}
        </Card>
      )}
    </Loaded>
  );
}
