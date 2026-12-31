import { expect, test } from "@playwright/test";

test("sign in and wait for the network", async ({ page }) => {
  test.setTimeout(180_000);
  await page.goto("/");
  await page.getByLabel("Username").fill("admin");
  await page.getByLabel("Password").fill("wrong-password-here");
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(page.getByRole("alert").filter({ hasText: /password/i })).toBeVisible();
  await page.getByLabel("Password").fill("correct-horse-battery");
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(page.getByRole("heading", { name: "Overview" })).toBeVisible();
  // The session is only in a cookie that scripts cannot read.
  expect(await page.evaluate(() => document.cookie)).toBe("");
  await expect.poll(async () => (await (await page.request.get("/api/v1/players")).json()).length, { timeout: 150_000 }).toBeGreaterThanOrEqual(12);
  await page.context().storageState({ path: "test-results/admin.json" });
});
