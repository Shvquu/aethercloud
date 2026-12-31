"use client";

import { useSyncExternalStore } from "react";
import { THEME_KEY } from "./theme-script";

export type Theme = "dark" | "light";
const listeners = new Set<() => void>();

export function setTheme(theme: Theme) {
  document.documentElement.dataset.theme = theme;
  try {
    localStorage.setItem(THEME_KEY, theme);
  } catch {
    // The choice then lasts until the page is closed.
  }
  listeners.forEach((l) => l());
}

export const useTheme = (): Theme => useSyncExternalStore(
  (l) => (listeners.add(l), () => listeners.delete(l)),
  () => (document.documentElement.dataset.theme === "light" ? "light" : "dark"),
  () => "dark",
);
