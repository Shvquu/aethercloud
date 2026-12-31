import type { ComponentProps, ReactNode } from "react";
import { cn } from "@/lib/utils";

export function Card({ className, ...props }: ComponentProps<"section">) {
  return <section className={cn("rounded-lg border border-line bg-surface", className)} {...props} />;
}

interface PanelProps extends Omit<ComponentProps<"section">, "title"> {
  title: ReactNode;
  description?: ReactNode;
  actions?: ReactNode;
  /** Without inner spacing, for tables that reach the edges. */
  flush?: boolean;
}

/** A card with a heading. */
export function Panel({ title, description, actions, flush, children, className, ...props }: PanelProps) {
  return (
    <Card className={cn("min-w-0", className)} {...props}>
      <header className={cn("flex flex-wrap items-center justify-between gap-3 px-5 pt-4", flush ? "pb-3" : "pb-0")}>
        <div className="min-w-0">
          <h2 className="text-sm font-semibold">{title}</h2>
          {description && <p className="mt-0.5 text-[13px] text-muted">{description}</p>}
        </div>
        {actions && <div className="flex items-center gap-2">{actions}</div>}
      </header>
      <div className={flush ? "" : "p-5 pt-4"}>{children}</div>
    </Card>
  );
}
