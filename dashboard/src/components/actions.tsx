"use client";

import { useCallback, useRef, useState, type ReactNode } from "react";
import { ApiFailure } from "@/lib/api";
import { Button } from "./ui/button";
import { Dialog } from "./ui/dialog";
import { toast } from "./ui/toast";

/** Runs changes one at a time and reports how they ended. Resolves to whether the change succeeded. */
export function useAction() {
  const [pending, setPending] = useState(false);
  const busy = useRef(false);
  const run = useCallback(async (work: () => Promise<unknown>, success?: string): Promise<boolean> => {
    if (busy.current) {
      return false;
    }
    busy.current = true;
    setPending(true);
    try {
      await work();
      if (success) {
        toast.success(success);
      }
      return true;
    } catch (error) {
      if (!(error instanceof ApiFailure)) {
        console.error(error);
      }
      toast.error(error instanceof Error ? error.message : String(error), error instanceof ApiFailure ? error.details : []);
      return false;
    } finally {
      busy.current = false;
      setPending(false);
    }
  }, []);
  return { run, pending };
}

export interface Confirmation {
  title: string;
  text: ReactNode;
  action: string;
  /** Resolves to true when the dialog may close. */
  confirm: () => Promise<boolean>;
}

/** Asks before a step that cannot be undone. */
export function useConfirm(): [ReactNode, (confirmation: Confirmation) => void] {
  const [asked, setAsked] = useState<Confirmation>();
  const [pending, setPending] = useState(false);
  const close = () => setAsked(undefined);
  const dialog = (
    <Dialog
      open={!!asked}
      onClose={close}
      title={asked?.title ?? ""}
      description={asked?.text}
      footer={
        <>
          <Button onClick={close}>Cancel</Button>
          <Button
            variant="danger"
            pending={pending}
            onClick={async () => {
              setPending(true);
              const done = await asked!.confirm();
              setPending(false);
              if (done) {
                close();
              }
            }}
          >
            {asked?.action}
          </Button>
        </>
      }
    />
  );
  return [dialog, setAsked];
}
