import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ResourceStore } from "./resources";

const event = (type: string, data: unknown = {}) => ({ id: "1", type, at: "2026-01-01T00:00:00Z", data });

describe("resources", () => {
  let answers: Record<string, unknown>;
  const load = vi.fn(async (key: string) => {
    if (answers[key] instanceof Error) {
      throw answers[key];
    }
    return answers[key];
  });
  let store: ResourceStore;

  beforeEach(() => {
    vi.useFakeTimers();
    load.mockClear();
    answers = { "/servers": ["a"], "/servers/1/logs?lines=5": ["line"], "/groups": ["g"], "/system/statistics": { players: 1 } };
    store = new ResourceStore(load);
  });
  afterEach(() => vi.useRealTimers());

  it("loads once for several listeners", async () => {
    const [a, b] = [vi.fn(), vi.fn()];
    store.subscribe("/servers", a);
    store.subscribe("/servers", b);
    expect(store.snapshot("/servers").loading).toBe(true);
    await vi.runAllTimersAsync();
    expect(load).toHaveBeenCalledOnce();
    expect(store.snapshot("/servers")).toEqual({ data: ["a"], loading: false });
    expect(b).toHaveBeenCalled();
  });

  it("answers a burst of events with one request, for affected paths only", async () => {
    ["/servers", "/servers/1/logs?lines=5", "/system/statistics"].forEach((key) => store.subscribe(key, () => {}));
    await vi.runAllTimersAsync();
    load.mockClear();
    for (let i = 0; i < 5; i++) {
      store.handle(event("InstanceStateChanged"));
    }
    await vi.runAllTimersAsync();
    expect(load.mock.calls.map(([key]) => key)).toEqual(["/servers"]);
  });

  it("takes statistics from the event itself", async () => {
    store.subscribe("/system/statistics", () => {});
    await vi.runAllTimersAsync();
    store.handle(event("ResourceUsageChanged", { players: 7 }));
    expect(store.snapshot("/system/statistics").data).toEqual({ players: 7 });
  });

  it("tells configuration changes apart", async () => {
    store.subscribe("/groups", () => {});
    await vi.runAllTimersAsync();
    load.mockClear();
    store.handle(event("CloudConfigurationChanged", { kind: "template" }));
    await vi.runAllTimersAsync();
    expect(load).not.toHaveBeenCalled();
    store.handle(event("CloudConfigurationChanged", { kind: "group" }));
    await vi.runAllTimersAsync();
    expect(load).toHaveBeenCalledOnce();
  });

  it("keeps the last content next to an error and shows it again on return", async () => {
    const stop = store.subscribe("/servers", () => {});
    await vi.runAllTimersAsync();
    answers["/servers"] = new Error("down");
    await store.refresh("/servers");
    expect(store.snapshot("/servers")).toMatchObject({ data: ["a"], error: { message: "down" } });
    stop();
    answers["/servers"] = ["b"];
    store.subscribe("/servers", () => {});
    expect(store.snapshot("/servers").data).toEqual(["a"]);
    await vi.runAllTimersAsync();
    expect(store.snapshot("/servers")).toEqual({ data: ["b"], loading: false });
  });
});
