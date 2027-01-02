import { execFileSync } from "node:child_process";
import { expect, type Page, test } from "@playwright/test";
import {
  asOwner,
  cancelOrder,
  csrfToken,
  openAllDay,
  setCashOnPickup,
} from "../local/backend";

// What neither the server's tests nor the other trial looks at. Never merged.
test.setTimeout(240_000);
const sql = (statement: string) =>
  execFileSync(
    "docker",
    ["compose", "exec", "-T", "postgres", "psql", "-U", "dishpatch", "-d", "dishpatch", "-v", "ON_ERROR_STOP=1", "-tAc", statement],
    { cwd: "backend" },
  )
    .toString()
    .trim();
type Mail = { ID: string; Subject: string; To: { Address: string }[] };
const mails = async (to: string) =>
  (
    await (await fetch("http://localhost:8025/api/v1/messages?limit=200")).json()
  ).messages.filter(
    (one: Mail) =>
      /We miss you/.test(one.Subject) &&
      one.To.some(({ Address }) => Address === to),
  ) as Mail[];
async function morning() {
  const ahead = ((11 - new Date().getUTCHours() + 36) % 24) - 12;
  const all = (to: string) => sql(`update locations set time_zone='${to}'`);
  const was = sql("select time_zone from locations limit 1");
  all(`Etc/GMT${-ahead >= 0 ? "+" : ""}${-ahead}`);
  sql("delete from automatic_email_runs");
  sql("update scheduled_tasks set execution_time=now() where task_name='marketing-automatic-email-plan'");
  await expect.poll(() => sql("select count(*) from automatic_email_runs"), { timeout: 60_000 }).not.toBe("0");
  await expect.poll(() => sql("select count(*) from automatic_email_sends where status='PLANNED'"), { timeout: 90_000 }).toBe("0");
  all(was);
}
let at: string;
let dish: { id: string; name: string; price: string };
let other: { id: string; name: string; price: string };
const ask = async (page: Page, path: string, data: object, headers = {}) =>
  page.request.post(`/api/v1/locations/${at}/${path}`, {
    headers: { "X-XSRF-TOKEN": await csrfToken(page.request), ...headers },
    data,
  });
const cart = (item: string, more: object = {}) => ({
  fulfillment: "PICKUP",
  paymentMethod: "CASH_ON_PICKUP",
  lines: [{ itemId: item, quantity: 1 }],
  ...more,
});
const order = async (page: Page, email: string, more: object = {}, item = other.id) => {
  const answer = await ask(
    page,
    "orders",
    cart(item, { guest: { name: "Asha Rai", email, phone: "+12175550142" }, offersByEmail: true, ...more }),
    { "Idempotency-Key": crypto.randomUUID() },
  );
  expect(answer.status(), await answer.text()).toBe(201);
  return answer.json();
};
const daysAgo = (id: string, days: number) =>
  sql(`update orders set placed_at=now()-interval '${days} days' where id='${id}'`);
const soldOut = async (page: Page, is: boolean) => {
  const answer = await page.request.put(`/api/v1/locations/${at}/menu-items/${dish.id}/sold-out`, {
    headers: await asOwner(page.request),
    data: { soldOut: is },
  });
  expect(answer.ok(), await answer.text()).toBe(true);
};

