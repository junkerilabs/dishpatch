import { execFileSync } from "node:child_process";
import { mkdirSync } from "node:fs";
import {
  type Browser,
  expect,
  type Locator,
  type Page,
  test,
} from "@playwright/test";
import {
  accounts,
  csrfToken,
  openAllDay,
  password,
  setCashOnPickup,
} from "../local/backend";

// The whole way of an offer on the real server, website and admin, with
// pictures. Mail goes to the stand-in mailbox only. Never merged.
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
  // To the end and back, so that frames far down are drawn too.
  await page.evaluate(() => window.scrollTo(0, document.body.scrollHeight));
  await page.waitForTimeout(500);
  await page.evaluate(() => window.scrollTo(0, 0));
  await page.waitForTimeout(700);
  const wide = await page.evaluate(
    () =>
      document.documentElement.scrollWidth -
      document.documentElement.clientWidth,
  );
  if (wide > 0) problems.push(`${name}: the page is ${wide}px too wide`);
  const to = {
    path: `pictures/${name}.jpg`,
    type: "jpeg",
    quality: 74,
  } as const;
  if (of) await of.screenshot(to);
  else {
    // A window as tall as the page, so that fixed bars are where they belong.
    const was = page.viewportSize() ?? sizes.computer;
    const height = await page.evaluate(
      () => document.documentElement.scrollHeight,
    );
    await page.setViewportSize({ width: was.width, height });
    await page.waitForTimeout(900);
    await page.screenshot({ ...to, fullPage: true });
    await page.setViewportSize(was);
  }
}
const both = async (page: Page, name: string, of?: Locator) => {
  for (const [size, viewport] of Object.entries(sizes)) {
    await page.setViewportSize(viewport);
    await shot(page, `${name}-${size}`, of);
  }
  await page.setViewportSize(sizes.computer);
};
type Mail = { ID: string; Subject: string; To: { Address: string }[] };
const mails = async (to: string): Promise<Mail[]> =>
  (
    await (
      await fetch("http://localhost:8025/api/v1/messages?limit=200")
    ).json()
  ).messages.filter((one: Mail) =>
    one.To.some(({ Address }) => Address === to),
  );
const mail = async (to: string, subject: RegExp) => {
  let found: Mail | undefined;
  await expect
    .poll(
      async () => {
        found = (await mails(to)).find((one) => subject.test(one.Subject));
        return found?.Subject;
      },
      { timeout: 60_000 },
    )
    .toMatch(subject);
  return (
    await fetch(`http://localhost:8025/api/v1/message/${found?.ID}`)
  ).json() as Promise<{ HTML: string; Text: string; ID: string }>;
};
async function mailShot(browser: Browser, name: string, html: string) {
  for (const [size, viewport] of Object.entries({
    computer: { width: 720, height: 900 },
    phone: { width: 390, height: 844 },
  }))
    for (const colorScheme of ["light"] as const) {
      const page = await browser.newPage({ viewport, colorScheme });
      await page.setContent(html, { waitUntil: "load" });
      await shot(page, `${name}-${size}`);
      await page.close();
    }
}
/** The restaurant's clock set to its morning, and the run started now. */
async function morning() {
  const hour = new Date().getUTCHours();
  const ahead = ((11 - hour + 36) % 24) - 12;
  const zone = `Etc/GMT${-ahead >= 0 ? "+" : ""}${-ahead}`;
  const was = sql(
    "select time_zone from locations l join tenants t on t.id=l.tenant_id where t.slug='demo' limit 1",
  );
  const all = (to: string) =>
    sql(
      `update locations set time_zone='${to}' where tenant_id=(select id from tenants where slug='demo')`,
    );
  all(zone);
  sql("delete from automatic_email_runs");
  sql(
    "update scheduled_tasks set execution_time=now() where task_name='marketing-automatic-email-plan'",
  );
  await expect
    .poll(() => sql("select count(*) from automatic_email_runs"), {
      timeout: 60_000,
    })
    .not.toBe("0");
  await expect
    .poll(
      () =>
        sql(
          "select count(*) from automatic_email_sends where status='PLANNED'",
        ),
      { timeout: 90_000 },
    )
    .toBe("0");
  all(was);
}
let dish: { id: string; name: string };
let locationId: string;
async function toCheckout(page: Page) {
  await page.goto(`/menu?item=${dish.id}`);
  const sheet = page.getByRole("dialog", { name: dish.name });
  await sheet.getByRole("button", { name: /Add to order/ }).click();
  await expect(sheet).toBeHidden();
  await page.goto("/checkout");
  await page.getByRole("radio", { name: "Pay at pickup" }).check();
}
const fill = async (page: Page, name: string, email: string) => {
  await page.getByLabel("Full name").fill(name);
  await page.getByLabel("Email").first().fill(email);
  await page.getByLabel("Mobile number").fill("+12175550142");
};
const place = async (page: Page) => {
  const placing = page.waitForResponse(
    (response) =>
      response.url().endsWith("/orders") &&
      response.request().method() === "POST",
  );
  await page.getByRole("button", { name: /Place pickup order/ }).click();
  const response = await placing;
  expect(response.status(), await response.text()).toBe(201);
  return response.json();
};
const offersBox = (page: Page) =>
  page.getByRole("checkbox", { name: /^Email me offers from / });
