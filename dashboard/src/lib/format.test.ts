import { describe, expect, it } from "vitest";
import { bytes, duration, label, megabytes, percent, plural, since } from "./format";

describe("format", () => {
  it("shortens sizes", () => {
    expect([megabytes(512), megabytes(1536), megabytes(204_800), megabytes(3_145_728)]).toEqual(["512 MB", "1.5 GB", "200 GB", "3 TB"]);
    expect([bytes(40), bytes(2048), bytes(5_242_880)]).toEqual(["40 B", "2 KB", "5 MB"]);
  });

  it("shows the two largest units of a duration", () => {
    expect([0, 59, 60, 3_725, 90_000, 172_800].map(duration)).toEqual(["0s", "59s", "1m", "1h 2m", "1d 1h", "2d"]);
  });

  it("tells how long ago something was, or when it will be", () => {
    const now = Date.parse("2026-01-01T12:00:00Z");
    expect(since("2026-01-01T11:59:58Z", now)).toBe("just now");
    expect(since("2026-01-01T12:00:09Z", now)).toBe("just now");
    expect(since("2026-01-01T10:30:00Z", now)).toBe("1h 30m ago");
    expect(since("2026-01-02T12:00:00Z", now)).toBe("in 1d");
  });

  it("writes constants, percentages and counts for people", () => {
    expect(label("AWAITING_ENROLLMENT")).toBe("Awaiting enrollment");
    expect([percent(0), percent(0.5), percent(1), percent(42.4)]).toEqual(["0%", "0.5%", "1%", "42%"]);
    expect([plural(1, "proxy", "proxies"), plural(1200, "player")]).toEqual(["1 proxy", "1,200 players"]);
  });
});
