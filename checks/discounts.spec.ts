import { execFileSync } from "node:child_process";
import { mkdirSync } from "node:fs";
import { expect, type Locator, type Page, test } from "@playwright/test";
import {
  accounts,
  asOwner,
  openAllDay,
  password,
  setCashOnPickup,
} from "../local/backend";

// Automatic discounts on the real server, website and admin, with pictures.
// Never merged.
test.setTimeout(240_000);
const sizes = {
  computer: { width: 1280, height: 900 },
  phone: { width: 390, height: 844 },
};
const sql = (statement: string) =>
  execFileSync(
    "docker",
    [
      "compose",
      "exec",
      "-T",
      "postgres",
      "psql",
      "-U",
      "dishpatch",
      "-d",
      "dishpatch",
      "-v",
      "ON_ERROR_STOP=1",
      "-tAc",
      statement,
    ],
    { cwd: "backend" },
  )
    .toString()
    .trim();
const theme = (name: string) =>
  sql(`insert into site_designs(id,tenant_id,theme,header,top,footer,draft,published,changed_at,changed_by,changed_by_operator)
    select gen_random_uuid(), id, '${name}','CLASSIC','STILL_PHOTO','SIMPLE','{}','{}',now(),gen_random_uuid(),true from tenants where slug='demo'
    on conflict (tenant_id) do update set theme='${name}'`);
const problems: string[] = [];
async function shot(page: Page, name: string, of?: Locator) {
  await page.evaluate(() => window.scrollTo(0, document.body.scrollHeight));
  await page.waitForTimeout(400);
  await page.evaluate(() => window.scrollTo(0, 0));
  await page.waitForTimeout(600);
  const wide = await page.evaluate(
    () =>
      document.documentElement.scrollWidth -
      document.documentElement.clientWidth,
  );
  if (wide > 0) problems.push(`${name}: the page is ${wide}px too wide`);
  const to = {
    path: `pictures/${name}.jpg`,
    type: "jpeg",
    quality: 76,
  } as const;
  if (of) return of.screenshot(to);
  const was = page.viewportSize() ?? sizes.computer;
  const height = await page.evaluate(
    () => document.documentElement.scrollHeight,
  );
  await page.setViewportSize({ width: was.width, height });
  await page.waitForTimeout(700);
  await page.screenshot({ ...to, fullPage: true });
  await page.setViewportSize(was);
}
const both = async (page: Page, name: string) => {
  for (const [size, viewport] of Object.entries(sizes)) {
    await page.setViewportSize(viewport);
    await shot(page, `${name}-${size}`);
  }
  await page.setViewportSize(sizes.computer);
};
const signIn = async (page: Page, next: string) => {
  await page.goto(next);
  await page.getByLabel("Email").first().fill(accounts.owner);
  await page.getByLabel("Password", { exact: true }).first().fill(password);
  await page.getByRole("button", { name: "Sign in", exact: true }).click();
  await expect(page).toHaveURL(new RegExp(`${next}$`), { timeout: 30_000 });
  await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
};

type Dish = { id: string; name: string; price: string };
let dish: Dish;
let other: Dish;
let orderId: string;
test.beforeAll(async ({ request }) => {
  mkdirSync("pictures", { recursive: true });
  const [location] = (await (await request.get("/api/v1/locations")).json())
    .content;
  await setCashOnPickup(request, location.id, true);
  await openAllDay(request, location.id);
  const menu = await (
    await request.get(`/api/v1/locations/${location.id}/menu`)
  ).json();
  const plain = menu.categories
    .flatMap((category: { items?: object[] }) => category.items ?? [])
    .filter(
      (item: {
        available: boolean;
        modifierGroups?: { required?: boolean }[];
      }) =>
        item.available &&
        !(item.modifierGroups ?? []).some(({ required }) => required),
    );
  dish = plain.find(({ price }: Dish) => Number(price) >= 8) ?? plain[0];
  other =
    plain.find(({ id, price }: Dish) => id !== dish.id && Number(price) < 8) ??
    plain[1];
  console.log(
    `== dishes: ${dish.name} ${dish.price}, ${other.name} ${other.price}`,
  );
});
test.afterAll(() => {
  console.log(`== problems: ${problems.length}\n${problems.join("\n")}`);
});

const card = (page: Page) =>
  page.getByRole("region", { name: "Automatic discounts" });

