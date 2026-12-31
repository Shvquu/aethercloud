"use client";

import { Download, Rocket, Settings2, Trash2, Upload } from "lucide-react";
import { useRouter } from "next/navigation";
import { useState, type FormEvent } from "react";
import { useAction, useConfirm } from "@/components/actions";
import { Ago, Facts, Loaded, Page, TextLink } from "@/components/page";
import { TemplateForm } from "@/components/template-form";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Panel } from "@/components/ui/card";
import { Dialog } from "@/components/ui/dialog";
import { Field, Input, Switch } from "@/components/ui/form";
import { DataTable } from "@/components/ui/table";
import { Meter } from "@/components/usage";
import { api, path, url } from "@/lib/api";
import { bytes, label, plural } from "@/lib/format";
import { useParam } from "@/lib/params";
import { resources, useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Rollout, Template } from "@/lib/types";

export default function TemplatePage() {
  const { can } = useSession();
  const router = useRouter();
  const { run } = useAction();
  const [name] = useParam("name");
  const base = path("templates", name);
  const resource = useResource<Template>(name ? base : undefined);
  const [open, setOpen] = useState<"settings" | "version" | "deploy">();
  const [dialog, confirm] = useConfirm();
  const template = resource.data;
  const write = can("templates.write");
  const close = () => setOpen(undefined);
  const change = (work: () => Promise<unknown>, message: string) => run(async () => {
    await work();
    resources.invalidate(["/templates"]);
  }, message);
  return (
    <Page
      parent={{ href: "/templates/", label: "Templates" }}
      title={name}
      description={template?.description}
      actions={template && write && (
        <>
          {template.storage !== "NODE_LOCAL" && <Button variant="primary" onClick={() => setOpen("version")}><Upload aria-hidden />{template.storage === "HTTP" ? "Add version" : "Upload version"}</Button>}
          {template.activeVersion !== undefined && <Button onClick={() => setOpen("deploy")}><Rocket aria-hidden />Deploy</Button>}
          <Button onClick={() => setOpen("settings")}><Settings2 aria-hidden />Settings</Button>
          <Button variant="ghost" size="icon" aria-label="Delete template" onClick={() => confirm({
            title: `Delete ${name}?`, text: "All of its versions are deleted. Instances that run keep their files.", action: "Delete",
            confirm: async () => {
              const done = await change(() => api.delete(base), `${name} was deleted`);
              if (done) {
                router.push("/templates/");
              }
              return done;
            },
          })}><Trash2 /></Button>
        </>
      )}
    >
      {dialog}
      {template && open === "settings" && <TemplateForm template={template} onClose={close} />}
      {template && open === "version" && (template.storage === "HTTP" ? <RemoteVersion base={base} onClose={close} /> : <UploadVersion base={base} onClose={close} />)}
      {template && open === "deploy" && <Deploy base={base} template={template} onClose={close} />}
      <Loaded resource={resource} height="h-96">
        {(data) => (
          <>
            <RolloutProgress base={base} />
            <Panel title="Details">
              <Facts items={[
                ["Used by", data.scope === "GLOBAL" ? "All instances" : `${label(data.scope)}s that name it`],
                ["Stored", { CENTRAL: "On the controller", NODE_LOCAL: "In the folder templates/" + data.name + " of each node", HTTP: "On a web server" }[data.storage]],
                ["Based on", data.parent && <TextLink key="p" href={`/templates/view/?name=${encodeURIComponent(data.parent)}`}>{data.parent}</TextLink>],
                ["Files left out", data.exclusions.length > 0 && <code key="e" className="font-mono text-xs">{data.exclusions.join(", ")}</code>],
                ["Variables", Object.keys(data.variables).length > 0 && <code key="v" className="font-mono text-xs whitespace-pre-wrap">{Object.entries(data.variables).map(([k, v]) => `${k}=${v}`).join("\n")}</code>],
              ]} />
            </Panel>
            {data.storage !== "NODE_LOCAL" && (
              <Panel title="Versions" flush>
                <DataTable
                  label="Versions"
                  rows={data.versions}
                  rowKey={(v) => String(v.version)}
                  sort={{ column: "version", descending: true }}
                  empty={data.storage === "HTTP" ? "Add the address of a zip archive as the first version." : "Upload a zip archive as the first version."}
                  columns={[
                    { id: "version", header: "Version", sort: (v) => v.version, cell: (v) => <span className="inline-flex items-center gap-2 font-medium tabular-nums">{v.version}{v.version === data.activeVersion && <Badge tone="good">Active</Badge>}</span> },
                    { id: "note", header: "Note", cell: (v) => v.note ?? v.source ?? <span className="text-muted">–</span> },
                    { id: "files", header: "Files", align: "right", cell: (v) => v.files },
                    { id: "size", header: "Size", align: "right", cell: (v) => bytes(v.sizeBytes) },
                    { id: "by", header: "Added by", cell: (v) => v.createdBy ?? "–" },
                    { id: "at", header: "Added", cell: (v) => <span className="text-muted"><Ago at={v.createdAt} /></span> },
                    {
                      id: "actions", header: "", align: "right",
                      cell: (v) => (
                        <span className="inline-flex gap-1">
                          {write && v.version !== data.activeVersion && <Button size="sm" onClick={() => void change(() => api.post(`${base}/versions/${v.version}/activate`), `Version ${v.version} is active`)}>Activate</Button>}
                          {data.storage === "CENTRAL" && <Button asChild size="icon" variant="ghost"><a href={url(`${base}/versions/${v.version}/archive`)} download={`${data.name}-${v.version}.zip`} aria-label={`Download version ${v.version}`}><Download /></a></Button>}
                        </span>
                      ),
                    },
                  ]}
                />
              </Panel>
            )}
          </>
        )}
      </Loaded>
    </Page>
  );
}

