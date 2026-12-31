import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";

const PAGES = ["/", "/map/", "/servers/", "/groups/", "/groups/edit/?name=Lobby&kind=SERVER", "/templates/view/?name=lobby", "/backups/", "/players/", "/roots/", "/nodes/",
  "/monitoring/", "/api-access/", "/users/", "/audit/", "/settings/", "/account/", "/cloudflare/", "/cloudflare/?tab=zones", "/cloudflare/?tab=changes"];

for (const colorScheme of ["dark", "light"] as const) {
  test(`has no detectable accessibility problems in the ${colorScheme} theme`, async ({ browser }) => {
    const page = await (await browser.newContext({ colorScheme, reducedMotion: "reduce", storageState: "test-results/admin.json" })).newPage();
    for (const path of PAGES) {
      await page.goto(path);
      await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
      await expect(page.getByRole("status", { name: "Loading" })).toHaveCount(0);
      const { violations } = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21a", "wcag21aa"]).analyze();
      expect.soft(violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target).join(" | ")}`), path).toEqual([]);
    }
  });
}
