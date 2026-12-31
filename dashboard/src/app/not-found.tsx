import Link from "next/link";
import { Button } from "@/components/ui/button";

export default function NotFound() {
  return (
    <div className="flex min-h-[70vh] flex-col items-center justify-center gap-3 px-6 text-center">
      <h1 className="text-lg font-semibold">This page does not exist</h1>
      <p className="text-sm text-muted">The address may be mistyped, or the page was moved.</p>
      <Button asChild><Link href="/">Go to the overview</Link></Button>
    </div>
  );
}
