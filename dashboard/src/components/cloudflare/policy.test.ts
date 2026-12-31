import { describe, expect, it } from "vitest";
import { completeName, draftOf, lines, requestOf } from "./policy";

describe("completeName", () => {
  it("adds the zone when it is missing", () => {
    expect(completeName("play", "example.com")).toBe("play.example.com");
    expect(completeName("Play.Example.com.", "example.com")).toBe("play.example.com");
    expect(completeName("", "example.com")).toBe("example.com");
    expect(completeName("@", "example.com")).toBe("example.com");
    expect(completeName("evilexample.com", "example.com")).toBe("evilexample.com.example.com");
  });
});

describe("lines", () => {
  it("keeps the words of a text together", () => {
    expect(lines("203.0.113.1, 203.0.113.2\n\n203.0.113.3", "A")).toEqual(["203.0.113.1", "203.0.113.2", "203.0.113.3"]);
    expect(lines("v=spf1 a, mx -all\nsecond", "TXT")).toEqual(["v=spf1 a, mx -all", "second"]);
  });
});

describe("requestOf", () => {
  const draft = { ...draftOf(undefined, "acc/zone"), name: "play", proxyGroup: "Proxy" };

  it("sends either a proxy group or values", () => {
    expect(requestOf({ ...draft, values: "left over" }, "example.com")).toMatchObject({ account: "acc", zoneId: "zone", name: "play.example.com", proxyGroup: "Proxy", values: [], ttl: undefined });
    const fixed = requestOf({ ...draft, type: "A", source: "fixed", values: "203.0.113.1" }, "example.com");
    expect(fixed).toMatchObject({ values: ["203.0.113.1"], ttl: 1, port: 25565 });
    expect(fixed.proxyGroup).toBeUndefined();
  });

  it("never asks for Cloudflare's HTTP proxy on a Minecraft name", () => {
    const web = { ...draft, type: "A" as const, source: "fixed" as const, proxied: true };
    expect(requestOf(web, "example.com").proxied).toBe(false);
    expect(requestOf({ ...web, purpose: "DASHBOARD" }, "example.com").proxied).toBe(true);
  });

  it("switches to fixed values for types that can't follow proxies", () => {
    expect(requestOf({ ...draft, type: "TXT", values: "hello world" }, "example.com")).toMatchObject({ values: ["hello world"], proxyGroup: undefined });
  });
});
