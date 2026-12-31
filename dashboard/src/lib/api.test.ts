import { afterEach, describe, expect, it, vi } from "vitest";
import { api, ApiFailure, onSignedOut, path, url } from "./api";

function answer(status: number, body?: unknown) {
  const fetch = vi.fn(async (...[]: [target: string, init: RequestInit]) => new Response(body === undefined ? null : typeof body === "string" ? body : JSON.stringify(body), { status }));
  vi.stubGlobal("fetch", fetch);
  return fetch;
}

describe("api", () => {
  afterEach(() => vi.unstubAllGlobals());

  it("encodes paths and leaves out empty parameters", () => {
    expect(path("templates", "a/b ?")).toBe("/templates/a%2Fb%20%3F");
    expect(url("/audit", { actor: "", action: "a b", limit: 5, before: undefined })).toBe("/api/v1/audit?action=a+b&limit=5");
  });

  it("marks requests as coming from the dashboard and sends JSON", async () => {
    const fetch = answer(204);
    await expect(api.post("/servers/x/stop", { force: true })).resolves.toBeUndefined();
    const init = fetch.mock.calls[0]![1];
    expect(init.headers).toMatchObject({ "X-Aether-Client": "dashboard", "Content-Type": "application/json" });
    expect(init.body).toBe('{"force":true}');
  });

  it("reports the error of the controller with its details", async () => {
    answer(400, { code: "INVALID", message: "Invalid group", details: ["memory must be positive"] });
    await expect(api.get("/groups")).rejects.toMatchObject({ status: 400, code: "INVALID", message: "Invalid group", details: ["memory must be positive"] });
  });

  it("copes with answers of a reverse proxy and with no answer", async () => {
    answer(502, "<html>Bad gateway</html>");
    await expect(api.get("/roots")).rejects.toMatchObject({ status: 502, message: "The controller answered with status 502" });
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new TypeError("Failed to fetch")));
    await expect(api.get("/roots")).rejects.toBeInstanceOf(ApiFailure);
  });

  it("tells the session when it ended, but not after a wrong password", async () => {
    const ended = vi.fn();
    const stop = onSignedOut(ended);
    answer(401, { code: "UNAUTHORIZED", message: "Wrong password" });
    await expect(api.post("/auth/login", {})).rejects.toThrow();
    expect(ended).not.toHaveBeenCalled();
    await expect(api.get("/roots")).rejects.toThrow();
    expect(ended).toHaveBeenCalledOnce();
    stop();
  });
});
