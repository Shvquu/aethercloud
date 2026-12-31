"use client";

import { Table2, ChartLine } from "lucide-react";
import { useEffect, useId, useMemo, useRef, useState, type KeyboardEvent, type PointerEvent, type ReactNode } from "react";
import { binaryTicks, nearest, segments, ticks } from "@/lib/chart";
import { dateTime } from "@/lib/format";
import { useResource } from "@/lib/resources";
import type { MetricSeries } from "@/lib/types";
import { cn } from "@/lib/utils";
import { Button } from "./ui/button";
import { Panel } from "./ui/card";
import { Select } from "./ui/form";

export interface Series {
  /** Name of the value in the metric points. */
  metric: string;
  label: string;
  color?: 1 | 2 | 3;
}

interface ChartProps {
  title: string;
  metrics: MetricSeries;
  series: Series[];
  format: (value: number) => string;
  /** Fixed upper end of the axis, for example 100 for percentages. */
  max?: number;
  /** For sizes, which are shown in units of 1024. */
  binary?: boolean;
  /** Whether the metrics are being loaded for another range. */
  dimmed?: boolean;
}

const HEIGHT = 190;
const MARGIN = { top: 10, right: 12, bottom: 24, left: 56 };

const TIME = new Intl.DateTimeFormat("en", { hour: "2-digit", minute: "2-digit", hourCycle: "h23" });
const SECOND = new Intl.DateTimeFormat("en", { hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23" });
const DAY = new Intl.DateTimeFormat("en", { month: "short", day: "numeric" });

function useWidth() {
  const ref = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(0);
  useEffect(() => {
    const observer = new ResizeObserver(([entry]) => setWidth(Math.floor(entry!.contentRect.width)));
    observer.observe(ref.current!);
    return () => observer.disconnect();
  }, []);
  return [ref, width] as const;
}

export function MetricChart({ title, metrics, series, format, max, binary, dimmed }: ChartProps) {
  const [table, setTable] = useState(false);
  const rows = useMemo(() => metrics.points.filter((p) => series.some((s) => p.values[s.metric] !== undefined)), [metrics, series]);
  return (
    <Panel
      title={title}
      actions={
        <Button variant="ghost" size="icon" aria-label={table ? `Show ${title} as a chart` : `Show ${title} as a table`} title={table ? "Chart" : "Table"} onClick={() => setTable(!table)}>
          {table ? <ChartLine /> : <Table2 />}
        </Button>
      }
      className={cn("transition-opacity", dimmed && "opacity-60")}
    >
      {series.length > 1 && (
        <ul className="mb-2 flex gap-4 text-xs text-muted">
          {series.map((s, i) => (
            <li key={s.metric} className="flex items-center gap-1.5">
              <span className="h-0.5 w-3.5 rounded" style={{ background: `var(--series-${s.color ?? i + 1})` }} />{s.label}
            </li>
          ))}
        </ul>
      )}
      {rows.length === 0 ? (
        <p className="flex items-center justify-center text-[13px] text-muted" style={{ height: HEIGHT }}>No samples in this period yet</p>
      ) : table ? (
        <div className="overflow-y-auto" style={{ height: HEIGHT }}>
          <table className="w-full text-left text-xs tabular-nums">
            <thead className="sticky top-0 bg-surface text-muted">
              <tr><th className="py-1 font-medium">Time</th>{series.map((s) => <th key={s.metric} className="py-1 text-right font-medium">{s.label}</th>)}</tr>
            </thead>
            <tbody>
              {rows.toReversed().map((p) => (
                <tr key={p.at} className="border-t border-line">
                  <td className="py-1">{dateTime(p.at)}</td>
                  {series.map((s) => <td key={s.metric} className="py-1 text-right">{p.values[s.metric] === undefined ? "–" : format(p.values[s.metric]!)}</td>)}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : (
        <Plot title={title} rows={rows} step={metrics.stepSeconds} series={series} format={format} max={max} binary={binary} />
      )}
    </Panel>
  );
}

function Plot({ title, rows, step, series, format, max, binary }: { title: string; rows: MetricSeries["points"]; step: number; series: Series[]; format: (v: number) => string; max?: number; binary?: boolean }) {
  const [ref, width] = useWidth();
  const [active, setActive] = useState<number>();
  const clip = useId();
  const times = useMemo(() => rows.map((r) => Date.parse(r.at)), [rows]);
  const lines = useMemo(() => series.map((s) => segments(
    rows.flatMap((r, i) => (r.values[s.metric] === undefined ? [] : [{ at: times[i]!, value: r.values[s.metric]! }])), step)), [rows, series, times, step]);
  const top = max ?? Math.max(...lines.flat(2).map((p) => p.value));
  const axis = binary ? binaryTicks(top) : ticks(top);
  const ceiling = max ?? axis.at(-1)!;
  const [start, end] = [times[0]!, Math.max(times.at(-1)!, times[0]! + step * 1000)];
  const plotWidth = Math.max(width - MARGIN.left - MARGIN.right, 1);
  const plotHeight = HEIGHT - MARGIN.top - MARGIN.bottom;
  const x = (at: number) => MARGIN.left + ((at - start) / (end - start)) * plotWidth;
  const y = (value: number) => MARGIN.top + plotHeight - (Math.min(value, ceiling) / ceiling) * plotHeight;
  const steps = Math.max(2, Math.min(6, Math.floor(plotWidth / 90)));
  const timeFormat = end - start > 36 * 3_600_000 ? DAY : end - start < 600_000 ? SECOND : TIME;
  const labels = Array.from({ length: steps }, (_, i) => start + ((end - start) * (i + 0.5)) / steps);
  const shown = active === undefined ? undefined : Math.min(active, rows.length - 1);

  const move = (event: PointerEvent<SVGSVGElement>) => {
    const position = event.clientX - event.currentTarget.getBoundingClientRect().left;
    setActive(nearest(times, start + ((position - MARGIN.left) / plotWidth) * (end - start)));
  };
  const key = (event: KeyboardEvent) => {
    const change = event.key === "ArrowLeft" ? -1 : event.key === "ArrowRight" ? 1 : 0;
    if (change) {
      event.preventDefault();
      setActive(Math.max(0, Math.min(rows.length - 1, (shown ?? rows.length) + change)));
    }
  };

  return (
    <div ref={ref} className="relative" style={{ height: HEIGHT }}>
      {width > 0 && (
        <svg
          width={width}
          height={HEIGHT}
          role="img"
          aria-label={`${title}, line chart. Use the arrow keys to read values.`}
          tabIndex={0}
          className="block touch-pan-y"
          onPointerMove={move}
          onPointerLeave={() => setActive(undefined)}
          onBlur={() => setActive(undefined)}
          onKeyDown={key}
        >
          <clipPath id={clip}><rect x={MARGIN.left} y={MARGIN.top - 2} width={plotWidth} height={plotHeight + 4} /></clipPath>
          {axis.filter((t) => t <= ceiling).map((t) => (
            <g key={t}>
              <line x1={MARGIN.left} x2={width - MARGIN.right} y1={y(t)} y2={y(t)} stroke="var(--line)" />
              <text x={MARGIN.left - 8} y={y(t)} dy="0.32em" textAnchor="end" fontSize={11} fill="var(--ink-muted)">{format(t)}</text>
            </g>
          ))}
          {labels.map((at) => (
            <text key={at} x={x(at)} y={HEIGHT - 6} textAnchor="middle" fontSize={11} fill="var(--ink-muted)">{timeFormat.format(at)}</text>
          ))}
          <g clipPath={`url(#${clip})`}>
            {lines.map((parts, i) => parts.map((part) => part.length === 1 ? (
              <circle key={`${i}-${part[0]!.at}`} cx={x(part[0]!.at)} cy={y(part[0]!.value)} r={1.5} fill={`var(--series-${series[i]!.color ?? i + 1})`} />
            ) : (
              <path
                key={`${i}-${part[0]!.at}`}
                d={part.map((p, n) => `${n ? "L" : "M"}${x(p.at).toFixed(1)},${y(p.value).toFixed(1)}`).join("")}
                fill="none"
                stroke={`var(--series-${series[i]!.color ?? i + 1})`}
                strokeWidth={2}
                strokeLinejoin="round"
                strokeLinecap="round"
              />
            )))}
          </g>
          {shown !== undefined && (
            <g pointerEvents="none">
              <line x1={x(times[shown]!)} x2={x(times[shown]!)} y1={MARGIN.top} y2={MARGIN.top + plotHeight} stroke="var(--line-strong)" />
              {series.map((s, i) => rows[shown]!.values[s.metric] !== undefined && (
                <circle key={s.metric} cx={x(times[shown]!)} cy={y(rows[shown]!.values[s.metric]!)} r={4} fill={`var(--series-${s.color ?? i + 1})`} stroke="var(--surface)" strokeWidth={2} />
              ))}
            </g>
          )}
        </svg>
      )}
      {shown !== undefined && (
        <div
          className="pointer-events-none absolute top-1 z-10 rounded-md border border-line-strong bg-raised px-3 py-2 text-xs shadow-lg"
          style={x(times[shown]!) > width / 2 ? { right: width - x(times[shown]!) + 12 } : { left: x(times[shown]!) + 12 }}
          role="status"
        >
          {series.map((s, i) => (
            <div key={s.metric} className="flex items-center gap-2 whitespace-nowrap">
              {series.length > 1 && <span className="h-0.5 w-3 rounded" style={{ background: `var(--series-${s.color ?? i + 1})` }} />}
              <strong className="font-semibold tabular-nums">{rows[shown]!.values[s.metric] === undefined ? "–" : format(rows[shown]!.values[s.metric]!)}</strong>
              <span className="text-muted">{s.label}</span>
            </div>
          ))}
          <div className="mt-1 whitespace-nowrap text-muted">{dateTime(rows[shown]!.at)}</div>
        </div>
      )}
    </div>
  );
}

const RANGES = { "15m": "Last 15 minutes", "1h": "Last hour", "6h": "Last 6 hours", "24h": "Last 24 hours", "7d": "Last 7 days", "30d": "Last 30 days" };

/** Charts over a period that the person picks. While another period loads, the charts of the last one stay visible. */
export function MetricCharts({ path, children }: { path: string; children: (metrics: MetricSeries, dimmed: boolean) => ReactNode }) {
  const [range, setRange] = useState("1h");
  const { data, error } = useResource<MetricSeries>(`${path}?range=${range}`);
  const [last, setLast] = useState<MetricSeries>();
  if (data && data !== last) {
    setLast(data);
  }
  const metrics = data ?? last;
  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between gap-3">
        <Select aria-label="Period" value={range} onChange={(e) => setRange(e.target.value)} className="w-44">
          {Object.entries(RANGES).map(([value, text]) => <option key={value} value={value}>{text}</option>)}
        </Select>
        {error && <span role="alert" className="text-[13px] text-bad">{error.message}</span>}
      </div>
      <div className="grid gap-4 xl:grid-cols-2">{metrics && children(metrics, !data)}</div>
    </div>
  );
}
