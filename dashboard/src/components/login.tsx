"use client";

import { useState, type FormEvent } from "react";
import { ApiFailure } from "@/lib/api";
import { useSession } from "@/lib/session";
import { Logo } from "./logo";
import { Button } from "./ui/button";
import { Card } from "./ui/card";
import { Field, Input } from "./ui/form";

export function Login() {
  const { signIn } = useSession();
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string>();

  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    setPending(true);
    setError(undefined);
    try {
      await signIn(String(form.get("username")), String(form.get("password")));
    } catch (failure) {
      setError(failure instanceof ApiFailure ? failure.message : "Signing in failed");
      setPending(false);
    }
  };

  return (
    <main className="flex min-h-screen flex-col items-center justify-center gap-8 px-4">
      <Logo />
      <Card className="w-full max-w-sm p-6">
        <h1 className="text-base font-semibold">Sign in</h1>
        <p className="mt-1 text-[13px] text-muted">One Cloud. Every Server.</p>
        <form onSubmit={submit} className="mt-5 space-y-4">
          <Field label="Username">{(id) => <Input id={id} name="username" autoComplete="username" autoCapitalize="none" required autoFocus />}</Field>
          <Field label="Password">{(id) => <Input id={id} name="password" type="password" autoComplete="current-password" required />}</Field>
          {error && <p role="alert" className="rounded-md bg-bad-soft px-3 py-2 text-[13px] text-bad">{error}</p>}
          <Button type="submit" variant="primary" className="w-full" pending={pending}>Sign in</Button>
        </form>
      </Card>
    </main>
  );
}
