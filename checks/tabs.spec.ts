import { expect, type Page, test } from "@playwright/test";

test.setTimeout(120_000);
test.beforeEach(async ({ request }) => {
  await request.post("http://localhost:4010/test/reset");
});
test("two tabs share one renewal", async ({ page, request, context }) => {
  const log: string[] = [];
  const started = Date.now();
  const note = (line: string) => log.push(`${Date.now() - started} ${line}`);
  const follow = (tab: Page, name: string) => {
    const short = (url: string) => url.replace(/^https?:\/\/[^/]+/, "").slice(0, 110);
    tab.on("request", (r) => r.url().includes("/api/v1") && note(`${name} > ${r.method()} ${short(r.url())}`));
    tab.on("response", (r) => r.url().includes("/api/v1") && note(`${name} < ${r.status()} ${r.request().method()} ${short(r.url())}`));
    tab.on("requestfailed", (r) => r.url().includes("/api/v1") && note(`${name} x ${r.method()} ${short(r.url())} ${r.failure()?.errorText}`));
    tab.on("console", (m) => m.type() === "error" && note(`${name} console ${m.text().slice(0, 200)}`));
  };
  follow(page, "one");
  await page.goto("/admin/orders");
  await page.getByLabel("Email").fill("owner@demo.example");
  await page.getByLabel("Password").fill("right");
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(page.getByRole("heading", { name: "Orders" })).toBeVisible();
  const second = await context.newPage();
  follow(second, "two");
  await second.goto("/admin/orders");
  await expect(second.getByRole("heading", { name: "Orders" })).toBeVisible();
  await request.post("http://localhost:4010/test/expire-tokens");
  note("expired");
  const ready = (tab: Page, order: string) =>
    tab.getByRole("button", { name: `Mark as ready for order ${order}` });
  await Promise.all([
    page.getByRole("button", { name: "Mark as in progress" }).first().click().then(() => note("one pressed")),
    ready(second, "A-101").click().then(() => note("two pressed")),
  ]);
  try {
    for (const tab of [page, second]) {
      await expect(ready(tab, "A-102")).toBeVisible();
      await expect(ready(tab, "A-101")).toHaveCount(0);
    }
  } catch (error) {
    note("failed");
    const says = async (tab: Page) =>
      `${await ready(tab, "A-101").count()} old A-101, ${await ready(tab, "A-102").count()} A-102 | ${(await tab.locator("main [role=status], main [role=alert]").allInnerTexts()).join(" / ")}`;
    console.log(`@@ hidden: one ${await page.evaluate(() => document.visibilityState)}, two ${await second.evaluate(() => document.visibilityState)}`);
    console.log(`@@ one: ${await says(page)}\n@@ two: ${await says(second)}`);
    for (let second_ = 0; second_ < 70; second_ += 1) {
      if ((await ready(page, "A-101").count()) === 0) break;
      await page.waitForTimeout(1000);
    }
    note(`one is up to date: ${(await ready(page, "A-101").count()) === 0}`);
    console.log(`@@ one caught up ${Date.now() - started - Number(log.find((line) => line.includes("expired"))?.split(" ")[0])} ms after the token ran out: ${await says(page)}`);
    console.log(log.slice(log.findIndex((line) => line.includes("expired")) - 4).map((line) => `@@ ${line}`).join("\n"));
    throw error;
  }
});

test("one admin tab behind another site two tabs share", async ({ page, request, context }) => {
  const log: string[] = [];
  const started = Date.now();
  page.on("request", (r) => r.url().includes("order-events") && log.push(`${Date.now() - started} > ${r.url().slice(-50)}`));
  page.on("response", (r) => r.url().includes("order-events") && log.push(`${Date.now() - started} < ${r.status()} ${r.url().slice(-50)}`));
  await page.goto("/admin/orders");
  await page.getByLabel("Email").fill("owner@demo.example");
  await page.getByLabel("Password").fill("right");
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(page.getByRole("button", { name: "Mark as ready for order A-101" })).toBeVisible();
  const other = await context.newPage();
  await other.goto("data:text/html,<h1>another site</h1>");
  const hidden = await page.evaluate(() => document.visibilityState);
  for (let round = 0; round < 3; round++) {
    await request.post("http://localhost:4010/test/expire-tokens");
    log.push(`${Date.now() - started} expired`);
    await page.waitForTimeout(4000);
  }
  const rows = await page.getByRole("button", { name: /for order A-/ }).count();
  const before = log.filter((line) => line.includes("< 200")).length;
  const placed = await request.post("http://localhost:4010/test/new-order");
  log.push(`${Date.now() - started} placed ${placed.status()}`);
  await page.waitForTimeout(3000);
  console.log(`## ${hidden}, ${before} streams answered, title "${await page.title()}", orders before ${rows}, now ${await page.getByRole("button", { name: /for order A-/ }).count()}\n${log.map((line) => `## ${line}`).join("\n")}`);
});
