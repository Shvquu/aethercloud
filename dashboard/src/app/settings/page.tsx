"use client";

import { useState, type FormEvent } from "react";
import { useAction, useConfirm } from "@/components/actions";
import { Ago, Facts, Loaded, Page } from "@/components/page";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Panel } from "@/components/ui/card";
import { Dialog } from "@/components/ui/dialog";
import { Field, Input, NumberInput, Switch, Textarea } from "@/components/ui/form";
import { api, path } from "@/lib/api";
import { label } from "@/lib/format";
import { resources, useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Module, NetworkSettings, SystemStatus, SystemVersion } from "@/lib/types";

export default function SettingsPage() {
  const { can } = useSession();
  const settings = useResource<NetworkSettings>("/system/settings");
  return (
    <Page title="System Settings">
      <div className="grid items-start gap-4 xl:grid-cols-2">
        <Loaded resource={settings}>{(data) => <Network key={JSON.stringify(data)} settings={data} />}</Loaded>
        <Controller />
      </div>
      {can("modules.read") && <Modules />}
    </Page>
  );
}

function Network({ settings }: { settings: NetworkSettings }) {
  const { can } = useSession();
  const { run, pending } = useAction();
  const [draft, setDraft] = useState(settings);
  const write = can("system.write");
  const submit = (event: FormEvent) => {
    event.preventDefault();
    void run(async () => {
      await api.put("/system/settings", draft);
      await resources.refresh("/system/settings");
    }, "The settings were saved");
  };
  return (
    <Panel title="Network">
      <form onSubmit={submit} className="space-y-4">
        <Field label="Name of the network">{(id) => <Input id={id} required maxLength={64} disabled={!write} value={draft.name} onChange={(e) => setDraft({ ...draft, name: e.target.value })} />}</Field>
        <Field label="Seconds between measurements" hint="How often nodes report CPU, memory and players.">
          {(id) => <NumberInput id={id} min={1} max={60} required disabled={!write} value={draft.statsIntervalSeconds} onChange={(v) => setDraft({ ...draft, statsIntervalSeconds: v ?? 5 })} />}
        </Field>
        <Switch
          label="Accept the Minecraft EULA"
          hint={<>Servers start only after you agree to the <a className="underline" href="https://aka.ms/MinecraftEULA" target="_blank" rel="noreferrer">Minecraft End User License Agreement</a>.</>}
          checked={draft.eulaAccepted}
          onChange={(eulaAccepted) => setDraft({ ...draft, eulaAccepted })}
          disabled={!write}
        />
        {write && <Button type="submit" variant="primary" pending={pending}>Save</Button>}
      </form>
    </Panel>
  );
}

function Controller() {
  const status = useResource<SystemStatus>("/system/status", { every: 15_000 });
  const version = useResource<SystemVersion>("/system/version");
  return (
    <Panel title="Controller">
      <Loaded resource={status} height="h-40">
        {(data) => (
          <Facts items={[
            ["Version", data.version],
            ["Health", label(data.health)],
            ["Role", data.leader ? "Leader" : "Standby"],
            ["Identifier", <code key="i" className="font-mono text-xs">{data.controllerId}</code>],
            ["Running since", <Ago key="a" at={data.startedAt} />],
            ...Object.entries(data.components).map(([name, state]): [string, string] => [label(name), label(state)]),
            ["Minecraft versions", version.data?.minecraftVersions.join(", ")],
          ]} />
        )}
      </Loaded>
    </Panel>
  );
}

function Modules() {
  const { can } = useSession();
  const modules = useResource<Module[]>("/modules");
  const { run, pending } = useAction();
  const [dialog, confirm] = useConfirm();
  const [editing, setEditing] = useState<Module>();
  const toggle = (module: Module) => {
    const enable = module.state !== "ENABLED";
    const work = () => run(async () => {
      await api.post(`${path("modules", module.id)}/${enable ? "enable" : "disable"}`);
      await resources.refresh("/modules");
    }, `${module.name} is ${enable ? "enabled" : "disabled"}`);
    if (enable) {
      void work();
    } else {
      confirm({ title: `Disable ${module.name}?`, text: "Its functions stop working for everyone. Its settings and data are kept.", action: "Disable", confirm: work });
    }
  };
  return (
    <Panel title="Modules" description="Extensions of the controller. They are installed as files in its modules folder." flush>
      {dialog}
      {editing && <ModuleConfig module={editing} onClose={() => setEditing(undefined)} />}
      <Loaded resource={modules}>
        {(data) => data.length === 0 ? <p className="border-t border-line px-5 py-8 text-center text-sm text-muted">No module is installed.</p> : (
          <ul className="divide-y divide-line border-t border-line">
            {data.map((module) => (
              <li key={module.id} className="flex flex-wrap items-center gap-4 px-5 py-3.5 text-[13px]">
                <div className="min-w-0 flex-1 basis-64">
                  <span className="font-medium">{module.name}</span> <span className="text-muted">{module.version}</span>
                  {module.description && <p className="text-muted">{module.description}</p>}
                  {module.error && <p className="text-bad">{module.error}</p>}
                </div>
                <Badge tone={module.state === "ENABLED" ? "good" : module.state === "FAILED" ? "bad" : "neutral"}>{module.state === "INSTALLED" ? "Disabled" : label(module.state)}</Badge>
                {can("modules.write") && (
                  <span className="flex gap-2">
                    <Button size="sm" onClick={() => setEditing(module)}>Configure</Button>
                    <Button size="sm" pending={pending} onClick={() => toggle(module)}>{module.state === "ENABLED" ? "Disable" : "Enable"}</Button>
                  </span>
                )}
              </li>
            ))}
          </ul>
        )}
      </Loaded>
    </Panel>
  );
}

function ModuleConfig({ module, onClose }: { module: Module; onClose: () => void }) {
  const { run, pending } = useAction();
  const [text, setText] = useState(JSON.stringify(module.config ?? {}, null, 2));
  const [error, setError] = useState<string>();
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    let config: unknown;
    try {
      config = JSON.parse(text);
    } catch (failure) {
      setError((failure as Error).message);
      return;
    }
    if (await run(async () => {
      await api.put(`${path("modules", module.id)}/config`, config);
      await resources.refresh("/modules");
    }, `${module.name} was configured`)) {
      onClose();
    }
  };
  return (
    <Dialog
      open
      onClose={onClose}
      wide
      title={`Configure ${module.name}`}
      description="Hidden values stay as they are unless you replace them."
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="module" variant="primary" pending={pending}>Save</Button></>}
    >
      <form id="module" onSubmit={submit}>
        <Field label="Configuration (JSON)" error={error}>{(id) => <Textarea id={id} spellCheck={false} aria-invalid={!!error} className="min-h-72 font-mono text-[13px]" value={text} onChange={(e) => { setText(e.target.value); setError(undefined); }} />}</Field>
      </form>
    </Dialog>
  );
}
