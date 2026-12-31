"use client";

import { Backups } from "@/components/backups";
import { Page } from "@/components/page";

export default function BackupsPage() {
  return (
    <Page title="Backups" description="Copies of persistent servers and proxies, also of those that were deleted.">
      <Backups path="/backups" />
    </Page>
  );
}
