import { mkdirSync, readdirSync, readFileSync } from "node:fs";
import path from "node:path";
import { type Browser, chromium, expect, type Page, test, webkit } from "@playwright/test";

const out = process.env.OUT ?? "out";
const emails = process.env.EMAILS ?? "";
const themes = readdirSync(emails).filter((one) => !["heyord", "own-brand"].includes(one));
const grey = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 16 12"><rect width="16" height="12" fill="#b9b2a6"/></svg>';
const dishes: Record<string, string> = {
  forno: "Prosciutto e rúcola", comal: "Tacos de piña y jalapeño", saigon: "Phở bò tái nạm",
  kaito: "サーモン握り Salmon nigiri", tamarind: "पनीर टिक्का Paneer tikka", lantern: "麻婆豆腐 Mapo tofu",
};
mkdirSync(out, { recursive: true });

async function open(page: Page, file: string) {
  await page.route("https://namche.example/theme-fonts/**", (route) => {
    const at = new URL(route.request().url()).pathname;
    return route.fulfill({ path: path.join("public", at), headers: { "Access-Control-Allow-Origin": "*" } });
  });
  await page.route("https://mail.example/**", (route) =>
    route.fulfill({ contentType: "text/html; charset=utf-8", body: readFileSync(path.join(emails, file), "utf8")
      .replaceAll("cid:platform-icon", `data:image/png;base64,${readFileSync(path.join(emails, "..", "icon.png")).toString("base64")}`)
      .replaceAll("https://pictures.example/logo.png", `data:image/png;base64,${readFileSync(path.join(emails, "..", "logo.png")).toString("base64")}`) }));
  await page.goto(`https://mail.example/${file}`);
  await page.evaluate(() => document.fonts.ready);
}
async function shot(browser: Browser, file: string, width: number, name: string, colorScheme: "light" | "dark" = "light", change?: () => void) {
  const context = await browser.newContext({ viewport: { width, height: 600 }, deviceScaleFactor: 2, colorScheme });
  const page = await context.newPage();
  await open(page, file);
  if (change) await page.evaluate(change);
  const wide = await page.evaluate(() => document.documentElement.scrollWidth);
  expect(wide, `${file} at ${width}`).toBeLessThanOrEqual(width);
  const font = await page.evaluate(() => {
    const h1 = document.querySelector("h1");
    const family = h1 ? getComputedStyle(h1).fontFamily.split(",")[0] : "";
    return { family, loaded: [...document.fonts].some((one) => one.status === "loaded" && family.includes(one.family.replaceAll('"', ""))) };
  });
  await page.screenshot({ path: path.join(out, `${name}.png`), fullPage: true });
  await context.close();
  return font;
}

for (const theme of themes) {
  test(`email ${theme}`, async () => {
    const apple = await webkit.launch();
    const google = await chromium.launch();
    const darkened = await chromium.launch({ args: ["--enable-features=WebContentsForceDark"] });
    for (const width of [390, 700]) {
      const font = await shot(apple, `${theme}/order-confirmation.html`, width, `email-${theme}-${width}`);
      expect(font.loaded, `${theme} ${font.family}`).toBe(true);
    }
    await shot(apple, `${theme}/order-confirmation.html`, 390, `appledark-${theme}`, "dark");
    // Gmail: no fonts from elsewhere.
    await shot(google, `${theme}/order-confirmation.html`, 390, `gmail-${theme}`, "light", () => {
      for (const one of document.querySelectorAll("link")) one.remove();
    });
    // A mail program that drops the head's styles as well.
    await shot(google, `${theme}/order-confirmation.html`, 390, `nostyles-${theme}`, "light", () => {
      for (const one of document.querySelectorAll("link, style")) one.remove();
    });
    await shot(darkened, `${theme}/order-confirmation.html`, 390, `forceddark-${theme}`, "dark", () => {
      for (const one of document.querySelectorAll("link, meta[name=color-scheme]")) one.remove();
    });
    await shot(google, `${theme}/order-confirmation.html`, 320, `narrow-${theme}`);
    for (const one of [apple, google, darkened]) await one.close();
  });
}
test("email every template", async () => {
  const apple = await webkit.launch();
  for (const theme of ["himal", "table", "heyord", "own-brand"])
    for (const file of readdirSync(path.join(emails, theme)))
      for (const width of [390, 700])
        await shot(apple, `${theme}/${file}`, width, `all-${theme}-${file.replace(".html", "")}-${width}`);
  await apple.close();
});

for (const theme of themes) {
  test(`website ${theme}`, async () => {
    const browser = await chromium.launch();
    for (const width of [390, 1280]) {
      const context = await browser.newContext({ viewport: { width, height: 800 }, deviceScaleFactor: 2 });
      const page = await context.newPage();
      await page.request.post("http://localhost:4010/test/reset");
      await page.route("https://photos.test/**", (route) => route.fulfill({ contentType: "image/svg+xml", body: grey }));
      const site = `http://${theme}-demo.localhost:3100`;
      const dish = dishes[theme] ?? "Chicken momo";
      await page.goto(`${site}/menu`);
      await page.getByRole("link", { name: `Add ${dish}` }).click();
      const sheet = page.getByRole("dialog", { name: dish });
      await sheet.getByRole("button", { name: /Add to order/ }).click();
      await expect(sheet).toBeHidden();
      await page.goto(`${site}/checkout`);
      await page.getByLabel("Full name").fill("Asha Rai");
      await page.getByLabel("Email").fill("asha@example.test");
      await page.getByLabel("Mobile number").fill("+12175550123");
      await page.getByRole("button", { name: /Place pickup order/ }).click();
      await expect(page.getByRole("heading", { level: 1, name: "Your order is confirmed" })).toBeVisible();
      await page.evaluate(() => document.fonts.ready);
      await page.screenshot({ path: path.join(out, `site-${theme}-${width}.png`), fullPage: true });
      await context.close();
    }
    await browser.close();
  });
}
