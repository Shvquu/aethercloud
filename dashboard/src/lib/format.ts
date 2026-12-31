/** Text for numbers and dates. Everything uses English formats, the language of the dashboard. */

const NUMBER = new Intl.NumberFormat("en");
const DATE = new Intl.DateTimeFormat("en", { dateStyle: "medium", timeStyle: "medium", hourCycle: "h23" });

export const number = (value: number) => NUMBER.format(value);

export const percent = (value: number) => `${value < 10 ? Math.round(value * 10) / 10 : Math.round(value)}%`;

export function megabytes(value: number): string {
  if (value < 1024) {
    return `${Math.round(value)} MB`;
  }
  const gigabytes = value / 1024;
  return gigabytes < 1024 ? `${trim(gigabytes)} GB` : `${trim(gigabytes / 1024)} TB`;
}

export function bytes(value: number): string {
  if (value < 1024) {
    return `${Math.round(value)} B`;
  }
  return value < 1024 * 1024 ? `${trim(value / 1024)} KB` : megabytes(value / 1024 / 1024);
}

export const rate = (bytesPerSecond: number) => `${bytes(bytesPerSecond)}/s`;

function trim(value: number): string {
  return value >= 100 ? String(Math.round(value)) : value.toFixed(1).replace(/\.0$/, "");
}

export function duration(seconds: number): string {
  const s = Math.max(0, Math.floor(seconds));
  const units: [string, number][] = [["d", 86_400], ["h", 3_600], ["m", 60], ["s", 1]];
  const first = units.findIndex(([, size]) => s >= size);
  if (first < 0) {
    return "0s";
  }
  return units.slice(first, first + 2).map(([unit, size], i, all) => {
    const rest = i === 0 ? s : s % (all[0]?.[1] ?? 1);
    return [Math.floor(rest / size), unit] as const;
  }).filter(([amount], i) => i === 0 || amount > 0).map(([amount, unit]) => amount + unit).join(" ");
}

export const dateTime = (iso: string) => DATE.format(new Date(iso));

export function since(iso: string, now: number): string {
  const seconds = (now - Date.parse(iso)) / 1000;
  // The clock of the page moves in steps of ten seconds, so what just happened can lie slightly ahead of it.
  return seconds > -15 && seconds < 5 ? "just now" : seconds < 0 ? `in ${duration(-seconds)}` : `${duration(seconds)} ago`;
}

/** `RUNNING` becomes `Running`, `AWAITING_ENROLLMENT` becomes `Awaiting enrollment`. */
export function label(constant: string): string {
  const text = constant.toLowerCase().replaceAll("_", " ");
  return text.charAt(0).toUpperCase() + text.slice(1);
}

export const plural = (count: number, one: string, many = one + "s") => `${number(count)} ${count === 1 ? one : many}`;
