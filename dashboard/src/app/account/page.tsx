"use client";

import { type FormEvent } from "react";
import { useAction } from "@/components/actions";
import { Ago, Facts, Loaded, Page } from "@/components/page";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Panel } from "@/components/ui/card";
import { Field, Input } from "@/components/ui/form";
import { DataTable } from "@/components/ui/table";
import { toast } from "@/components/ui/toast";
import { api, path } from "@/lib/api";
import { useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Session } from "@/lib/types";

/** Browser and system out of a user agent, as far as it says so. */
function client(userAgent?: string): string {
  if (!userAgent) {
    return "Unknown";
  }
  const browser = /(Edg|OPR|Firefox|Chrome|Safari)\/(\d+)?/.exec(userAgent);
  const system = /(Windows|Android|iPhone|iPad|Mac OS X|Linux)/.exec(userAgent);
  const name = { Edg: "Edge", OPR: "Opera" }[browser?.[1] ?? ""] ?? browser?.[1];
  return name ? name + (system ? ` on ${system[1] === "Mac OS X" ? "macOS" : system[1]}` : "") : userAgent;
}

export default function AccountPage() {
  const { identity } = useSession();
  const sessions = useResource<Session[]>("/auth/sessions");
  const { run, pending } = useAction();
  const changePassword = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const element = event.currentTarget;
    const form = new FormData(element);
    if (form.get("newPassword") !== form.get("repeated")) {
      toast.error("The new passwords are not the same");
      return;
    }
    if (await run(() => api.post("/auth/password", { currentPassword: form.get("currentPassword"), newPassword: form.get("newPassword") }), "Your password was changed")) {
      element.reset();
      void sessions.refresh();
    }
  };
  return (
    <Page title="Account and sessions">
      <div className="grid items-start gap-4 xl:grid-cols-2">
        <Panel title="Account">
          <Facts items={[
            ["Username", identity?.username],
            ["Display name", identity?.displayName],
            ["Roles", identity?.roles.join(", ")],
            ["Permissions", <span key="p" className="flex flex-wrap gap-1">{identity?.permissions.map((p) => <Badge key={p}>{p === "*" ? "Everything" : p}</Badge>)}</span>],
          ]} />
        </Panel>
        <Panel title="Password" description="Changing it signs you out everywhere else.">
          <form onSubmit={(e) => void changePassword(e)} className="space-y-4">
            <input type="text" name="username" autoComplete="username" value={identity?.username ?? ""} readOnly hidden />
            <Field label="Current password">{(id) => <Input id={id} name="currentPassword" type="password" autoComplete="current-password" required />}</Field>
            <Field label="New password" hint="At least 12 characters.">{(id) => <Input id={id} name="newPassword" type="password" autoComplete="new-password" minLength={12} required />}</Field>
            <Field label="Repeat the new password">{(id) => <Input id={id} name="repeated" type="password" autoComplete="new-password" minLength={12} required />}</Field>
            <Button type="submit" variant="primary" pending={pending}>Change password</Button>
          </form>
        </Panel>
      </div>
      <Panel title="Sessions" description="Where you are signed in." flush>
        <Loaded resource={sessions}>
          {(data) => (
            <DataTable
              label="Sessions"
              rows={data}
              rowKey={(s) => s.id}
              sort={{ column: "seen", descending: true }}
              empty="There are no sessions."
              columns={[
                { id: "client", header: "Browser", cell: (s) => <span className="inline-flex items-center gap-2 font-medium" title={s.userAgent}>{client(s.userAgent)}{s.current && <Badge tone="good">This one</Badge>}</span> },
                { id: "ip", header: "Address", cell: (s) => s.ip ?? "–" },
                { id: "created", header: "Signed in", cell: (s) => <span className="text-muted"><Ago at={s.createdAt} /></span> },
                { id: "seen", header: "Last active", sort: (s) => s.lastSeenAt, cell: (s) => <span className="text-muted"><Ago at={s.lastSeenAt} /></span> },
                { id: "expires", header: "Ends", cell: (s) => <span className="text-muted"><Ago at={s.expiresAt} /></span> },
                {
                  id: "actions", header: "", align: "right",
                  cell: (s) => !s.current && <Button size="sm" pending={pending} onClick={() => void run(async () => {
                    await api.delete(path("auth", "sessions", s.id));
                    await sessions.refresh();
                  }, "The session was ended")}>End session</Button>,
                },
              ]}
            />
          )}
        </Loaded>
      </Panel>
    </Page>
  );
}
