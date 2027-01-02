import { expect, test } from "@playwright/test";
import { checkButton, checkFrame, guarded, standInForTurnstile } from "./turnstile-stand-in";

test.beforeEach(async ({ request }) => {
  await request.post("http://localhost:4010/test/reset");
});
for (const how of ["email only", "password too", "password, then away from it", "no scan"])
  test(`a press after ${how}`, async ({ page, browser }) => {
    await standInForTurnstile(page);
    await page.goto(`${guarded}/admin/orders`);
    await expect(checkButton(page)).toBeVisible();
    const inside = checkFrame(page).contentFrame().locator("body");
    await inside.evaluate(() => {
      const seen: string[] = [];
      (window as unknown as { seen: string[] }).seen = seen;
      for (const name of ["pointerdown", "touchstart", "mousedown", "pointerup", "click", "pointercancel"])
        addEventListener(name, (e) => seen.push(`${name}@${Math.round((e as MouseEvent).clientX ?? -1)},${Math.round((e as MouseEvent).clientY ?? -1)}`), true);
    });
    await page.evaluate(() => {
      const seen: string[] = [];
      (window as unknown as { seen: string[] }).seen = seen;
      for (const name of ["pointerdown", "mousedown", "click", "blur", "resize", "scroll"])
        addEventListener(name, (e) => seen.push(`${name}@${(e.target as Element)?.tagName ?? "window"}`), true);
    });
    await page.getByLabel("Email").fill("twostep@demo.example");
    if (how !== "email only") await page.getByLabel("Password").fill("right");
    if (how.includes("away")) await page.getByRole("heading", { level: 1 }).click();
    const says = async () =>
      `${await inside.innerText()} inside ${await inside.evaluate(() => (window as unknown as { seen: string[] }).seen.join(" "))} | page ${await page.evaluate(() => (window as unknown as { seen: string[] }).seen.join(" "))}`;
    const at = await checkFrame(page).boundingBox();
    await checkButton(page).click();
    await page.waitForTimeout(700);
    console.log(`@@ ${browser.version()} ${how}: frame ${JSON.stringify(at)}; first press: ${await says()}`);
    if (await checkButton(page).count()) {
      await checkButton(page).click();
      await page.waitForTimeout(700);
      console.log(`@@ ${how}: second press: ${await says()}`);
    }
  });
