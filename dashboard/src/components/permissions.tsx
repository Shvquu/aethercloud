"use client";

import { useResource } from "@/lib/resources";
import { useSession } from "@/lib/session";

/** Checkboxes for permissions, one row per area. Only what the person may do themselves can be given away. */
export function PermissionPicker({ value, onChange, disabled }: { value: string[]; onChange: (value: string[]) => void; disabled?: boolean }) {
  const { can } = useSession();
  const all = useResource<string[]>("/permissions").data ?? [];
  const areas = [...Map.groupBy(all, (p) => p.slice(0, p.lastIndexOf(".")))];
  const everything = value.includes("*");
  const covered = (permission: string) => everything || value.some((v) => v.endsWith(".*") && permission.startsWith(v.slice(0, -1)));
  const toggle = (permission: string, on: boolean) => onChange(on ? [...value, permission] : value.filter((v) => v !== permission));
  const box = (permission: string, text: string, fixed = false) => (
    <label key={permission} className="inline-flex items-center gap-1.5 text-[13px] has-disabled:opacity-60">
      <input
        type="checkbox"
        className="size-4 accent-(--primary)"
        checked={fixed || value.includes(permission)}
        disabled={disabled || fixed || (!can(permission) && !value.includes(permission))}
        onChange={(e) => toggle(permission, e.target.checked)}
      />
      {text}
    </label>
  );
  return (
    <fieldset className="space-y-2">
      <legend className="mb-1.5 text-[13px] font-medium">Permissions</legend>
      <div className="border-b border-line pb-2">{box("*", "Everything, including what later versions add")}</div>
      {areas.map(([area, permissions]) => (
        <div key={area} className="grid grid-cols-[9rem_1fr] items-start gap-2">
          <span className="text-[13px] text-muted">{area}</span>
          <span className="flex flex-wrap gap-x-5 gap-y-1.5">{permissions.map((p) => box(p, p.slice(p.lastIndexOf(".") + 1), covered(p)))}</span>
        </div>
      ))}
      {value.filter((v) => v.endsWith(".*")).map((v) => <div key={v}>{box(v, v)}</div>)}
    </fieldset>
  );
}
