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

test("win-back: at most 50 older guests a day", async ({ page }) => {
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
  const first = (await order(page, "old0@example.test")).id;
  daysAgo(first, 100);
  await expect.poll(() => sql("select count(*) from offer_consents where agreed")).toBe("1");
  sql(`insert into orders select (jsonb_populate_record(null::orders, to_jsonb(o) || jsonb_build_object('id', gen_random_uuid(), 'order_number', 'OLD-' || n, 'guest_email', 'old' || n || '@example.test'))).* from orders o, generate_series(1, 59) n where o.id='${first}'`);
  sql("insert into offer_consents select (jsonb_populate_record(null::offer_consents, to_jsonb(c) || jsonb_build_object('id', gen_random_uuid(), 'email', 'old' || n || '@example.test'))).* from offer_consents c, generate_series(1, 59) n");
  const on = async (includePast: boolean) => {
    const headers = await asOwner(page.request);
    const all = await (await page.request.get("/api/v1/admin/automatic-emails", { headers })).json();
    const { version } = all.emails.find(({ kind }: { kind: string }) => kind === "WIN_BACK");
    const answer = await page.request.put("/api/v1/admin/automatic-emails/WIN_BACK", {
      headers: { ...headers, "If-Match": `"${version}"` },
      data: { enabled: true, subject: "We miss you", message: "Come by.", offer: "PERCENT_OFF", percentOff: "10", validDays: 14, afterCount: 30, includePast },
    });
    expect(answer.ok(), await answer.text()).toBe(true);
  };
  const sent = () => sql("select count(*) from automatic_email_sends where status='SENT'");
  await on(false);
  await morning();
  expect(sent()).toBe("0");
  await on(true);
  await morning();
  expect(sent()).toBe("50");
  await morning();
  expect(sent()).toBe("60");
  // The two questions of the going back steps.
  console.log(`== going back: ${sql("SELECT EXISTS (SELECT 1 FROM orders WHERE payment_method IN ('SPLIT', 'GIFT_CARD')) OR EXISTS (SELECT 1 FROM payments WHERE provider IN ('GIFT_CARD', 'CARD_READER')) OR EXISTS (SELECT 1 FROM payments WHERE NOT counted)")}`);
  console.log(`== discounted and unpaid: "${sql("SELECT order_number FROM orders WHERE automatic_discounts IS NOT NULL AND payment_status IN ('PENDING', 'FAILED') AND status <> 'CANCELLED'")}"`);
});
