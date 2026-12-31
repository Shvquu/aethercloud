import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { LiveConnection } from "./live";

class FakeSocket {
  readyState = 0;
  sent: Record<string, unknown>[] = [];
  onopen?: () => void;
  onclose?: () => void;
  onmessage?: (event: { data: string }) => void;

  send(text: string) {
    this.sent.push(JSON.parse(text));
  }

  close() {
    this.readyState = 3;
    this.onclose?.();
  }

  connect() {
    this.readyState = 1;
    this.onopen?.();
  }

  receive(message: object) {
    this.onmessage?.({ data: JSON.stringify(message) });
  }
}

describe("live connection", () => {
  let sockets: FakeSocket[];
  let live: LiveConnection;

  beforeEach(() => {
    vi.useFakeTimers();
    sockets = [];
    live = new LiveConnection(() => {
      sockets.push(new FakeSocket());
      return sockets.at(-1) as unknown as WebSocket;
    });
  });
  afterEach(() => vi.useRealTimers());

  it("subscribes to events and passes them on", () => {
    const events = vi.fn();
    live.onEvent(events);
    live.start();
    sockets[0]!.connect();
    expect(sockets[0]!.sent).toEqual([{ type: "subscribe", events: ["*"] }]);
    sockets[0]!.receive({ type: "subscribed", events: ["*"] });
    sockets[0]!.receive({ id: "1", type: "ServerStarted", at: "2026-01-01T00:00:00Z", data: {} });
    expect(events).toHaveBeenCalledTimes(1);
    expect(live.status()).toBe("live");
  });

  it("reconnects with growing pauses and asks for a reload then", () => {
    const reopened = vi.fn();
    live.onReopen(reopened);
    live.start();
    sockets[0]!.connect();
    sockets[0]!.close();
    expect(live.status()).toBe("offline");
    vi.advanceTimersByTime(1_000);
    sockets[1]!.close();
    vi.advanceTimersByTime(1_999);
    expect(sockets).toHaveLength(2);
    vi.advanceTimersByTime(1);
    sockets[2]!.connect();
    expect(reopened).toHaveBeenCalledOnce();
  });

  it("streams a console once for several viewers, and again after a reconnect", () => {
    live.start();
    sockets[0]!.connect();
    const [first, second] = [{ onLines: vi.fn(), onStart: vi.fn() }, { onLines: vi.fn(), onStart: vi.fn() }];
    const stopFirst = live.watchConsole("srv_1", first);
    const stopSecond = live.watchConsole("srv_1", second);
    const consoles = () => sockets.at(-1)!.sent.filter((m) => m.type === "console").map((m) => m.enabled);
    expect(consoles()).toEqual([true]);
    sockets[0]!.receive({ type: "ConsoleLines", at: "2026-01-01T00:00:00Z", data: { instanceId: "srv_1", lines: ["hello"] } });
    expect(first.onLines).toHaveBeenCalledWith(["hello"]);
    expect(second.onLines).toHaveBeenCalledWith(["hello"]);
    sockets[0]!.close();
    vi.advanceTimersByTime(1_000);
    sockets[1]!.connect();
    expect(consoles()).toEqual([true]);
    expect(first.onStart).not.toHaveBeenCalled();
    sockets[1]!.receive({ type: "console", instanceId: "srv_1", enabled: true });
    expect(first.onStart).toHaveBeenCalledOnce();
    stopFirst();
    expect(consoles()).toEqual([true]);
    stopSecond();
    expect(consoles()).toEqual([true, false]);
  });

  it("stays closed after it was stopped", () => {
    live.start();
    sockets[0]!.connect();
    live.stop();
    vi.advanceTimersByTime(60_000);
    expect(sockets).toHaveLength(1);
  });
});
