import { expect, it } from "vitest";
import { allows } from "./session";

it("matches permissions like the controller", () => {
  expect(allows(["*"], "users.write")).toBe(true);
  expect(allows(["instances.*"], "instances.console")).toBe(true);
  expect(allows(["instances.*"], "instancesx.read")).toBe(false);
  expect(allows(["instances.read"], "instances.write")).toBe(false);
  expect(allows([], "system.read")).toBe(false);
});
