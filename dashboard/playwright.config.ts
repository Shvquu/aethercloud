import { defineConfig } from "@playwright/test";

// The tests run against a real controller with two nodes, see the class Stack in tests/e2e. Build the dashboard before.
const url = process.env.AETHER_URL ?? "http://127.0.0.1:7410";
const ADMIN_PASSWORD = "correct-horse-battery";

export default defineConfig({
  testDir: "e2e",
  timeout: 60_000,
  expect: { timeout: 20_000 },
  fullyParallel: true,
  workers: process.env.CI ? 2 : 3,
  forbidOnly: !!process.env.CI,
  reporter: process.env.CI ? [["list"], ["html", { open: "never" }]] : "list",
  use: {
    baseURL: url,
    trace: "retain-on-failure",
    launchOptions: { executablePath: process.env.CHROME_PATH, args: ["--no-proxy-server"] },
  },
  webServer: {
    command: "../gradlew -p .. -q --console=plain :tests:e2e:stack",
    url: `${url}/api/v1/system/health`,
    env: { AETHER_ADMIN_PASSWORD: ADMIN_PASSWORD },
    timeout: 300_000,
    reuseExistingServer: !process.env.CI,
  },
  projects: [
    { name: "setup", testMatch: "setup.ts" },
    { name: "dashboard", dependencies: ["setup"], use: { storageState: "test-results/admin.json" } },
  ],
});
