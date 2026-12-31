import { describe, expect, it } from "vitest";
import { parseAnsi } from "./ansi";

describe("console colours", () => {
  it("splits a line where its colour changes", () => {
    const spans = parseAnsi("\u001b[32mDone\u001b[0m in \u001b[38;2;1;2;3m3 s\u001b[m!");
    expect(spans.map((s) => s.text)).toEqual(["Done", " in ", "3 s", "!"]);
    expect(spans[0]!.color).toBeDefined();
    expect(spans[1]!.color).toBeUndefined();
    expect(spans[2]!.color).toBe("rgb(1,2,3)");
  });

  it("leaves out other escape sequences and keeps markup as text", () => {
    expect(parseAnsi("\u001b[2K\u001b[1G> <img src=x onerror=alert(1)>").map((s) => s.text).join("")).toBe("> <img src=x onerror=alert(1)>");
  });

  it("colours warnings and errors by their level", () => {
    expect(parseAnsi("[12:00:00 WARN]: Can't keep up!")[0]!.color).toBe("#f5b942");
    expect(parseAnsi("[12:00:00 ERROR]: No")[0]!.color).toBe("#ff7a7a");
    expect(parseAnsi("[12:00:00 INFO]: an ERROR in text")[0]!.color).toBeUndefined();
  });
});