test("win-back: canceled orders, the switch for guest emails, and a free dish that sells out", async ({ page }) => {
  const [location] = (await (await page.request.get("/api/v1/locations")).json()).content;
  at = location.id;
  await setCashOnPickup(page.request, at, true);
  await openAllDay(page.request, at);
  const menu = await (await page.request.get(`/api/v1/locations/${at}/menu`)).json();
  const plain = menu.categories
    .flatMap((category: { items?: object[] }) => category.items ?? [])
    .filter((item: { available: boolean; modifierGroups?: { required?: boolean }[] }) =>
      item.available && !(item.modifierGroups ?? []).some(({ required }) => required));
  [dish, other] = plain;
  const on = async (enabled = true) => {
    const headers = await asOwner(page.request);
    const all = await (await page.request.get("/api/v1/admin/automatic-emails", { headers })).json();
    const { version } = all.emails.find(({ kind }: { kind: string }) => kind === "WIN_BACK");
    const answer = await page.request.put("/api/v1/admin/automatic-emails/WIN_BACK", {
      headers: { ...headers, "If-Match": `"${version}"` },
      data: { enabled, subject: "We miss you", message: "Come by.", offer: "FREE_DISH", freeItemId: dish.id, validDays: 14, afterCount: 30 },
    });
    expect(answer.ok(), await answer.text()).toBe(true);
  };
  await on();

  const back = "canceled.lately@example.test";
  const never = "only.canceled@example.test";
  daysAgo((await order(page, back)).id, 30);
  const lately = (await order(page, back)).id;
  daysAgo(lately, 3);
  await cancelOrder(page.request, lately);
  const only = (await order(page, never)).id;
  daysAgo(only, 30);
  await cancelOrder(page.request, only);
  await expect.poll(() => sql("select count(*) from offer_consents where agreed")).toBe("2");
  sql("update automatic_emails set enabled_at=now()-interval '3 days'");

  // The restaurant's own switch for guest emails holds them back.
  const url = `/api/v1/admin/locations/${at}`;
  const guestEmails = async (wanted: boolean) => {
    const headers = await asOwner(page.request);
    const read = await page.request.get(url, { headers });
    const now = await read.json();
    const { settings } = now;
    const data: Record<string, unknown> = {
      paymentMethods: settings.paymentMethods, tips: settings.tips, socialLinks: settings.socialLinks,
      scheduledOrders: settings.scheduledOrders, sendOrderEmails: wanted,
    };
    for (const field of ["name", "address", "phone", "email", "description", "timeZone", "taxRate", "restaurantFee", "deliveryFee", "minOrderAmount", "pickupMinOrderAmount", "deliveryMinOrderAmount", "preparationMinutes", "pickupPreparationMinutes", "deliveryPreparationMinutes", "lastOrderBufferMinutes", "acceptsPickup", "acceptsDelivery", "acceptingOrders", "autoAcceptOrders", "cateringInquiries"])
      if (now[field] !== undefined) data[field] = now[field];
    const changed = await page.request.put(url, { headers: { ...headers, "If-Match": read.headers().etag ?? "" }, data });
    expect(changed.status(), await changed.text()).toBe(200);
  };
  await guestEmails(false);
  await morning();
  expect(await mails(back)).toHaveLength(0);
  await guestEmails(true);
  await morning();
  await expect.poll(async () => (await mails(back)).length, { timeout: 30_000 }).toBe(1);
  expect(await mails(never)).toHaveLength(0);

  const [{ ID }] = await mails(back);
  const text = (await (await fetch(`http://localhost:8025/api/v1/message/${ID}`)).json()).Text as string;
  const code = /coupon=([A-Z0-9]+)/.exec(text)?.[1] ?? "";
  expect(code).not.toBe("");

  await soldOut(page, true);
  const gone = await ask(page, "order-quotes", cart(dish.id, { couponCode: code }));
  console.log(`== sold out dish: ${gone.status()} ${await gone.text()}`);
  expect(gone.status()).toBeGreaterThanOrEqual(400);
  const without = await ask(page, "order-quotes", cart(other.id, { couponCode: code }));
  console.log(`== without the dish: ${without.status()} ${await without.text()}`);
  expect(without.status()).toBe(422);
  // What the guest reads on the website.
  await page.goto(`/menu?coupon=${code}`);
  await page.goto(`/menu?item=${other.id}`);
  const sheet = page.getByRole("dialog", { name: other.name });
  await sheet.getByRole("button", { name: /Add to order/ }).click();
  await expect(sheet).toBeHidden();
  await page.goto("/cart");
  await page.waitForTimeout(3000);
  console.log(`== cart says: ${(await page.locator("main").innerText()).replaceAll("\n", " | ")}`);

  await soldOut(page, false);
  await expect.poll(async () => (await ask(page, "order-quotes", cart(dish.id, { couponCode: code }))).status(), { timeout: 20_000 }).toBe(200);
  const used = await order(page, back, { couponCode: code }, dish.id);
  expect(Number(used.totals.discount)).toBe(Number(dish.price));
});
