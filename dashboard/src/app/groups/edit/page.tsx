"use client";

import { useRouter } from "next/navigation";
import { useState, type FormEvent, type ReactNode } from "react";
import { useAction, useConfirm } from "@/components/actions";
import { Loaded, Page } from "@/components/page";
import { Messages, ProxyLookEditor } from "@/components/proxy-look";
import { Button } from "@/components/ui/button";
import { Panel } from "@/components/ui/card";
import { Field, Input, ListInput, NumberInput, PairsInput, Select, Switch, Textarea } from "@/components/ui/form";
import { api, path } from "@/lib/api";
import { useParam } from "@/lib/params";
import { resources, useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Group, InstanceKind, Root, RootGroup, SystemVersion, Template } from "@/lib/types";

/** The controller fills in the defaults for everything that is left out. */
type Draft = Partial<Omit<Group, "scaling" | "recovery" | "routing" | "placement" | "resources" | "ports" | "backup">> & {
  scaling: Partial<Group["scaling"]>;
  recovery: Partial<Group["recovery"]>;
  routing: Partial<Group["routing"]>;
  placement: Partial<Group["placement"]>;
  resources: Partial<Group["resources"]>;
  ports?: { start: number; end: number };
  backup?: Partial<NonNullable<Group["backup"]>>;
};

const SERVER_STRATEGIES = { "lowest-players": "Fewest players", "least-loaded": "Lowest load", "round-robin": "In turn", priority: "Highest priority first" };

export default function GroupPage() {
  const [name] = useParam("name");
  const [kindParam] = useParam("kind", "SERVER");
  const kind: InstanceKind = kindParam === "PROXY" ? "PROXY" : "SERVER";
  const collection = kind === "PROXY" ? "proxy-groups" : "groups";
  const resource = useResource<Group>(name ? path(collection, name) : undefined);
  const title = name || (kind === "PROXY" ? "New proxy group" : "New server group");
  const initial: Draft = { type: kind === "PROXY" ? "VELOCITY" : "PAPER", scaling: {}, recovery: {}, routing: {}, placement: {}, resources: {}, minServers: 1, maxServers: 1 };
  return (
    <Page parent={{ href: "/groups/", label: "Groups" }} title={title} description="Changes to memory, templates and Java options reach instances at their next start.">
      {name
        ? <Loaded resource={resource} height="h-96">{(group) => <Editor key={name} kind={kind} collection={collection} initial={group} existing={group} />}</Loaded>
        : <Editor key={kind} kind={kind} collection={collection} initial={initial} />}
    </Page>
  );
}

const Section = ({ title, description, children }: { title: string; description?: string; children: ReactNode }) => (
  <Panel title={title} description={description}><div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-3">{children}</div></Panel>
);

