"use client";

import { EllipsisVertical, Play, RotateCw, Skull, Square, Trash2, Wrench } from "lucide-react";
import { api, path } from "@/lib/api";
import { resources } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Instance, InstanceKind } from "@/lib/types";
import { useAction, useConfirm } from "../actions";
import { Button } from "../ui/button";
import { Menu, MenuItem, MenuSeparator } from "../ui/menu";

export const collection = (kind: InstanceKind) => (kind === "PROXY" ? "proxies" : "servers");
export const instanceHref = (instance: { kind: InstanceKind; id: string }) => `/${collection(instance.kind)}/view/?id=${instance.id}`;

const active = (instance: Instance) => !["STOPPED", "CRASHED", "LOST"].includes(instance.state);

export function InstanceActions({ instance, full, onDeleted }: { instance: Instance; full?: boolean; onDeleted?: () => void }) {
  const { can } = useSession();
  const { run, pending } = useAction();
  const [dialog, confirm] = useConfirm();
  if (!can("instances.write")) {
    return null;
  }
  const base = path(collection(instance.kind), instance.id);
  const running = active(instance);
  const players = instance.stats?.players ?? 0;
  const change = (work: () => Promise<unknown>, text: string) => run(work, text).then((done) => {
    resources.invalidate([`/${collection(instance.kind)}`]);
    return done;
  });
  const start = () => change(() => api.post(`${base}/start`), `${instance.name} is starting`);
  const stop = () => change(() => api.post(`${base}/stop`), `${instance.name} is stopping`);
  const restart = () => change(() => api.post(`${base}/restart`), `${instance.name} is restarting`);
  const maintenance = () => change(() => api.patch(base, { maintenance: !instance.maintenance }),
    instance.maintenance ? `${instance.name} accepts players again` : `${instance.name} is in maintenance`);
  const kill = () => confirm({
    title: `Kill ${instance.name}?`,
    text: "The process ends at once, without saving the world. Use this only when a normal stop does not work.",
    action: "Kill",
    confirm: () => change(() => api.post(`${base}/stop`, { force: true }), `${instance.name} was killed`),
  });
  const remove = () => confirm({
    title: `Delete ${instance.name}?`,
    text: `${players > 0 ? `${players} players are moved away. ` : ""}Its files are deleted from the node, including worlds. This cannot be undone.${instance.persistent ? " Its backups stay." : ""}`,
    action: "Delete",
    confirm: async () => {
      const done = await change(() => api.delete(base), `${instance.name} is being deleted`);
      if (done) {
        onDeleted?.();
      }
      return done;
    },
  });
  return (
    <>
      {dialog}
      {full && (running ? (
        <>
          <Button pending={pending} onClick={() => void restart()}><RotateCw aria-hidden />Restart</Button>
          <Button pending={pending} onClick={() => void stop()}><Square aria-hidden />Stop</Button>
        </>
      ) : <Button variant="primary" pending={pending} onClick={() => void start()}><Play aria-hidden />Start</Button>)}
      <Menu trigger={<Button variant="ghost" size="icon" aria-label={`Actions for ${instance.name}`}><EllipsisVertical /></Button>}>
        {!full && !running && <MenuItem onSelect={() => void start()}><Play aria-hidden />Start</MenuItem>}
        {!full && running && <MenuItem onSelect={() => void restart()}><RotateCw aria-hidden />Restart</MenuItem>}
        {!full && running && <MenuItem onSelect={() => void stop()}><Square aria-hidden />Stop</MenuItem>}
        <MenuItem onSelect={() => void maintenance()}><Wrench aria-hidden />{instance.maintenance ? "End maintenance" : "Start maintenance"}</MenuItem>
        <MenuSeparator />
        {running && <MenuItem danger onSelect={kill}><Skull aria-hidden />Kill</MenuItem>}
        <MenuItem danger onSelect={remove}><Trash2 aria-hidden />Delete</MenuItem>
      </Menu>
    </>
  );
}
