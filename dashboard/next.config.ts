import type { NextConfig } from "next";

// The dashboard is a set of static files that the controller serves. In development, requests to the API go to a controller
// that runs elsewhere: AETHER_URL=http://127.0.0.1:7400 npm run dev
const target = process.env.AETHER_URL ?? "http://127.0.0.1:7400";
const development = process.env.NODE_ENV === "development";

const config: NextConfig = {
  output: development ? undefined : "export",
  trailingSlash: true,
  images: { unoptimized: true },
  reactStrictMode: true,
  poweredByHeader: false,
  skipTrailingSlashRedirect: development,
  ...(development && {
    rewrites: async () => [{ source: "/api/:path*", destination: `${target}/api/:path*` }],
  }),
};

export default config;