test("the owner makes them", async ({ page }) => {
  await signIn(page, "/admin/promos");
  await expect(
    card(page).getByText("No automatic discounts yet."),
  ).toBeVisible();
  await card(page).getByRole("link", { name: "Create discount" }).click();
  await page.getByRole("radio", { name: "Buy one, get one" }).check();
  await page.getByRole("button", { name: "Save", exact: true }).click();
  await expect(page.getByText("Enter a name.")).toBeVisible();
  await shot(page, "x-admin-missing-computer");
  await page
    .getByLabel("Name")
    .fill(`Buy one ${dish.name}, get one free`.slice(0, 60));
  await page.getByLabel("Search the menu").fill(dish.name);
  await page
    .getByRole("checkbox", { name: dish.name, exact: true })
    .first()
    .check();
  await both(page, "2-admin-buy-one-get-one");
  await page.getByRole("button", { name: "Save", exact: true }).click();
  await expect(
    card(page).getByRole("row").filter({ hasText: dish.name }),
  ).toBeVisible();

  await card(page).getByRole("link", { name: "Create discount" }).click();
  await page.getByLabel("Name").fill("Happy hour");
  await page.getByLabel("Discount percentage").fill("10");
  await page.getByLabel("Minimum spend (optional)").fill("60");
  for (const day of ["Sat", "Sun"])
    await page.getByRole("checkbox", { name: day, exact: true }).uncheck();
  await page.getByRole("radio", { name: "Set hours" }).check();
  await page.getByLabel("From", { exact: true }).fill("16:00");
  await page.getByLabel("To", { exact: true }).fill("18:00");
  await both(page, "3-admin-happy-hour");
  await page.getByRole("button", { name: "Save", exact: true }).click();
  await expect(card(page).getByText("Happy hour")).toBeVisible();

  await card(page).getByRole("link", { name: "Create discount" }).click();
  await page.getByLabel("Name").fill(`Free ${other.name} over $50`);
  await page.getByRole("radio", { name: "Free item" }).check();
  await page
    .getByLabel("Free item", { exact: true })
    .last()
    .selectOption(other.id);
  await page.getByLabel("Minimum spend (optional)").fill("50");
  await shot(page, "4-admin-free-item-computer");
  await page.getByRole("button", { name: "Save", exact: true }).click();
  await expect(
    card(page).getByText(`Free ${other.name} over $50`),
  ).toBeVisible();
  await both(page, "1-admin-list");
  await shot(page, "1-admin-list-close-up", card(page));
});

const add = async (page: Page, { id, name }: Dish) => {
  await page.goto(`/menu?item=${id}`);
  const sheet = page.getByRole("dialog", { name });
  await sheet.getByRole("button", { name: /Add to order/ }).click();
  await expect(sheet).toBeHidden();
};
const fits = (page: Page) =>
  page
    .getByText(`Buy one ${dish.name}, get one free`.slice(0, 60))
    .filter({ visible: true })
    .first();

test("a guest gets one free, and a code that saves less is refused", async ({
  page,
  request,
}) => {
  const made = await request.post("/api/v1/coupons", {
    headers: await asOwner(request),
    data: {
      code: "SAVE1",
      type: "FIXED_AMOUNT",
      amountOff: "1.00",
      validFrom: "2026-01-01T00:00:00Z",
    },
  });
  expect([201, 409]).toContain(made.status());
  await add(page, dish);
  await add(page, dish);
  await page.goto("/cart");
  await expect(fits(page)).toBeVisible({ timeout: 20_000 });
  await both(page, "5-cart");
  await page.getByRole("textbox", { name: "Promo code" }).fill("SAVE1");
  await page.getByRole("button", { name: "Apply" }).click();
  await expect(
    page.getByText("This order already has a better discount."),
  ).toBeVisible();
  await page.setViewportSize(sizes.phone);
  await shot(page, "6-cart-code-refused-phone");
  await page.setViewportSize(sizes.computer);
  await page.getByRole("textbox", { name: "Promo code" }).fill("");
  await page.getByRole("button", { name: "Apply" }).click();
  await expect(fits(page)).toBeVisible({ timeout: 20_000 });

  await page.goto("/checkout");
  await page.getByRole("radio", { name: "Pay at pickup" }).check();
  await page.getByLabel("Full name").fill("Asha Rai");
  await page.getByLabel("Email").first().fill("asha@example.test");
  await page.getByLabel("Mobile number").fill("+12175550142");
  await expect(fits(page)).toBeVisible({ timeout: 20_000 });
  await both(page, "7-checkout");
  const placing = page.waitForResponse(
    (response) =>
      response.url().endsWith("/orders") &&
      response.request().method() === "POST",
  );
  await page.getByRole("button", { name: /Place pickup order/ }).click();
  const answer = await placing;
  expect(answer.status(), await answer.text()).toBe(201);
  const order = await answer.json();
  orderId = order.id;
  console.log(`== order ${JSON.stringify(order.totals)}`);
  expect(order.totals.discount).toBe(Number(dish.price).toFixed(2));
  await expect(page).toHaveURL(/\/orders\//);
  await expect(fits(page)).toBeVisible({ timeout: 20_000 });
  await both(page, "8-guest-order");
});

test("the owner sees it on the order", async ({ page }) => {
  await signIn(page, `/admin/orders/${orderId}`);
  await expect(fits(page)).toBeVisible();
  await both(page, "9-admin-order");
});

test("in a dark theme", async ({ page }) => {
  theme("TAMARIND");
  await expect
    .poll(
      async () => {
        await page.goto("/menu");
        return page.locator('[data-theme="TAMARIND"]').count();
      },
      { timeout: 60_000 },
    )
    .toBeGreaterThan(0);
  await add(page, dish);
  await add(page, dish);
  await page.goto("/cart");
  await expect(fits(page)).toBeVisible({ timeout: 20_000 });
  await page.setViewportSize(sizes.phone);
  await shot(page, "10-cart-dark-phone");
});
