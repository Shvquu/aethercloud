"use client";

import { Plus } from "lucide-react";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { Ago, Loaded, Page, TextLink } from "@/components/page";
import { TemplateForm } from "@/components/template-form";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { DataTable } from "@/components/ui/table";
import { bytes, label } from "@/lib/format";
import { useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Template } from "@/lib/types";

const STORAGE = { CENTRAL: "On the controller", NODE_LOCAL: "On each node", HTTP: "From a web server" };

export default function TemplatesPage() {
  const { can } = useSession();
  const router = useRouter();
  const templates = useResource<Template[]>("/templates");
  const [creating, setCreating] = useState(false);
  const active = (t: Template) => t.versions.find((v) => v.version === t.activeVersion);
  return (
    <Page
      title="Templates"
      description="Files that every instance of a group starts with: plugins, worlds and configuration."
      actions={can("templates.write") && <Button variant="primary" onClick={() => setCreating(true)}><Plus aria-hidden />Create template</Button>}
    >
      {creating && <TemplateForm onClose={() => setCreating(false)} onCreated={(name) => router.push(`/templates/view/?name=${encodeURIComponent(name)}`)} />}
      <Loaded resource={templates}>
        {(data) => (
          <Card className="overflow-hidden [&>div]:border-t-0">
            <DataTable
              label="Templates"
              rows={data}
              rowKey={(t) => t.name}
              sort={{ column: "name" }}
              empty="There is no template yet. Create one and upload a zip archive with the files."
              columns={[
                {
                  id: "name", header: "Name", sort: (t) => t.name,
                  cell: (t) => <><TextLink href={`/templates/view/?name=${encodeURIComponent(t.name)}`}>{t.name}</TextLink>{t.description && <span className="block text-xs text-muted">{t.description}</span>}</>,
                },
                { id: "scope", header: "Used by", sort: (t) => t.scope, cell: (t) => <Badge>{t.scope === "GLOBAL" ? "All instances" : `${label(t.scope)}s that name it`}</Badge> },
                { id: "parent", header: "Based on", cell: (t) => t.parent ?? <span className="text-muted">–</span> },
                { id: "storage", header: "Stored", cell: (t) => STORAGE[t.storage] },
                { id: "version", header: "Active version", align: "right", cell: (t) => t.activeVersion ?? <span className="text-muted">–</span> },
                { id: "size", header: "Size", align: "right", sort: (t) => active(t)?.sizeBytes ?? 0, cell: (t) => active(t) ? bytes(active(t)!.sizeBytes) : <span className="text-muted">–</span> },
                { id: "changed", header: "Changed", sort: (t) => active(t)?.createdAt ?? "", cell: (t) => <span className="text-muted">{active(t) ? <Ago at={active(t)!.createdAt} /> : "–"}</span> },
              ]}
            />
          </Card>
        )}
      </Loaded>
    </Page>
  );
}
