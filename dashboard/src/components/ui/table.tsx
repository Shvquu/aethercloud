"use client";

import { ChevronDown, ChevronUp } from "lucide-react";
import { useMemo, useState, type ReactNode } from "react";
import { cn } from "@/lib/utils";

export interface Column<T> {
  id: string;
  header: string;
  cell: (row: T) => ReactNode;
  /** Makes the column sortable. */
  sort?: (row: T) => string | number;
  align?: "right";
  className?: string;
}

interface TableProps<T> {
  label: string;
  columns: Column<T>[];
  rows: T[];
  rowKey: (row: T) => string;
  empty: ReactNode;
  sort?: { column: string; descending?: boolean };
}

export function DataTable<T>({ label, columns, rows, rowKey, empty, sort: initial }: TableProps<T>) {
  const [sort, setSort] = useState(initial);
  const sorted = useMemo(() => {
    const by = columns.find((c) => c.id === sort?.column)?.sort;
    if (!by) {
      return rows;
    }
    const direction = sort?.descending ? -1 : 1;
    return rows.toSorted((a, b) => {
      const [x, y] = [by(a), by(b)];
      return direction * (typeof x === "number" && typeof y === "number" ? x - y : String(x).localeCompare(String(y), "en", { numeric: true }));
    });
  }, [rows, columns, sort]);
  if (rows.length === 0) {
    return <div className="border-t border-line px-5 py-10 text-center text-sm text-muted">{empty}</div>;
  }
  return (
    <div className="overflow-x-auto border-t border-line">
      <table className="w-full text-left text-[13px]" aria-label={label}>
        <thead>
          <tr className="border-b border-line text-xs text-muted">
            {columns.map((column) => (
              <th
                key={column.id}
                scope="col"
                aria-sort={sort?.column === column.id ? (sort.descending ? "descending" : "ascending") : undefined}
                className={cn("px-3 py-2.5 font-medium whitespace-nowrap first:pl-5 last:pr-5", column.align === "right" && "text-right")}
              >
                {column.sort ? (
                  <button
                    type="button"
                    className="inline-flex items-center gap-1 hover:text-ink"
                    onClick={() => setSort({ column: column.id, descending: sort?.column === column.id && !sort.descending })}
                  >
                    {column.header}
                    {sort?.column === column.id && (sort.descending ? <ChevronDown className="size-3" /> : <ChevronUp className="size-3" />)}
                  </button>
                ) : column.header}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {sorted.map((row) => (
            <tr key={rowKey(row)} className="border-b border-line last:border-0 hover:bg-raised/60">
              {columns.map((column) => (
                <td key={column.id} className={cn("px-3 py-2.5 align-middle first:pl-5 last:pr-5", column.align === "right" && "text-right tabular-nums", column.className)}>
                  {column.cell(row)}
                </td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
