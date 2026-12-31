export const Mark = ({ className }: { className?: string }) => (
  <svg viewBox="0 0 32 32" className={className} aria-hidden>
    <rect width="32" height="32" rx="7" fill="#6d4aff" />
    <path d="M9 23 16 8l7 15M11.8 17.5h8.4" fill="none" stroke="#fff" strokeWidth="2.8" strokeLinecap="round" strokeLinejoin="round" />
  </svg>
);

export const Logo = () => (
  <span className="flex items-center gap-2.5">
    <Mark className="size-7" />
    <span className="leading-tight">
      <span className="block text-sm font-semibold tracking-wide">AETHER</span>
      <span className="block text-[11px] text-muted">CloudSystem</span>
    </span>
  </span>
);
