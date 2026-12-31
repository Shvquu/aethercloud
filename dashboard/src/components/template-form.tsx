"use client";

import { useState, type FormEvent } from "react";
import { api, path } from "@/lib/api";
import { resources, useResource } from "@/lib/resources";
import type { Template } from "@/lib/types";
import { useAction } from "./actions";
import { Button } from "./ui/button";
import { Dialog } from "./ui/dialog";
import { Field, Input, ListInput, PairsInput, Select } from "./ui/form";

export function TemplateForm({ template, onClose, onCreated }: { template?: Template; onClose: () => void; onCreated?: (name: string) => void }) {
  const { run, pending } = useAction();
  const all = useResource<Template[]>("/templates");
  const [draft, setDraft] = useState<Partial<Template>>(template ?? { scope: "GROUP", storage: "CENTRAL" });
  const set = (change: Partial<Template>) => setDraft((d) => ({ ...d, ...change }));
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    const { name, scope, parent, storage, description, exclusions, variables } = draft;
    const request = { name, scope, parent: parent ?? "", storage, description: description ?? "", exclusions, variables };
    const done = await run(async () => {
      if (template) {
        await api.patch(path("templates", template.name), request);
      } else {
        await api.post("/templates", { ...request, parent });
      }
      resources.invalidate(["/templates"]);
    }, `${name} was ${template ? "saved" : "created"}`);
    if (done) {
      onClose();
      onCreated?.(name!);
    }
  };
  return (
    <Dialog
      open
      onClose={onClose}
      wide
      title={template ? `Settings of ${template.name}` : "Create a template"}
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="template" variant="primary" pending={pending}>{template ? "Save" : "Create"}</Button></>}
    >
      <form id="template" onSubmit={submit} className="grid gap-4 sm:grid-cols-2">
        <Field label="Name">{(id) => <Input id={id} required maxLength={64} pattern="[A-Za-z0-9_\-]+" title="Letters, digits, - and _" disabled={!!template} value={draft.name ?? ""} onChange={(e) => set({ name: e.target.value })} />}</Field>
        <Field label="Used by">
          {(id) => (
            <Select id={id} value={draft.scope} onChange={(e) => set({ scope: e.target.value as Template["scope"] })}>
              <option value="GROUP">Groups that name it</option><option value="GLOBAL">All instances</option><option value="SERVER">The single server it is named after</option>
            </Select>
          )}
        </Field>
        <Field label="Stored">
          {(id) => (
            <Select id={id} disabled={!!template} value={draft.storage} onChange={(e) => set({ storage: e.target.value as Template["storage"] })}>
              <option value="CENTRAL">On the controller, uploaded here</option><option value="NODE_LOCAL">In a folder on each node</option><option value="HTTP">On a web server</option>
            </Select>
          )}
        </Field>
        <Field label="Based on" hint="The files of that template are copied first.">
          {(id) => (
            <Select id={id} value={draft.parent ?? ""} onChange={(e) => set({ parent: e.target.value || undefined })}>
              <option value="">No other template</option>
              {all.data?.filter((t) => t.name !== template?.name).map((t) => <option key={t.name}>{t.name}</option>)}
            </Select>
          )}
        </Field>
        <Field label="Description" className="sm:col-span-2">{(id) => <Input id={id} value={draft.description ?? ""} onChange={(e) => set({ description: e.target.value })} />}</Field>
        <Field label="Files left out" hint="Patterns such as logs/** or *.bak, separated by commas.">{(id) => <ListInput id={id} value={draft.exclusions ?? []} onChange={(exclusions) => set({ exclusions })} />}</Field>
        <Field label="Variables" hint="One name=value per line. They replace ${name} in the files.">{(id) => <PairsInput id={id} value={draft.variables ?? {}} onChange={(variables) => set({ variables })} />}</Field>
      </form>
    </Dialog>
  );
}
