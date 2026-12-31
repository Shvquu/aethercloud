"use client";

import { CloudOff, FlaskConical, Plus, RefreshCw } from "lucide-react";
import { useState } from "react";
import { useAction } from "@/components/actions";
import { AccountForm, Accounts } from "@/components/cloudflare/accounts";
import { RecordForm } from "@/components/cloudflare/record-form";
import { Records } from "@/components/cloudflare/records";
import { MODULE } from "@/components/cloudflare/shared";
import { Spectrum } from "@/components/cloudflare/spectrum";
import { ChangeLog, Zones } from "@/components/cloudflare/zones";
import { Loaded, Page, TextLink } from "@/components/page";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Tabs } from "@/components/ui/tabs";
import { api } from "@/lib/api";
import { useParam } from "@/lib/params";
import { resources, useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { CloudflareOverview } from "@/lib/types";

export default function CloudflarePage() {
  const { can } = useSession();
  const { run, pending } = useAction();
  const overview = useResource<CloudflareOverview>(`${MODULE}/`, { every: 30_000 });
  const [tab, setTab] = useParam("tab", "dns");
  const [adding, setAdding] = useState<"record" | "account">();
  const { data, error } = overview;
  const close = () => setAdding(undefined);
  const zones = data?.accounts.some((a) => a.zones.length > 0) ?? false;
  const off = !data && (error?.status === 404 || error?.status === 409);
  return (
    <Page
      title="Cloudflare"
      description="DNS records and Spectrum applications that follow your network."
      actions={data && (
        <>
          {can("modules.cloudflare.write") && data.records.length > 0 && (
            <Button pending={pending} onClick={() => void run(async () => {
              await api.post(`${MODULE}/sync`);
              resources.invalidate(["/modules/cloudflare"]);
            }, "Everything was compared with Cloudflare")}><RefreshCw aria-hidden />Compare now</Button>
          )}
          {can("modules.cloudflare.accounts") && <Button variant={zones ? "secondary" : "primary"} onClick={() => setAdding("account")}><Plus aria-hidden />Connect account</Button>}
          {can("modules.cloudflare.write") && zones && <Button variant="primary" onClick={() => setAdding("record")}><Plus aria-hidden />Add policy</Button>}
        </>
      )}
    >
      {adding === "account" && <AccountForm onClose={close} />}
      {data && adding === "record" && <RecordForm accounts={data.accounts} onClose={close} />}
      {off ? <Off installed={error?.status === 409} /> : (
        <Loaded resource={overview} height="h-96">
          {(content) => (
            <>
              {content.dryRun && (
                <Card className="flex items-center gap-3 px-5 py-3.5 text-[13px]" role="status">
                  <FlaskConical className="size-4 shrink-0 text-warn" aria-hidden />
                  <p>Dry-run mode is on: policies are calculated and shown, but nothing changes at Cloudflare. Turn it off in the module&apos;s configuration in the <TextLink href="/settings/">System Settings</TextLink>.</p>
                </Card>
              )}
              {!zones && content.accounts.length === 0 ? (
                <Card className="px-5 py-10 text-center text-sm">
                  <p className="font-medium">Connect a Cloudflare account to start</p>
                  <p className="mx-auto mt-1 max-w-xl text-muted">AETHER then publishes the proxies that can take players and withdraws those that can&apos;t. It only changes records it created.</p>
                </Card>
              ) : (
                <Tabs
                  label="Cloudflare"
                  value={tab}
                  onChange={setTab}
                  tabs={[
                    { id: "dns", label: "DNS policies", content: <Records records={content.records} accounts={content.accounts} dryRun={content.dryRun} /> },
                    ...(content.spectrum ? [{ id: "spectrum", label: "Spectrum", content: <Spectrum apps={content.spectrumApps} accounts={content.accounts} /> }] : []),
                    ...(zones ? [{ id: "zones", label: "Zones", content: <Zones accounts={content.accounts} /> }] : []),
                    { id: "changes", label: "Changes", content: <ChangeLog /> },
                    { id: "accounts", label: "Accounts", content: <Accounts accounts={content.accounts} /> },
                  ]}
                />
              )}
            </>
          )}
        </Loaded>
      )}
    </Page>
  );
}

function Off({ installed }: { installed: boolean }) {
  const { can } = useSession();
  const { run, pending } = useAction();
  return (
    <Card className="px-5 py-12 text-center text-sm">
      <CloudOff className="mx-auto size-6 text-muted" aria-hidden />
      <p className="mt-3 font-medium">{installed ? "The Cloudflare module is turned off" : "The Cloudflare module is not installed"}</p>
      <p className="mx-auto mt-1 max-w-xl text-muted">
        {installed ? "It keeps DNS records in step with your proxies. Nothing happens at Cloudflare until you connect an account and add a policy." : "Put its jar into the modules folder of the controller and restart the controller."}
      </p>
      {installed && can("modules.write") && (
        <Button variant="primary" className="mt-4" pending={pending} onClick={() => void run(async () => {
          await api.post("/modules/cloudflare/enable");
          resources.invalidate(["/modules"]);
          await resources.refresh(`${MODULE}/`);
        }, "The Cloudflare module is on")}>Turn on</Button>
      )}
    </Card>
  );
}
