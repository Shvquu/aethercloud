import { expect, it } from "vitest";
import { formatPairs, parseList, parsePairs } from "./form";

it("reads lists and pairs as people type them", () => {
  expect(parseList(" eu, us\nasia,,eu ")).toEqual(["eu", "us", "asia"]);
  expect(parsePairs("# comment\nmotd = Hello = world\n\nbroken\nempty=")).toEqual({ motd: "Hello = world", empty: "" });
  expect(parsePairs(formatPairs({ a: "1", b: "x=y" }))).toEqual({ a: "1", b: "x=y" });
});
