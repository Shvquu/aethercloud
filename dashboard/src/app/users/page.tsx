"use client";

import { Pencil, Plus, Trash2 } from "lucide-react";
import { useState, type FormEvent } from "react";
import { useAction, useConfirm } from "@/components/actions";
import { Ago, Loaded, Page } from "@/components/page";
import { PermissionPicker } from "@/components/permissions";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Panel } from "@/components/ui/card";
import { Dialog } from "@/components/ui/dialog";
import { Field, Input, Switch } from "@/components/ui/form";
import { DataTable } from "@/components/ui/table";
import { api, path } from "@/lib/api";
import { resources, useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";
import type { Role, User } from "@/lib/types";

const NONE: Partial<User> = {};

export default function UsersPage() {
  return (
    <Page title="Users & Permissions" description="People get their permissions from roles.">
      <Users />
      <Roles />
    </Page>
  );
}

function Users() {
  const { can, identity } = useSession();
  const users = useResource<User[]>("/users");
  const { run } = useAction();
  const [dialog, confirm] = useConfirm();
  const [editing, setEditing] = useState<Partial<User>>();
  const write = can("users.write");
  return (
    <Panel title="Users" flush actions={write && <Button size="sm" variant="primary" onClick={() => setEditing(NONE)}><Plus aria-hidden />Create user</Button>}>
      {dialog}
      {editing && <UserForm user={editing} onClose={() => setEditing(undefined)} />}
      <Loaded resource={users}>
        {(data) => (
          <DataTable
            label="Users"
            rows={data}
            rowKey={(u) => u.id}
            sort={{ column: "name" }}
            empty="There are no users."
            columns={[
              { id: "name", header: "Username", sort: (u) => u.username, cell: (u) => <><span className="font-medium">{u.username}</span>{u.displayName && u.displayName !== u.username && <span className="block text-xs text-muted">{u.displayName}</span>}</> },
              { id: "roles", header: "Roles", cell: (u) => <span className="inline-flex flex-wrap gap-1">{u.roles.map((r) => <Badge key={r}>{r}</Badge>)}</span> },
              { id: "state", header: "State", cell: (u) => u.enabled ? "Active" : <Badge tone="warn">Locked</Badge> },
              { id: "login", header: "Last sign-in", sort: (u) => u.lastLoginAt ?? "", cell: (u) => <span className="text-muted"><Ago at={u.lastLoginAt} /></span> },
              { id: "created", header: "Created", sort: (u) => u.createdAt, cell: (u) => <span className="text-muted"><Ago at={u.createdAt} /></span> },
              {
                id: "actions", header: "", align: "right",
                cell: (u) => write && (
                  <span className="inline-flex gap-1">
                    <Button size="icon" variant="ghost" aria-label={`Edit ${u.username}`} onClick={() => setEditing(u)}><Pencil /></Button>
                    <Button size="icon" variant="ghost" aria-label={`Delete ${u.username}`} disabled={u.id === identity?.userId} onClick={() => confirm({
                      title: `Delete ${u.username}?`, text: "The account, its sessions and its API tokens stop working at once. Audit entries stay.", action: "Delete",
                      confirm: () => run(async () => {
                        await api.delete(path("users", u.id));
                        await resources.refresh("/users");
                      }, `${u.username} was deleted`),
                    })}><Trash2 /></Button>
                  </span>
                ),
              },
            ]}
          />
        )}
      </Loaded>
    </Panel>
  );
}

function UserForm({ user, onClose }: { user: Partial<User>; onClose: () => void }) {
  const { run, pending } = useAction();
  const roles = useResource<Role[]>("/roles");
  const [username, setUsername] = useState(user.username ?? "");
  const [displayName, setDisplayName] = useState(user.displayName ?? "");
  const [password, setPassword] = useState("");
  const [granted, setGranted] = useState(user.roles ?? []);
  const [enabled, setEnabled] = useState(user.enabled ?? true);
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    const request = { username, displayName, roles: granted, enabled, password: password || undefined };
    const done = await run(async () => {
      await (user.id ? api.patch(path("users", user.id), request) : api.post("/users", request));
      await resources.refresh("/users");
    }, `${username} was ${user.id ? "saved" : "created"}`);
    if (done) {
      onClose();
    }
  };
  return (
    <Dialog
      open
      onClose={onClose}
      title={user.id ? `Edit ${user.username}` : "Create a user"}
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="user" variant="primary" pending={pending}>{user.id ? "Save" : "Create"}</Button></>}
    >
      <form id="user" onSubmit={submit} className="space-y-4">
        <Field label="Username">{(id) => <Input id={id} required autoComplete="off" autoCapitalize="none" disabled={!!user.id} value={username} onChange={(e) => setUsername(e.target.value)} />}</Field>
        <Field label="Display name">{(id) => <Input id={id} value={displayName} onChange={(e) => setDisplayName(e.target.value)} />}</Field>
        <Field label={user.id ? "New password" : "Password"} hint={user.id ? "Empty to keep the current one. A new password ends all sessions." : "At least 12 characters."}>
          {(id) => <Input id={id} type="password" autoComplete="new-password" minLength={12} required={!user.id} value={password} onChange={(e) => setPassword(e.target.value)} />}
        </Field>
        <fieldset>
          <legend className="mb-1.5 text-[13px] font-medium">Roles</legend>
          <div className="space-y-1.5">
            {roles.data?.map((role) => (
              <label key={role.name} className="flex items-start gap-2 text-[13px]">
                <input type="checkbox" className="mt-0.5 size-4 accent-(--primary)" checked={granted.includes(role.name)} onChange={(e) => setGranted(e.target.checked ? [...granted, role.name] : granted.filter((g) => g !== role.name))} />
                <span>{role.name}{role.description && <span className="block text-xs text-muted">{role.description}</span>}</span>
              </label>
            ))}
          </div>
        </fieldset>
        <Switch label="May sign in" checked={enabled} onChange={setEnabled} />
      </form>
    </Dialog>
  );
}