const signIn = async (page: Page, who: string, next: string) => {
  await page.goto(next);
  await page.getByLabel("Email").first().fill(who);
  await page.getByLabel("Password", { exact: true }).first().fill(password);
  await page.getByRole("button", { name: "Sign in", exact: true }).click();
  await expect(page).toHaveURL(new RegExp(`${next}$`), { timeout: 30_000 });
  await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
};

test.beforeAll(async ({ request }) => {
  mkdirSync("pictures", { recursive: true });
  const [location] = (await (await request.get("/api/v1/locations")).json())
    .content;
  locationId = location.id;
  await setCashOnPickup(request, locationId, true);
  await openAllDay(request, locationId);
  const menu = await (
    await request.get(`/api/v1/locations/${locationId}/menu`)
  ).json();
  dish = menu.categories
    .flatMap((category: { items?: object[] }) => category.items ?? [])
    .find(
      (item: { available: boolean; price: string }) =>
        item.available && Number(item.price) >= 8,
    );
});
test.afterAll(() => {
  console.log(`== problems: ${problems.length}\n${problems.join("\n")}`);
});

const campaign = (page: Page, name: string) =>
  page
    .getByRole("region", { name: "Automated campaigns" })
    .getByRole("row")
    .filter({ hasText: name });

test("the owner sets the emails up", async ({ page }) => {
  await signIn(page, accounts.owner, "/admin/promos");
  await expect(campaign(page, "We miss you")).toBeVisible();
  await shot(
    page,
    "1-admin-campaigns-close-up",
    page.getByRole("region", { name: "Automated campaigns" }),
  );
  await both(page, "1-admin-all-off");

  await page.getByRole("link", { name: "Edit We miss you" }).click();
  await expect(page.getByRole("switch")).toHaveCount(1);
  await page.getByRole("switch").click();
  await page.getByLabel("Percent off", { exact: true }).last().fill("15");
  await page.getByLabel("Minimum order").fill("5");
  await page.getByText("Remind guests 3 days before").click();
  await expect(
    page.frameLocator("iframe").getByText("15% off your next order"),
  ).toBeVisible();
  await both(page, "2-admin-we-miss-you");
  await page.setViewportSize(sizes.phone);
  await page.locator("iframe").scrollIntoViewIfNeeded();
  await page.mouse.wheel(0, 300);
  await page.waitForTimeout(1200);
  await page.screenshot({
    path: "pictures/2-admin-we-miss-you-preview-phone.jpg",
    type: "jpeg",
    quality: 74,
  });
  await page.setViewportSize(sizes.computer);
  await page.getByRole("button", { name: "Save", exact: true }).click();
  await expect(page.getByText(/Saved. Campaign is on/)).toBeVisible();

  await page.goto("/admin/promos/automated/birthday");
  await expect(page.getByRole("switch")).toHaveCount(1);
  await page.getByRole("switch").click();
  await page.getByRole("button", { name: "Save", exact: true }).click();
  await expect(page.getByText("Choose an item.")).toBeVisible();
  await shot(page, "3-admin-birthday-dish-missing");
  await page.getByLabel("Item", { exact: true }).selectOption(dish.id);
  await expect(
    page.frameLocator("iframe").getByText(`A free ${dish.name}`),
  ).toBeVisible();
  await both(page, "4-admin-birthday");
  await page.getByRole("button", { name: "Send me a test" }).click();
  await expect(page.getByText(/Test sent to owner@demo.example/)).toBeVisible();
  await page.getByRole("button", { name: "Save", exact: true }).click();
  await expect(page.getByText(/Saved. Campaign is on/)).toBeVisible();
  for (const [slug, as] of [
    ["welcome", "5-admin-welcome"],
    ["frequent-guest", "6-admin-frequent-guest"],
  ]) {
    await page.goto(`/admin/promos/automated/${slug}`);
    await expect(page.getByRole("switch")).toHaveCount(1);
    await page.getByRole("switch").click();
    if (slug === "frequent-guest") {
      await page.getByLabel("Number of orders").fill("2");
      await page.getByRole("radio", { name: "Spend and save" }).check();
      await page.getByLabel("Amount off", { exact: true }).last().fill("2");
      await page.getByLabel("Minimum spend").fill("5");
    }
    await page.waitForTimeout(1200);
    await shot(page, `${as}-computer`);
    await page.getByRole("button", { name: "Save", exact: true }).click();
    await expect(page.getByText(/Saved. Campaign is on/)).toBeVisible();
  }
});

