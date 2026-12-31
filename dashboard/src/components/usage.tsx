import { CircleX, TriangleAlert } from "lucide-react";
import type { ReactNode } from "react";
import { cn } from "@/lib/utils";
import { Card } from "./ui/card";

interface MeterProps {
  value: number;
  max: number;
  label: string;
  /** Text next to the bar. */
  text?: string;
  /** Shares from which the value is worth a look. */
  warn?: number;
  critical?: number;
  className?: string;
}

/** The share of a limited resource that is in use. */
export function Meter({ value, max, label, text, warn = 0.8, critical = 0.95, className }: MeterProps) {
  const share = max > 0 ? Math.min(value / max, 1) : 0;
  const level = share >= critical ? "bad" : share >= warn ? "warn" : "normal";
  return (
    <div className={cn("flex items-center gap-2.5", className)}>
      <div
        role="meter"
        aria-label={label}
        aria-valuenow={Math.round(share * 100)}
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuetext={text}
        className="h-1.5 min-w-12 flex-1 overflow-hidden rounded-full bg-primary-soft"
      >
        <div
          className={cn("h-full rounded-full transition-[width]", level === "bad" ? "bg-bad" : level === "warn" ? "bg-warn" : "bg-(--series-1)")}
          style={{ width: `${share * 100}%` }}
        />
      </div>
      {level === "bad" && <CircleX className="size-3.5 text-bad" aria-label="Critical" />}
      {level === "warn" && <TriangleAlert className="size-3.5 text-warn" aria-label="High" />}
      {text && <span className="text-xs whitespace-nowrap text-muted tabular-nums">{text}</span>}
    </div>
  );
}

interface StatProps {
  label: string;
  value: ReactNode;
  detail?: ReactNode;
  children?: ReactNode;
}

export function Stat({ label, value, detail, children }: StatProps) {
  return (
    <Card className="px-5 py-4">
      <div className="text-[13px] text-muted">{label}</div>
      <div className="mt-1 text-2xl font-semibold tracking-tight">{value}</div>
      {detail && <div className="mt-0.5 text-xs text-muted">{detail}</div>}
      {children && <div className="mt-3">{children}</div>}
    </Card>
  );
}
