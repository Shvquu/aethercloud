import type { CloudEvent, LogLines } from "./types";

export type LiveStatus = "connecting" | "live" | "offline";
type EventListener = (event: CloudEvent) => void;

interface ConsoleListener {
  /** New output. */
  onLines: (lines: string[]) => void;
  /** The stream has begun, also again after an interruption. What was written before has to be read from the log. */
  onStart: () => void;
}

const FIRST_RETRY = 1_000;
const MAX_RETRY = 20_000;
const PING_INTERVAL = 25_000;

/**
 * The connection to the event stream. It reconnects on its own; listeners of `onOpen` then load again what they show, because
 * events of the time without a connection are not repeated.
 */
export class LiveConnection {
  private socket?: WebSocket;
  private retry = FIRST_RETRY;
  private timer?: ReturnType<typeof setTimeout>;
  private ping?: ReturnType<typeof setInterval>;
  private wanted = false;
  private opened = false;
  private state: LiveStatus = "offline";
  private readonly events = new Set<EventListener>();
  private readonly statusListeners = new Set<() => void>();
  private readonly reopened = new Set<() => void>();
  private readonly consoles = new Map<string, Set<ConsoleListener>>();

  constructor(private readonly open: () => WebSocket) {}

  start(): void {
    if (!this.wanted) {
      this.wanted = true;
      this.connect();
    }
  }

  stop(): void {
    this.wanted = false;
    this.opened = false;
    clearTimeout(this.timer);
    clearInterval(this.ping);
    this.socket?.close();
    this.socket = undefined;
    this.setStatus("offline");
  }

  status = (): LiveStatus => this.state;

  onStatus = (listener: () => void) => {
    this.statusListeners.add(listener);
    return () => this.statusListeners.delete(listener);
  };

  onEvent(listener: EventListener) {
    this.events.add(listener);
    return () => this.events.delete(listener);
  }

  /** Called whenever a connection was established again after it had been lost. */
  onReopen(listener: () => void) {
    this.reopened.add(listener);
    return () => this.reopened.delete(listener);
  }

  watchConsole(instance: string, listener: ConsoleListener) {
    let listeners = this.consoles.get(instance);
    if (!listeners) {
      listeners = new Set();
      this.consoles.set(instance, listeners);
      this.send({ type: "console", instance, enabled: true });
    }
    listeners.add(listener);
    return () => {
      listeners.delete(listener);
      if (listeners.size === 0 && this.consoles.get(instance) === listeners) {
        this.consoles.delete(instance);
        this.send({ type: "console", instance, enabled: false });
      }
    };
  }

  private connect(): void {
    this.setStatus("connecting");
    const socket = this.open();
    this.socket = socket;
    socket.onopen = () => {
      this.retry = FIRST_RETRY;
      this.send({ type: "subscribe", events: ["*"] });
      for (const instance of this.consoles.keys()) {
        this.send({ type: "console", instance, enabled: true });
      }
      this.ping = setInterval(() => this.send({ type: "ping" }), PING_INTERVAL);
      this.setStatus("live");
      if (this.opened) {
        this.reopened.forEach((listener) => listener());
      }
      this.opened = true;
    };
    socket.onmessage = (message) => this.receive(String(message.data));
    socket.onclose = () => {
      clearInterval(this.ping);
      if (this.socket !== socket || !this.wanted) {
        return;
      }
      this.setStatus("offline");
      this.timer = setTimeout(() => this.connect(), this.retry);
      this.retry = Math.min(this.retry * 2, MAX_RETRY);
    };
  }

  private receive(text: string): void {
    const event = JSON.parse(text) as CloudEvent;
    if (event.type === "ConsoleLines") {
      const data = event.data as LogLines;
      this.consoles.get(data.instanceId)?.forEach((listener) => listener.onLines(data.lines));
    } else if (event.type === "console") {
      const answer = event as unknown as { instanceId: string; enabled: boolean };
      if (answer.enabled) {
        this.consoles.get(answer.instanceId)?.forEach((listener) => listener.onStart());
      }
    } else if (event.at) {
      this.events.forEach((listener) => listener(event));
    }
  }

  private send(message: object): void {
    if (this.socket?.readyState === 1) {
      this.socket.send(JSON.stringify(message));
    }
  }

  private setStatus(status: LiveStatus): void {
    if (this.state !== status) {
      this.state = status;
      this.statusListeners.forEach((listener) => listener());
    }
  }
}

export const live = new LiveConnection(
  () => new WebSocket(`${location.protocol === "https:" ? "wss" : "ws"}://${location.host}/api/v1/ws`),
);