test("the emails follow the website's theme", async ({ page, browser }) => {
  await signIn(page, accounts.owner, "/admin/promos");
  for (const name of ["TAMARIND", "KAITO", "MARQUEE", "HIMAL"]) {
    theme(name);
    await page.goto("/admin/promos/automated/birthday");
    const shown = page.locator("iframe");
    await expect(shown).toBeVisible();
    await expect
      .poll(async () => (await shown.getAttribute("srcdoc")) ?? "", {
        timeout: 20_000,
      })
      .toContain(`/theme-fonts/${name.toLowerCase()}.css`);
    const html = (await shown.getAttribute("srcdoc")) ?? "";
    await page.waitForTimeout(800);
    await shot(page, `18-admin-preview-${name.toLowerCase()}`);
    await mailShot(browser, `18-email-birthday-${name.toLowerCase()}`, html);
  }
});

for (const [name, as] of [
  ["HIMAL", "light"],
  ["TAMARIND", "dark"],
])
  test(`checkout asks for offers, ${as}`, async ({ page }) => {
    theme(name);
    await expect
      .poll(
        async () => {
          await page.goto("/menu");
          return page.locator(`[data-theme="${name}"]`).count();
        },
        { timeout: 60_000 },
      )
      .toBeGreaterThan(0);
    await toCheckout(page);
    await expect(offersBox(page)).not.toBeChecked();
    await both(page, `7-checkout-${as}`);
    const card = page.locator("section", { has: offersBox(page) });
    await offersBox(page).check();
    await shot(page, `7-checkout-${as}-close-up`, card);
  });

test("guests order, the emails go out, and a code works for its guest alone", async ({
  page,
  browser,
}) => {
  theme("HIMAL");
  const order = async (email: string, offers: boolean) => {
    await toCheckout(page);
    await fill(page, "Asha Rai", email);
    if (offers) await offersBox(page).check();
    return place(page);
  };
  const shifted = (id: string, days: number) =>
    sql(
      `update orders set placed_at=now()-interval '${days} days' where id='${id}'`,
    );
  const gone = "asha.gone@example.test";
  const silent = "bina.silent@example.test";
  const fresh = "chandra.new@example.test";
  const regular = "dev.regular@example.test";
  shifted((await order(gone, true)).id, 30);
  shifted((await order(silent, false)).id, 30);
  await order(fresh, true);
  await order(regular, true);
  await order(regular, false);
  await expect
    .poll(() => sql("select count(*) from offer_consents where agreed"))
    .toBe("3");
  // Yesterday, and the emails on since before that.
  sql(
    `update orders set placed_at=now()-interval '1 day' where guest_email in ('${fresh}','${regular}')`,
  );
  sql("update automatic_emails set enabled_at=now()-interval '3 days'");
  await morning();
  await morning();

  const missed = await mail(gone, /We miss you/);
  await mailShot(browser, "10-email-we-miss-you", missed.HTML);
  await mailShot(
    browser,
    "11-email-welcome",
    (await mail(fresh, /first order/)).HTML,
  );
  await mailShot(
    browser,
    "12-email-thank-you",
    (await mail(regular, /^Thank you from/)).HTML,
  );
  const offers = async (to: string) =>
    (await mails(to)).filter((one) =>
      /We miss you|first order|^Thank you from/.test(one.Subject),
    ).length;
  expect(await offers(gone)).toBe(1);
  expect(await offers(fresh)).toBe(1);
  expect(await offers(regular)).toBe(1);
  expect(await offers(silent)).toBe(0);

  // The button in the email carries the code to checkout.
  const link = /https?:\S+\/menu\?coupon=([A-Z0-9]+)/.exec(missed.Text);
  const code = link?.[1] ?? "";
  console.log(`== code ${code.length} letters, link ${link?.[0].slice(0, 40)}`);
  await page.goto(`/menu?coupon=${code}`);
  await expect(page.getByText(`${code} is on your order`)).toBeVisible();
  await both(page, "12b-menu-from-the-email");
  await toCheckout(page);
  await expect(page.getByText(`${code} applied`)).toBeVisible();
  await fill(page, "Somebody Else", "someone.else@example.test");
  await expect(
    page.getByText(/This code is for a different email address/),
  ).toBeVisible();
  await expect(
    page.getByRole("button", { name: `Remove ${code}` }),
  ).toBeVisible();
  await both(page, "13-checkout-code-of-somebody-else");
  await page.getByLabel("Email").first().fill(gone);
  await expect(page.getByText(`${code} applied`)).toBeVisible();
  await shot(page, "14-checkout-code-works-computer");
  const used = await place(page);
  expect(Number(used.totals.discount)).toBeGreaterThan(0);
  const answer = await page.request.post(
    `/api/v1/locations/${locationId}/order-quotes`,
    {
      headers: { "X-XSRF-TOKEN": await csrfToken(page.request) },
      data: {
        fulfillment: "PICKUP",
        paymentMethod: "CASH_ON_PICKUP",
        couponCode: code,
        lines: [{ itemId: dish.id, quantity: 1 }],
      },
    },
  );
  expect((await answer.json()).code).toBe("COUPON_ALREADY_USED");

  // The link at the foot stops them, without signing in.
  const stop = /https?:\S+(\/offers\/stop\?token=\S+)/.exec(missed.Text)?.[1];
  await page.goto(stop ?? "/");
  await expect(
    page.getByRole("heading", { name: "You’re unsubscribed" }),
  ).toBeVisible();
  await both(page, "15-offers-stopped");
  expect(sql(`select agreed from offer_consents where email='${gone}'`)).toBe(
    "f",
  );
  // Gmail's own button: no cookies, a form, the address in the header.
  await page.getByRole("button", { name: "Resubscribe" }).click();
  await expect(
    page.getByRole("heading", { name: "You’re subscribed" }),
  ).toBeVisible();
  const headers = await (
    await fetch(`http://localhost:8025/api/v1/message/${missed.ID}/headers`)
  ).json();
  const oneClick = new URL(headers["List-Unsubscribe"][0].replace(/[<>]/g, ""));
  const pressed = await fetch(
    `http://demo.localhost:3200${oneClick.pathname}`,
    {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: "List-Unsubscribe=One-Click",
      redirect: "manual",
    },
  );
  console.log(
    `== one click ${pressed.status} ${headers["List-Unsubscribe-Post"]}`,
  );
  expect(pressed.status).toBe(200);
  expect(sql(`select agreed from offer_consents where email='${gone}'`)).toBe(
    "f",
  );
});