function Editor({ kind, collection, initial, existing }: { kind: InstanceKind; collection: string; initial: Draft; existing?: Group }) {
  const { can } = useSession();
  const router = useRouter();
  const { run, pending } = useAction();
  const [dialog, confirm] = useConfirm();
  const [draft, setDraft] = useState<Draft>(initial);
  const version = useResource<SystemVersion>("/system/version");
  const roots = useResource<Root[]>(can("roots.read") ? "/roots" : undefined);
  const rootGroups = useResource<RootGroup[]>(can("roots.read") ? "/root-groups" : undefined);
  const templates = useResource<Template[]>(can("templates.read") ? "/templates" : undefined);
  const proxy = kind === "PROXY";
  const editable = can("groups.write");

  const set = (change: Partial<Draft>) => setDraft((d) => ({ ...d, ...change }));
  const scaling = (change: Draft["scaling"]) => setDraft((d) => ({ ...d, scaling: { ...d.scaling, ...change } }));
  const recovery = (change: Draft["recovery"]) => setDraft((d) => ({ ...d, recovery: { ...d.recovery, ...change } }));
  const routing = (change: Draft["routing"]) => setDraft((d) => ({ ...d, routing: { ...d.routing, ...change } }));
  const placement = (change: Draft["placement"]) => setDraft((d) => ({ ...d, placement: { ...d.placement, ...change } }));
  const backup = (change: NonNullable<Draft["backup"]>) => setDraft((d) => ({ ...d, backup: { ...d.backup, ...change } }));
  const limits = (change: Draft["resources"]) => setDraft((d) => ({ ...d, resources: { ...d.resources, ...change } }));

  const save = async (setFilesAside: boolean) => {
    // Only persistent groups can have scheduled backups.
    const group = draft.persistent ? draft : { ...draft, backup: { ...draft.backup, intervalHours: 0 } };
    const done = await run(async () => {
      if (existing) {
        await api.put(path(collection, existing.name), group, setFilesAside ? { setFilesAside } : {});
      } else {
        await api.post(`/${collection}`, group);
      }
      resources.invalidate([`/${collection}`]);
    }, `${draft.name} was ${existing ? "saved" : "created"}`);
    if (done && !existing) {
      router.push("/groups/");
    }
    return done;
  };

  const submit = (event: FormEvent) => {
    event.preventDefault();
    if (existing?.persistent && !draft.persistent) {
      confirm({
        title: `Stop keeping the files of ${existing.name}?`,
        text: "Instances of this group begin with fresh files at their next start, also after a crash. Until then nothing changes. Their worlds and other files are not deleted: they are moved to the directory “discarded” on the root. Scheduled backups end, and existing ones stay.",
        action: "Save and start fresh",
        confirm: () => save(true),
      });
    } else {
      void save(false);
    }
  };

  return (
    <form onSubmit={submit}>
      {dialog}
      <fieldset disabled={!editable} className="space-y-4">
        <Section title="General">
          <Field label="Name" hint={`Instances are called ${draft.name || "Name"}-1, ${draft.name || "Name"}-2 and so on.`}>
            {(id) => <Input id={id} required maxLength={32} pattern="[A-Za-z0-9_\-]+" title="Letters, digits, - and _" disabled={!!existing} value={draft.name ?? ""} onChange={(e) => set({ name: e.target.value })} />}
          </Field>
          {!proxy && (
            <Field label="Software">
              {(id) => (
                <Select id={id} value={draft.type} onChange={(e) => set({ type: e.target.value as Group["type"] })}>
                  <option value="PAPER">Paper</option><option value="PURPUR">Purpur</option><option value="CUSTOM">Paper-compatible, from a template</option>
                </Select>
              )}
            </Field>
          )}
          <Field label={proxy ? "Velocity version" : "Minecraft version"} hint={proxy ? "latest, or a version such as 3.4.0. This does not depend on the version of the servers." : undefined}>
            {(id) => (
              <>
                <Input id={id} required list={proxy ? undefined : "minecraft-versions"} placeholder={proxy ? "latest" : undefined} value={draft.minecraftVersion ?? (proxy ? "latest" : "")} onChange={(e) => set({ minecraftVersion: e.target.value.trim() })} />
                {!proxy && <datalist id="minecraft-versions">{version.data?.minecraftVersions.toReversed().map((v) => <option key={v}>{v}</option>)}</datalist>}
              </>
            )}
          </Field>
          <Field label="Build" hint="Empty for the newest stable build.">{(id) => <NumberInput id={id} min={1} value={draft.build} onChange={(build) => set({ build })} />}</Field>
          <Field label="Description" className="sm:col-span-2">{(id) => <Input id={id} value={draft.description ?? ""} onChange={(e) => set({ description: e.target.value })} />}</Field>
        </Section>

        <Section title="Size" description="How many instances run, and what each of them may use.">
          <Field label="Instances that always run">{(id) => <NumberInput id={id} min={0} max={1000} required value={draft.minServers} onChange={(v) => set({ minServers: v, maxServers: Math.max(v ?? 0, draft.maxServers ?? 1) })} />}</Field>
          <Field label="Most instances">{(id) => <NumberInput id={id} min={Math.max(1, draft.minServers ?? 1)} max={1000} required value={draft.maxServers} onChange={(maxServers) => set({ maxServers })} />}</Field>
          <Field label="Player slots per instance" hint="100 by default.">{(id) => <NumberInput id={id} min={1} max={10000} value={draft.scaling.maxPlayers} onChange={(maxPlayers) => scaling({ maxPlayers })} />}</Field>
          <Field label="Heap at start (MB)">{(id) => <NumberInput id={id} min={128} value={draft.memory?.min} onChange={(min) => set({ memory: { min: min ?? 0, max: draft.memory?.max ?? Math.max(min ?? 0, proxy ? 512 : 2048) } })} />}</Field>
          <Field label="Largest heap (MB)" hint={proxy ? "512 by default." : "2048 by default."}>{(id) => <NumberInput id={id} min={128} value={draft.memory?.max} onChange={(max) => set({ memory: max === undefined ? undefined : { min: Math.min(draft.memory?.min ?? 512, max), max } })} />}</Field>
          <Field label="Memory limit (MB)" hint="Heap plus what Java needs besides it. Empty to calculate it.">{(id) => <NumberInput id={id} min={draft.memory?.max ?? 128} value={draft.resources.ramLimit} onChange={(ramLimit) => limits({ ramLimit })} />}</Field>
          <Field label="CPU cores" hint={`${proxy ? 1 : 2} by default.`}>{(id) => <NumberInput id={id} min={0.1} step="any" value={draft.resources.cpuLimit} onChange={(cpuLimit) => limits({ cpuLimit })} />}</Field>
          <Field label="Disk reserved (MB)" hint="1024 by default.">{(id) => <NumberInput id={id} min={1} value={draft.resources.diskMb} onChange={(diskMb) => limits({ diskMb })} />}</Field>
        </Section>

        <Panel title="Automatic scaling">
          <div className="space-y-4">
            <Switch label="Start and stop instances as needed" checked={draft.scaling.enabled ?? false} onChange={(enabled) => scaling({ enabled })} disabled={!editable} />
            {draft.scaling.enabled && (
              <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
                <Field label="Start another above (%)" hint="Share of player slots in use. 80 by default.">{(id) => <NumberInput id={id} min={1} max={100} value={draft.scaling.scaleUpThreshold} onChange={(scaleUpThreshold) => scaling({ scaleUpThreshold })} />}</Field>
                <Field label="Stop one below (%)" hint="20 by default.">{(id) => <NumberInput id={id} min={0} max={99} value={draft.scaling.scaleDownThreshold} onChange={(scaleDownThreshold) => scaling({ scaleDownThreshold })} />}</Field>
                <Field label="Start another above CPU (%)" hint="0 to ignore the CPU.">{(id) => <NumberInput id={id} min={0} max={100} value={draft.scaling.cpuThreshold} onChange={(cpuThreshold) => scaling({ cpuThreshold })} />}</Field>
                <Field label="Pause between steps (s)" hint="60 by default.">{(id) => <NumberInput id={id} min={5} value={draft.scaling.cooldownSeconds} onChange={(cooldownSeconds) => scaling({ cooldownSeconds })} />}</Field>
              </div>
            )}
          </div>
        </Panel>

        <Section title={proxy ? "Reachability" : "Players"} description={proxy ? "How this group is used when another proxy is needed, for example before a restart." : "How players get to the servers of this group."}>
          <Field label={proxy ? "Choose a proxy by" : "Choose a server by"}>
            {(id) => proxy
              ? <Input id={id} list="proxy-strategies" placeholder="lowest-players" value={draft.routing.strategy ?? ""} onChange={(e) => routing({ strategy: e.target.value || undefined })} />
              : <Input id={id} list="server-strategies" placeholder="lowest-players" value={draft.routing.strategy ?? ""} onChange={(e) => routing({ strategy: e.target.value || undefined })} />}
          </Field>
          <Field label="Priority" hint="Groups with a higher number are tried first.">{(id) => <NumberInput id={id} value={draft.routing.priority} onChange={(priority) => routing({ priority })} />}</Field>
          <Field label="Fallback groups" hint="Tried in this order when no instance is free. Separated by commas.">{(id) => <ListInput id={id} value={draft.routing.fallbackGroups ?? []} onChange={(fallbackGroups) => routing({ fallbackGroups })} />}</Field>
          {!proxy && <Switch label="Players join here" hint="New players and players without a server get to this group." checked={draft.routing.initial ?? false} onChange={(initialGroup) => routing({ initial: initialGroup })} disabled={!editable} />}
          <datalist id="server-strategies">{Object.entries(SERVER_STRATEGIES).map(([value, text]) => <option key={value} value={value}>{text}</option>)}</datalist>
          <datalist id="proxy-strategies">{["least-connections", "lowest-players", "priority", "health", "geographic", "round-robin"].map((s) => <option key={s} value={s} />)}</datalist>
        </Section>

        <Section title="Maintenance" description="Switched on and off in the list of groups. Only players with the permission aether.maintenance.bypass can join then.">
          <Switch label="Players have to leave when it begins" hint={proxy ? "They are disconnected with the message below. Otherwise they can stay until they leave." : "They are moved to the fallback groups with the message below. Otherwise they can stay until they leave."}
            checked={draft.kickAtMaintenance ?? true} onChange={(kickAtMaintenance) => set({ kickAtMaintenance })} disabled={!editable} />
        </Section>
        <Messages kind={kind} value={draft.messages ?? {}} onChange={(messages) => set({ messages })} />
        {proxy && <ProxyLookEditor value={draft.proxy ?? { tablist: { intervalSeconds: 5, pages: [] }, motd: [], maintenanceMotd: [] }} onChange={(look) => set({ proxy: look })} />}

        <Section title="Content" description="Templates are copied in this order, later ones win.">
          <Field label="Templates" hint={templates.data ? `Available: ${templates.data.map((t) => t.name).join(", ") || "none yet"}` : undefined}>{(id) => <ListInput id={id} value={draft.templates ?? []} onChange={(value) => set({ templates: value })} />}</Field>
          <Switch label="Keep files between starts" hint={existing && !existing.persistent && draft.persistent
            ? "Instances keep the files they have now, and stay on their root."
            : existing?.persistent && !draft.persistent
              ? "Instances begin with fresh files at their next start. The previous ones are moved to “discarded” on the root."
              : "For worlds that must last. The instances then stay on their root."} checked={draft.persistent ?? false} onChange={(persistent) => set({ persistent })} disabled={!editable} />
          <Switch label="Start instances right after they are created" checked={draft.autoStart ?? true} onChange={(autoStart) => set({ autoStart })} disabled={!editable} />
          <Field label="Properties" hint={proxy ? "Settings for velocity.toml, one name=value per line." : "Settings for server.properties, one name=value per line."}>{(id) => <PairsInput id={id} value={draft.properties ?? {}} onChange={(properties) => set({ properties })} />}</Field>
          <Field label="Variables" hint="Replace ${name} in template files.">{(id) => <PairsInput id={id} value={draft.variables ?? {}} onChange={(variables) => set({ variables })} />}</Field>
          <Field label="Java options" hint="One per line, starting with -X or -D.">
            {(id) => <Textarea id={id} spellCheck={false} className="font-mono text-[13px]" defaultValue={draft.jvmArgs?.join("\n")} onChange={(e) => set({ jvmArgs: e.target.value.split("\n").map((l) => l.trim()).filter(Boolean) })} />}
          </Field>
        </Section>

        {draft.persistent && (
          <Section title="Backups" description="Copies of all files, made while the instances run. They stay on the root unless its node uses a directory on another machine.">
            <Field label="Make one every (h)" hint="24 for daily ones. 0 for none.">{(id) => <NumberInput id={id} min={0} max={744} value={draft.backup?.intervalHours ?? 0} onChange={(intervalHours) => backup({ intervalHours: intervalHours ?? 0 })} />}</Field>
            <Field label="Counted from" hint="Time of day where the controller runs.">{(id) => <Input id={id} type="time" value={draft.backup?.time ?? "04:00"} onChange={(e) => backup({ time: e.target.value || undefined })} />}</Field>
            <Field label="Keep" hint="Older ones are deleted, except those made by hand. 7 by default.">{(id) => <NumberInput id={id} min={1} max={365} value={draft.backup?.keep} onChange={(keep) => backup({ keep })} />}</Field>
            <Field label="Leave out" className="sm:col-span-2" hint="Patterns such as logs/** or plugins/dynmap/web/**, separated by commas.">
              {(id) => <ListInput id={id} placeholder="cache/**, libraries/**, versions/**, logs/**" value={draft.backup?.exclude ?? []} onChange={(exclude) => backup({ exclude })} />}
            </Field>
          </Section>
        )}

        <Section title="Plugins" description="What plugins on these instances may do in the whole cloud, through PlayerAPI, ServerAPI and GroupAPI. You can only give permissions you have yourself.">
          <Field label="Permissions of plugins" className="sm:col-span-2 xl:col-span-3" hint="players, instances and groups with .read, .write or .*, also instances.console and instances.backups. Separated by commas. groups.write and instances.console allow control over all roots.">
            {(id) => <ListInput id={id} placeholder="players.read, instances.read" value={draft.pluginPermissions ?? ["players.read", "instances.read"]} onChange={(pluginPermissions) => set({ pluginPermissions })} />}
          </Field>
        </Section>

        <Section title="Placement" description="Without rules, the root with the most free capacity is used. Lists are separated by commas.">
          <Field label="Only these roots" hint={roots.data && `Known: ${roots.data.map((r) => r.name).join(", ") || "none yet"}`}>{(id) => <ListInput id={id} value={draft.placement.roots ?? []} onChange={(value) => placement({ roots: value })} />}</Field>
          <Field label="Never these roots">{(id) => <ListInput id={id} value={draft.placement.excludeRoots ?? []} onChange={(excludeRoots) => placement({ excludeRoots })} />}</Field>
          <Field label="Root groups" hint={rootGroups.data && `Known: ${rootGroups.data.map((r) => r.name).join(", ") || "none yet"}`}>{(id) => <ListInput id={id} value={draft.placement.rootGroups ?? []} onChange={(value) => placement({ rootGroups: value })} />}</Field>
          <Field label="Regions">{(id) => <ListInput id={id} value={draft.placement.regions ?? []} onChange={(regions) => placement({ regions })} />}</Field>
          <Field label="Required tags">{(id) => <ListInput id={id} value={draft.placement.tags ?? []} onChange={(tags) => placement({ tags })} />}</Field>
          <Switch label="Spread over roots" hint="Prefer roots that run fewer instances of this group." checked={draft.placement.spread ?? true} onChange={(spread) => placement({ spread })} disabled={!editable} />
          <Field label="First port" hint="Empty to use the ports of the root.">{(id) => <NumberInput id={id} min={1024} max={65535} value={draft.ports?.start || undefined} onChange={(start) => set({ ports: start === undefined ? undefined : { start, end: Math.max(start, draft.ports?.end ?? start) } })} />}</Field>
          <Field label="Last port">{(id) => <NumberInput id={id} min={draft.ports?.start ?? 1024} max={65535} disabled={!draft.ports?.start} value={draft.ports?.end || undefined} onChange={(end) => draft.ports && set({ ports: { start: draft.ports.start, end: end ?? draft.ports.start } })} />}</Field>
        </Section>

        <Section title="Recovery">
          <Field label="When a root fails">
            {(id) => (
              <Select id={id} value={draft.recovery.onRootFailure ?? ""} onChange={(e) => recovery({ onRootFailure: (e.target.value || undefined) as Group["recovery"]["onRootFailure"] })}>
                <option value="">{draft.persistent ? "Default: wait for the root" : "Default: start replacements"}</option>
                <option value="REPROVISION">Start replacements on other roots</option>
                <option value="WAIT">Wait for the root to come back</option>
              </Select>
            )}
          </Field>
          <Field label="After (s)" hint="30 by default.">{(id) => <NumberInput id={id} min={0} value={draft.recovery.rootFailureDelaySeconds} onChange={(rootFailureDelaySeconds) => recovery({ rootFailureDelaySeconds })} />}</Field>
          <Switch label="Restart after a crash" checked={draft.recovery.restartOnCrash ?? true} onChange={(restartOnCrash) => recovery({ restartOnCrash })} disabled={!editable} />
          <Field label="Give up after crashes" hint="3 by default.">{(id) => <NumberInput id={id} min={1} value={draft.recovery.maxCrashes} onChange={(maxCrashes) => recovery({ maxCrashes })} />}</Field>
          <Field label="Within (s)" hint="600 by default.">{(id) => <NumberInput id={id} min={1} value={draft.recovery.crashWindowSeconds} onChange={(crashWindowSeconds) => recovery({ crashWindowSeconds })} />}</Field>
          <Field label="Start may take (s)" hint="180 by default.">{(id) => <NumberInput id={id} min={10} value={draft.startupTimeoutSeconds} onChange={(startupTimeoutSeconds) => set({ startupTimeoutSeconds })} />}</Field>
          <Field label="Stop may take (s)" hint="45 by default.">{(id) => <NumberInput id={id} min={5} value={draft.stopTimeoutSeconds} onChange={(stopTimeoutSeconds) => set({ stopTimeoutSeconds })} />}</Field>
        </Section>

        {editable && (
          <div className="sticky bottom-0 flex justify-end gap-2 border-t border-line bg-background py-3">
            <Button onClick={() => router.push("/groups/")}>Cancel</Button>
            <Button type="submit" variant="primary" pending={pending}>{existing ? "Save" : "Create group"}</Button>
          </div>
        )}
      </fieldset>
    </form>
  );
}
