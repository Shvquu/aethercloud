export interface Span {
  text: string;
  color?: string;
  bold?: boolean;
}

/** Readable on the dark console background. */
const COLORS = ["#8b91a7", "#ff7a7a", "#3ecf8e", "#f5b942", "#7aa2ff", "#d08cff", "#4fd1e0", "#e9ebf3"];

/** Splits a console line into coloured parts. Escape sequences other than colours are left out. */
export function parseAnsi(line: string): Span[] {
  const spans: Span[] = [];
  let color: string | undefined;
  let bold = false;
  let last = 0;
  for (const match of line.matchAll(/\u001b\[([\d;?]*)([A-Za-z])/g)) {
    push(line.slice(last, match.index));
    last = match.index + match[0].length;
    if (match[2] !== "m") {
      continue;
    }
    const codes = (match[1] || "0").split(";").map(Number);
    for (let i = 0; i < codes.length; i++) {
      const code = codes[i]!;
      if (code === 0) {
        color = undefined;
        bold = false;
      } else if (code === 1) {
        bold = true;
      } else if (code === 39) {
        color = undefined;
      } else if (code >= 30 && code <= 37) {
        color = COLORS[code - 30];
      } else if (code >= 90 && code <= 97) {
        color = COLORS[code - 90];
      } else if (code === 38 && codes[i + 1] === 2) {
        color = `rgb(${codes.slice(i + 2, i + 5).map((c) => c || 0).join(",")})`;
        i += 4;
      } else if (code === 38 && codes[i + 1] === 5) {
        color = COLORS[(codes[i + 2] ?? 7) % 8];
        i += 2;
      }
    }
  }
  push(line.slice(last));
  return spans;

  function push(text: string) {
    if (text) {
      spans.push({ text, color: color ?? levelColor(line), bold: bold || undefined });
    }
  }
}

/** Colour of a line by its log level, for lines without colours of their own. */
function levelColor(line: string): string | undefined {
  const level = /^\[[^\]]*\b(WARN|ERROR|FATAL)\]?|^\S+ \[[^\]]*\b(WARN|ERROR|FATAL)\]/.exec(line);
  const name = level?.[1] ?? level?.[2];
  return name === undefined ? undefined : name === "WARN" ? COLORS[3] : COLORS[1];
}
