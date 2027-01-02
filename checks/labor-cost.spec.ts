import { join } from "node:path";
import { type Browser, expect, type Page, test } from "@playwright/test";
import { checkPage, watch } from "../check-page";
import { accounts, password, pressSignIn } from "../local/backend";

const out = join(process.cwd(), "pictures");
const shot = (page: Page, name: string, fullPage = true) =>
  page.screenshot({ path: join(out, `${name}.png`), fullPage });
const days = "/admin/time-sheets?from=2026-12-16&to=2026-12-31";

async function desk(browser: Browser, email: string) {
  const context = await browser.newContext({
    viewport: { width: 1280, height: 900 },
    baseURL: "http://demo.localhost:3200",
    acceptDownloads: true,
  });
  const page = await context.newPage();
  await page.goto("/admin/orders");
  await page.getByLabel("Email").fill(email);
  await page.getByLabel("Password", { exact: true }).fill(password);
  await pressSignIn(page);
  return page;
}

test("dates, the file, pay and labor cost with the real server", async ({
  browser,
}) => {
  test.setTimeout(600_000);
  const page = await desk(browser, accounts.owner);
  const problems = watch(page);
  const [{ id: main }] = (
    await (await page.request.get("/api/v1/locations")).json()
  ).content.filter((one: { slug: string }) => one.slug === "main");
  await page.goto(`${days}&location=${main}`);
  const hours = page.getByRole("table", { name: "Hours by person" });
  const row = (name: string) => hours.getByRole("row", { name });
  await expect(row("Maya Rai")).toContainText("72 h 00 min");
  await expect(row("Maya Rai")).toContainText("10 h 00 min");
  await expect(page.getByText(/Overtime counts the full weeks? of/)).toBeVisible();
  const cost = page.getByRole("region", { name: "Labor cost" });
  const costRow = (name: string) => cost.getByRole("row", { name });
  await expect(costRow("Maya Rai")).toContainText("$1,303.25");
  await expect(costRow("Dev Shah")).toContainText("$895.97");
  await expect(costRow("Priya Lama")).toContainText("No pay set");
  await expect(cost).toContainText("$9,703.00");
  await expect(cost).toContainText("28.6%");
  await checkPage(page, "labor-cost");
  await page.getByRole("region", { name: "Hours by person" }).screenshot({ path: join(out, "1b hours by person.png") });
  await shot(page, "1 time sheet, Dec 16 to 31");
  await cost.screenshot({ path: join(out, "2 labor cost, one without pay.png") });

  await page.getByLabel("Dates", { exact: true }).focus();
  await page.evaluate(() => window.scrollTo(0, 0));
  await shot(page, "3 choosing dates", false);

  // Her pay is set where the notice leads.
  await cost.getByRole("link", { name: "Priya Lama" }).click();
  const pay = page.getByRole("region", { name: "Pay" });
  await pay.getByRole("button", { name: "Set pay" }).click();
  const dialog = page.getByRole("dialog");
  await dialog.getByLabel("Hourly rate (USD)").fill("14.75");
  await dialog.getByLabel("Start date").fill("2026-12-01");
  await shot(page, "4 setting pay", false);
  await dialog.getByRole("button", { name: "Save pay" }).click();
  await expect(pay).toContainText("$14.75");

  await page.getByRole("link", { name: "Team", exact: true }).first().click();
  await page.getByRole("link", { name: "Maya Rai", exact: true }).click();
  await expect(pay).toContainText("$17.50 an hour since");
  await expect(pay).toContainText("$16.00 from");
  await shot(page, "5 employee number and pay");
  await page.getByRole("link", { name: "Team", exact: true }).first().click();
  await page.getByRole("link", { name: "Demo Manager", exact: true }).click();
  const allow = page.getByRole("switch", { name: "Can see pay" });
  await expect(allow).not.toBeChecked();
  await shot(page, "6 a manager, pay not allowed");

  // Everybody has pay now: 20 hours at 14.75 more.
  await page.goto(`${days}&location=${main}`);
  await expect(costRow("Priya Lama")).toContainText("$295.00");
  await expect(cost).toContainText("$3,070.22");
  await cost.screenshot({ path: join(out, "7 labor cost by person.png") });
  await cost.getByRole("button", { name: "By day" }).click();
  await expect(cost.getByRole("row", { name: /Dec 20/ })).toContainText(
    "$858.00",
  );
  await cost.screenshot({ path: join(out, "8 labor cost by day.png") });
  await cost.getByRole("button", { name: "By location" }).click();
  await expect(costRow("Riverside")).toContainText("$1,395.00");
  await expect(costRow("Riverside")).toContainText("$309.75");
  await cost.screenshot({ path: join(out, "9 labor cost by location.png") });

  // The file somebody puts together.
  await page.getByRole("button", { name: "Customize…" }).click();
  await dialog.getByLabel("By person", { exact: true }).check();
  await dialog.getByLabel("All 2").check();
  await dialog.getByLabel("Employee number").check();
  await dialog.getByLabel("Pay (estimate)").check();
  await dialog.getByLabel("Excel").check();
  await shot(page, "10 download window", false);
  const excel = page.waitForEvent("download");
  await dialog.getByRole("button", { name: "Export", exact: true }).click();
  const book = await excel;
  await book.saveAs(join(out, book.suggestedFilename()));
  await expect(dialog).toBeHidden();
  for (const button of ["Export hours (CSV)", "Export shifts (CSV)"]) {
    const saving = page.waitForEvent("download");
    await page.getByRole("button", { name: button }).click();
    const file = await saving;
    await file.saveAs(join(out, file.suggestedFilename()));
  }
  // The quick choices, and an address of before.
  await page.getByLabel("Dates", { exact: true }).selectOption("Last month");
  await expect(page).toHaveURL(/from=\d{4}-\d\d-01&to=/);
  await page.goto(`/admin/time-sheets?week=2026-12-21&location=${main}`);
  await expect(row("Maya Rai")).toContainText("45 h 00 min");
  expect(problems).toEqual([]);

  // A manager sees hours and no pay, until the owner allows it.
  const manager = await desk(browser, accounts.manager);
  await manager.goto(`${days}&location=${main}`);
  const theirs = manager.getByRole("region", { name: "Labor cost" });
  await expect(
    manager.getByRole("table", { name: "Hours by person" }),
  ).toContainText("Maya Rai");
  await expect(theirs).toHaveCount(0);
  await shot(manager, "11 what a manager sees without it");
  await page.goto("/admin/settings?tab=team");
  await page.getByRole("link", { name: "Demo Manager", exact: true }).click();
  await allow.click();
  await expect(allow).toBeChecked();
  await manager.reload();
  await expect(theirs).toContainText("$3,070.22");
  await manager.goto("/admin/settings?tab=team");
  await manager.getByRole("link", { name: "Demo Manager", exact: true }).click();
  await expect(manager.getByText("Only an owner can change your pay.")).toBeVisible();

  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto(`${days}&location=${main}`);
  await expect(costRow("Maya Rai")).toContainText("$1,303.25");
  expect(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= window.innerWidth,
    ),
  ).toBe(true);
  await cost.screenshot({ path: join(out, "12 labor cost on a phone.png") });
});
