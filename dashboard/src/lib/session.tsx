"use client";

import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from "react";
import { api, ApiFailure, onSignedOut } from "./api";
import { connectResources } from "./resources";
import type { Identity } from "./types";

interface SessionState {
  /** Undefined while it is not known yet, null without a session. */
  identity?: Identity | null;
  /** Set when the controller does not answer at all. */
  failure?: ApiFailure;
  can: (permission: string) => boolean;
  signIn: (username: string, password: string) => Promise<void>;
  signOut: () => Promise<void>;
  retry: () => void;
}

const SessionContext = createContext<SessionState | null>(null);

/** Same rule as the controller: `*` covers everything and `instances.*` everything that starts with `instances.`. */
export function allows(granted: string[], permission: string): boolean {
  return granted.some((g) => g === "*" || g === permission || (g.endsWith(".*") && permission.startsWith(g.slice(0, -1))));
}

export function SessionProvider({ children }: { children: ReactNode }) {
  const [identity, setIdentity] = useState<Identity | null>();
  const [failure, setFailure] = useState<ApiFailure>();
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let current = true;
    api.get<Identity>("/auth/me").then(
      (me) => current && (setIdentity(me), setFailure(undefined)),
      (error: ApiFailure) => {
        if (current && error.status === 401) {
          setIdentity(null);
          setFailure(undefined);
        } else if (current) {
          setFailure(error);
        }
      },
    );
    return () => {
      current = false;
    };
  }, [attempt]);

  useEffect(() => onSignedOut(() => setIdentity(null)), []);

  const signedInAs = identity?.userId;
  useEffect(() => (signedInAs ? connectResources() : undefined), [signedInAs]);

  const signIn = useCallback(async (username: string, password: string) => {
    const response = await api.post<{ identity: Identity }>("/auth/login", { username, password });
    setIdentity(response.identity);
  }, []);
  const signOut = useCallback(async () => {
    await api.post("/auth/logout");
    setIdentity(null);
  }, []);
  const state = useMemo<SessionState>(() => ({
    identity, failure, signIn, signOut,
    can: (permission) => allows(identity?.permissions ?? [], permission),
    retry: () => {
      setFailure(undefined);
      setAttempt((a) => a + 1);
    },
  }), [identity, failure, signIn, signOut]);
  return <SessionContext value={state}>{children}</SessionContext>;
}

export function useSession(): SessionState {
  const state = useContext(SessionContext);
  if (!state) {
    throw new Error("No session provider");
  }
  return state;
}