function Roles() {
  const { can } = useSession();
  const roles = useResource<Role[]>("/roles");
  const { run } = useAction();
  const [dialog, confirm] = useConfirm();
  const [editing, setEditing] = useState<Role | "new">();
  const write = can("users.write");
  return (
    <Panel title="Roles" flush actions={write && <Button size="sm" onClick={() => setEditing("new")}><Plus aria-hidden />Create role</Button>}>
      {dialog}
      {editing && <RoleForm role={editing === "new" ? undefined : editing} onClose={() => setEditing(undefined)} />}
      <Loaded resource={roles}>
        {(data) => (
          <DataTable
            label="Roles"
            rows={data}
            rowKey={(r) => r.name}
            empty="There are no roles."
            columns={[
              { id: "name", header: "Name", sort: (r) => r.name, cell: (r) => <span className="inline-flex items-center gap-2 font-medium">{r.name}{r.builtin && <Badge>Built in</Badge>}</span> },
              { id: "description", header: "Description", cell: (r) => r.description ?? <span className="text-muted">–</span> },
              { id: "permissions", header: "Permissions", className: "max-w-md", cell: (r) => <span className="flex flex-wrap gap-1">{r.permissions.map((p) => <Badge key={p}>{p === "*" ? "Everything" : p}</Badge>)}</span> },
              {
                id: "actions", header: "", align: "right",
                cell: (r) => write && !r.builtin && (
                  <span className="inline-flex gap-1">
                    <Button size="icon" variant="ghost" aria-label={`Edit ${r.name}`} onClick={() => setEditing(r)}><Pencil /></Button>
                    <Button size="icon" variant="ghost" aria-label={`Delete ${r.name}`} onClick={() => confirm({
                      title: `Delete the role ${r.name}?`, text: "Everyone who has it loses its permissions.", action: "Delete",
                      confirm: () => run(async () => {
                        await api.delete(path("roles", r.name));
                        await Promise.all([resources.refresh("/roles"), resources.refresh("/users")]);
                      }, `${r.name} was deleted`),
                    })}><Trash2 /></Button>
                  </span>
                ),
              },
            ]}
          />
        )}
      </Loaded>
    </Panel>
  );
}

function RoleForm({ role, onClose }: { role?: Role; onClose: () => void }) {
  const { run, pending } = useAction();
  const [name, setName] = useState(role?.name ?? "");
  const [description, setDescription] = useState(role?.description ?? "");
  const [permissions, setPermissions] = useState(role?.permissions ?? []);
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    const request = { name, description, permissions, builtin: false };
    const done = await run(async () => {
      await (role ? api.put(path("roles", role.name), request) : api.post("/roles", request));
      await resources.refresh("/roles");
    }, `${name} was ${role ? "saved" : "created"}`);
    if (done) {
      onClose();
    }
  };
  return (
    <Dialog
      open
      onClose={onClose}
      wide
      title={role ? `Edit ${role.name}` : "Create a role"}
      footer={<><Button onClick={onClose}>Cancel</Button><Button type="submit" form="role" variant="primary" pending={pending}>{role ? "Save" : "Create"}</Button></>}
    >
      <form id="role" onSubmit={submit} className="space-y-4">
        <Field label="Name">{(id) => <Input id={id} required maxLength={64} pattern="[A-Za-z0-9_\-]+" title="Letters, digits, - and _" disabled={!!role} value={name} onChange={(e) => setName(e.target.value)} />}</Field>
        <Field label="Description">{(id) => <Input id={id} value={description} onChange={(e) => setDescription(e.target.value)} />}</Field>
        <PermissionPicker value={permissions} onChange={setPermissions} />
      </form>
    </Dialog>
  );
}
