"use client";

import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { useCallback } from "react";

/** A value kept in the address, so that a link leads to the same view. */
export function useParam(name: string, fallback = ""): [string, (value: string) => void] {
  const params = useSearchParams();
  const router = useRouter();
  const pathname = usePathname();
  const set = useCallback((value: string) => {
    const next = new URLSearchParams(params.toString());
    if (value && value !== fallback) {
      next.set(name, value);
    } else {
      next.delete(name);
    }
    router.replace(pathname + (next.size ? `?${next}` : ""), { scroll: false });
  }, [params, router, pathname, name, fallback]);
  return [params.get(name) ?? fallback, set];
}
