import type { ApiError } from "./types";

const BASE = "/api/v1";

/** A request the controller answered with an error, or could not answer at all (status 0). */
export class ApiFailure extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    message: string,
    readonly details: string[] = [],
  ) {
    super(message);
    this.name = "ApiFailure";
  }
}

type Listener = () => void;
const signedOut = new Set<Listener>();

/** Called when the controller no longer accepts the session. */
export function onSignedOut(listener: Listener): Listener {
  signedOut.add(listener);
  return () => signedOut.delete(listener);
}

export type Query = Record<string, string | number | boolean | undefined>;

export function url(path: string, query: Query = {}): string {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(query)) {
    if (value !== undefined && value !== "") {
      search.set(key, String(value));
    }
  }
  const text = search.toString();
  return BASE + path + (text ? `?${text}` : "");
}

/** Joins path segments, encoding each of them. */
export function path(...segments: string[]): string {
  return "/" + segments.map(encodeURIComponent).join("/");
}

async function request<T>(method: string, target: string, body?: unknown, signal?: AbortSignal): Promise<T> {
  // The controller accepts changes made with the session cookie only with this header, which other sites cannot send.
  const headers: Record<string, string> = { "X-Aether-Client": "dashboard", Accept: "application/json" };
  let payload: BodyInit | undefined;
  if (body instanceof Blob) {
    headers["Content-Type"] = "application/zip";
    payload = body;
  } else if (body !== undefined) {
    headers["Content-Type"] = "application/json";
    payload = JSON.stringify(body);
  }
  let response: Response;
  try {
    response = await fetch(target, { method, headers, body: payload, signal, credentials: "same-origin", cache: "no-store" });
  } catch (error) {
    if (signal?.aborted) {
      throw error;
    }
    throw new ApiFailure(0, "UNREACHABLE", "The controller cannot be reached");
  }
  const text = await response.text();
  if (response.ok) {
    return (text ? JSON.parse(text) : undefined) as T;
  }
  let error: Partial<ApiError> = {};
  try {
    error = JSON.parse(text) as ApiError;
  } catch {
    // A reverse proxy in front of the controller answers with its own page.
  }
  if (response.status === 401 && !target.endsWith("/auth/login")) {
    signedOut.forEach((listener) => listener());
  }
  throw new ApiFailure(response.status, error.code ?? "HTTP_" + response.status, error.message ?? `The controller answered with status ${response.status}`,
    error.details ?? []);
}

export const api = {
  get: <T>(target: string, query?: Query, signal?: AbortSignal) => request<T>("GET", url(target, query), undefined, signal),
  post: <T = void>(target: string, body?: unknown, query?: Query) => request<T>("POST", url(target, query), body),
  put: <T = void>(target: string, body?: unknown, query?: Query) => request<T>("PUT", url(target, query), body),
  patch: <T = void>(target: string, body?: unknown) => request<T>("PATCH", url(target), body),
  delete: <T = void>(target: string, query?: Query) => request<T>("DELETE", url(target, query)),
};