test("a customer switches offers on, adds a birthday and gets the treat", async ({
  page,
  browser,
}) => {
  // The seeded customer, with the address confirmed.
  sql(
    `update users set email_verified_at=now() where email='${accounts.customer}'`,
  );
  await page.goto("/sign-in?next=/account");
  const form = page.getByRole("form", { name: "Sign in" });
  await form.getByLabel("Email").fill(accounts.customer);
  await form.getByLabel("Password", { exact: true }).fill(password);
  await form.getByRole("button", { name: "Sign in" }).click();
  const offers = page.getByRole("switch", { name: /Offers by email/ });
  await expect(offers).toBeEnabled();
  await expect(offers).not.toBeChecked();
  const birthday = page.getByRole("region", { name: "Your birthday" });
  await expect(birthday).toContainText(/Get a free/i);
  await both(page, "8-account-light");

  // The order's page, before the birthday is there.
  await toCheckout(page);
  await expect(offersBox(page)).toBeVisible();
  await place(page);
  await expect(
    page.getByRole("heading", { name: "Get a birthday treat" }),
  ).toBeVisible();
  await both(page, "9-order-placed-birthday-line");

  await page.goto("/account");
  await offers.click();
  await expect(page.getByText("Saved.", { exact: true })).toBeVisible();
  await expect(offers).toBeChecked();
  const day = new Date(Date.now() + 5 * 86_400_000);
  await birthday
    .getByLabel("Month")
    .selectOption(String(day.getUTCMonth() + 1));
  await birthday.getByLabel("Day").selectOption(String(day.getUTCDate()));
  await birthday.getByRole("button", { name: "Save birthday" }).click();
  await expect(page.getByText("Birthday saved.")).toBeVisible();
  await toCheckout(page);
  await expect(offersBox(page)).toHaveCount(0);
  sql(
    "update loyalty_members set birthday_set_at=now()-interval '30 days' where birth_month is not null",
  );
  await morning();
  const treat = await mail(accounts.customer, /birthday treat/);
  await mailShot(browser, "16-email-birthday", treat.HTML);
  theme("TAMARIND");
  await expect
    .poll(
      async () => {
        await page.goto("/account");
        return page.locator('[data-theme="TAMARIND"]').count();
      },
      { timeout: 60_000 },
    )
    .toBeGreaterThan(0);
  await expect(offers).toBeChecked();
  await both(page, "8-account-dark");
  theme("HIMAL");
});

test("the owner sees what came back", async ({ page }) => {
  await signIn(page, accounts.owner, "/admin/promos");
  const missed = campaign(page, "We miss you");
  await expect(
    missed.getByRole("cell", { name: "1", exact: true }).last(),
  ).toBeVisible();
  await both(page, "17-admin-results");
  await page.goto("/admin/activity");
  await expect(
    page.getByText("Switched an automated campaign on").first(),
  ).toBeVisible();
});
