import { describe, expect, it } from "vitest";
import { binaryTicks, nearest, segments, ticks } from "./chart";

describe("chart geometry", () => {
  it("uses round steps that cover the largest value", () => {
    expect(ticks(12)).toEqual([0, 5, 10, 15]);
    expect(ticks(100)).toEqual([0, 25, 50, 75, 100]);
    expect(ticks(0.3)).toEqual([0, 0.1, 0.2, 0.3]);
    expect(ticks(0)).toEqual([0, 1]);
  });

  it("uses steps of whole units for sizes", () => {
    expect(binaryTicks(17_000).map((t) => t / 1024)).toEqual([0, 5, 10, 15, 20]);
    expect(binaryTicks(600)).toEqual([0, 200, 400, 600]);
    expect(binaryTicks(0)).toEqual([0, 1]);
  });

  it("does not connect samples across a gap", () => {
    const at = (second: number) => ({ at: second * 1000, value: 1 });
    expect(segments([at(0), at(10), at(20), at(90), at(100)], 10).map((s) => s.length)).toEqual([3, 2]);
    expect(segments([], 10)).toEqual([]);
  });

  it("finds the sample closest to the pointer", () => {
    const times = [0, 10, 20, 30];
    expect([-5, 4, 6, 24, 99].map((t) => nearest(times, t))).toEqual([0, 0, 1, 2, 3]);
  });
});
