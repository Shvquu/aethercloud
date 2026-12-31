import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { expect, test, type Page } from "@playwright/test";

const row = (page: Page, text: string) => page.getByRole("row").filter({ has: page.getByRole("link", { name: text, exact: true }) });

/** Fails a test when the page reports an error of its own, such as a violated content security policy. */
test.beforeEach(({ page }) => {
  page.on("pageerror", (error) => expect(error).toBeUndefined());
  page.on("console", (message) => {
    if (message.type() === "error" && !message.text().startsWith("Failed to load resource")) {
      expect(message.text()).toBe("");
    }
  });
});

test("shows the network and follows it live", async ({ page }) => {
  await page.goto("/");
  await expect(page.getByText("Live", { exact: true })).toBeVisible();
  await expect(page.getByText("Players online")).toBeVisible();
  await expect(row(page, "fra-1")).toContainText("Online");
  await expect(row(page, "ash-1")).toContainText("Online");
  await page.getByRole("link", { name: "Infrastructure Map" }).click();
  await expect(page.getByRole("link", { name: /Proxy-1/ })).toBeVisible();
  await expect(page.getByRole("link", { name: /Survival-1/ })).toContainText("4 players");
});

test("runs a group from its creation to its end", async ({ page }) => {
  test.setTimeout(120_000);
  await page.goto("/groups/");
  await page.getByRole("link", { name: "Create server group" }).click();
  await page.getByLabel("Name", { exact: true }).fill("Arena");
  await page.getByLabel("Minecraft version").fill("26.3");
  await page.getByLabel("Heap at start (MB)").fill("128");
  await page.getByLabel("Largest heap (MB)").fill("128");
  await page.getByLabel("CPU cores").fill("0.5");
  await page.getByLabel("Properties").fill("motd=Arena\npvp=true");
  await page.getByRole("button", { name: "Create group" }).click();
  await expect(row(page, "Arena")).toContainText("1 of 1");

  // The console shows what the server writes as it happens.
  await page.goto("/servers/?group=Arena");
  await expect(row(page, "Arena-1")).toContainText("Running");
  await page.getByRole("link", { name: "Arena-1" }).click();
  await page.getByRole("tab", { name: "Console" }).click();
  const log = page.getByRole("log");
  await expect(log).toContainText("Listening on");
  await page.getByLabel("Console command").fill("/ping <b>1</b>");
  await page.getByRole("button", { name: "Send" }).click();
  await expect(log).toContainText("unknown command ping <b>1</b>");

  // Files.
  await page.getByRole("tab", { name: "Files" }).click();
  await page.getByRole("button", { name: /server\.properties/ }).click();
  const editor = page.getByLabel("Content of server.properties");
  await expect(editor).toHaveValue(/pvp=true/);
  await editor.fill((await editor.inputValue()) + "\nspawn-protection=0\n");
  await page.getByRole("button", { name: "Save" }).click();
  await expect(page.getByText(/server.properties was saved/)).toBeVisible();
  await expect(page.getByText("Not saved")).toBeHidden();

  // A crash is recorded with the output before it, and the server comes back.
  await page.getByRole("tab", { name: "Console" }).click();
  await page.getByLabel("Console command").fill("crash");
  await page.getByRole("button", { name: "Send" }).click();
  await page.getByRole("tab", { name: "Crashes" }).click();
  await page.getByRole("button", { name: /exit code 7/ }).click();
  await expect(page.locator("pre")).toContainText("Listening on");
  await expect(page.getByRole("heading", { level: 1 })).toContainText("Running");

  // The number of servers.
  await page.goto("/groups/");
  await page.getByRole("button", { name: "Actions for Arena" }).click();
  await page.getByRole("menuitem", { name: "Edit" }).click();
  await page.getByLabel("Most instances").fill("3");
  await page.getByRole("button", { name: "Save" }).click();
  await expect(page.getByText("Arena was saved")).toBeVisible();

  // Its files can be kept from now on, and be given up again after a confirmation.
  const keep = page.getByRole("switch", { name: "Keep files between starts" });
  await page.reload();
  await keep.click();
  await page.getByRole("button", { name: "Save" }).click();
  await expect(page.getByText("Arena was saved")).toBeVisible();
  await page.goto("/groups/");
  await expect(row(page, "Arena")).toContainText("Persistent");
  await page.goto("/groups/edit/?name=Arena&kind=SERVER");
  await keep.click();
  await page.getByRole("button", { name: "Save" }).click();
  await expect(page.getByRole("dialog")).toContainText("fresh files");
  await page.getByRole("button", { name: "Save and start fresh" }).click();
  await expect(page.getByText("Arena was saved")).toBeVisible();
  await page.goto("/groups/");
  await expect(row(page, "Arena")).not.toContainText("Persistent");
  await page.getByRole("button", { name: "Actions for Arena" }).click();
  await page.getByRole("menuitem", { name: "Scale" }).click();
  await page.getByRole("switch").click();
  await page.getByLabel("Instances", { exact: true }).fill("2");
  await page.getByRole("button", { name: "Apply" }).click();
  await expect(row(page, "Arena")).toContainText("2 of 2");

  await page.getByRole("button", { name: "Actions for Arena" }).click();
  await page.getByRole("menuitem", { name: "Delete" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Delete" }).click();
  await expect(row(page, "Arena")).toBeHidden();
});

test("sets what players see of a proxy group", async ({ page }) => {
  await page.goto("/groups/edit/?name=Proxy&kind=PROXY");
  await page.getByRole("button", { name: "Add text", exact: true }).click();
  await page.getByLabel("First line").fill("<green>Our network");
  await page.getByLabel("Lines under the mouse").fill("One\nTwo");
  await page.getByRole("button", { name: "Add page" }).click();
  await page.getByRole("button", { name: "Add page" }).click();
  await page.getByLabel("Header (1)").fill("Hello <player>");
  await page.getByRole("button", { name: "Remove page 2" }).click();
  await page.getByLabel("Network in maintenance").fill("Back at eight");
  await page.getByRole("switch", { name: "Players have to leave when it begins" }).click();
  await page.getByRole("button", { name: "Save" }).click();
  await expect(page.getByText("Proxy was saved")).toBeVisible();
  expect(await (await page.request.get("/api/v1/proxy-groups/Proxy")).json()).toMatchObject({
    kickAtMaintenance: false,
    messages: { maintenance: "Back at eight" },
    proxy: { motd: [{ firstLine: "<green>Our network", hover: ["One", "Two"] }], maintenanceMotd: [], tablist: { intervalSeconds: 5, pages: [{ header: "Hello <player>", footer: "" }] } },
  });
  await page.reload();
  await page.getByLabel("Network in maintenance").fill("");
  await page.getByLabel("In place of the player count").fill("§cold");
  await page.getByRole("button", { name: "Save" }).click();
  await expect(page.getByText(/old color code/).first()).toBeVisible();
});

test("shows why the controller refuses a change", async ({ page }) => {
  await page.goto("/groups/edit/?kind=SERVER");
  await page.getByLabel("Name", { exact: true }).fill("Old");
  await page.getByLabel("Minecraft version").fill("1.8.9");
  await page.getByRole("button", { name: "Create group" }).click();
  await expect(page.getByText(/1\.8\.9 is not supported/).first()).toBeVisible();
  await expect(page.getByLabel("Name", { exact: true })).toHaveValue("Old");
});

test("starts and stops a server and moves players", async ({ page }) => {
  await page.goto("/servers/");
  await page.getByRole("link", { name: "BedWars-1" }).click();
  await page.getByRole("button", { name: "Actions for BedWars-1" }).click();
  await page.getByRole("menuitem", { name: "Start maintenance" }).click();
  await expect(page.getByRole("heading", { level: 1 })).toContainText("Maintenance");
  await page.getByRole("button", { name: "Actions for BedWars-1" }).click();
  await page.getByRole("menuitem", { name: "End maintenance" }).click();
  await page.getByRole("button", { name: "Restart" }).click();
  await expect(page.getByText("BedWars-1 is restarting")).toBeVisible();
  await expect(page.getByRole("heading", { level: 1 })).toContainText("Running");

  await page.goto("/players/");
  await page.getByLabel("Search players").fill("mira");
  await page.getByRole("button", { name: "Actions for Mira" }).click();
  await page.getByRole("menuitem", { name: "Send to a server" }).click();
  await page.getByLabel("Server", { exact: true }).selectOption("Survival-1");
  await page.getByRole("button", { name: "Send" }).click();
  await expect(page.getByText("Mira is moving to Survival-1")).toBeVisible();
});

test("backs up a persistent server and restores it", async ({ page }) => {
  await page.request.post("/api/v1/groups", {
    headers: { "X-Aether-Client": "test" },
    data: { name: "World", minecraftVersion: "26.3", persistent: true, minServers: 1, maxServers: 1, memory: { min: 128, max: 128 }, backup: { intervalHours: 24 } },
  });
  try {
    await page.goto("/groups/edit/?name=World&kind=SERVER");
    await expect(page.getByLabel("Make one every (h)")).toHaveValue("24");
    await page.getByLabel("Keep", { exact: true }).fill("3");
    await page.getByRole("button", { name: "Save" }).click();
    await expect(page.getByText("World was saved")).toBeVisible();
    await expect.poll(async () => (await (await page.request.get("/api/v1/servers/World-1")).json()).state, { timeout: 40_000 }).toBe("RUNNING");
    const { id } = await (await page.request.get("/api/v1/servers/World-1")).json();
    await page.goto(`/servers/view/?id=${id}&tab=backups`);
    await expect(page.getByText("There is no backup yet.")).toBeVisible();
    await page.getByRole("button", { name: "Back up now" }).click();
    await page.getByLabel("Note").fill("before the event");
    await page.getByRole("dialog").getByRole("button", { name: "Back up" }).click();
    const row = page.getByRole("row").filter({ hasText: "before the event" });
    await expect(row.getByText("Ready")).toBeVisible({ timeout: 20_000 });

    await row.getByRole("button", { name: /Actions/ }).click();
    await page.getByRole("menuitem", { name: "Restore" }).click();
    await expect(page.getByText("World-1 is running. Stop it first.")).toBeVisible();
    await expect(page.getByRole("dialog").getByRole("button", { name: "Restore" })).toBeDisabled();
    await page.getByRole("button", { name: "Cancel" }).click();
    await page.getByRole("button", { name: "Stop" }).click();
    await expect(page.getByRole("heading", { level: 1 }).getByText("Stopped")).toBeVisible({ timeout: 20_000 });
    await row.getByRole("button", { name: /Actions/ }).click();
    await page.getByRole("menuitem", { name: "Restore" }).click();
    await page.getByRole("dialog").getByRole("button", { name: "Restore" }).click();
    await expect(row.getByText(/^Restored/)).toBeVisible({ timeout: 20_000 });
    await expect(page.getByRole("row").filter({ hasText: "Before a restore" }).getByText("Ready")).toBeVisible();

    // A group that is no longer persistent has no schedule either.
    await page.goto("/groups/edit/?name=World&kind=SERVER");
    await page.getByRole("switch", { name: "Keep files between starts" }).click();
    await expect(page.getByLabel("Make one every (h)")).toBeHidden();
    await page.getByRole("button", { name: "Save" }).click();
    await page.getByRole("dialog").getByRole("button", { name: "Save and start fresh" }).click();
    await expect(page.getByText("World was saved")).toBeVisible();
    expect(await (await page.request.get("/api/v1/groups/World")).json()).toMatchObject({ persistent: false, backup: { intervalHours: 0 } });
  } finally {
    await page.request.delete("/api/v1/groups/World?force=true", { headers: { "X-Aether-Client": "test" } });
  }
  // The copies outlive the server.
  await page.goto("/backups/");
  const row = page.getByRole("row").filter({ hasText: "before the event" });
  await expect(row).toContainText("World-1");
  await row.getByRole("button", { name: /Actions/ }).click();
  await page.getByRole("menuitem", { name: "Delete" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Delete" }).click();
  await expect(row).toHaveCount(0);
});

test("uploads and deploys a template", async ({ page }) => {
  test.setTimeout(120_000);
  const directory = mkdtempSync(join(tmpdir(), "template-"));
  writeFileSync(join(directory, "rules.txt"), "Be kind");
  execFileSync("python3", ["-m", "zipfile", "-c", "content.zip", "rules.txt"], { cwd: directory });

  await page.goto("/templates/");
  await page.getByRole("button", { name: "Create template" }).click();
  await page.getByLabel("Name", { exact: true }).fill("rules");
  await page.getByRole("button", { name: "Create", exact: true }).click();
  await page.getByRole("button", { name: "Upload version" }).click();
  await page.getByLabel("Archive").setInputFiles(join(directory, "content.zip"));
  await page.getByLabel("Note").fill("House rules");
  await page.getByRole("button", { name: "Upload", exact: true }).click();
  await expect(page.getByRole("row", { name: /House rules/ })).toContainText("Active");
  const download = page.waitForEvent("download");
  await page.getByRole("link", { name: "Download version 1" }).click();
  expect((await download).suggestedFilename()).toBe("rules-1.zip");
  await page.getByRole("button", { name: "Delete template" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Delete" }).click();
  await expect(page.getByRole("heading", { name: "Templates" })).toBeVisible();

  await page.getByRole("link", { name: "lobby", exact: true }).click();
  await page.getByRole("button", { name: "Deploy" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Deploy" }).click();
  await expect(page.getByText("2 of 2 instances")).toBeVisible({ timeout: 90_000 });
});

test("registers a root and shows the command for it once", async ({ page }) => {
  await page.goto("/nodes/");
  await page.getByRole("link", { name: "Register node" }).click();
  await page.getByLabel("Name", { exact: true }).fill("tyo-1");
  await page.getByLabel("Region").fill("ap-northeast");
  await page.getByLabel("Tags").fill("nvme, spare");
  await page.getByRole("button", { name: "Add root" }).last().click();
  await expect(page.getByLabel("Command", { exact: true })).toContainText("aether-node enroll --controller");
  await page.getByRole("button", { name: "Done" }).click();
  await expect(row(page, "tyo-1")).toContainText("Awaiting enrollment");
  await page.getByRole("link", { name: "tyo-1", exact: true }).click();
  await page.getByRole("button", { name: "Settings", exact: true }).click();
  await page.getByLabel("Description").fill("Arrives next week");
  await page.getByLabel("Tags").fill("spare");
  await page.getByRole("button", { name: "Save" }).click();
  await expect(page.getByText("Arrives next week")).toBeVisible();
  await page.getByRole("button", { name: "Actions for tyo-1" }).click();
  await page.getByRole("menuitem", { name: "Disable" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Disable" }).click();
  await expect(page.getByRole("heading", { level: 1 })).toContainText("Disabled");
  await page.getByRole("button", { name: "Actions for tyo-1" }).click();
  await page.getByRole("menuitem", { name: "Remove" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Remove" }).click();
  await expect(page.getByRole("heading", { name: "Roots" })).toBeVisible();
  await expect(row(page, "tyo-1")).toBeHidden();
});

test("gives people only what their role allows", async ({ page, browser }) => {
  const name = `watcher-${Date.now()}`;
  const password = createHash("sha256").update(String(process.pid)).digest("hex").slice(0, 20);
  await page.goto("/users/");
  await page.getByRole("button", { name: "Create user" }).click();
  await page.getByLabel("Username").fill(name);
  await page.getByLabel("Password").fill(password);
  await page.getByLabel(/^viewer/).check();
  await page.getByRole("button", { name: "Create", exact: true }).click();
  await expect(page.getByText(`${name} was created`)).toBeVisible();

  const other = await (await browser.newContext({ storageState: { cookies: [], origins: [] } })).newPage();
  await other.goto("/servers/");
  await other.getByLabel("Username").fill(name);
  await other.getByLabel("Password").fill(password);
  await other.getByRole("button", { name: "Sign in" }).click();
  await expect(other.getByRole("link", { name: "Survival-1" })).toBeVisible();
  await expect(other.getByRole("button", { name: "Create server" })).toBeHidden();
  await expect(other.getByRole("button", { name: /Actions for/ })).toHaveCount(0);
  await expect(other.getByRole("link", { name: "Users & Permissions" })).toBeHidden();
  await other.getByRole("link", { name: "Survival-1" }).click();
  await expect(other.getByRole("tab", { name: "Metrics" })).toBeVisible();
  await expect(other.getByRole("tab", { name: "Console" })).toBeHidden();

  // Deleting the account ends the session that is open.
  await page.getByRole("button", { name: `Delete ${name}` }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Delete" }).click();
  await expect(page.getByText(`${name} was deleted`)).toBeVisible();
  // The next request shows it. The page may have made one by itself before the click.
  const signIn = other.getByRole("button", { name: "Sign in" });
  await other.getByRole("tab", { name: "Crashes" }).or(signIn).click();
  await expect(signIn).toBeVisible();
});

test("creates an API token that works until it is revoked", async ({ page, playwright, baseURL }) => {
  await page.goto("/api-access/");
  await page.getByRole("button", { name: "Create token" }).click();
  await page.getByLabel("Name", { exact: true }).fill("backup script");
  await page.getByRole("dialog").locator("div").filter({ hasText: /^templates/ }).getByLabel("read").check();
  await page.getByRole("button", { name: "Create", exact: true }).click();
  const token = await page.getByLabel("Token", { exact: true }).textContent();
  const client = await playwright.request.newContext({ baseURL, storageState: { cookies: [], origins: [] }, extraHTTPHeaders: { Authorization: `Bearer ${token}` } });
  expect((await client.get("/api/v1/templates")).status()).toBe(200);
  expect((await client.get("/api/v1/servers")).status()).toBe(403);
  await page.getByRole("button", { name: "Done" }).click();
  await page.getByRole("row", { name: /backup script/ }).getByRole("button", { name: "Revoke" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Revoke" }).click();
  await expect(page.getByRole("row", { name: /backup script/ })).toContainText("Revoked");
  expect((await client.get("/api/v1/templates")).status()).toBe(401);

  await page.goto("/audit/?action=tokens");
  await expect(page.getByRole("row", { name: /POST \/tokens/ }).first()).toContainText("backup script");
});

test("publishes the proxies in DNS and leaves other records alone", async ({ page }) => {
  await page.goto("/cloudflare/");
  const policies = page.getByRole("table", { name: "DNS policies" });

  // A name that follows the proxies. Their ports are not the usual one, which SRV records can express.
  await page.getByRole("button", { name: "Add policy" }).click();
  await page.getByLabel("Name", { exact: true }).fill("mc");
  await expect(page.getByLabel("Proxy group")).toHaveValue("Proxy");
  await page.getByRole("button", { name: "Review changes" }).click();
  await expect(page.getByRole("list", { name: "Changes" }).getByRole("listitem")).toHaveCount(4);
  await page.getByRole("button", { name: "Save and apply" }).click();
  await expect(page.getByText("The policy was created")).toBeVisible();
  const network = policies.getByRole("row", { name: /mc\.example\.com/ });
  await expect(network).toContainText("In sync");
  await expect(network).toContainText("proxy-1.mc.example.com");
  await network.getByRole("button", { name: /^mc\.example\.com/ }).click();
  await expect(page.getByText("Cloudflare has exactly what the policy asks for")).toBeVisible();
  await page.getByRole("button", { name: "Close" }).click();

  // A name that somebody else uses: AETHER reports it and changes nothing until it is told to.
  await page.getByRole("button", { name: "Add policy" }).click();
  await page.getByLabel("Name", { exact: true }).fill("play.example.com");
  await page.getByLabel("Record type").selectOption("A");
  await page.getByLabel("Fixed values").check();
  await page.getByLabel("IPv4 addresses").fill("10.0.0.1");
  await page.getByRole("button", { name: "Review changes" }).click();
  await expect(page.getByText(/private address/).first()).toBeVisible();
  await page.getByLabel("IPv4 addresses").fill("203.0.113.10");
  await page.getByRole("button", { name: "Review changes" }).click();
  await expect(page.getByText(/not managed by AETHER/)).toBeVisible();
  await page.getByRole("button", { name: "Save and apply" }).click();
  const taken = policies.getByRole("row", { name: /play\.example\.com/ });
  await expect(taken).toContainText("Conflict");
  await taken.getByRole("button", { name: /Actions for/ }).click();
  await page.getByRole("menuitem", { name: "Take over existing records" }).click();
  await page.getByRole("button", { name: "Show the records" }).click();
  await expect(page.getByRole("list", { name: "Changes" })).toContainText("198.51.100.7");
  await page.getByRole("button", { name: "Take over", exact: true }).click();
  await expect(taken).toContainText("In sync");
  await expect(taken).toContainText("203.0.113.10");

  await page.getByRole("tab", { name: "Zones" }).click();
  await expect(page.getByRole("row", { name: /v=spf1/ })).toContainText("Not managed");
  await expect(page.getByRole("row", { name: /_minecraft\._tcp\.mc/ }).first()).toContainText("AETHER policy");

  // Spectrum forwards connections instead of publishing addresses.
  await page.getByRole("tab", { name: "Spectrum" }).click();
  await page.getByRole("button", { name: "Add application" }).click();
  await page.getByLabel("Name", { exact: true }).fill("edge");
  await page.getByRole("button", { name: "Save and apply" }).click();
  // The scheduler decides which of the two roots the proxies run on, and both can be on the same one.
  await expect(page.getByRole("row", { name: /edge\.example\.com:25565/ })).toContainText(/203\.0\.113\.[12]0:11\d{3}/);

  await page.getByRole("tab", { name: "DNS policies" }).click();
  await network.getByRole("button", { name: /Actions for/ }).click();
  await page.getByRole("menuitem", { name: "Delete" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "Delete" }).click();
  await expect(network).toHaveCount(0);
  await page.getByRole("tab", { name: "Changes" }).click();
  await expect(page.getByRole("row", { name: /_minecraft\._tcp\.mc/ }).first()).toContainText("Delete");
  await expect(page.getByRole("row", { name: /play\.example\.com/ }).filter({ hasText: "Take over" })).toContainText("admin");
});

test("works on a phone", async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 800 });
  await page.goto("/");
  await expect(page.getByRole("link", { name: "Servers" })).toBeHidden();
  await page.getByRole("button", { name: "Open the navigation" }).click();
  await page.getByRole("link", { name: "Servers" }).click();
  await expect(page.getByRole("heading", { name: "Servers" })).toBeVisible();
  await expect(page.getByRole("link", { name: "Proxies" })).toBeHidden();
  for (const path of ["/", "/servers/", "/roots/", "/groups/", "/map/", "/monitoring/", "/settings/", "/audit/", "/cloudflare/"]) {
    await page.goto(path);
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    await page.waitForLoadState("networkidle").catch(() => {});
    expect(await page.evaluate(() => document.documentElement.scrollWidth), path).toBeLessThanOrEqual(390);
  }
});