function RolloutProgress({ base }: { base: string }) {
  const rollout = useResource<Rollout>(`${base}/deploy`, { every: 5_000 }).data;
  if (!rollout) {
    return null;
  }
  const running = rollout.status === "RUNNING";
  const text = { RUNNING: "Deploying", COMPLETED: "Deployed", FAILED: "Stopped", ROLLED_BACK: "Rolled back" }[rollout.status];
  return (
    <Panel title={`${text}: version ${rollout.version}`} description={running ? <>Started <Ago at={rollout.startedAt} /></> : <>Finished <Ago at={rollout.finishedAt} /></>}>
      <Meter label="Instances updated" warn={2} critical={2} value={rollout.updated.length} max={rollout.planned.length} text={`${rollout.updated.length} of ${plural(rollout.planned.length, "instance")}`} />
      {rollout.error && <p className="mt-3 text-[13px] text-bad">{rollout.error}</p>}
    </Panel>
  );
}

function UploadVersion({ base, onClose }: { base: string; onClose: () => void }) {
  const { run, pending } = useAction();
  const [file, setFile] = useState<File>();
  const [note, setNote] = useState("");
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (file && await run(async () => {
      await api.post(`${base}/versions`, file, { note: note.trim() });
      resources.invalidate(["/templates"]);
    }, "The new version is active for instances that start from now on")) {
      onClose();
    }
  };
  return (
    <Dialog
      open
      onClose={onClose}
      title="Upload a version"
      description="A zip archive with the files as they should be in the folder of the server."
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="upload" variant="primary" pending={pending} disabled={!file}>Upload</Button></>}
    >
      <form id="upload" onSubmit={submit} className="space-y-4">
        <Field label="Archive" hint={file && bytes(file.size)}>{(id) => <Input id={id} type="file" accept=".zip,application/zip" required className="py-1.5" onChange={(e) => setFile(e.target.files?.[0])} />}</Field>
        <Field label="Note" hint="What changed. Optional.">{(id) => <Input id={id} maxLength={200} value={note} onChange={(e) => setNote(e.target.value)} />}</Field>
      </form>
    </Dialog>
  );
}

function RemoteVersion({ base, onClose }: { base: string; onClose: () => void }) {
  const { run, pending } = useAction();
  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const form = Object.fromEntries(new FormData(event.currentTarget));
    if (await run(async () => {
      await api.post(`${base}/versions`, form);
      resources.invalidate(["/templates"]);
    }, "The new version is active for instances that start from now on")) {
      onClose();
    }
  };
  return (
    <Dialog
      open
      onClose={onClose}
      title="Add a version"
      description="Nodes download the archive themselves and check it against the hash."
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="remote" variant="primary" pending={pending}>Add</Button></>}
    >
      <form id="remote" onSubmit={submit} className="space-y-4">
        <Field label="Address of the zip archive">{(id) => <Input id={id} name="url" type="url" pattern="https://.+" title="An https:// address" required placeholder="https://" />}</Field>
        <Field label="SHA-256 of the archive">{(id) => <Input id={id} name="sha256" pattern="[0-9a-f]{64}" title="64 hexadecimal digits in lower case" required className="font-mono text-[13px]" />}</Field>
        <Field label="Note" hint="Optional.">{(id) => <Input id={id} name="note" maxLength={200} />}</Field>
      </form>
    </Dialog>
  );
}

function Deploy({ base, template, onClose }: { base: string; template: Template; onClose: () => void }) {
  const { run, pending } = useAction();
  const [rollback, setRollback] = useState(true);
  const submit = async () => {
    if (await run(async () => {
      await api.post(`${base}/deploy`, { version: template.activeVersion, rollback });
      await resources.refresh(`${base}/deploy`);
    }, `Version ${template.activeVersion} is being deployed`)) {
      onClose();
    }
  };
  return (
    <Dialog
      open
      onClose={onClose}
      title={`Deploy version ${template.activeVersion}?`}
      description="Instances that use this template restart one after the other. Players are moved to other servers before each restart."
      footer={<><Button onClick={onClose}>Cancel</Button><Button variant="primary" pending={pending} onClick={() => void submit()}>Deploy</Button></>}
    >
      <Switch label="Go back when an instance fails to start" hint="The last version is then activated again." checked={rollback} onChange={setRollback} />
    </Dialog>
  );
}
