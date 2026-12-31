"use client";

import { Switch as SwitchPrimitive } from "radix-ui";
import { useId, type ComponentProps, type ReactNode } from "react";
import { cn } from "@/lib/utils";

const control =
  "w-full rounded-md border border-line-strong bg-background px-3 text-sm text-ink placeholder:text-muted/70 disabled:opacity-50 aria-invalid:border-bad";

export const Input = ({ className, ...props }: ComponentProps<"input">) => <input className={cn(control, "h-9", className)} {...props} />;

export const Textarea = ({ className, ...props }: ComponentProps<"textarea">) => (
  <textarea className={cn(control, "min-h-20 py-2", className)} {...props} />
);

export const Select = ({ className, ...props }: ComponentProps<"select">) => (
  <select className={cn(control, "h-9 cursor-pointer pr-8", className)} {...props} />
);

interface FieldProps {
  label: string;
  hint?: ReactNode;
  error?: string;
  className?: string;
  children: (id: string) => ReactNode;
}

/** A labelled control. The function receives the id that connects label and control. */
export function Field({ label, hint, error, className, children }: FieldProps) {
  const id = useId();
  return (
    <div className={cn("space-y-1.5", className)}>
      <label htmlFor={id} className="block text-[13px] font-medium">{label}</label>
      {children(id)}
      {error ? <p className="text-xs text-bad">{error}</p> : hint && <p className="text-xs text-muted">{hint}</p>}
    </div>
  );
}

interface SwitchProps {
  checked: boolean;
  onChange: (checked: boolean) => void;
  label: string;
  hint?: ReactNode;
  disabled?: boolean;
}

export function Switch({ checked, onChange, label, hint, disabled }: SwitchProps) {
  const id = useId();
  return (
    <div className="flex items-start gap-3">
      <SwitchPrimitive.Root
        id={id}
        checked={checked}
        onCheckedChange={onChange}
        disabled={disabled}
        className="mt-0.5 h-5 w-9 shrink-0 rounded-full border border-line-strong bg-raised transition-colors disabled:opacity-50 data-[state=checked]:border-primary data-[state=checked]:bg-primary"
      >
        <SwitchPrimitive.Thumb className="block size-3.5 translate-x-0.5 rounded-full bg-muted transition-transform data-[state=checked]:translate-x-[18px] data-[state=checked]:bg-white" />
      </SwitchPrimitive.Root>
      <label htmlFor={id} className="text-[13px]">
        <span className="font-medium">{label}</span>
        {hint && <span className="block text-xs text-muted">{hint}</span>}
      </label>
    </div>
  );
}

/** Text of a list, one entry per line or separated by commas. */
export function ListInput({ value, onChange, ...props }: Omit<ComponentProps<"input">, "value" | "onChange"> & { value: string[]; onChange: (value: string[]) => void }) {
  return <Input defaultValue={value.join(", ")} onChange={(e) => onChange(parseList(e.target.value))} {...props} />;
}

export const parseList = (text: string) => [...new Set(text.split(/[\s,]+/).filter(Boolean))];

/** Entries of the form `name=value`, one per line. Lines starting with # are left out. */
export function parsePairs(text: string): Record<string, string> {
  const pairs: Record<string, string> = {};
  for (const line of text.split("\n")) {
    const at = line.indexOf("=");
    if (at > 0 && !line.trimStart().startsWith("#")) {
      pairs[line.slice(0, at).trim()] = line.slice(at + 1).trim();
    }
  }
  return pairs;
}

export const formatPairs = (pairs: Record<string, string>) => Object.entries(pairs).map(([key, value]) => `${key}=${value}`).join("\n");

export function PairsInput({ value, onChange, ...props }: Omit<ComponentProps<"textarea">, "value" | "onChange"> & { value: Record<string, string>; onChange: (value: Record<string, string>) => void }) {
  return (
    <Textarea spellCheck={false} className="font-mono text-[13px]" defaultValue={formatPairs(value)} onChange={(e) => onChange(parsePairs(e.target.value))} {...props} />
  );
}

/** A number, or undefined while the field is empty. */
export function NumberInput({ value, onChange, ...props }: Omit<ComponentProps<"input">, "value" | "onChange"> & { value: number | undefined; onChange: (value: number | undefined) => void }) {
  return (
    <Input type="number" value={value ?? ""} onChange={(e) => onChange(e.target.value === "" ? undefined : e.target.valueAsNumber)} {...props} />
  );
}
