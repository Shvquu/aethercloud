/** Geometry of the line charts. */

export interface Point {
  at: number;
  value: number;
}

/** Round steps for an axis from zero to at least `max`. */
export function ticks(max: number, count = 4): number[] {
  if (!(max > 0)) {
    return [0, 1];
  }
  const raw = max / count;
  const magnitude = 10 ** Math.floor(Math.log10(raw));
  const step = [1, 2, 2.5, 5, 10].map((m) => m * magnitude).find((s) => s >= raw * 0.999)!;
  const result = [0];
  while (result.at(-1)! < max * 0.999) {
    result.push(Number((result.length * step).toPrecision(12)));
  }
  return result;
}

/** Like `ticks`, with steps that are round in the units of 1024 that sizes are shown in. */
export function binaryTicks(max: number, count = 4): number[] {
  const unit = max >= 1 ? 1024 ** Math.floor(Math.log2(max) / 10) : 1;
  return ticks(max / unit, count).map((t) => t * unit);
}

/** Splits a series where samples are missing, so that no line is drawn across a time without data. */
export function segments(points: Point[], stepSeconds: number): Point[][] {
  const result: Point[][] = [];
  let previous: Point | undefined;
  for (const point of points) {
    if (!previous || point.at - previous.at > stepSeconds * 3_000) {
      result.push([]);
    }
    result.at(-1)!.push(point);
    previous = point;
  }
  return result;
}

/** Index of the entry closest to a time, in a sorted list of times. */
export function nearest(times: number[], at: number): number {
  let low = 0;
  let high = times.length - 1;
  while (low < high) {
    const middle = (low + high) >> 1;
    if (times[middle]! < at) {
      low = middle + 1;
    } else {
      high = middle;
    }
  }
  return low > 0 && at - times[low - 1]! <= times[low]! - at ? low - 1 : low;
}
